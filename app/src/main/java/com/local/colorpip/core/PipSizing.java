package com.local.colorpip.core;

/** Screen-space sizing shared by the system window and the settings preview. */
public final class PipSizing {
    public static final float REFERENCE_ASPECT = 16f / 9f;
    public static final int MIN_PERCENT = 16;

    private PipSizing() {}

    public static int[] dimensions(int displayW, int displayH, int safeW, int safeH, float aspect,
                                   float fraction, float density, float textUnit, boolean allowTiny) {
        float shortSide = Math.min(displayW, displayH);
        float areaWidth = (float) Math.sqrt(aspect / REFERENCE_ASPECT);
        float desired = shortSide * fraction * areaWidth;
        // Keep enough room for two subtitle lines and one danmaku line with video visible.
        float minWidth = allowTiny ? 64 * density : Math.max(140 * density, 10 * textUnit);
        float minHeight = allowTiny ? 48 * density : Math.max(92 * density, 7.5f * textUnit);
        float limit = Math.min(safeW, safeH * aspect);
        float width = Math.min(limit, Math.max(desired, Math.max(minWidth, minHeight * aspect)));
        return new int[]{Math.max(1, Math.round(width)), Math.max(1, Math.round(width / aspect))};
    }

    // Convert the portrait height preference into the area-based unit used for
    // normal PiP sizes. dimensions() still clips both axes to Shell's safe area.
    public static float maximumFraction(int displayW, int displayH, float aspect, float configured) {
        if (aspect >= 1f) return configured;
        float heightFraction = displayH * configured * (float) Math.sqrt(aspect * REFERENCE_ASPECT)
                / Math.min(displayW, displayH);
        return Math.max(configured, heightFraction);
    }

    public static float fractionFor(int width, int height, int shortSide) {
        return (float) Math.sqrt((double) width * height * REFERENCE_ASPECT) / shortSide;
    }

    public static float overlaySp(int videoWidth, int videoHeight, float density, float fontScale,
                                  int compensation, boolean subtitle) {
        float font = Math.max(.8f, Math.min(2f, fontScale));
        float base = (subtitle ? 12f : 11f) * font;
        float reference = (subtitle ? 16f : 13f) * (compensation / (subtitle ? 140f : 150f)) * font;
        float shortSp = Math.min(videoWidth, videoHeight) / density;
        float bound = Math.min(videoWidth / (density * (subtitle ? 9f : 10f)), shortSp * (subtitle ? .15f : .12f));
        return Math.min(bound, Math.max(base, reference * Math.min(1.25f, shortSp / 145f)));
    }
}
