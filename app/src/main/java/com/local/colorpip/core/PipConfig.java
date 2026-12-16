package com.local.colorpip.core;

import android.content.SharedPreferences;
import java.util.Map;
import java.util.Set;

/**
 * Resolved effective PiP configuration for global or a specific target package.
 */
public final class PipConfig {

    public final boolean globalEnabled;
    public final PipLayout layout;
    public final int cornerRadiusDp;
    public final int defaultWidthPct;
    public final int minWidthPct;
    public final int maxWidthPct;
    public final int edgeMarginDp;
    public final int edgeValue;
    public final boolean relativeEdge;
    private final int[] landscape;
    private final boolean ownLandscape;

    public boolean usesOwnSize(boolean horizontal) {
        return hasLayoutOverride || (horizontal && ownLandscape);
    }

    public boolean hasLandscapeSize() { return landscape != null; }

    public int widthPct(int index, boolean horizontal) {
        return horizontal && landscape != null ? landscape[index] : layout.get(index);
    }

    public int edgePx(int displayW, int displayH, float density) {
        return PipSizing.edgePx(displayW, displayH, density, relativeEdge, edgeValue);
    }

    public boolean sameEdge(PipConfig other) {
        return relativeEdge == other.relativeEdge && edgeValue == other.edgeValue;
    }

    public final boolean freeFloat;
    public final boolean disableDragDismiss;
    public final int springPreset;
    public final int menuStyle;
    public final int iosRenderMode;
    public final PipGlassProfile glassProfile;
    public final boolean videoRefraction;
    public final boolean customMenuSeek;
    public final int seekStepSec;
    public final boolean proportionalScrub;
    public final int scrubSecondsPer100Dp;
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
    public final boolean hasAppOverride, hasLayoutOverride, hasPlaybackOverride;
    static final String LAYOUT = ":layout_enabled", PLAYBACK = ":playback_enabled";
    public final boolean audioFocusGuard;
    public final boolean danmakuKeep;
    public final int danmakuScalePct;
    public final int subtitleScalePct;
    public final int danmakuArea;
    public final boolean danmakuAvoidSubtitle;
    public final boolean fallbackNativePip;

    private PipConfig(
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
            int seekStepSec, boolean proportionalScrub, int scrubSecondsPer100Dp,
            boolean frameRateSynergy,
            boolean suppressHdrHeadroom,
            boolean edgeGuard,
            boolean unlockAspectRatio,
            int doubleTapMode,
            int menuTimeoutMs,
            boolean rememberPipSize, boolean allowTinyPip, boolean closeOnCompletion,
            boolean hasLayoutOverride, boolean hasPlaybackOverride,
            boolean audioFocusGuard,
            boolean danmakuKeep,
            int danmakuScalePct,
            int subtitleScalePct,
            int danmakuArea,
            boolean danmakuAvoidSubtitle,
            boolean fallbackNativePip, PipLayout layout, int[] landscape, boolean ownLandscape, int tenths, int bps) {
        this.landscape = landscape;
        relativeEdge = bps >= 0;
        edgeValue = relativeEdge ? bps : tenths;
        this.layout = layout;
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
        this.proportionalScrub = proportionalScrub;
        this.scrubSecondsPer100Dp = scrubSecondsPer100Dp;
        this.frameRateSynergy = frameRateSynergy;
        this.suppressHdrHeadroom = suppressHdrHeadroom;
        this.edgeGuard = edgeGuard;
        this.unlockAspectRatio = unlockAspectRatio;
        this.doubleTapMode = doubleTapMode;
        this.menuTimeoutMs = menuTimeoutMs;
        this.rememberPipSize = rememberPipSize;
        this.allowTinyPip = allowTinyPip;
        this.closeOnCompletion = closeOnCompletion;
        this.hasLayoutOverride = hasLayoutOverride;
        this.hasPlaybackOverride = hasPlaybackOverride;
        this.ownLandscape = ownLandscape;
        this.hasAppOverride = hasLayoutOverride || hasPlaybackOverride || ownLandscape;
        this.audioFocusGuard = audioFocusGuard;
        this.danmakuKeep = danmakuKeep;
        this.danmakuScalePct = danmakuScalePct;
        this.subtitleScalePct = subtitleScalePct;
        this.danmakuArea = danmakuArea;
        this.danmakuAvoidSubtitle = danmakuAvoidSubtitle;
        this.fallbackNativePip = fallbackNativePip;
    }

    // A static material doesn't need to own a frame or a decoder surface.
    public boolean menuGlassEnabled() {
        return menuStyle == PipConstants.MENU_STYLE_IOS
                && (iosRenderMode == PipConstants.IOS_RENDER_PERFORMANCE || videoRefraction);
    }

    public boolean menuOpticsEnabled() {
        return globalEnabled && menuGlassEnabled() && iosRenderMode == PipConstants.IOS_RENDER_VISUAL
                && glassProfile.samplesVideo();
    }

    public static PipConfig defaults() {
        return defaults(PipConstants.DEFAULT_GLOBAL_ENABLED);
    }

    // The first install has a valid, empty preference map. A read failure is different.
    public static final PipConfig UNAVAILABLE = defaults(false);

    private static PipConfig defaults(boolean enabled) {
        return new PipConfig(
                enabled,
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
                PipConstants.DEFAULT_SCRUB_MODE == 1, PipConstants.DEFAULT_SCRUB_SEC_PER_100_DP,
                PipConstants.DEFAULT_FRAME_RATE_SYNERGY,
                PipConstants.DEFAULT_SUPPRESS_HDR_HEADROOM,
                PipConstants.DEFAULT_EDGE_GUARD,
                PipConstants.DEFAULT_UNLOCK_ASPECT_RATIO,
                PipConstants.DEFAULT_DOUBLE_TAP_MODE,
                PipConstants.DEFAULT_MENU_TIMEOUT_MS,
                PipConstants.DEFAULT_REMEMBER_PIP_SIZE, false, PipConstants.DEFAULT_CLOSE_ON_COMPLETION,
                false, false,
                PipConstants.DEFAULT_AUDIO_FOCUS_GUARD,
                PipConstants.DEFAULT_DANMAKU_KEEP,
                PipConstants.DEFAULT_DANMAKU_SCALE_PCT,
                PipConstants.DEFAULT_SUBTITLE_SCALE_PCT,
                PipConstants.DEFAULT_DANMAKU_AREA,
                PipConstants.DEFAULT_DANMAKU_AVOID_SUB,
                PipConstants.DEFAULT_FALLBACK_PIP,
                PipLayout.read(null, null, PipConstants.DEFAULT_MIN_WIDTH_PCT, PipConstants.DEFAULT_WIDTH_PCT,
                        PipConstants.DEFAULT_MAX_WIDTH_PCT, PipConstants.DEFAULT_CORNER_RADIUS_DP),
                null, false, PipConstants.DEFAULT_EDGE_MARGIN_DP * 10, -1);
    }

    public static PipConfig resolve(SharedPreferences prefs, String pkg) {
        return prefs == null ? defaults() : resolve(new Values(prefs.getAll(), null), pkg);
    }

    /** Same policy as resolve(), without a map copy or layout work in system_server. */
    public static boolean fallbackEnabled(SharedPreferences prefs, String pkg) {
        boolean fallback = PipConstants.defaultFallbackPip(pkg);
        // Old profiles had one switch, so a missing group flag means enabled.
        if (prefs == null || !prefs.getBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), false)
                || !prefs.getBoolean(PipConstants.appKey(pkg, PLAYBACK), true)) return fallback;
        return prefs.getBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_FALLBACK_PIP), fallback);
    }

    // The same field definitions clamp installed preferences and reject invalid backups.
    static final class Values {
        final Map<String, ?> data;
        final Set<String> unchecked;

        Values(Map<String, ?> data, Set<String> unchecked) {
            this.data = data;
            this.unchecked = unchecked;
        }

        private Object read(String key) {
            if (unchecked != null) unchecked.remove(key);
            return data.get(key);
        }

        boolean getBoolean(String key, boolean fallback) {
            Object value = read(key);
            return value == null ? fallback : (Boolean) value;
        }

        int number(String key, int fallback, int min, int max) {
            Object value = read(key);
            if (value == null) return fallback;
            int n = (Integer) value;
            if (unchecked != null && (n < min || n > max)) throw new IllegalArgumentException(key);
            return clamp(n, min, max);
        }
    }

    static PipConfig resolve(Values prefs, String pkg) {
        boolean globalEnabled = prefs.getBoolean(
                PipConstants.KEY_GLOBAL_ENABLED, PipConstants.DEFAULT_GLOBAL_ENABLED);
        int cornerDp = prefs.number(PipConstants.KEY_CORNER_RADIUS_DP, PipConstants.DEFAULT_CORNER_RADIUS_DP, 0, 36);
        boolean allowTiny = prefs.getBoolean(PipConstants.KEY_ALLOW_TINY_PIP, false);
        boolean closeOnCompletion = prefs.getBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION,
                prefs.data.isEmpty() && PipConstants.DEFAULT_CLOSE_ON_COMPLETION);
        int defaultW = prefs.number(PipConstants.KEY_DEFAULT_WIDTH_PCT, PipConstants.DEFAULT_WIDTH_PCT,
                PipSizing.MIN_PERCENT, 100);
        int minW = prefs.number(PipConstants.KEY_MIN_WIDTH_PCT, PipConstants.DEFAULT_MIN_WIDTH_PCT, PipSizing.MIN_PERCENT, 100);
        int maxW = prefs.number(PipConstants.KEY_MAX_WIDTH_PCT, PipConstants.DEFAULT_MAX_WIDTH_PCT, PipSizing.MIN_PERCENT, 100);
        int edgeDp = prefs.number(PipConstants.KEY_EDGE_MARGIN_DP, PipConstants.DEFAULT_EDGE_MARGIN_DP, 0, 24);
        int tenths = prefs.number(PipConstants.KEY_EDGE_TENTHS, edgeDp * 10, 0, 240);
        int bps = prefs.number(PipConstants.KEY_EDGE_BPS, -1, 0, 2500);
        boolean freeFloat = prefs.getBoolean(
                PipConstants.KEY_FREE_FLOAT, PipConstants.DEFAULT_FREE_FLOAT);
        boolean disableDragDismiss = prefs.getBoolean(
                PipConstants.KEY_DISABLE_DRAG_DISMISS, PipConstants.DEFAULT_DISABLE_DRAG_DISMISS);
        int springPreset = prefs.number(PipConstants.KEY_SPRING_PRESET, PipConstants.DEFAULT_SPRING_PRESET, 0, 3);
        int menuStyle = prefs.number(PipConstants.KEY_MENU_STYLE, PipConstants.DEFAULT_MENU_STYLE, 0, 1);
        int iosRenderMode = prefs.number(PipConstants.KEY_IOS_RENDER_MODE, PipConstants.DEFAULT_IOS_RENDER_MODE, 0, 1);
        boolean customSeek = prefs.getBoolean(
                PipConstants.KEY_CUSTOM_MENU_SEEK, PipConstants.DEFAULT_CUSTOM_MENU_SEEK);
        int seekStep = prefs.number(PipConstants.KEY_SEEK_STEP_SEC, PipConstants.DEFAULT_SEEK_STEP_SEC, 3, 60);
        boolean proportionalScrub = prefs.number(PipConstants.KEY_SCRUB_MODE, PipConstants.DEFAULT_SCRUB_MODE, 0, 1) == 1;
        int scrubSeconds = prefs.number(PipConstants.KEY_SCRUB_SEC_PER_100_DP, PipConstants.DEFAULT_SCRUB_SEC_PER_100_DP,
                1, PipConstants.MAX_SCRUB_SEC_PER_100_DP);
        boolean fpsSynergy = prefs.getBoolean(
                PipConstants.KEY_FRAME_RATE_SYNERGY, PipConstants.DEFAULT_FRAME_RATE_SYNERGY);
        boolean suppressHdr = prefs.getBoolean(
                PipConstants.KEY_SUPPRESS_HDR_HEADROOM, PipConstants.DEFAULT_SUPPRESS_HDR_HEADROOM);
        boolean edgeGuard = prefs.getBoolean(
                PipConstants.KEY_EDGE_GUARD, PipConstants.DEFAULT_EDGE_GUARD);
        boolean unlockAr = prefs.getBoolean(
                PipConstants.KEY_UNLOCK_ASPECT_RATIO, PipConstants.DEFAULT_UNLOCK_ASPECT_RATIO);
        int doubleTapMode = prefs.number(PipConstants.KEY_DOUBLE_TAP_MODE, PipConstants.DEFAULT_DOUBLE_TAP_MODE, 0, 2);
        int menuTimeoutMs = prefs.number(PipConstants.KEY_MENU_TIMEOUT_MS, PipConstants.DEFAULT_MENU_TIMEOUT_MS, 1000, 8000);
        boolean rememberPipSize = prefs.getBoolean(
                PipConstants.KEY_REMEMBER_PIP_SIZE, PipConstants.DEFAULT_REMEMBER_PIP_SIZE);

        boolean layout = false, playback = false;
        int[] ownLandscape = null;
        boolean audioGuard = PipConstants.DEFAULT_AUDIO_FOCUS_GUARD;
        boolean danmakuKeep = PipConstants.DEFAULT_DANMAKU_KEEP;
        int danmakuScale = PipConstants.DEFAULT_DANMAKU_SCALE_PCT;
        int subtitleScale = PipConstants.DEFAULT_SUBTITLE_SCALE_PCT;
        int danmakuArea = PipConstants.DEFAULT_DANMAKU_AREA;
        boolean danmakuAvoidSub = PipConstants.DEFAULT_DANMAKU_AVOID_SUB;
        boolean fallbackPip = PipConstants.defaultFallbackPip(pkg);

        if (pkg != null && !pkg.isEmpty()) {
            boolean enabled = prefs.getBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), false);
            layout = prefs.getBoolean(PipConstants.appKey(pkg, LAYOUT), true) && enabled;
            playback = prefs.getBoolean(PipConstants.appKey(pkg, PLAYBACK), true) && enabled;
            if (enabled || prefs.unchecked != null) ownLandscape = PipLayout.readLandscape(prefs, pkg);
            if (prefs.unchecked != null && enabled && !layout && !playback && ownLandscape == null)
                throw new IllegalArgumentException("empty enabled profile");
            if (layout || prefs.unchecked != null) {
                cornerDp = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_CORNER_DP), cornerDp, 0, 36);
                defaultW = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_DEFAULT_WIDTH_PCT), defaultW,
                        PipSizing.MIN_PERCENT, 100);
            }
            if (playback || prefs.unchecked != null) {
                seekStep = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_SEEK_STEP_SEC), seekStep, 3, 60);
                suppressHdr = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_SUPPRESS_HDR), suppressHdr);
                audioGuard = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_AUDIO_GUARD), audioGuard);
                danmakuKeep = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_KEEP), danmakuKeep);
                danmakuScale = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_SCALE_PCT), danmakuScale, 80, 260);
                subtitleScale = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_SUBTITLE_SCALE_PCT), subtitleScale, 80, 240);
                danmakuArea = prefs.number(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AREA), danmakuArea, 0, 2);
                danmakuAvoidSub = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AVOID_SUB), danmakuAvoidSub);
                fallbackPip = prefs.getBoolean(
                        PipConstants.appKey(pkg, PipConstants.SUFFIX_FALLBACK_PIP), fallbackPip);
            }
        }

        if (prefs.unchecked != null && minW > maxW) throw new IllegalArgumentException("width limits");
        defaultW = clamp(defaultW, minW, Math.max(minW, maxW));
        maxW = Math.max(minW, maxW);
        return new PipConfig(
                globalEnabled, cornerDp, defaultW, minW, maxW, edgeDp,
                freeFloat, disableDragDismiss, springPreset, menuStyle, iosRenderMode, PipGlassProfile.read(prefs),
                prefs.getBoolean(PipConstants.KEY_VIDEO_REFRACTION, true),
                customSeek, seekStep, proportionalScrub, scrubSeconds,
                fpsSynergy, suppressHdr, edgeGuard, unlockAr,
                doubleTapMode, menuTimeoutMs, rememberPipSize, allowTiny, closeOnCompletion,
                layout, playback, audioGuard, danmakuKeep, danmakuScale, subtitleScale,
                danmakuArea, danmakuAvoidSub, fallbackPip,
                PipLayout.read(prefs, layout || prefs.unchecked != null ? pkg : null, minW, defaultW, maxW, cornerDp),
                ownLandscape != null || layout ? ownLandscape : PipLayout.readLandscape(prefs, null),
                ownLandscape != null, tenths, bps);
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
