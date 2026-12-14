package com.local.colorpip.core;

import com.local.colorpip.R;

import android.content.SharedPreferences;
import java.util.Arrays;

/** Shared glass adjustments for the Shell menu and whichever process produces the video effect. */
public final class PipGlassProfile {
    private static final int LEGACY_GAIN_KNEE = 160;

    private static final int FULL_BEVEL_PERCENT = 240;

    public enum Control {
        OVERALL("glass_strength_pct", R.string.glass_strength, 136),
        REFRACTION_STRENGTH("glass_refraction_strength_pct", R.string.refraction_strength, 168, 254),
        REFRACTION_WIDTH("glass_refraction_width_pct", R.string.refraction_width, 100),
        DISPERSION_STRENGTH("glass_dispersion_strength_pct", R.string.dispersion_strength, 160, 280),
        DISPERSION_WIDTH("glass_dispersion_width_pct", R.string.dispersion_width, 133),
        SOFTNESS("glass_softness_pct", R.string.glass_softness, 125),
        BACKDROP_BLUR("glass_backdrop_blur_pct", R.string.glass_background_blur, 160, 96),
        LENS_SHOULDER("glass_lens_shoulder_pct", R.string.bevel_transition, 100),
        LIGHT_BAND("glass_light_band_pct", R.string.adaptive_highlights, 100),
        CAPSULE_END("glass_capsule_end_pct", R.string.track_refraction, 136),
        GLINT_STRENGTH("glass_glint_strength_pct", R.string.glint_strength, 85, 73),
        GLINT_WIDTH("glass_glint_width_pct", R.string.glint_width, 100, 82),
        LIGHT_ANGLE("glass_light_angle_deg", R.string.light_angle, -33),
        CONTOUR_HALO("glass_contour_halo_pct", R.string.halo_strength, 100, 105),
        LIGHT_TINT("glass_light_tint_pct", R.string.light_tint, 100),
        DARK_TINT("glass_dark_tint_pct", R.string.dark_tint, 100, 75);

        public final String key;
        public final int label;
        // Rendering, stored preferences and backup files keep their original units.
        public final int baseline;
        // Defaults can change without rescaling stored values or the slider range.
        public final int defaultValue;
        public int minValue() { return this == LIGHT_ANGLE ? -180 : 0; }
        public int maxValue() {
            if (this == LIGHT_ANGLE) return 180;
            if (this == BACKDROP_BLUR) return 3 * baseline;
            return 2 * baseline;
        }
        public String formatValue(int value) { return value + (this == LIGHT_ANGLE ? "°" : "%"); }
        public int displayValue(int raw) {
            return this == LIGHT_ANGLE ? raw : Math.round(100f * raw / baseline);
        }

        // Percent controls give each half of the track equal travel. The blur's
        // second half covers twice as much range, up to 300% of the reference.
        public int sliderPosition(int raw) {
            if (this != BACKDROP_BLUR) return raw;
            return raw <= baseline ? 2 * raw : baseline + raw;
        }

        public int rawAtPosition(int position) {
            if (this != BACKDROP_BLUR) return position;
            return position <= 2 * baseline ? (position + 1) / 2 : position - baseline;
        }

        public String sliderLabel(int position) {
            return formatValue(displayValue(rawAtPosition(position)));
        }

        Control(String key, int label, int baseline) {
            this(key, label, baseline, baseline);
        }

        Control(String key, int label, int baseline, int defaultValue) {
            this.defaultValue = defaultValue;
            this.key = key;
            this.label = label;
            this.baseline = baseline;
        }
    }

    private static final Control[] CONTROLS = Control.values();
    public static final PipGlassProfile DEFAULT = calibratedDefaults();

    private static PipGlassProfile calibratedDefaults() {
        int[] values = new int[CONTROLS.length];
        for (Control control : CONTROLS) values[control.ordinal()] = control.defaultValue;
        return new PipGlassProfile(values);
    }
    private final int[] percentages;

    private PipGlassProfile(int[] percentages) {
        this.percentages = percentages;
    }

    static PipGlassProfile read(PipConfig.Values prefs) {
        int[] values = new int[CONTROLS.length];
        for (Control control : CONTROLS) {
            values[control.ordinal()] = prefs.number(control.key, control.defaultValue,
                    control.minValue(), control.maxValue());
        }
        return new PipGlassProfile(values);
    }

    public static PipGlassProfile fromValues(int[] values, PipGlassProfile defaultProfile) {
        if (values == null || values.length < Control.SOFTNESS.ordinal() || values.length > CONTROLS.length) return defaultProfile;
        int[] normalized = defaultProfile.toValues();
        for (int i = 0; i < values.length; i++) {
            normalized[i] = Math.max(CONTROLS[i].minValue(), Math.min(CONTROLS[i].maxValue(), values[i]));
        }
        return new PipGlassProfile(normalized);
    }

    public void writeTo(SharedPreferences.Editor editor) {
        for (Control control : CONTROLS) editor.putInt(control.key, percent(control));
    }

    public int[] toValues() { return percentages.clone(); }

    // The player renders the lens only. Theme tint stays in the menu process.
    public int[] toVideoValues() { return Arrays.copyOf(percentages, Control.CONTOUR_HALO.ordinal() + 1); }

    public int percent(Control control) { return percentages[control.ordinal()]; }

    public float factor(Control control) { return percent(control) / 100f; }

    public float tintGain(boolean light) { return factor(light ? Control.LIGHT_TINT : Control.DARK_TINT); }

    public float refractionGain() {
        return gain(Control.REFRACTION_STRENGTH, Control.REFRACTION_WIDTH);
    }

    // The extended range broadens the bend within the geometry-limited bevel.
    public float refractionBody() {
        if (refractionGain() == 0f) return 0f;
        return Math.min(1f, Math.max(0, percent(Control.REFRACTION_STRENGTH) - LEGACY_GAIN_KNEE)
                / (float)(FULL_BEVEL_PERCENT - LEGACY_GAIN_KNEE));
    }

    public float extraDispersion() {
        return Math.max(0, percent(Control.DISPERSION_STRENGTH) - LEGACY_GAIN_KNEE) / (float) LEGACY_GAIN_KNEE;
    }

    public float softnessGain() { return Math.min(1f, factor(Control.OVERALL)) * factor(Control.SOFTNESS); }

    public float backdropBlurGain() { return Math.min(1f, factor(Control.OVERALL)) * factor(Control.BACKDROP_BLUR); }

    public float dispersionGain() { return gain(Control.DISPERSION_STRENGTH, Control.DISPERSION_WIDTH); }

    private float gain(Control strength, Control width) {
        return percent(width) == 0 ? 0f : factor(Control.OVERALL) * factor(strength);
    }

    public boolean samplesVideo() { return refractionGain() > 0f || dispersionGain() > 0f || softnessGain() > 0f || backdropBlurGain() > 0f; }

    @Override public boolean equals(Object other) {
        return other instanceof PipGlassProfile && Arrays.equals(percentages, ((PipGlassProfile)other).percentages);
    }

    @Override public int hashCode() { return Arrays.hashCode(percentages); }
}
