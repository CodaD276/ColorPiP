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

    static Object itemKey(long queueId, MediaMetadata metadata) {
        String mediaId = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        String mediaUri = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI);
        String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        long duration = metadata == null ? 0L : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        return java.util.Arrays.asList(
                queueId, mediaId, mediaUri, mediaId == null && mediaUri == null ? title : null, duration);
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
        if (selected == null || pkg == null || getFieldValue(controller, "mCloseAction") != null) return false;
        Object state = getFieldValue(controller, "mPipTransitionState");
        Object task = callMethodZero(state, "getPipTaskInfo");
        if (!pkg.equals(PipClose.owner(task))) return false;
        Object params = getFieldValue(task, "pictureInPictureParams");
        if (callMethodZero(params, "getCloseAction") != null) return false;
        try {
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

        private final Map<String, Value> values = new HashMap<>();
        synchronized void record(String scope, float fraction, int saved) {
            if (fraction > 0f && Float.isFinite(fraction)) values.put(scope, new Value(fraction, saved));
        }
        synchronized float resolve(String scope, int min, int saved, int max) {
            Value value = values.get(scope);
            if (value == null || value.saved != saved) {
                values.remove(scope);
                return saved / 100f;
            }
            return Math.max(min / 100f, Math.min(max / 100f, value.fraction));
        }
        synchronized void forget(String scope) { values.remove(scope); }
        synchronized void clear() { values.clear(); }
    }
}
