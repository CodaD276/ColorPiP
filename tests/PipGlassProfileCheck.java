package com.local.colorpip.core;

import static com.local.colorpip.core.PipGlassProfile.Control.*;

public final class PipGlassProfileCheck {
    private static PipGlassProfile read(int... values) {
        return PipGlassProfile.fromValues(values, PipGlassProfile.DEFAULT);
    }

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    public static void main(String[] args) {
        int[] daily = {136, 254, 100, 280, 133, 125, 96, 100, 100, 136, 73, 82, -33, 105, 100, 75};
        check(java.util.Arrays.equals(PipGlassProfile.DEFAULT.toValues(), daily));
        check(BACKDROP_BLUR.sliderLabel(BACKDROP_BLUR.sliderPosition(BACKDROP_BLUR.defaultValue)).equals("60%"));
        for (PipGlassProfile.Control control : PipGlassProfile.Control.values()) {
            int expected = control == LIGHT_ANGLE ? -33 : 100;
            check(control.displayValue(control.baseline) == expected);
            for (int raw = control.minValue(); raw <= control.maxValue(); raw++) {
                check(control.rawAtPosition(control.sliderPosition(raw)) == raw);
            }
            if (control == LIGHT_ANGLE) continue;
            int middle = control.sliderPosition(control.baseline);
            int end = control.sliderPosition(control.maxValue());
            check(2 * middle == end && control.sliderLabel(middle).equals("100%"));
            check(control.sliderLabel(0).equals("0%"));
            check(control.sliderLabel(end).equals(control == BACKDROP_BLUR ? "300%" : "200%"));
            check(control.rawAtPosition(middle - 2) < control.baseline);
            check(control.rawAtPosition(middle + 2) > control.baseline);
        }
        check(DISPERSION_STRENGTH.rawAtPosition(DISPERSION_STRENGTH.sliderPosition(320)) == 320);
        check(read(136,168,100,320,133,125,160).dispersionGain() > PipGlassProfile.DEFAULT.dispersionGain());
        check(read(136,168,100,320,133,125,160).extraDispersion() == 1f);
        check(read(136,168,100,160,133,125,480).backdropBlurGain() == 4.8f);
        int[] older = java.util.Arrays.copyOf(PipGlassProfile.DEFAULT.toValues(), LIGHT_ANGLE.ordinal() + 1);
        check(read(older).percent(CONTOUR_HALO) == 105);
        int[] extended = read(older).toValues();
        for (int halo : new int[]{0, 20, 100, 200}) {
            extended[CONTOUR_HALO.ordinal()] = halo;
            check(read(extended).percent(CONTOUR_HALO) == halo && read(extended).percent(LIGHT_ANGLE) == -33);
        }
        int[] beforeTints = java.util.Arrays.copyOf(extended, CONTOUR_HALO.ordinal() + 1);
        check(read(beforeTints).tintGain(true) == 1f && read(beforeTints).tintGain(false) == .75f);
        extended[DARK_TINT.ordinal()] = 90;
        check(read(extended).tintGain(false) == .90f && read(extended).tintGain(true) == 1f);
        check(java.util.Arrays.equals(read(extended).toVideoValues(), beforeTints));
        extended[LIGHT_TINT.ordinal()] = 0;
        extended[DARK_TINT.ordinal()] = 200;
        check(read(extended).tintGain(true) == 0f && read(extended).tintGain(false) == 2f);
        check(java.util.Arrays.equals(read(extended).toVideoValues(), beforeTints));
        check(read(extended).backdropBlurGain() == read(beforeTints).backdropBlurGain());
        PipGlassProfile legacy = read(120, 131, 139, 107, 112);
        check(legacy.percent(REFRACTION_STRENGTH) == 131 && legacy.percent(SOFTNESS) == 125);
        check(legacy.refractionBody() == 0f && legacy.percent(BACKDROP_BLUR) == 96);
        check(read(100, 0, 135, 0, 120, 41).percent(SOFTNESS) == 41);
        check(read(100, 0, 135, 0, 120, 0, 160).backdropBlurGain() == 1.6f);
        check(read(100, 0, 135, 0, 120, 0, 160).samplesVideo());
        PipGlassProfile softnessOnly = read(100, 0, 135, 0, 120, 160);
        check(softnessOnly.samplesVideo() && softnessOnly.softnessGain() == 1.6f);
        check(!read(0, 240, 135, 118, 120, 160).samplesVideo());
        check(!read(124, 0, 135, 0, 120, 0, 0).samplesVideo());
        check(read(124, 200, 0, 118, 120, 100).refractionBody() == 0f);
        PipGlassProfile last = read(124, 160, 135, 118, 120, 0);
        PipGlassProfile middle = read(124, 200, 135, 118, 120, 0);
        PipGlassProfile max = read(124, 500, 135, 118, 120, 500);
        check(middle.refractionGain() > last.refractionGain() && middle.refractionBody() == .5f);
        check(max.refractionBody() == 1f && max.percent(SOFTNESS) == 250 && max.refractionGain() > last.refractionGain());
        float priorGain = 0f;
        for (int strength = 1; strength <= REFRACTION_STRENGTH.maxValue(); strength++) {
            float nextGain = read(136, strength, 100, 160, 133, 125).refractionGain();
            check(nextGain > priorGain);
            priorGain = nextGain;
        }
        PipGlassProfile seven = read(136, 168, 116, 118, 120, 125, 70);
        check(seven.percent(REFRACTION_WIDTH) == 116 && seven.percent(GLINT_WIDTH) == 82);
        check(seven.percent(LIGHT_ANGLE) == -33 && LIGHT_ANGLE.formatValue(-33).equals("-33°"));
        int[] values = seven.toValues();
        values[LIGHT_ANGLE.ordinal()] = -270;
        values[GLINT_STRENGTH.ordinal()] = 0;
        values[CAPSULE_END.ordinal()] = 250;
        PipGlassProfile custom = read(values);
        check(custom.percent(LIGHT_ANGLE) == -180 && custom.percent(GLINT_STRENGTH) == 0);
        check(custom.percent(CAPSULE_END) == 250);
        check(custom.equals(read(custom.toValues())));
        System.out.println("Glass profile checks passed");
    }
}
