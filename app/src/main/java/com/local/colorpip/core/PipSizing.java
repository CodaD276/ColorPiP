package com.local.colorpip.core;

/** Screen-space sizing shared by the system window and the settings preview. */
public final class PipSizing {
    public static final float REFERENCE_ASPECT = 16f / 9f;
    public static final int MIN_PERCENT = 16;
    public static final float MAX_SUBTITLE_LINE_FRACTION = .15f;

    private PipSizing() {}

    /** min / default / max share an axis. Push only neighbours crossed by this edit. */
    public static void moveRatio(int[] ratios, int index, int percent) {
        int next = Math.max(MIN_PERCENT, Math.min(100, percent));
        for (int i = 0; i < 3; i++)
            ratios[i] = i < index ? Math.min(ratios[i], next) : i > index ? Math.max(ratios[i], next) : next;
    }

    public static int[] dimensions(int displayW, int displayH, int safeW, int safeH, float aspect,
                                   float fraction, float density, float textUnit, boolean allowTiny) {
        if (displayW > displayH) {
            // Only device rotation selects this branch. A wide movie in portrait keeps the old limits.
            boolean tall = aspect < 1f;
            double target = tall ? safeH * fraction * aspect
                    : displayH * fraction * Math.sqrt(aspect / REFERENCE_ASPECT);
            double minW = allowTiny ? 64 * density : Math.max((tall ? 112 : 178) * density, 10 * textUnit);
            double minH = allowTiny ? 48 * density : Math.max((tall ? 145 : 114) * density, 7.5 * textUnit);
            double area = .25 * safeW * safeH;
            double cap = Math.min(Math.min(.52 * safeW, .8 * safeH * aspect), Math.sqrt(area * aspect));
            double width = Math.min(cap, Math.max(target, Math.max(minW, minH * aspect)));
            int w = (int) Math.round(width), h = Math.round(w / aspect);
            if (w > .52 * safeW || h > .8 * safeH || (long) w * h > area) {
                w = (int) width;
                h = (int) (width / aspect);
            }
            return new int[]{Math.max(1, w), Math.max(1, h)};
        }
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
        if (displayW > displayH || aspect >= 1f) return configured;
        float heightFraction = displayH * configured * (float) Math.sqrt(aspect * REFERENCE_ASPECT)
                / Math.min(displayW, displayH);
        return Math.max(configured, heightFraction);
    }

    public static float fractionFor(int width, int height, int displayW, int displayH, int safeH) {
        if (displayW > displayH && width < height) return height / (float) Math.max(1, safeH);
        return fractionFor(width, height, Math.min(displayW, displayH));
    }

    public static float edgeDistance(int shortSide, float density, boolean relative, int value) {
        return relative ? shortSide * value / 10000f : value * density / 10f;
    }

    public static int edgePx(int displayW, int displayH, float density, boolean relative, int value) {
        return Math.round(edgeDistance(Math.min(displayW, displayH), density, relative, value));
    }

    public static float fractionFor(int width, int height, int shortSide) {
        return (float) Math.sqrt((double) width * height * REFERENCE_ASPECT) / shortSide;
    }

    /** Relative displacement after the hold, in milliseconds. Both menus use the visible track width. */
    public static long scrubTarget(long anchor, long duration, float dx, float width, float density,
                                   boolean proportional, int secondsPer100Dp) {
        double step = proportional ? (double) duration / Math.max(1f, width) : secondsPer100Dp * 10.0 / density;
        return Math.max(0, Math.min(duration, anchor + Math.round(dx * step)));
    }

    public static float overlaySp(int videoWidth, int videoHeight, float density, float fontScale,
                                  int compensation, boolean subtitle) {
        float font = Math.max(.8f, Math.min(2f, fontScale));
        float base = (subtitle ? 12f : 11f) * font;
        float reference = (subtitle ? 16f : 13f) * (compensation / (subtitle ? 140f : 150f)) * font;
        float shortSp = Math.min(videoWidth, videoHeight) / density;
        float bound = Math.min(videoWidth / (density * (subtitle ? 9f : 10f)), shortSp * (subtitle ? MAX_SUBTITLE_LINE_FRACTION : .12f));
        return Math.min(bound, Math.max(base, reference * Math.min(1.25f, shortSp / 145f)));
    }
}
