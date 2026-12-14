package com.local.colorpip.xposed;

/** All calls happen on the menu thread. Only the capture itself runs on a worker. */
final class PipSampling<T> {
    private int generation;
    private boolean scheduled, pending, closed, blocked;
    boolean paused;
    private boolean fresh;
    private T lens;

    T lens() { return lens; }

    // A retained sample can supply the lens, never the full video underneath it.
    boolean coversVideo() { return fresh && !paused; }

    void publish(T sample) {
        lens = sample;
        fresh = sample != null;
    }

    boolean schedule() {
        if (scheduled || pending || !needed()) return false;
        scheduled = true;
        return true;
    }

    private boolean needed() { return !closed && !blocked && !(paused && fresh); }

    int start(boolean validLayers) {
        scheduled = false;
        if (pending || !validLayers || !needed()) return -1;
        pending = true;
        return generation;
    }

    boolean complete(int token) {
        if (!pending) return false;
        pending = false;
        return !closed && token == generation;
    }

    void refresh() {
        generation++;
        fresh = false;
    }

    void invalidate(boolean newContent) {
        refresh();
        lens = null;
        if (newContent) blocked = false;
    }

    // Cancellation and publication share a generation. A worker already inside
    // captureLayers must not republish its frame, even after a subsequent retry.
    void disable() { blocked = true; invalidate(false); }
    void close() { closed = true; publish(null); }
}
