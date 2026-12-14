package com.local.colorpip.xposed;

/** Source selection and timing. A missing on-device capability must not change video output. */
final class PipOptics {
    static final int REVEAL_MS = 160;
    static final float DIM = .12f;
    static final int IDLE_MS = 1200;
    static final int MAX_MISSES = 4;
    static final int PLAYER = 0, TASK = 1, STATIC = 2;
    private static volatile String state = "等待小窗";
    private PipOptics() {}

    static void report(String value) { state = value; }
    static String status() { return state; }

    // A representation can veto SDR. It cannot establish SDR by itself.
    static boolean useDecoder(String transfer, int quality) {
        if (!"SDR".equals(transfer)) return false;
        switch (quality) {
            case 0: case 6: case 16: case 32: case 64: case 74: case 80: case 112: case 116: case 120:
                return true;
            default: return false;
        }
    }

    static boolean canSample(boolean secure, boolean protectedContent, boolean classified) {
        return classified && !secure && !protectedContent;
    }

    static boolean acceptsFrame(long before, long next, boolean readable, long now, long deadline) {
        return before > 0 && next > before && readable && now <= deadline;
    }

    static int retryDelay(int misses) {
        return misses >= MAX_MISSES ? -1 : 41 << misses;
    }

    static float fade(float fraction) {
        float x = Math.max(0f, Math.min(1f, fraction));
        return x*x*(3f-2f*x);
    }
}
