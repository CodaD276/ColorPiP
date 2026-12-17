package com.local.colorpip.xposed;

import com.local.colorpip.core.PipConstants;

/** Damped motion in seconds, independent of display refresh and animator scheduling. */
final class PressSpring {
    static final PressSpring TRANSPORT_DOWN = new PressSpring(32f, 21f, 240);
    static final PressSpring TRANSPORT_UP = PipConstants.IOS27_PREVIEW
            ? new PressSpring(11.3f, 31f, 480) : new PressSpring(17f, 30f, 400);
    static final PressSpring RAIL_DOWN = new PressSpring(28f, 26f, 220);
    static final PressSpring RAIL_ARM = new PressSpring(17f, 30f, 400);
    static final PressSpring RAIL_UP = PipConstants.IOS27_PREVIEW
            ? new PressSpring(15f, 31f, 420) : RAIL_ARM;
    static final PressSpring CORNER_DOWN = new PressSpring(65f, 0f, 130);
    static final PressSpring CORNER_UP = PipConstants.IOS27_PREVIEW
            ? new PressSpring(15f, 42f, 300) : new PressSpring(22f, 46f, 260);

    interface Receiver {
        void apply(float scale, float velocity);
    }

    final float decay, frequency;
    final int durationMs;

    private PressSpring(float decay, float frequency, int durationMs) {
        this.decay = decay;
        this.frequency = frequency;
        this.durationMs = durationMs;
    }

    // Retarget from the last rendered position AND its derivative, including mid-rebound.
    void at(float start, float speed, float target, float seconds, Receiver receiver) {
        if (seconds <= 0f) { receiver.apply(start, speed); return; }
        if (seconds >= durationMs / 1000f) { receiver.apply(target, 0f); return; }
        float offset = start - target;
        float component = speed + decay * offset;
        double shape, derivative;
        if (frequency == 0f) {
            shape = offset + component * seconds;
            derivative = component;
        } else {
            double wave = frequency * seconds;
            double cos = Math.cos(wave), sin = Math.sin(wave);
            shape = offset * cos + component * sin / frequency;
            derivative = -offset * frequency * sin + component * cos;
        }
        double envelope = Math.exp(-decay * seconds);
        receiver.apply(target + (float)(envelope * shape),
                (float)(envelope * (derivative - decay * shape)));
    }
}
