package com.local.colorpip.core;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * SharedPreferences wrapper using MODE_WORLD_READABLE when LSPosed xposedsharedprefs
 * is active, falling back gracefully to MODE_PRIVATE otherwise, and broadcasting live
 * config changes so open PiP windows update in real time.
 */
public final class PrefsStore {

    private static final long BROADCAST_THROTTLE_MS = 32L;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final boolean worldReadable;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long lastBroadcastMs;
    private String pendingChangedKey;
    private boolean pendingBroadcastScheduled;
    private final Runnable deferredBroadcast = new Runnable() {
        @Override
        public void run() {
            pendingBroadcastScheduled = false;
            dispatchConfigChangedBroadcast(pendingChangedKey);
        }
    };

    @SuppressWarnings("deprecation")
    public PrefsStore(Context context) {
        this.appContext = context.getApplicationContext();
        SharedPreferences resolved;
        boolean world = false;
        try {
            resolved = context.getSharedPreferences(PipConstants.PREFS_NAME, Context.MODE_WORLD_READABLE);
            world = true;
            migratePrivateIfNeeded(context, resolved);
        } catch (SecurityException ignored) {
            resolved = context.getSharedPreferences(PipConstants.PREFS_NAME, Context.MODE_PRIVATE);
        }
        this.prefs = resolved;
        this.worldReadable = world;
        ensureInitialized();
        if (!prefs.contains(PipConstants.KEY_MENU_APPEARANCE)) {
            int previous = prefs.getInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM);
            prefs.edit().putInt(PipConstants.KEY_MENU_APPEARANCE, previous).commit();
        }
        if (prefs.contains(PipConstants.KEY_HDR_REFRACTION) || prefs.contains(PipConstants.KEY_DOLBY_REFRACTION)) {
            boolean enabled = prefs.contains(PipConstants.KEY_VIDEO_REFRACTION)
                    ? prefs.getBoolean(PipConstants.KEY_VIDEO_REFRACTION, true)
                    : prefs.getBoolean(PipConstants.KEY_HDR_REFRACTION, false)
                        || prefs.getBoolean(PipConstants.KEY_DOLBY_REFRACTION, false);
            prefs.edit().putBoolean(PipConstants.KEY_VIDEO_REFRACTION, enabled)
                    .remove(PipConstants.KEY_HDR_REFRACTION).remove(PipConstants.KEY_DOLBY_REFRACTION).apply();
        }
    }

    private void ensureInitialized() {
        if (prefs.getAll().isEmpty()) {
            SharedPreferences.Editor ed = prefs.edit();
            writeGlobalDefaults(ed);
            // Saved per-app choices; both overrides start disabled.
            ed.putInt(PipConstants.appKey(PipConstants.BILI_PACKAGE, PipConstants.SUFFIX_CORNER_DP), 22);
            ed.putInt(PipConstants.appKey(PipConstants.BILI_PACKAGE, PipConstants.SUFFIX_DANMAKU_SCALE_PCT), 165);
            ed.putBoolean(PipConstants.appKey("com.google.android.youtube", PipConstants.SUFFIX_FALLBACK_PIP), true);
            ed.apply();
        }
    }

    public void resetGlobalToDefaults() {
        SharedPreferences.Editor ed = prefs.edit();
        writeGlobalDefaults(ed);
        ed.apply();
        broadcastConfigChanged("reset_defaults", true);
    }

    private static void writeGlobalDefaults(SharedPreferences.Editor ed) {
        PipGlassProfile.DEFAULT.writeTo(ed);
        ed.putBoolean(PipConstants.KEY_GLOBAL_ENABLED, PipConstants.DEFAULT_GLOBAL_ENABLED)
                .putInt(PipConstants.KEY_CORNER_RADIUS_DP, PipConstants.DEFAULT_CORNER_RADIUS_DP)
                .putInt(PipConstants.KEY_DEFAULT_WIDTH_PCT, PipConstants.DEFAULT_WIDTH_PCT)
                .putInt(PipConstants.KEY_MIN_WIDTH_PCT, PipConstants.DEFAULT_MIN_WIDTH_PCT)
                .putBoolean(PipConstants.KEY_ALLOW_TINY_PIP, false)
                .putBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION, PipConstants.DEFAULT_CLOSE_ON_COMPLETION)
                .putInt(PipConstants.KEY_MAX_WIDTH_PCT, PipConstants.DEFAULT_MAX_WIDTH_PCT)
                .putInt(PipConstants.KEY_EDGE_MARGIN_DP, PipConstants.DEFAULT_EDGE_MARGIN_DP)
                .putBoolean(PipConstants.KEY_FREE_FLOAT, PipConstants.DEFAULT_FREE_FLOAT)
                .putBoolean(PipConstants.KEY_DISABLE_DRAG_DISMISS, PipConstants.DEFAULT_DISABLE_DRAG_DISMISS)
                .putInt(PipConstants.KEY_SPRING_PRESET, PipConstants.DEFAULT_SPRING_PRESET)
                .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.DEFAULT_MENU_STYLE)
                .putBoolean(PipConstants.KEY_VIDEO_REFRACTION, true)
                .putInt(PipConstants.KEY_IOS_RENDER_MODE, PipConstants.DEFAULT_IOS_RENDER_MODE)
                .putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, PipConstants.DEFAULT_CUSTOM_MENU_SEEK)
                .putInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM)
                .putInt(PipConstants.KEY_MENU_APPEARANCE, PipConstants.APPEARANCE_SYSTEM)
                .putInt(PipConstants.KEY_SCRUB_MODE, PipConstants.DEFAULT_SCRUB_MODE)
                .putInt(PipConstants.KEY_SEEK_STEP_SEC, PipConstants.DEFAULT_SEEK_STEP_SEC)
                .putBoolean(PipConstants.KEY_FRAME_RATE_SYNERGY, PipConstants.DEFAULT_FRAME_RATE_SYNERGY)
                .putBoolean(PipConstants.KEY_SUPPRESS_HDR_HEADROOM, PipConstants.DEFAULT_SUPPRESS_HDR_HEADROOM)
                .putBoolean(PipConstants.KEY_EDGE_GUARD, PipConstants.DEFAULT_EDGE_GUARD)
                .putBoolean(PipConstants.KEY_UNLOCK_ASPECT_RATIO, PipConstants.DEFAULT_UNLOCK_ASPECT_RATIO)
                .putInt(PipConstants.KEY_DOUBLE_TAP_MODE, PipConstants.DEFAULT_DOUBLE_TAP_MODE)
                .putInt(PipConstants.KEY_MENU_TIMEOUT_MS, PipConstants.DEFAULT_MENU_TIMEOUT_MS)
                .putBoolean(PipConstants.KEY_REMEMBER_PIP_SIZE, PipConstants.DEFAULT_REMEMBER_PIP_SIZE);
    }

    private static void migratePrivateIfNeeded(Context context, SharedPreferences target) {
        try {
            SharedPreferences fallback = context.getSharedPreferences(PipConstants.PREFS_NAME, Context.MODE_PRIVATE);
            if (fallback == target) {
                return;
            }
            Map<String, ?> all = fallback.getAll();
            if (all == null || all.isEmpty()) {
                return;
            }
            SharedPreferences.Editor editor = target.edit();
            boolean changed = false;
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                String k = entry.getKey();
                if (!target.contains(k)) {
                    Object v = entry.getValue();
                    if (v instanceof Boolean) {
                        editor.putBoolean(k, (Boolean) v);
                        changed = true;
                    } else if (v instanceof Integer) {
                        editor.putInt(k, (Integer) v);
                        changed = true;
                    } else if (v instanceof String) {
                        editor.putString(k, (String) v);
                        changed = true;
                    }
                }
            }
            if (changed) {
                editor.apply();
            }
        } catch (Throwable ignored) {}
    }

    public boolean isWorldReadable() {
        return worldReadable;
    }

    public SharedPreferences raw() {
        return prefs;
    }

    public PipConfig getGlobalConfig() {
        return PipConfig.resolve(prefs, null);
    }

    public PipConfig getConfigForPackage(String pkg) {
        return PipConfig.resolve(prefs, pkg);
    }

    public boolean hasAppOverride(String pkg) {
        return pkg != null && prefs.getBoolean(
                PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), false);
    }

    public int countOverriddenApps() {
        Map<String, ?> all = prefs.getAll();
        if (all == null) {
            return 0;
        }
        int count = 0;
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String k = entry.getKey();
            if (k != null && k.startsWith(PipConstants.PREFIX_APP)
                    && k.endsWith(PipConstants.SUFFIX_OVERRIDE)
                    && Boolean.TRUE.equals(entry.getValue())) {
                count++;
            }
        }
        return count;
    }

    public void putBoolean(String key, boolean value) {
        SharedPreferences.Editor edit = prefs.edit().putBoolean(key, value);
        if (PipConstants.KEY_VIDEO_REFRACTION.equals(key)) {
            if (!edit.commit()) return;
        } else {
            edit.apply();
        }
        broadcastConfigChanged(key, true);
    }

    public void putSizeLimits(Map<String, Integer> limits, String changedKey) {
        SharedPreferences.Editor editor = prefs.edit();
        for (Map.Entry<String, Integer> limit : limits.entrySet()) {
            editor.putInt(limit.getKey(), limit.getValue());
        }
        editor.apply();
        broadcastConfigChanged(changedKey, false);
    }

    public void putInt(String key, int value) {
        if (PipConstants.KEY_APPEARANCE.equals(key)) {
            prefs.edit().putInt(key, value).apply();
            return;
        }
        if (PipConstants.KEY_MENU_APPEARANCE.equals(key)) {
            if (prefs.edit().putInt(key, value).commit()) broadcastConfigChanged(key, true);
            return;
        }
        prefs.edit().putInt(key, value).apply();
        broadcastConfigChanged(key, false);
    }

    public void broadcastConfigChanged(String changedKey, boolean immediate) {
        if (appContext == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (immediate || (now - lastBroadcastMs) >= BROADCAST_THROTTLE_MS) {
            mainHandler.removeCallbacks(deferredBroadcast);
            pendingBroadcastScheduled = false;
            dispatchConfigChangedBroadcast(changedKey);
        } else {
            pendingChangedKey = changedKey;
            if (!pendingBroadcastScheduled) {
                pendingBroadcastScheduled = true;
                long delay = Math.max(8L, BROADCAST_THROTTLE_MS - (now - lastBroadcastMs));
                mainHandler.postDelayed(deferredBroadcast, delay);
            }
        }
    }

    private void dispatchConfigChangedBroadcast(String changedKey) {
        if (appContext == null) {
            return;
        }
        lastBroadcastMs = SystemClock.uptimeMillis();
        try {
            Intent sysIntent = new Intent(PipConstants.ACTION_CONFIG_CHANGED)
                    .setPackage(PipConstants.SYSTEMUI_PACKAGE)
                    .putExtra(PipConstants.EXTRA_CHANGED_KEY, changedKey);
            appContext.sendBroadcast(sysIntent);
        } catch (Throwable ignored) {}
        if (PipConstants.KEY_MENU_APPEARANCE.equals(changedKey)) return;
        try {
            Intent selfIntent = new Intent(PipConstants.ACTION_CONFIG_CHANGED)
                    .setPackage(PipConstants.MODULE_PACKAGE)
                    .putExtra(PipConstants.EXTRA_CHANGED_KEY, changedKey);
            appContext.sendBroadcast(selfIntent);
        } catch (Throwable ignored) {}
        try {
            Intent dynIntent = new Intent(PipConstants.ACTION_CONFIG_CHANGED)
                    .putExtra(PipConstants.EXTRA_CHANGED_KEY, changedKey);
            appContext.sendBroadcast(dynIntent);
        } catch (Throwable ignored) {}
    }

    public void saveAppOverride(
            String pkg,
            boolean overrideEnabled,
            int cornerDp,
            int defaultWidthPct,
            int seekStepSec,
            boolean suppressHdr,
            boolean audioGuard,
            boolean danmakuKeep,
            int danmakuScalePct,
            int subtitleScalePct,
            int danmakuArea,
            boolean danmakuAvoidSub,
            boolean fallbackPip) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        SharedPreferences.Editor ed = prefs.edit();
        ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), overrideEnabled);
        if (overrideEnabled) {
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_CORNER_DP), cornerDp);
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_DEFAULT_WIDTH_PCT), defaultWidthPct);
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_SEEK_STEP_SEC), seekStepSec);
            ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_SUPPRESS_HDR), suppressHdr);
            ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_AUDIO_GUARD), audioGuard);
            ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_KEEP), danmakuKeep);
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_SCALE_PCT), danmakuScalePct);
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_SUBTITLE_SCALE_PCT), subtitleScalePct);
            ed.putInt(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AREA), danmakuArea);
            ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AVOID_SUB), danmakuAvoidSub);
            ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_FALLBACK_PIP), fallbackPip);
        }
        ed.apply();
        broadcastConfigChanged("app_override", true);
    }

    public List<String> getOverriddenPackages() {
        List<String> list = new ArrayList<>();
        Map<String, ?> all = prefs.getAll();
        if (all == null) {
            return list;
        }
        int prefixLen = PipConstants.PREFIX_APP.length();
        int suffixLen = PipConstants.SUFFIX_OVERRIDE.length();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String k = entry.getKey();
            if (k != null && k.startsWith(PipConstants.PREFIX_APP)
                    && k.endsWith(PipConstants.SUFFIX_OVERRIDE)
                    && Boolean.TRUE.equals(entry.getValue())
                    && k.length() > prefixLen + suffixLen) {
                list.add(k.substring(prefixLen, k.length() - suffixLen));
            }
        }
        return list;
    }

    public void clearAppOverride(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        String prefix = PipConstants.PREFIX_APP + pkg + ":";
        Map<String, ?> all = prefs.getAll();
        SharedPreferences.Editor ed = prefs.edit();
        if (all != null) {
            for (String key : all.keySet()) {
                if (key != null && key.startsWith(prefix)) {
                    ed.remove(key);
                }
            }
        }
        ed.apply();
        broadcastConfigChanged("app_override", true);
    }

    public String repairPermissionsAndResync(Context ctx) {
        StringBuilder note = new StringBuilder();
        try {
            File dataDir = ctx.getApplicationContext().getDataDir();
            if (dataDir != null && dataDir.exists()) {
                try {
                    Os.chmod(dataDir.getAbsolutePath(), 0771);
                } catch (Throwable ignored) {}
                File prefsDir = new File(dataDir, "shared_prefs");
                if (prefsDir.exists()) {
                    try {
                        Os.chmod(prefsDir.getAbsolutePath(), 0771);
                    } catch (Throwable ignored) {}
                    File xml = new File(prefsDir, PipConstants.PREFS_NAME + ".xml");
                    if (xml.exists()) {
                        xml.setReadable(true, false);
                        try {
                            Os.chmod(xml.getAbsolutePath(), 0664);
                        } catch (Throwable ignored) {}
                        note.append("prefsReadable=").append(xml.canRead());
                    }
                }
            }
        } catch (Throwable t) {
            note.append("chmod=").append(t.getClass().getSimpleName());
        }

        // Clamp out-of-range sizing bounds and commit immediately so SystemUI sees clean values
        PipConfig g = getGlobalConfig();
        SharedPreferences.Editor ed = prefs.edit();
        g.glassProfile.writeTo(ed);
        ed.putInt(PipConstants.KEY_MIN_WIDTH_PCT, g.minWidthPct)
                .putInt(PipConstants.KEY_DEFAULT_WIDTH_PCT, g.defaultWidthPct)
                .putInt(PipConstants.KEY_MAX_WIDTH_PCT, g.maxWidthPct)
                .putInt(PipConstants.KEY_CORNER_RADIUS_DP, g.cornerRadiusDp)
                .putInt(PipConstants.KEY_EDGE_MARGIN_DP, g.edgeMarginDp)
                .putInt(PipConstants.KEY_DOUBLE_TAP_MODE, g.doubleTapMode)
                .putInt(PipConstants.KEY_MENU_TIMEOUT_MS, g.menuTimeoutMs)
                .putBoolean(PipConstants.KEY_VIDEO_REFRACTION, g.videoRefraction)
                .putInt(PipConstants.KEY_IOS_RENDER_MODE, g.iosRenderMode)
                .commit();
        DiagLogBuffer.record("[Prefs]", "Repair & resync config (" + note + ")");
        broadcastConfigChanged("diag_resync", true);
        return note.toString();
    }

    public String exportToJsonString() {
        try {
            JSONObject root = new JSONObject();
            root.put("schema", "colorpip_backup_v1");
            root.put("versionCode", PipConstants.MODULE_VERSION_CODE);
            root.put("versionName", PipConstants.MODULE_VERSION_NAME);
            JSONObject entries = new JSONObject();
            Map<String, ?> all = prefs.getAll();
            if (all != null) {
                for (Map.Entry<String, ?> entry : all.entrySet()) {
                    String k = entry.getKey();
                    Object v = entry.getValue();
                    if (k != null && (v instanceof Boolean || v instanceof Integer || v instanceof String)) {
                        entries.put(k, v);
                    }
                }
            }
            root.put("entries", entries);
            return root.toString(2);
        } catch (Throwable t) {
            return null;
        }
    }

    public boolean importFromJsonString(Context ctx, String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) {
                return false;
            }
            SharedPreferences.Editor ed = prefs.edit();
            ed.clear();
            writeGlobalDefaults(ed);
            // Backups written before this switch existed used the disabled behavior.
            if (!entries.has(PipConstants.KEY_CLOSE_ON_COMPLETION)) {
                ed.putBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION, false);
            }
            if (!entries.has(PipConstants.KEY_VIDEO_REFRACTION)
                    && (entries.has(PipConstants.KEY_HDR_REFRACTION) || entries.has(PipConstants.KEY_DOLBY_REFRACTION))) {
                ed.putBoolean(PipConstants.KEY_VIDEO_REFRACTION,
                        entries.optBoolean(PipConstants.KEY_HDR_REFRACTION) || entries.optBoolean(PipConstants.KEY_DOLBY_REFRACTION));
            }
            Iterator<String> keys = entries.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null || k.isEmpty() || PipConstants.KEY_HDR_REFRACTION.equals(k) || PipConstants.KEY_DOLBY_REFRACTION.equals(k)) {
                    continue;
                }
                Object v = entries.get(k);
                if (v instanceof Boolean) {
                    ed.putBoolean(k, (Boolean) v);
                } else if (v instanceof Number) {
                    ed.putInt(k, ((Number) v).intValue());
                } else if (v instanceof String) {
                    ed.putString(k, (String) v);
                }
            }
            if (!ed.commit()) {
                return false;
            }
            repairPermissionsAndResync(ctx);
            DiagLogBuffer.record("[Prefs]", "Imported JSON config backup (" + entries.length() + " keys)");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
