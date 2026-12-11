package com.local.colorpip.core;

import java.util.Objects;

/** Short-lived seek feedback scoped to one PiP task, session and media item. */
public final class PipPlaybackTimeline {
    public static final long SEEK_FEEDBACK_MS = 1500L;

    private Object session;
    private Object item;
    private long generation;
    private long seekPosition = -1;
    private long seekAt;
    private long stateAtSeek;

    public synchronized long bind(Object session, Object item) {
        if (!Objects.equals(this.session, session) || !Objects.equals(this.item, item)) {
            this.session = session;
            this.item = item;
            invalidate();
        }
        return generation;
    }

    public synchronized void newTask() {
        session = null;
        item = null;
        invalidate();
    }

    private void invalidate() {
        generation++;
        seekPosition = -1;
    }

    public synchronized boolean isCurrent(long expectedGeneration) {
        return expectedGeneration == generation;
    }

    public synchronized void clearSeek() {
        seekPosition = -1;
    }

    public synchronized void recordSeek(long expectedGeneration, long target, long now, long stateUpdated) {
        if (expectedGeneration == generation && session != null) {
            seekPosition = target;
            seekAt = now;
            stateAtSeek = stateUpdated;
        }
    }

    public synchronized long position(long reported, long updated, long now, float speed, boolean advancing) {
        long age = now - seekAt;
        if (seekPosition >= 0 && age >= 0 && age < SEEK_FEEDBACK_MS) {
            long expected = advance(seekPosition, age, speed, advancing);
            long atReport = advance(seekPosition, Math.max(0L, updated - seekAt), speed, advancing);
            if (reported < 0 || updated <= stateAtSeek || Math.abs(reported - atReport) > 250L)
                return expected;
        }
        clearSeek();
        if (reported < 0) return 0;
        return advance(reported, updated > 0 ? Math.max(0L, now - updated) : 0L, speed, advancing);
    }

    private static long advance(long position, long elapsed, float speed, boolean advancing) {
        if (!advancing || !(speed > 0f) || !Float.isFinite(speed)) {
            return position;
        }
        double estimate = position + elapsed * (double) speed;
        return Math.round(estimate);
    }
}
