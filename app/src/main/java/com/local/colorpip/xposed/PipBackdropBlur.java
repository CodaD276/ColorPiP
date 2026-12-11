package com.local.colorpip.xposed;

/** Gaussian radius is measured in PiP menu pixels, before icons or text are composited. */
final class PipBackdropBlur {
    private PipBackdropBlur() {}

    static float sigma(float shortSide, float gain) {
        return Math.min(24f, shortSide * .0375f * gain);
    }

    static int support(float sigma) {
        return Math.min(64, (int)Math.ceil(2.65f * sigma));
    }

    // Two one-dimensional passes. Pair adjacent pixels using the texture's linear filter.
    static final class Kernel {
        final float[] taps = new float[64];
        int pairs;
        float center;
        private float lastSigma = -1f;

        void update(float sigma) {
            if (sigma == lastSigma) return;
            lastSigma = sigma;
            int reach = support(sigma);
            pairs = (reach + 1) / 2;
            double denominator = 2.0 * Math.max(.001, sigma * sigma);
            double total = 1.0;
            for (int i = 0; i < pairs; i++) {
                int a = i * 2 + 1, b = a + 1;
                double wa = Math.exp(-a * a / denominator);
                double wb = b <= reach ? Math.exp(-b * b / denominator) : 0;
                double weight = wa + wb;
                taps[2*i] = weight > 0 ? (float)(a + wb / weight) : a;
                taps[2*i+1] = (float)weight;
                total += 2 * weight;
            }
            center = (float)(1.0 / total);
            for (int i = 0; i < pairs; i++) taps[2*i+1] *= center;
        }
    }

    // Optics always sample this field, including at the outer bevel. The original
    // pixel is used separately when compositing the HDR delta onto the video.


    static String axisShader(String function, String sample, boolean horizontal) {
        return "uniform vec2 taps[32];uniform int pairs;uniform float centerWeight;"
                + "vec3 " + function + "(vec2 p){vec3 sum=centerWeight*" + sample + "(p);"
                + "for(int i=0;i<32;i++){if(i>=pairs)break;vec2 tap=taps[i];vec2 offset="
                + (horizontal ? "vec2(tap.x,0.)" : "vec2(0.,tap.x)")
                + ";sum+=tap.y*(" + sample + "(p-offset)+" + sample + "(p+offset));}return sum;}";
    }
}
