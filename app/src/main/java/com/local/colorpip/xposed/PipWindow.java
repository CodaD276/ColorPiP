package com.local.colorpip.xposed;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;

import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipMediaActions;

import java.util.HashMap;
import java.util.Map;

import static com.local.colorpip.xposed.SystemUiPipHook.callMethodZero;
import static com.local.colorpip.xposed.SystemUiPipHook.getFieldValue;

/** Decisions shared by menu actions, launcher returns and task teardown. */
final class PipWindow {
    static final String YOUTUBE = "com.google.android.youtube";

    private PipWindow() {}

    static java.util.List<?> itemKey(long queueId, MediaMetadata metadata) {
        String mediaId = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        String mediaUri = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI);
        String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        long duration = metadata == null ? 0L : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        return java.util.Arrays.asList(
                queueId, mediaId, mediaUri, mediaId == null && mediaUri == null ? title : null, duration);
    }

    static java.util.List<?> itemKey(PlaybackState state, MediaMetadata metadata) {
        return itemKey(state == null ? -1L : state.getActiveQueueItemId(), metadata);
    }

    // Only an opaque item fingerprint crosses processes. Never send the title or URI.
    static String itemToken(MediaController media) {
        return itemToken(media.getPlaybackState(), media.getMetadata());
    }

    static String itemToken(PlaybackState state, MediaMetadata metadata) {
        String json = new org.json.JSONArray(itemKey(state, metadata)).toString();
        return java.util.UUID.nameUUIDFromBytes(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    static int actions(MediaController media) {
        return media == null ? 0 : actions(media.getPlaybackState(), media.getMetadata());
    }

    static int actions(PlaybackState state, MediaMetadata item) {
        if (state == null) return 0;
        return PipMediaActions.controls(state.getActions(), state.getState(),
                item == null ? 0 : item.getLong(MediaMetadata.METADATA_KEY_DURATION), state.getPosition());
    }

    static boolean video(String pkg, int category) {
        return pkg != null && (PipConstants.isBiliFamilyPackage(pkg) || PipConstants.MODULE_PACKAGE.equals(pkg)
                || YOUTUBE.equals(pkg) || category == ApplicationInfo.CATEGORY_VIDEO);
    }

    static boolean ownerConfirmed(int count, boolean selected, boolean tokenMatch) {
        return selected && count == 1 && tokenMatch;
    }

    // Resolve at intent boundaries only, never on a motion event or a rendered frame.
    static boolean canOwn(Context context, Object controller, String pkg, MediaController selected) {
        Object state = getFieldValue(controller, "mPipTransitionState");
        return canOwn(context, controller, pkg, selected, callMethodZero(state, "getPipTaskInfo"));
    }

    static boolean canOwn(Context context, Object controller, String pkg, MediaController selected, Object task) {
        if (selected == null || pkg == null || getFieldValue(controller, "mCloseAction") != null) return false;
        Object params = getFieldValue(task, "pictureInPictureParams");
        if (callMethodZero(params, "getCloseAction") != null) return false;
        try {
            if (!PipClose.matches(PipClose.owner(task), pkg, selected.getPackageName())) return false;
            ApplicationInfo app = context.getPackageManager().getApplicationInfo(pkg, 0);
            if (!video(pkg, app.category) || !Integer.valueOf(android.os.Process.myUid() / 100000)
                    .equals(getFieldValue(task, "userId"))) return false;
            PlaybackState playback = selected.getPlaybackState();
            if (playback == null || (playback.getState() != PlaybackState.STATE_PAUSED
                    && (actions(selected) & PipMediaActions.PAUSE) == 0)) return false;
            return unique(context, pkg, selected);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean unique(Context context, String pkg, MediaController selected) {
        if (context == null || pkg == null) return false;
        try {
            MediaSessionManager manager = context.getSystemService(MediaSessionManager.class);
            int count = 0;
            boolean match = false;
            for (MediaController other : manager.getActiveSessions(null)) {
                if (!pkg.equals(other.getPackageName())) continue;
                count++;
                if (selected != null && selected.getSessionToken().equals(other.getSessionToken()))
                    match = true;
            }
            return ownerConfirmed(count, selected != null, match);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    // A null scope is the shared global preset. Compare the saved default on entry
    // too, since another application can edit its own preset while this one plays.
    static final class Sizes {
        private static final class Value {
            final float fraction;
            final int saved;
            Value(float fraction, int saved) { this.fraction = fraction; this.saved = saved; }
        }

        private final Map<Integer, Map<String, Value>> values = new HashMap<>();
        synchronized void record(int display, String scope, float fraction, int saved) {
            if (fraction > 0f && Float.isFinite(fraction))
                values.computeIfAbsent(display, id -> new HashMap<>()).put(scope, new Value(fraction, saved));
        }

        // Both the remembered fraction and the limit are in area units. For a
        // portrait movie either can exceed 1 even on a display with maxWidth < 100%.
        synchronized float resolve(int display, String scope, int min, int saved, float limit) {
            Map<String, Value> entries = values.get(display);
            Value value = entries == null ? null : entries.get(scope);
            if (value == null) return saved / 100f;
            if (value.saved != saved) {
                entries.remove(scope);
                return saved / 100f;
            }
            return Math.max(min / 100f, Math.min(limit, value.fraction));
        }

        synchronized void forget(String scope) {
            for (Map<String, Value> entries : values.values()) entries.remove(scope);
        }
        synchronized void clear() { values.clear(); }
    }
}
