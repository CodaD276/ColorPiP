package com.local.colorpip.xposed;

import android.app.Activity;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** App sessions have precedence. A codec frame is not a transport control. */
final class PipBridgeMedia {
    private final WeakHashMap<MediaSession, WeakReference<Object>> callbacks = new WeakHashMap<>();
    private volatile MediaSession fallback;
    private WeakReference<Object> fallbackPlayer;
    private long source;
    private long duration;

    synchronized void callback(MediaSession session, Object callback) {
        if (callback == null) callbacks.remove(session);
        else callbacks.put(session, new WeakReference<>(callback));
    }

    synchronized boolean hasApp() {
        for (MediaSession session : callbacks.keySet()) if (session.isActive()) return true;
        return false;
    }

    synchronized MediaSession soleApp() {
        MediaSession match = null;
        for (MediaSession session : callbacks.keySet()) {
            if (!session.isActive()) continue;
            if (match != null) return null;
            match = session;
        }
        return match;
    }

    synchronized MediaSession match(Object token) {
        MediaSession session = hasApp() ? soleApp() : fallback;
        return session != null && session.getSessionToken().equals(token) ? session : null;
    }

    synchronized boolean ownsCallback(Object callback) {
        MediaSession session = soleApp();
        return session != null && callbacks.get(session).get() == callback;
    }

    boolean isFallback(Object session) { return session != null && session == fallback; }

    static boolean callable(Object player, String name, Class<?>... args) {
        try {
            player.getClass().getMethod(name, args);
            return true;
        } catch (NoSuchMethodException | SecurityException | LinkageError unsupported) {
            return false;
        }
    }

    /** Called on main only. Never publish a placeholder for a player we cannot actually control. */
    PlaybackState publish(Activity act, Object player, long generation, Handler handler, MediaSession.Callback callback,
            boolean playing, long position, long length) {
        if (player == null || hasApp()) {
            release();
            return null;
        }
        if (fallback != null && (fallbackPlayer.get() != player || source != generation)) release();
        try {
            if (fallback == null) {
                if ((!callable(player, "start") && !callable(player, "native_start"))
                        || (!callable(player, "pause") && !callable(player, "native_pause"))) return null;
                fallbackPlayer = new WeakReference<>(player);
                source = generation;
                fallback = new MediaSession(act.getApplicationContext(), "ColorPiP_Bridge");
                fallback.setCallback(callback, handler);
            }
            if (duration != length) {
                fallback.setMetadata(length > 0 ? new MediaMetadata.Builder()
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, length).build() : null);
                duration = length;
            }
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE;
            if (length > 0 && callable(player, "seekTo", long.class)) actions |= PlaybackState.ACTION_SEEK_TO;
            PlaybackState published = new PlaybackState.Builder().setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            Math.max(0L, position), playing ? 1f : 0f, SystemClock.elapsedRealtime()).build();
            fallback.setPlaybackState(published);
            if (!fallback.isActive()) fallback.setActive(true);
            return published;
        } catch (RuntimeException unavailable) {
            Log.w("ColorPiP", "Unable to publish player session", unavailable);
            release();
            return null;
        }
    }

    void release() {
        if (fallback == null) return;
        try {
            fallback.release();
        } finally {
            fallback = null;
            fallbackPlayer = null;
            duration = 0;
        }
    }
}
