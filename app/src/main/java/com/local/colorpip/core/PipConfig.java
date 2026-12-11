package com.local.colorpip.core;

import android.content.SharedPreferences;

/**
 * Resolved effective PiP configuration for global or a specific target package.
 */
public final class PipConfig {

    public final boolean globalEnabled;
    public final int cornerRadiusDp;
    public final int defaultWidthPct;
    public final int minWidthPct;
    public final int maxWidthPct;
    public final int edgeMarginDp;
    public final boolean freeFloat;
    public final boolean disableDragDismiss;
    public final int springPreset;
    public final int menuStyle;
    public final int iosRenderMode;
    public final PipGlassProfile glassProfile;
    public final boolean videoRefraction;
    public final boolean customMenuSeek;
    public final int seekStepSec;
    public final boolean frameRateSynergy;
    public final boolean suppressHdrHeadroom;
    public final boolean edgeGuard;
    public final boolean unlockAspectRatio;
    public final int doubleTapMode;
    public final int menuTimeoutMs;
    public final boolean rememberPipSize;
    public final boolean allowTinyPip;
    public final boolean closeOnCompletion;

    // Per-app specific settings (or defaults)
    public final boolean hasAppOverride;
    public final boolean audioFocusGuard;
    public final boolean danmakuKeep;
    public final int danmakuScalePct;
    public final int subtitleScalePct;
    public final int danmakuArea;
    public final boolean danmakuAvoidSubtitle;
    public final boolean fallbackNativePip;

    public PipConfig(
            boolean globalEnabled,
            int cornerRadiusDp,
            int defaultWidthPct,
            int minWidthPct,
            int maxWidthPct,
            int edgeMarginDp,
            boolean freeFloat,
            boolean disableDragDismiss,
            int springPreset,
            int menuStyle,
            int iosRenderMode, PipGlassProfile glassProfile, boolean videoRefraction,
            boolean customMenuSeek,
            int seekStepSec,
            boolean frameRateSynergy,
            boolean suppressHdrHeadroom,
            boolean edgeGuard,
            boolean unlockAspectRatio,
            int doubleTapMode,
            int menuTimeoutMs,
            boolean rememberPipSize, boolean allowTinyPip, boolean closeOnCompletion,
            boolean hasAppOverride,
            boolean audioFocusGuard,
            boolean danmakuKeep,
            int danmakuScalePct,
            int subtitleScalePct,
            int danmakuArea,
            boolean danmakuAvoidSubtitle,
            boolean fallbackNativePip) {
        this.globalEnabled = globalEnabled;
        this.cornerRadiusDp = cornerRadiusDp;
        this.defaultWidthPct = defaultWidthPct;
        this.minWidthPct = minWidthPct;
        this.maxWidthPct = maxWidthPct;
        this.edgeMarginDp = edgeMarginDp;
        this.freeFloat = freeFloat;
        this.disableDragDismiss = disableDragDismiss;
        this.springPreset = springPreset;
        this.menuStyle = menuStyle;
        this.iosRenderMode = iosRenderMode;
        this.glassProfile = glassProfile;
        this.videoRefraction = videoRefraction;
        this.customMenuSeek = customMenuSeek;
        this.seekStepSec = seekStepSec;
        this.frameRateSynergy = frameRateSynergy;
        this.suppressHdrHeadroom = suppressHdrHeadroom;
        this.edgeGuard = edgeGuard;
        this.unlockAspectRatio = unlockAspectRatio;
        this.doubleTapMode = doubleTapMode;
        this.menuTimeoutMs = menuTimeoutMs;
        this.rememberPipSize = rememberPipSize;
        this.allowTinyPip = allowTinyPip;
        this.closeOnCompletion = closeOnCompletion;
        this.hasAppOverride = hasAppOverride;
        this.audioFocusGuard = audioFocusGuard;
        this.danmakuKeep = danmakuKeep;
        this.danmakuScalePct = danmakuScalePct;
        this.subtitleScalePct = subtitleScalePct;
        this.danmakuArea = danmakuArea;
        this.danmakuAvoidSubtitle = danmakuAvoidSubtitle;
        this.fallbackNativePip = fallbackNativePip;
    }

    public boolean menuOpticsEnabled() {
        return globalEnabled && menuStyle == PipConstants.MENU_STYLE_IOS && videoRefraction;
    }

    public static PipConfig defaults() {
        return new PipConfig(
                PipConstants.DEFAULT_GLOBAL_ENABLED,
                PipConstants.DEFAULT_CORNER_RADIUS_DP,
                PipConstants.DEFAULT_WIDTH_PCT,
                PipConstants.DEFAULT_MIN_WIDTH_PCT,
                PipConstants.DEFAULT_MAX_WIDTH_PCT,
                PipConstants.DEFAULT_EDGE_MARGIN_DP,
                PipConstants.DEFAULT_FREE_FLOAT,
                PipConstants.DEFAULT_DISABLE_DRAG_DISMISS,
                PipConstants.DEFAULT_SPRING_PRESET,
                PipConstants.DEFAULT_MENU_STYLE,
                PipConstants.DEFAULT_IOS_RENDER_MODE, PipGlassProfile.DEFAULT, true,
                PipConstants.DEFAULT_CUSTOM_MENU_SEEK,
                PipConstants.DEFAULT_SEEK_STEP_SEC,
                PipConstants.DEFAULT_FRAME_RATE_SYNERGY,
                PipConstants.DEFAULT_SUPPRESS_HDR_HEADROOM,
                PipConstants.DEFAULT_EDGE_GUARD,
                PipConstants.DEFAULT_UNLOCK_ASPECT_RATIO,
                PipConstants.DEFAULT_DOUBLE_TAP_MODE,
                PipConstants.DEFAULT_MENU_TIMEOUT_MS,
                PipConstants.DEFAULT_REMEMBER_PIP_SIZE, false, PipConstants.DEFAULT_CLOSE_ON_COMPLETION,
                false,
                PipConstants.DEFAULT_AUDIO_FOCUS_GUARD,
                PipConstants.DEFAULT_DANMAKU_KEEP,
                PipConstants.DEFAULT_DANMAKU_SCALE_PCT,
                PipConstants.DEFAULT_SUBTITLE_SCALE_PCT,
                PipConstants.DEFAULT_DANMAKU_AREA,
                PipConstants.DEFAULT_DANMAKU_AVOID_SUB,
                PipConstants.DEFAULT_FALLBACK_PIP);
    }

    public static PipConfig resolve(SharedPreferences prefs, String pkg) {
        if (prefs == null) {
            return defaults();
        }
        boolean globalEnabled = prefs.getBoolean(
                PipConstants.KEY_GLOBAL_ENABLED, PipConstants.DEFAULT_GLOBAL_ENABLED);
        int cornerDp = clamp(prefs.getInt(
                PipConstants.KEY_CORNER_RADIUS_DP, PipConstants.DEFAULT_CORNER_RADIUS_DP), 0, 36);
        boolean allowTiny = prefs.getBoolean(PipConstants.KEY_ALLOW_TINY_PIP, false);
        boolean closeOnCompletion = prefs.contains(PipConstants.KEY_CLOSE_ON_COMPLETION)
                ? prefs.getBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION, false)
                : prefs.getAll().isEmpty() && PipConstants.DEFAULT_CLOSE_ON_COMPLETION;
        int defaultW = clamp(prefs.getInt(
                PipConstants.KEY_DEFAULT_WIDTH_PCT, PipConstants.DEFAULT_WIDTH_PCT), 45, 92);
        int minW = clamp(prefs.getInt(
                PipConstants.KEY_MIN_WIDTH_PCT, PipConstants.DEFAULT_MIN_WIDTH_PCT), PipSizing.MIN_PERCENT, 75);
        int maxW = clamp(prefs.getInt(
                PipConstants.KEY_MAX_WIDTH_PCT, PipConstants.DEFAULT_MAX_WIDTH_PCT), 65, 100);
        int edgeDp = clamp(prefs.getInt(
                PipConstants.KEY_EDGE_MARGIN_DP, PipConstants.DEFAULT_EDGE_MARGIN_DP), 0, 24);
        boolean freeFloat = prefs.getBoolean(
                PipConstants.KEY_FREE_FLOAT, PipConstants.DEFAULT_FREE_FLOAT);
        boolean disableDragDismiss = prefs.getBoolean(
                PipConstants.KEY_DISABLE_DRAG_DISMISS, PipConstants.DEFAULT_DISABLE_DRAG_DISMISS);
        int springPreset = clamp(prefs.getInt(
                PipConstants.KEY_SPRING_PRESET, PipConstants.DEFAULT_SPRING_PRESET), 0, 3);
        int menuStyle = clamp(prefs.getInt(
                PipConstants.KEY_MENU_STYLE, PipConstants.DEFAULT_MENU_STYLE), 0, 1);
        int iosRenderMode = clamp(prefs.getInt(
                PipConstants.KEY_IOS_RENDER_MODE, PipConstants.DEFAULT_IOS_RENDER_MODE), 0, 1);
        boolean customSeek = prefs.getBoolean(
                PipConstants.KEY_CUSTOM_MENU_SEEK, PipConstants.DEFAULT_CUSTOM_MENU_SEEK);
        int seekStep = clamp(prefs.getInt(
                PipConstants.KEY_SEEK_STEP_SEC, PipConstants.DEFAULT_SEEK_STEP_SEC), 3, 60);
        boolean fpsSynergy = prefs.getBoolean(
                PipConstants.KEY_FRAME_RATE_SYNERGY, PipConstants.DEFAULT_FRAME_RATE_SYNERGY);
        boolean suppressHdr = prefs.getBoolean(
                PipConstants.KEY_SUPPRESS_HDR_HEADROOM, PipConstants.DEFAULT_SUPPRESS_HDR_HEADROOM);
        boolean edgeGuard = prefs.getBoolean(
                PipConstants.KEY_EDGE_GUARD, PipConstants.DEFAULT_EDGE_GUARD);
        boolean unlockAr = prefs.getBoolean(
                PipConstants.KEY_UNLOCK_ASPECT_RATIO, PipConstants.DEFAULT_UNLOCK_ASPECT_RATIO);
        int doubleTapMode = clamp(prefs.getInt(
                PipConstants.KEY_DOUBLE_TAP_MODE, PipConstants.DEFAULT_DOUBLE_TAP_MODE), 0, 2);
        int menuTimeoutMs = clamp(prefs.getInt(
                PipConstants.KEY_MENU_TIMEOUT_MS, PipConstants.DEFAULT_MENU_TIMEOUT_MS), 1000, 8000);
        boolean rememberPipSize = prefs.getBoolean(
                PipConstants.KEY_REMEMBER_PIP_SIZE, PipConstants.DEFAULT_REMEMBER_PIP_SIZE);

        boolean hasOverride = false;
        boolean audioGuard = PipConstants.DEFAULT_AUDIO_FOCUS_GUARD;
        boolean danmakuKeep = PipConstants.DEFAULT_DANMAKU_KEEP;
        int danmakuScale = PipConstants.DEFAULT_DANMAKU_SCALE_PCT;
        int subtitleScale = PipConstants.DEFAULT_SUBTITLE_SCALE_PCT;
        int danmakuArea = PipConstants.DEFAULT_DANMAKU_AREA;
        boolean danmakuAvoidSub = PipConstants.DEFAULT_DANMAKU_AVOID_SUB;
        boolean fallbackPip = PipConstants.defaultFallbackPip(pkg);

        if (pkg != null && !pkg.isEmpty()) {
            hasOverride = prefs.getBoolean(
                    PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), false);
            if (hasOverride) {
                cornerDp = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_CORNER_DP), cornerDp), 0, 36);
                defaultW = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DEFAULT_WIDTH_PCT), defaultW), 30, 90);
                seekStep = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_SEEK_STEP_SEC), seekStep), 3, 60);
                suppressHdr = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_SUPPRESS_HDR), suppressHdr);
                audioGuard = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_AUDIO_GUARD), audioGuard);
                danmakuKeep = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_KEEP), danmakuKeep);
                danmakuScale = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_SCALE_PCT), danmakuScale), 80, 260);
                subtitleScale = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_SUBTITLE_SCALE_PCT), subtitleScale), 80, 240);
                danmakuArea = clamp(prefs.getInt(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AREA), danmakuArea), 0, 2);
                danmakuAvoidSub = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AVOID_SUB), danmakuAvoidSub);
                fallbackPip = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_FALLBACK_PIP), fallbackPip);
            }
        }

        defaultW = clamp(defaultW, minW, Math.max(minW, maxW));
        maxW = Math.max(minW, maxW);
        return new PipConfig(
                globalEnabled, cornerDp, defaultW, minW, maxW, edgeDp,
                freeFloat, disableDragDismiss, springPreset, menuStyle, iosRenderMode, PipGlassProfile.read(prefs),
                prefs.getBoolean(PipConstants.KEY_VIDEO_REFRACTION, true),
                customSeek, seekStep,
                fpsSynergy, suppressHdr, edgeGuard, unlockAr,
                doubleTapMode, menuTimeoutMs, rememberPipSize, allowTiny, closeOnCompletion,
                hasOverride, audioGuard, danmakuKeep, danmakuScale, subtitleScale,
                danmakuArea, danmakuAvoidSub, fallbackPip);
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
