package com.local.colorpip.core;

/**
 * Shared constants, preference keys, defaults, and broadcast actions used by both
 * the configuration UI and Xposed runtime hooks.
 */
public final class PipConstants {

    private PipConstants() {}

    public static final String MODULE_PACKAGE = "com.local.colorpip";
    public static final String SYSTEMUI_PACKAGE = "com.android.systemui";
    public static final String BILI_HD_PACKAGE = "tv.danmaku.bilibilihd";
    public static final String BILI_IN_PACKAGE = "com.bilibili.app.in";
    public static final String BILI_PACKAGE = "tv.danmaku.bili";
    public static final String ACTION_PIP_CLOSED = MODULE_PACKAGE + ".PIP_CLOSED";
    public static final String ACTION_PIP_ENTRY_COMMITTED = MODULE_PACKAGE + ".PIP_ENTRY_COMMITTED";
    public static final String PREFS_NAME = "colorpip_prefs";
    public static final int MODULE_VERSION_CODE = 136;
    public static final String MODULE_VERSION_NAME = "1.10.4";
    public static final boolean IOS27_PREVIEW = true;

    public static final String KEY_APPEARANCE = "appearance_mode";
    public static final String KEY_MENU_APPEARANCE = "menu_appearance_mode";
    public static final int APPEARANCE_SYSTEM = 0, APPEARANCE_LIGHT = 1, APPEARANCE_DARK = 2;

    public static int nightMask(int appearance, int systemUiMode) {
        if (appearance == APPEARANCE_LIGHT) return android.content.res.Configuration.UI_MODE_NIGHT_NO;
        if (appearance == APPEARANCE_DARK) return android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return systemUiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    }

    // Global keys
    public static final String KEY_GLOBAL_ENABLED = "global_enabled";
    public static final String KEY_CORNER_RADIUS_DP = "corner_radius_dp";
    public static final String KEY_ALLOW_TINY_PIP = "allow_tiny_pip";
    public static final String KEY_CLOSE_ON_COMPLETION = "close_on_completion";
    public static final String KEY_DEFAULT_WIDTH_PCT = "default_width_pct";
    public static final String KEY_MIN_WIDTH_PCT = "min_width_pct";
    public static final String KEY_MAX_WIDTH_PCT = "max_width_pct";
    public static final String KEY_EDGE_TENTHS = "edge_margin_tenths";
    public static final String KEY_EDGE_BPS = "edge_margin_bps";
    public static final String KEY_EDGE_MARGIN_DP = "edge_margin_dp";
    public static final String KEY_FREE_FLOAT = "free_float";
    public static final String KEY_DISABLE_DRAG_DISMISS = "disable_drag_dismiss";
    public static final String KEY_SPRING_PRESET = "spring_preset";
    public static final String KEY_MENU_STYLE = "menu_style";
    public static final String KEY_HDR_REFRACTION = "hdr_refraction";
    public static final String KEY_DOLBY_REFRACTION = "dolby_refraction";
    public static final String KEY_VIDEO_REFRACTION = "video_refraction";
    public static final String KEY_IOS_RENDER_MODE = "ios_render_mode";
    public static final String KEY_CUSTOM_MENU_SEEK = "custom_menu_seek";
    public static final String KEY_SCRUB_MODE = "scrub_mode";
    public static final int DEFAULT_SCRUB_MODE = 1; // Fraction of full duration
    public static final String KEY_SCRUB_SEC_PER_100_DP = "scrub_sec_per_100_dp";
    public static final int DEFAULT_SCRUB_SEC_PER_100_DP = 30; // Original 300 ms/dp
    public static final int MAX_SCRUB_SEC_PER_100_DP = 120;
    public static final String KEY_SEEK_STEP_SEC = "seek_step_sec";
    public static final String KEY_FRAME_RATE_SYNERGY = "frame_rate_synergy";
    public static final String KEY_SUPPRESS_HDR_HEADROOM = "suppress_hdr_headroom";
    public static final String KEY_EDGE_GUARD = "edge_guard";
    public static final String KEY_UNLOCK_ASPECT_RATIO = "unlock_aspect_ratio";
    public static final String KEY_DOUBLE_TAP_MODE = "double_tap_mode";
    public static final String KEY_MENU_TIMEOUT_MS = "menu_timeout_ms";
    public static final String KEY_REMEMBER_PIP_SIZE = "remember_pip_size";

    // Per-app key helpers: app:<pkg>:<suffix>
    public static final String PREFIX_APP = "app:";
    public static final String SUFFIX_OVERRIDE = ":override";
    public static final String SUFFIX_CORNER_DP = ":corner_dp";
    public static final String SUFFIX_DEFAULT_WIDTH_PCT = ":default_width_pct";
    public static final String SUFFIX_SEEK_STEP_SEC = ":seek_step_sec";
    public static final String SUFFIX_SUPPRESS_HDR = ":suppress_hdr";
    public static final String SUFFIX_AUDIO_GUARD = ":audio_guard";
    public static final String SUFFIX_DANMAKU_KEEP = ":danmaku_keep";
    public static final String SUFFIX_DANMAKU_SCALE_PCT = ":danmaku_scale_pct";
    public static final String SUFFIX_SUBTITLE_SCALE_PCT = ":subtitle_scale_pct";
    public static final String SUFFIX_DANMAKU_AREA = ":danmaku_area";
    public static final String SUFFIX_DANMAKU_AVOID_SUB = ":danmaku_avoid_sub";
    public static final String SUFFIX_FALLBACK_PIP = ":fallback_pip";

    // Global defaults
    public static final boolean DEFAULT_GLOBAL_ENABLED = true;
    public static final int DEFAULT_CORNER_RADIUS_DP = 26;
    public static final int DEFAULT_WIDTH_PCT = 58;
    public static final int DEFAULT_MIN_WIDTH_PCT = 58;
    public static final int DEFAULT_MAX_WIDTH_PCT = 92;
    public static final int DEFAULT_EDGE_MARGIN_DP = 10;
    public static final boolean DEFAULT_FREE_FLOAT = false;
    public static final boolean DEFAULT_DISABLE_DRAG_DISMISS = true;
    public static final int SPRING_PRESET_IOS_SILKY = 0;
    public static final int SPRING_PRESET_SNAPPY = 1;
    public static final int SPRING_PRESET_BOUNCY = 2;
    public static final int SPRING_PRESET_NATIVE = 3;
    public static final int DEFAULT_SPRING_PRESET = SPRING_PRESET_IOS_SILKY;
    public static final int MENU_STYLE_CLASSIC = 0;
    public static final int MENU_STYLE_IOS = 1;
    public static final int DEFAULT_MENU_STYLE = MENU_STYLE_IOS;
    public static final int IOS_RENDER_VISUAL = 0;
    public static final int IOS_RENDER_PERFORMANCE = 1;
    public static final int DEFAULT_IOS_RENDER_MODE = IOS_RENDER_VISUAL;

    public static final boolean DEFAULT_CUSTOM_MENU_SEEK = true;
    public static final int DEFAULT_SEEK_STEP_SEC = 10;
    public static final boolean DEFAULT_FRAME_RATE_SYNERGY = true;
    public static final boolean DEFAULT_SUPPRESS_HDR_HEADROOM = false;
    public static final boolean DEFAULT_EDGE_GUARD = true;
    public static final boolean DEFAULT_UNLOCK_ASPECT_RATIO = true;
    public static final int DOUBLE_TAP_MIN_MAX = 0;
    public static final int DOUBLE_TAP_PLAY_PAUSE = 1;
    public static final int DOUBLE_TAP_NATIVE = 2;
    public static final int DEFAULT_DOUBLE_TAP_MODE = DOUBLE_TAP_MIN_MAX;
    public static final int DEFAULT_MENU_TIMEOUT_MS = 3500;
    public static final boolean DEFAULT_CLOSE_ON_COMPLETION = true;
    public static final boolean DEFAULT_REMEMBER_PIP_SIZE = false;

    // Per-app defaults
    public static final boolean DEFAULT_AUDIO_FOCUS_GUARD = true;
    public static final boolean DEFAULT_DANMAKU_KEEP = true;
    public static final int DEFAULT_DANMAKU_SCALE_PCT = 150;
    public static final int DEFAULT_SUBTITLE_SCALE_PCT = 140;
    public static final int DEFAULT_DANMAKU_AREA = 1; // 0=full, 1=top 1/3, 2=top 1/2
    public static final boolean DEFAULT_DANMAKU_AVOID_SUB = true;
    public static final boolean DEFAULT_FALLBACK_PIP = false;

    // SystemUI internal PiP RemoteAction broadcasts
    public static final String ACTION_PIP_SEEK_BACK = "com.local.colorpip.action.PIP_SEEK_BACK";
    public static final String ACTION_PIP_PLAY_PAUSE = "com.local.colorpip.action.PIP_PLAY_PAUSE";
    public static final String ACTION_PIP_SEEK_FWD = "com.local.colorpip.action.PIP_SEEK_FWD";

    // Live configuration change & diagnostics handshake broadcasts
    public static final String CONFIG_PERMISSION = MODULE_PACKAGE + ".permission.CONTROL";
    public static final String ACTION_CONFIG_CHANGED = "com.local.colorpip.action.CONFIG_CHANGED";
    public static final String EXTRA_CHANGED_KEY = "changed_key";
    public static final String ACTION_DIAG_PING = "com.local.colorpip.action.DIAG_PING";

    public static String appKey(String pkg, String suffix) {
        return PREFIX_APP + pkg + suffix;
    }

    public static boolean isBiliFamilyPackage(String pkg) {
        return BILI_PACKAGE.equals(pkg)
                || BILI_IN_PACKAGE.equals(pkg)
                || BILI_HD_PACKAGE.equals(pkg);
    }

    public static boolean isBiliLiveRoom(String pkg, String className) {
        return isBiliFamilyPackage(pkg)
                && ("com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3".equals(className)
                || "com.bilibili.bililive.room.ui.roomv3.LiveRoomTranslucentActivity".equals(className));
    }

    public static boolean isUtilityActivity(String name) {
        return name.contains("Setting") || name.contains("Dialog") || name.contains("Permission")
                || name.contains("Login") || name.contains("Auth") || name.contains("Splash")
                || name.contains("About") || name.contains("Preference") || name.contains("Main")
                || name.contains("Search") || name.contains("Web") || name.contains("Share")
                || name.contains("Vertex");
    }

    public static boolean isPlayerActivity(String pkg, String className) {
        // Watch Later and collections share a playback host. List browsers and
        // podcast screens also contain "Playlist" but must not receive a grant.
        if (isBiliFamilyPackage(pkg)
                && ("com.bilibili.ship.theseus.playlist.UnitedPlaylistActivity".equals(className)
                || "com.bilibili.ship.theseus.playlist.HDUnitedPlaylistActivity".equals(className))) return true;
        String name = className.substring(className.lastIndexOf('.') + 1);
        return !isUtilityActivity(name) && (name.contains("Detail") || name.contains("Player")
                || name.contains("Video") || name.contains("Bangumi") || name.contains("Live")
                || name.contains("Room") || name.contains("Story"));
    }

    public static boolean defaultFallbackPip(String pkg) {
        return isBiliFamilyPackage(pkg);
    }
}
