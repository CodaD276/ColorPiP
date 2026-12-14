package com.local.colorpip.xposed;

import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;

import com.local.colorpip.core.PipConfig;

import java.util.Objects;

import static com.local.colorpip.xposed.SystemUiPipHook.*;

/** A callback belongs to one task and one media token. Late callbacks cannot
 * cancel a newer task's close or act on a reused Shell controller. */
final class PipCompletion {
    private static PipCompletion bound;
    private final MediaController media;
    private final Handler handler = new Handler(Looper.myLooper());
    private final Object touch, menu, transition, token;
    private MediaMetadata lastPlaying;
    private boolean nextExpected;

    private PipCompletion(MediaController media, Object touch, Object menu, Object state, Object token) {
        this.media = media;
        this.touch = touch;
        this.menu = menu;
        this.transition = state;
        this.token = token;
    }

    static void bind(MediaController next, Object touch, Object menu) {
        Object state = next == null ? null : getFieldValue(touch, "mPipTransitionState");
        Object token = callMethodZero(state, "getPipTaskToken");
        if (bound != null) {
            if (next != null && bound.menu == menu && bound.touch == touch && bound.token.equals(token)
                    && bound.media.getSessionToken().equals(next.getSessionToken())) return;
            PipCompletion old = bound;
            bound = null;
            old.handler.removeCallbacks(old.close);
            old.media.unregisterCallback(old.listener);
        }
        if (next == null || token == null) return;
        bound = new PipCompletion(next, touch, menu, state, token);
        next.registerCallback(bound.listener, bound.handler);
        bound.observe(next.getPlaybackState());
    }

    private void observe(PlaybackState state) {
        if (state == null || state.getState() != PlaybackState.STATE_PLAYING) return;
        lastPlaying = media.getMetadata();
        nextExpected = (state.getActions() & PlaybackState.ACTION_SKIP_TO_NEXT) != 0
                || !atQueueEnd(media, state);
    }

    private boolean sameItem(MediaMetadata now) {
        if (lastPlaying == null || now == null) return false;
        return Objects.equals(lastPlaying.getDescription().getMediaId(), now.getDescription().getMediaId())
                && Objects.equals(lastPlaying.getDescription().getMediaUri(), now.getDescription().getMediaUri())
                && android.text.TextUtils.equals(lastPlaying.getDescription().getTitle(), now.getDescription().getTitle())
                && lastPlaying.getLong(MediaMetadata.METADATA_KEY_DURATION) == now.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }

    private final MediaController.Callback listener = new MediaController.Callback() {
        @Override public void onSessionDestroyed() {
            if (bound == PipCompletion.this) bind(null, null, null);
        }
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            if (bound != PipCompletion.this) return;
            handler.removeCallbacks(close);
            observe(state);
            MediaMetadata item = media.getMetadata();
            if (!nextExpected && sameItem(item) && terminalStop(media, state, item))
                handler.postDelayed(close, 2500);
        }
    };

    private final Runnable close = this::dismiss;

    private void dismiss() {
        if (bound != this || !token.equals(callMethodZero(transition, "getPipTaskToken"))) return;
        PipConfig cfg = getConfig();
        if (!cfg.globalEnabled || !cfg.closeOnCompletion || PipClose.isClosing(touch)) return;
        MediaController current = currentPipMedia(menu);
        MediaMetadata now = media.getMetadata();
        if (current == null || !current.getSessionToken().equals(media.getSessionToken())
                || !sameItem(now) || !terminalStop(media, media.getPlaybackState(), now)
                || !PipWindow.unique(resolveContext(menu), media.getPackageName(), current)) return;
        callMethodZero(callMethodZero(touch, "getMotionHelper"), "dismissPip");
    }

    static boolean terminal(int state, CharSequence error, long actions, long position, long duration, boolean end) {
        return state == PlaybackState.STATE_STOPPED && error == null && duration > 0 && position == duration
                && (actions & PlaybackState.ACTION_SKIP_TO_NEXT) == 0 && end;
    }

    private static boolean terminalStop(MediaController media, PlaybackState state, MediaMetadata meta) {
        return state != null && meta != null && terminal(state.getState(), state.getErrorMessage(),
                state.getActions(), state.getPosition(), meta.getLong(MediaMetadata.METADATA_KEY_DURATION),
                atQueueEnd(media, state));
    }

    private static boolean atQueueEnd(MediaController media, PlaybackState state) {
        java.util.List<android.media.session.MediaSession.QueueItem> queue = media.getQueue();
        return queue == null || queue.isEmpty() || (state.getActiveQueueItemId() >= 0
                && queue.get(queue.size()-1).getQueueId() == state.getActiveQueueItemId());
    }
}
