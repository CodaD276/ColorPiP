package com.local.colorpip.core;

public final class PipSizingCheck {
    private static void check(boolean pass) {
        if (!pass) throw new AssertionError();
    }

    public static void main(String[] args) {
        int[] landscape = PipSizing.dimensions(1272, 2772, 1202, 2632,
                PipSizing.REFERENCE_ASPECT, .58f, 3.5f, 42f, false);
        check(landscape[0] == 738 && landscape[1] == 415);
        int[] square = PipSizing.dimensions(1272, 2772, 1202, 2632,
                1f, .58f, 3.5f, 42f, false);
        check(Math.abs(landscape[0] * landscape[1] - square[0] * square[1]) < 1000);
        for (float aspect : new float[]{1f / 3f, .66f, 1f, 16f / 9f, 2.39f, 4f}) {
            int priorW = 0;
            for (int percent = PipSizing.MIN_PERCENT; percent <= 96; percent++) {
                int[] size = PipSizing.dimensions(1272, 2772, 1138, 2420, aspect,
                        percent / 100f, 3.5f, 42f, false);
                check(size[0] >= priorW && size[0] <= 1138 && size[1] <= 2420);
                check(Math.abs(size[1] - size[0] / aspect) < 2);
                float remembered = PipSizing.fractionFor(size[0], size[1], 1272);
                int[] restored = PipSizing.dimensions(1272, 2772, 1138, 2420, aspect,
                        remembered, 3.5f, 42f, false);
                check(Math.abs(restored[0] - size[0]) <= 1 && Math.abs(restored[1] - size[1]) <= 1);
                priorW = size[0];
            }
        }
        float portraitMax = PipSizing.maximumFraction(1272, 2772, .66f, .91f);
        int[] portrait = PipSizing.dimensions(1272, 2772, 1202, 2632, .66f, portraitMax, 3.5f, 42f, false);
        check(portrait[0] == 1202 && Math.abs(portrait[1] - 1202/.66f) < 1);
        float rotatedMax = PipSizing.maximumFraction(2772, 1272, .66f, .91f);
        int[] rotated = PipSizing.dimensions(2772, 1272, 2500, 1003, .66f, rotatedMax, 3.5f, 42f, false);
        check(rotated[1] == 1003);
        check(PipSizing.maximumFraction(1272, 2772, 16f/9f, .91f) == .91f);
        int[] normal = PipSizing.dimensions(1272, 2772, 1202, 2632, .66f, .16f, 3.5f, 42f, false);
        int[] tiny = PipSizing.dimensions(1272, 2772, 1202, 2632, .66f, .16f, 3.5f, 42f, true);
        check(tiny[0] < normal[0] && tiny[1] < normal[1]);
        float d0 = PipSizing.overlaySp(224, 340, 3.5f, 1f, 150, false);
        float d1 = PipSizing.overlaySp(490, 741, 3.5f, 1f, 150, false);
        float s0 = PipSizing.overlaySp(224, 340, 3.5f, 1f, 140, true);
        float s1 = PipSizing.overlaySp(490, 741, 3.5f, 1f, 140, true);
        check(d1 > d0 && s1 > s0);
        check(Math.abs(PipSizing.fractionFor(landscape[0], landscape[1], 1272) - .58f) < .001f);
        System.out.println("PiP size, readable floor, preview and overlay scale checks passed");
    }
}
