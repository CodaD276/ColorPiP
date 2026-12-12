package com.local.colorpip.ui;

import com.local.colorpip.core.PipConstants;

/**
 * Immutable 1:1 iOS 26 Picture-in-Picture control geometry and interaction token solver.
 * Uses smoothstep-clamped piecewise scaling so controls stay finger-friendly in tiny/narrow
 * windows (auto-collapsing skip buttons) and strictly capped in zoomed/large windows.
 */
public final class IosPipLayoutMetrics {

    public final int winWidthPx;
    public final int winHeightPx;

    // Corner buttons (Close + Restore Fullscreen)
    public final int cornerBtnSizePx;
    public final int cornerIconPadPx;
    public final int cornerMarginPx;

    // Center transport controls (Play/Pause + optional Skip Back/Forward)
    public final boolean showSkipButtons;
    public final int playBtnSizePx;
    public final int playIconPadPx;
    public final int skipBtnSizePx;
    public final int skipIconPadPx;
    public final int centerGapPx;
    public final int centerVerticalBiasPx;

    // Bottom progress capsule
    public final boolean showProgressTrack;
    public final int trackHeightPx;
    public final float trackRadiusPx;
    public final int trackHorizMarginPx;
    public final int trackBottomMarginPx;

    // Interaction & animation tokens (visual vs performance mode)
    public final float pressScale;
    public final long pressDownMs;
    public final long releaseUpMs;
    public final float overshootTension;
    public final boolean enableSkipRotation;
    public final boolean enableRevealScaleAnim;

    private IosPipLayoutMetrics(
            int winWidthPx,
            int winHeightPx,
            int cornerBtnSizePx,
            int cornerIconPadPx,
            int cornerMarginPx,
            boolean showSkipButtons,
            int playBtnSizePx,
            int playIconPadPx,
            int skipBtnSizePx,
            int skipIconPadPx,
            int centerGapPx,
            int centerVerticalBiasPx,
            boolean showProgressTrack,
            int trackHeightPx,
            float trackRadiusPx,
            int trackHorizMarginPx,
            int trackBottomMarginPx,
            float pressScale,
            long pressDownMs,
            long releaseUpMs,
            float overshootTension,
            boolean enableSkipRotation,
            boolean enableRevealScaleAnim) {
        this.winWidthPx = winWidthPx;
        this.winHeightPx = winHeightPx;
        this.cornerBtnSizePx = cornerBtnSizePx;
        this.cornerIconPadPx = cornerIconPadPx;
        this.cornerMarginPx = cornerMarginPx;
        this.showSkipButtons = showSkipButtons;
        this.playBtnSizePx = playBtnSizePx;
        this.playIconPadPx = playIconPadPx;
        this.skipBtnSizePx = skipBtnSizePx;
        this.skipIconPadPx = skipIconPadPx;
        this.centerGapPx = centerGapPx;
        this.centerVerticalBiasPx = centerVerticalBiasPx;
        this.showProgressTrack = showProgressTrack;
        this.trackHeightPx = trackHeightPx;
        this.trackRadiusPx = trackRadiusPx;
        this.trackHorizMarginPx = trackHorizMarginPx;
        this.trackBottomMarginPx = trackBottomMarginPx;
        this.pressScale = pressScale;
        this.pressDownMs = pressDownMs;
        this.releaseUpMs = releaseUpMs;
        this.overshootTension = overshootTension;
        this.enableSkipRotation = enableSkipRotation;
        this.enableRevealScaleAnim = enableRevealScaleAnim;
    }

    public static IosPipLayoutMetrics compute(
            int winWidthPx,
            int winHeightPx,
            float density,
            float cornerRadiusDp,
            int actionCount,
            int renderMode) {
        return compute(winWidthPx, winHeightPx, density, cornerRadiusDp, actionCount, renderMode, false, null);
    }

    public static IosPipLayoutMetrics compute(int winWidthPx, int winHeightPx, float density,
            float cornerRadiusDp, int actionCount, int renderMode, boolean allowTiny, IosPipLayoutMetrics previous) {
        float d = Math.max(1f, density);
        int safeW = (winWidthPx > 0) ? winWidthPx : dpToPx(d, 220f);
        int safeH = (winHeightPx > 0) ? winHeightPx : Math.round(safeW * 9f / 16f);

        float winWDp = safeW / d;
        float winHDp = safeH / d;
        float tW = (winWDp - 165f) / (280f - 165f);
        float tH = (winHDp - 105f) / (175f - 105f);
        float t = clamp(Math.min(tW, tH), 0f, 1f);
        float s = t * t * (3f - 2f * t);

        // Hide flanking skip buttons on tiny or narrow portrait PiP windows
        float slack = previous == null ? 0f : previous.showSkipButtons ? -3f : 3f;
        boolean showSkipButtons = actionCount >= 3 && winWDp >= 175f + slack && winHDp >= 110f + slack;

        int cornerBtnSizePx = dpToPx(d, clamp(26f + 8f * s, 26f, 34f));
        int cornerMarginPx = dpToPx(d, clamp(Math.max(10f + 4f * s, cornerRadiusDp * 0.40f), 8f, 18f));

        boolean showProgressTrack = !allowTiny || winHDp >= 88f;
        // Free the middle and the bottom rail first on short, wide movies.
        if (winHDp < 110f) {
            cornerBtnSizePx = Math.min(cornerBtnSizePx, Math.round(safeH * .26f));
            cornerMarginPx = Math.min(cornerMarginPx, Math.round(safeH * .07f));
        }
        // Leave each button in its own half. Spend side padding before shrinking the targets.
        if (2 * (cornerMarginPx + cornerBtnSizePx) > safeW) {
            int half = (safeW - dpToPx(d, 2f)) / 2;
            cornerMarginPx = Math.max(dpToPx(d, 3f), half - cornerBtnSizePx);
            cornerBtnSizePx = Math.max(1, half - cornerMarginPx);
        }
        int cornerIconPadPx = Math.round(cornerBtnSizePx * .235f);
        int trackHeightPx = Math.max(1, Math.round(Math.min(safeW * .070f, safeH * .12f)));
        float trackRadiusPx = trackHeightPx * 0.5f;
        int trackHorizMarginPx = dpToPx(d, clamp(Math.max(12f + 4f * s, cornerRadiusDp * 0.55f), 10f, 22f));
        int trackBottomMarginPx = Math.max(dpToPx(d, 2f), Math.round(Math.min(safeH * .023f, trackHeightPx * .22f)));

        int clearBuf = dpToPx(d, 6f);
        int topZoneEndPx = cornerMarginPx + cornerBtnSizePx + clearBuf;
        int botZoneStartPx = showProgressTrack
                ? (safeH - trackBottomMarginPx - trackHeightPx - clearBuf)
                : (safeH - cornerMarginPx);
        int availCenterH = Math.max(dpToPx(d, 28f), botZoneStartPx - topZoneEndPx);

        int playBtnSizePx = Math.min(dpToPx(d, clamp(38f + 14f * s, 38f, 52f)), availCenterH);
        int skipBtnSizePx = Math.min(
                dpToPx(d, clamp(32f + 10f * s, 32f, 42f)),
                Math.round(playBtnSizePx * 0.81f));
        int centerGapPx = Math.max(0, Math.round(safeW * .29f - (playBtnSizePx + skipBtnSizePx) * .5f));

        if (showSkipButtons) {
            int maxRowW = Math.max(dpToPx(d, 96f), safeW - dpToPx(d, 20f));
            int neededW = skipBtnSizePx * 2 + playBtnSizePx + centerGapPx * 2;
            if (neededW > maxRowW) {
                int minGap = dpToPx(d, 8f);
                centerGapPx = Math.max(minGap, (maxRowW - playBtnSizePx - skipBtnSizePx * 2) / 2);
                neededW = skipBtnSizePx * 2 + playBtnSizePx + centerGapPx * 2;
                if (neededW > maxRowW) {
                    int availBtnW = Math.max(dpToPx(d, 72f), maxRowW - centerGapPx * 2);
                    float shrink = (float) availBtnW / (float) Math.max(1, skipBtnSizePx * 2 + playBtnSizePx);
                    playBtnSizePx = Math.max(dpToPx(d, 28f), Math.round(playBtnSizePx * shrink));
                    skipBtnSizePx = Math.max(dpToPx(d, 22f), Math.round(skipBtnSizePx * shrink));
                }
            }
        }

        int playIconPadPx = Math.max(dpToPx(d, 6f), Math.round(playBtnSizePx * 0.24f));
        int skipIconPadPx = Math.max(dpToPx(d, 5f), Math.round(skipBtnSizePx * 0.205f));

        // Center vertically unless top corners or bottom progress track encroach on play button
        int centeredTop = (safeH - playBtnSizePx) / 2;
        int centeredBot = centeredTop + playBtnSizePx;
        int centerVerticalBiasPx = 0;
        if (centeredTop < topZoneEndPx || centeredBot > botZoneStartPx) {
            int safeMid = (topZoneEndPx + botZoneStartPx) / 2;
            centerVerticalBiasPx = safeMid - (safeH / 2);
        }

        boolean perfMode = (renderMode == PipConstants.IOS_RENDER_PERFORMANCE);
        return new IosPipLayoutMetrics(
                safeW,
                safeH,
                cornerBtnSizePx,
                cornerIconPadPx,
                cornerMarginPx,
                showSkipButtons,
                playBtnSizePx,
                playIconPadPx,
                skipBtnSizePx,
                skipIconPadPx,
                centerGapPx,
                centerVerticalBiasPx,
                showProgressTrack,
                trackHeightPx,
                trackRadiusPx,
                trackHorizMarginPx,
                trackBottomMarginPx,
                perfMode ? 0.93f : 0.88f,
                perfMode ? 60L : 80L,
                perfMode ? 120L : 240L,
                perfMode ? 0f : 1.85f,
                !perfMode,
                !perfMode);
    }

    private static int dpToPx(float density, float dp) {
        return Math.max(1, Math.round(dp * density));
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}
