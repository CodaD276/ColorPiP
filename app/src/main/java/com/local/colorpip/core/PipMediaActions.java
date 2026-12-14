package com.local.colorpip.core;

import android.media.session.PlaybackState;

/** Transport operations currently advertised for a specific media item. */
public final class PipMediaActions {
    public static final int PLAY = 1, PAUSE = 2, SEEK = 4;

    private PipMediaActions() {}

    public static int controls(long actions, int state, long duration, long position) {
        int result = 0;
        boolean playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING;
        if (playing && (actions & (PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE)) != 0)
            result = PAUSE;
        if ((state == PlaybackState.STATE_PAUSED || state == PlaybackState.STATE_STOPPED)
                && (actions & (PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE)) != 0)
            result = PLAY;
        if (duration > 0 && position >= 0 && (actions & PlaybackState.ACTION_SEEK_TO) != 0)
            result |= SEEK;
        return result;
    }
}
