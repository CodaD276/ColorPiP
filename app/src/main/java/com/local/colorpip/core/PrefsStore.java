package com.local.colorpip.core;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.system.Os;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

/**
 * SharedPreferences wrapper using MODE_WORLD_READABLE when LSPosed xposedsharedprefs
 * is active, falling back gracefully to MODE_PRIVATE otherwise, and broadcasting live
 * config changes so open PiP windows update in real time.
 */
public final class PrefsStore {

    public static final int MAX_BACKUP_BYTES = 2 * 1024 * 1024;
    public static final String LOOP_KEY = "loop";
    private final Context appContext;

    public static SharedPreferences motion(Context context) {
        return context.getSharedPreferences("colorpip_motion", Context.MODE_PRIVATE);
    }

    private final SharedPreferences prefs;
    private final boolean worldReadable;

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
        Map<String, ?> current = prefs.getAll();
        Map<String, Object> migrated = new HashMap<>(current);
        PipBackup.migrate(migrated);
        if (!current.equals(migrated)) {
            SharedPreferences.Editor edit = prefs.edit()
                    .remove(PipConstants.KEY_HDR_REFRACTION).remove(PipConstants.KEY_DOLBY_REFRACTION);
            for (Map.Entry<String, Object> entry : migrated.entrySet()) {
                if (!current.containsKey(entry.getKey())) put(edit, entry.getKey(), entry.getValue());
            }
            edit.commit();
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

    public ImportResult resetGlobalToDefaults() {
        SharedPreferences.Editor ed = prefs.edit();
        writeGlobalDefaults(ed);
        ed.remove(PipConstants.KEY_EDGE_TENTHS).remove(PipConstants.KEY_EDGE_BPS);
        for (int i = PipLayout.X; i <= PipLayout.THICKNESS; i++) ed.remove(PipLayout.key(null, i));
        return commit(ed, "reset_defaults");
    }

    private static void writeGlobalDefaults(SharedPreferences.Editor ed) {
        PipGlassProfile.DEFAULT.writeTo(ed);
        writeLandscape(ed, null, new int[]{58, 68, 88});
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
                .putInt(PipConstants.KEY_SCRUB_SEC_PER_100_DP, PipConstants.DEFAULT_SCRUB_SEC_PER_100_DP)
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
            // Never refill keys omitted by a deliberate import or explicit removal.
            if (fallback == target || !target.getAll().isEmpty()) {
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
                    if (v instanceof Boolean || v instanceof Integer || v instanceof String) {
                        put(editor, k, v);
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

    public ImportResult putBoolean(String key, boolean value) {
        return commit(prefs.edit().putBoolean(key, value), key);
    }

    /** One editor commit and one notification. Keep unrelated app and hidden settings intact. */
    public ImportResult saveLayout(String pkg, PipLayout before, PipLayout draft) {
        PipConfig current = getConfigForPackage(pkg);
        if (!getSavedConfig(pkg).layout.equals(before)) return ImportResult.CHANGED;
        boolean create = pkg != null && !current.hasLayoutOverride;
        if (!create && before.equals(draft)) return ImportResult.SAVED;
        SharedPreferences.Editor ed = prefs.edit();
        if (create) enableLayout(ed, pkg, current);
        for (int i = PipLayout.MIN; i <= PipLayout.THICKNESS; i++) {
            if (pkg != null && (i == PipLayout.MIN || i == PipLayout.MAX)) continue;
            if (current.menuStyle != PipConstants.MENU_STYLE_IOS && i >= PipLayout.scale(PipLayout.CLOSE)) continue;
            String key = PipLayout.key(pkg, i);
            if (before.get(i) == draft.get(i) && (!create || prefs.contains(key))) continue;
            if (pkg == null && i >= PipLayout.X && draft.get(i) == PipLayout.initial(i)) ed.remove(key);
            else ed.putInt(key, draft.get(i));
        }
        String changed = current.defaultWidthPct != draft.get(PipLayout.SIZE) ? PipConstants.KEY_DEFAULT_WIDTH_PCT
                : before.get(PipLayout.MIN) != draft.get(PipLayout.MIN) ? PipConstants.KEY_MIN_WIDTH_PCT
                : before.get(PipLayout.MAX) != draft.get(PipLayout.MAX) ? PipConstants.KEY_MAX_WIDTH_PCT
                : "layout";
        return commit(ed, pkg == null ? changed : PipConstants.appKey(pkg, ":" + changed));
    }

    private static void enableLayout(SharedPreferences.Editor ed, String pkg, PipConfig current) {
        ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), true);
        ed.remove(PipConstants.appKey(pkg, PipConfig.LAYOUT));
        if (!current.hasPlaybackOverride) ed.putBoolean(PipConstants.appKey(pkg, PipConfig.PLAYBACK), false);
    }

    private static void writeLandscape(SharedPreferences.Editor ed, String pkg, int[] values) {
        for (int i = PipLayout.MIN; i <= PipLayout.MAX; i++) {
            String key = PipLayout.landscapeKey(pkg, i);
            if (values == null) ed.remove(key);
            else ed.putInt(key, values[i]);
        }
    }

    public ImportResult saveLandscape(String pkg, int[] values) {
        if (values != null && !PipLayout.ordered(values)) return ImportResult.INVALID;
        SharedPreferences.Editor ed = prefs.edit();
        writeLandscape(ed, pkg, values);
        if (pkg != null) {
            String enabled = PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE);
            if (values != null && !hasAppOverride(pkg)) {
                // A landscape-only edit must not reactivate dormant portrait or playback choices.
                ed.putBoolean(enabled, true)
                        .putBoolean(PipConstants.appKey(pkg, PipConfig.LAYOUT), false)
                        .putBoolean(PipConstants.appKey(pkg, PipConfig.PLAYBACK), false);
            } else if (values == null) {
                PipConfig current = getConfigForPackage(pkg);
                if (!current.hasLayoutOverride && !current.hasPlaybackOverride) ed.putBoolean(enabled, false);
            }
        }
        return commit(ed, PipLayout.landscapeKey(pkg, PipLayout.SIZE));
    }

    public ImportResult saveEdge(boolean relative, int value) {
        if (value < 0 || value > (relative ? 2500 : 240)) return ImportResult.INVALID;
        SharedPreferences.Editor ed = prefs.edit().remove(PipConstants.KEY_EDGE_TENTHS)
                .remove(PipConstants.KEY_EDGE_BPS);
        if (relative) ed.putInt(PipConstants.KEY_EDGE_BPS, value);
        else {
            ed.putInt(PipConstants.KEY_EDGE_MARGIN_DP, Math.round(value / 10f));
            if (value % 10 != 0) ed.putInt(PipConstants.KEY_EDGE_TENTHS, value);
        }
        return commit(ed, PipConstants.KEY_EDGE_MARGIN_DP);
    }

    public ImportResult putInt(String key, int value) {
        return commit(prefs.edit().putInt(key, value), key);
    }

    private ImportResult commit(SharedPreferences.Editor editor, String key) {
        synchronized (prefs) {
            return commitLocked(editor, key);
        }
    }

    private ImportResult commitLocked(SharedPreferences.Editor editor, String key) {
        Map<String, ?> previous = prefs.getAll();
        boolean success;
        try {
            success = editor.commit();
        } catch (RuntimeException failure) {
            success = false;
        }
        if (!success) {
            if (!previous.equals(prefs.getAll()) && !replace(previous)) return ImportResult.RESTORE_FAILED;
            return ImportResult.WRITE_FAILED;
        }
        if (PipConstants.KEY_APPEARANCE.equals(key)) return ImportResult.SAVED;
        return dispatchConfigChangedBroadcast(key) && worldReadable ? ImportResult.SAVED : ImportResult.SYNC_FAILED;
    }

    private boolean dispatchConfigChangedBroadcast(String changedKey) {
        try {
            Intent change = new Intent(PipConstants.ACTION_CONFIG_CHANGED)
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                    .putExtra(PipConstants.EXTRA_CHANGED_KEY, changedKey);
            if (PipConstants.KEY_MENU_APPEARANCE.equals(changedKey)) change.setPackage(PipConstants.SYSTEMUI_PACKAGE);
            ConfigSignals.send(appContext, change);
            return true;
        } catch (RuntimeException failure) {
            DiagLogBuffer.record("[Prefs]", "Sync failed: " + failure.getClass().getSimpleName());
            return false;
        }
    }

    /** Show a dormant profile in its editor without applying it to the player. */
    public PipConfig getSavedConfig(String pkg) {
        if (pkg == null) return getGlobalConfig();
        Map<String, Object> saved = new HashMap<>(prefs.getAll());
        saved.put(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), true);
        saved.remove(PipConstants.appKey(pkg, PipConfig.LAYOUT));
        saved.remove(PipConstants.appKey(pkg, PipConfig.PLAYBACK));
        return PipConfig.resolve(new PipConfig.Values(saved, null), pkg);
    }

    public boolean playbackSelected(String pkg) {
        return prefs.getBoolean(PipConstants.appKey(pkg, PipConfig.PLAYBACK), true);
    }

    /** The player sheet submits changed fields only. Switching off never clears a stored value. */
    public ImportResult saveAppOverride(String pkg, boolean enabled, boolean playback, Map<String, Object> changes) {
        if (pkg == null || pkg.isEmpty()) return ImportResult.INVALID;
        SharedPreferences.Editor ed = prefs.edit();
        ed.putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), enabled);
        if (enabled) {
            PipConfig current = getConfigForPackage(pkg);
            boolean geometry = changes.containsKey(PipConstants.SUFFIX_CORNER_DP)
                    || changes.containsKey(PipConstants.SUFFIX_DEFAULT_WIDTH_PCT);
            if (geometry) ed.remove(PipConstants.appKey(pkg, PipConfig.LAYOUT));
            else if (!current.hasLayoutOverride && !hasPortraitLayout(pkg))
                ed.putBoolean(PipConstants.appKey(pkg, PipConfig.LAYOUT), false);
            if (playback) ed.remove(PipConstants.appKey(pkg, PipConfig.PLAYBACK));
            else if (geometry || current.hasLayoutOverride || hasSavedLayout(pkg))
                ed.putBoolean(PipConstants.appKey(pkg, PipConfig.PLAYBACK), false);
            else return ImportResult.INVALID;
            for (Map.Entry<String, Object> change : changes.entrySet()) {
                String suffix = change.getKey();
                if (playback || PipConstants.SUFFIX_CORNER_DP.equals(suffix) || PipConstants.SUFFIX_DEFAULT_WIDTH_PCT.equals(suffix))
                    put(ed, PipConstants.appKey(pkg, suffix), change.getValue());
            }
        }
        return commit(ed, PipConstants.appKey(pkg, ":app_override"));
    }

    public boolean hasSavedProfile(String pkg) {
        String prefix = PipConstants.PREFIX_APP + pkg + ":";
        for (String key : prefs.getAll().keySet()) if (key.startsWith(prefix)) return true;
        return false;
    }

    private boolean hasSavedLayout(String pkg) {
        return prefs.contains(PipLayout.landscapeKey(pkg, PipLayout.SIZE)) || hasPortraitLayout(pkg);
    }

    private boolean hasPortraitLayout(String pkg) {
        for (int i = PipLayout.SIZE; i <= PipLayout.THICKNESS; i++)
            if (i != PipLayout.MAX && prefs.contains(PipLayout.key(pkg, i))) return true;
        return false;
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

    public ImportResult clearAppOverride(String pkg) {
        if (pkg == null || pkg.isEmpty()) return ImportResult.INVALID;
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
        return commit(ed, PipConstants.appKey(pkg, ":app_override"));
    }

    public ImportResult repairPermissionsAndResync(Context ctx) {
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
                .putInt(PipConstants.KEY_IOS_RENDER_MODE, g.iosRenderMode);
        ImportResult result = commit(ed, "diag_resync");
        DiagLogBuffer.record("[Prefs]", "Repair & resync config " + result + " (" + note + ")");
        return result;
    }

    public static final class BackupTooLarge extends IOException {}

    /** The same byte budget applies to file input, in-memory import and export. */
    public static String readDocument(InputStream input) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > MAX_BACKUP_BYTES - data.size()) throw new BackupTooLarge();
            data.write(buffer, 0, count);
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
    }

    public String exportDocument() throws IOException {
        try {
            Map<String, Object> entries = PipBackup.exportable(prefs.getAll());
            if (entries.size() > PipBackup.MAX_ENTRIES) throw new BackupTooLarge();
            JSONObject root = new JSONObject();
            root.put("schema", PipBackup.SCHEMA);
            root.put("versionCode", PipConstants.MODULE_VERSION_CODE);
            root.put("versionName", PipConstants.MODULE_VERSION_NAME);
            root.put("highlightLoop", motion(appContext).getBoolean(LOOP_KEY, true));
            root.put("entries", new JSONObject(entries));
            String json = root.toString(2);
            if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES) throw new BackupTooLarge();
            if (previewImport(json) == null) throw new IOException("Invalid export");
            return json;
        } catch (org.json.JSONException | RuntimeException invalid) {
            throw new IOException(invalid);
        }
    }

    public String exportToJsonString() {
        try { return exportDocument(); }
        catch (IOException failure) { return null; }
    }

    public enum ImportResult {
        INVALID, CHANGED, WRITE_FAILED, RESTORE_FAILED, SAVED, SYNC_FAILED;
        public boolean saved() { return this == SAVED || this == SYNC_FAILED; }
    }

    private static void put(SharedPreferences.Editor editor, String key, Object value) {
        if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
        else if (value instanceof Integer) editor.putInt(key, (Integer) value);
        else if (value instanceof String) editor.putString(key, (String) value);
        else throw new IllegalArgumentException(key);
    }

    private boolean replace(Map<String, ?> values) {
        try {
            SharedPreferences.Editor editor = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : values.entrySet()) {
                put(editor, entry.getKey(), entry.getValue());
            }
            return editor.commit();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    public static final class ImportPreview {
        public final boolean complete;
        public final int supplied, changed, removed;
        private final Map<String, ?> previous;
        private final Map<String, Object> values;

        private final boolean previousLoop;
        private final Boolean loop;

        public boolean changesLoop() { return loop != null && loop != previousLoop; }

        ImportPreview(Map<String, ?> previous, Map<String, Object> values, int supplied, boolean complete,
                boolean previousLoop, Boolean loop) {
            this.previousLoop = previousLoop;
            this.loop = loop;
            this.previous = previous;
            this.values = values;
            this.complete = complete;
            this.supplied = supplied;
            int count = 0, drops = 0;
            for (String key : values.keySet()) if (!values.get(key).equals(previous.get(key))) count++;
            for (String key : previous.keySet()) if (!values.containsKey(key)) drops++;
            changed = count;
            removed = drops;
        }
    }

    public ImportPreview previewImport(String rawJson) {
        if (rawJson == null || rawJson.length() > MAX_BACKUP_BYTES
                || rawJson.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES) return null;
        try {
            return PipBackup.parse(rawJson, new HashMap<>(prefs.getAll()), motion(appContext).getBoolean(LOOP_KEY, true));
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    public ImportResult importBackup(String rawJson) {
        return restore(previewImport(rawJson));
    }

    public ImportResult restore(ImportPreview preview) {
        return restore(preview, true);
    }

    public ImportResult restore(ImportPreview preview, boolean includeMotion) {
        if (preview == null) return ImportResult.INVALID;
        synchronized (prefs) {
            SharedPreferences options = motion(appContext);
            boolean change = includeMotion && preview.changesLoop();
            if (!preview.previous.equals(prefs.getAll())
                    || (change && preview.previousLoop != options.getBoolean(LOOP_KEY, true))) return ImportResult.CHANGED;
            SharedPreferences.Editor edit = prefs.edit().clear();
            preview.values.forEach((key, value) -> put(edit, key, value));
            // Commit the private preference first. A failed main write must not signal hooks.
            Boolean old = change && options.contains(LOOP_KEY) ? preview.previousLoop : null;
            ImportResult result = change && !writeLoop(options, preview.loop)
                    ? ImportResult.WRITE_FAILED : commitLocked(edit, "diag_resync");
            if (!result.saved() && change && !writeLoop(options, old)) return ImportResult.RESTORE_FAILED;
            DiagLogBuffer.record("[Prefs]", "Import " + result + " (" + preview.supplied + " keys)");
            return result;
        }
    }

    private static boolean writeLoop(SharedPreferences options, Boolean value) {
        try {
            SharedPreferences.Editor edit = options.edit();
            return (value == null ? edit.remove(LOOP_KEY) : edit.putBoolean(LOOP_KEY, value)).commit();
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
