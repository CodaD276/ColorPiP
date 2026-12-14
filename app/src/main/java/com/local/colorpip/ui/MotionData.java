package com.local.colorpip.ui;

import android.content.Context;

import java.io.DataInputStream;
import java.io.IOException;

/** Small read-only tables shared by the app's indicators. See tools/generate_motion.py. */
final class MotionData {
    private static final int INTERVALS = 18 * 60;
    private static final int CURVE = (INTERVALS + 1) * 8;
    private final byte[] samples = new byte[CURVE + 1025];
    private static MotionData instance;

    static synchronized MotionData get(Context context) {
        if (instance == null) instance = new MotionData(context);
        return instance;
    }

    private MotionData(Context context) {
        try (DataInputStream in = new DataInputStream(context.getAssets().open("colorpip_motion.bin"))) {
            in.readFully(samples);
        } catch (IOException e) {
            throw new IllegalStateException("Missing ColorPiP motion asset", e);
        }
    }

    private int joint(int offset) {
        return (samples[offset] & 255) << 8 | (samples[offset + 1] & 255);
    }

    void sampleOrbit(long timeMs, float[] angles) {
        // 18 s / 0.7, with fractional milliseconds preserved at the loop seam.
        float frame = (timeMs * 7L % 180000L) * (INTERVALS / 180000f);
        int lower = (int) frame;
        float ratio = frame - lower;
        for (int i = 0; i < 4; ++i) {
            int index = lower * 8 + 2 * i;
            int start = joint(index);
            angles[i] = (start + (joint(index + 8) - start) * ratio) / 28f;
        }
    }

    int reflection(int offset) {
        return samples[CURVE + Math.min(Math.abs(offset), 1024)] & 255;
    }
}
