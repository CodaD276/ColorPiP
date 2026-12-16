package com.local.colorpip.core;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.local.colorpip.core.PipConstants.*;

/** Parse and resolve a complete candidate before opening a preference editor. */
final class PipBackup {
    static final int MAX_ENTRIES = 32768;
    static final String SCHEMA = "colorpip_backup_v1";
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+|android");

    private PipBackup() {}

    static void migrate(Map<String, Object> values) {
        values.putIfAbsent(KEY_APPEARANCE, APPEARANCE_SYSTEM);
        values.putIfAbsent(KEY_MENU_APPEARANCE, values.get(KEY_APPEARANCE));
        values.putIfAbsent(KEY_CLOSE_ON_COMPLETION, false);
        migrateOptics(values);
    }

    private static void migrateOptics(Map<String, Object> values) {
        Boolean hdr = (Boolean) values.remove(KEY_HDR_REFRACTION);
        Boolean dolby = (Boolean) values.remove(KEY_DOLBY_REFRACTION);
        if (hdr != null || dolby != null) {
            values.putIfAbsent(KEY_VIDEO_REFRACTION, Boolean.TRUE.equals(hdr) || Boolean.TRUE.equals(dolby));
        }
    }

    private static int integer(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER) throw new IllegalArgumentException();
        return Integer.parseInt(reader.nextString());
    }

    static PrefsStore.ImportPreview parse(String json, Map<String, ?> previous, boolean currentLoop) throws IOException {
        Map<String, Object> values = new HashMap<>();
        Set<String> fields = new HashSet<>();
        Boolean loop = null;
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String field = reader.nextName();
                if (!fields.add(field)) throw new IllegalArgumentException(field);
                switch (field) {
                    case "schema":
                        if (!SCHEMA.equals(reader.nextString())) throw new IllegalArgumentException(field);
                        break;
                    case "versionCode":
                        int code = integer(reader);
                        if (code < 1 || code > MODULE_VERSION_CODE) throw new IllegalArgumentException(field);
                        break;
                    case "versionName":
                        if (reader.peek() != JsonToken.STRING || reader.nextString().isEmpty())
                            throw new IllegalArgumentException(field);
                        break;
                    case "highlightLoop":
                        loop = reader.nextBoolean();
                        break;
                    case "entries":
                        reader.beginObject();
                        while (reader.hasNext()) {
                            if (values.size() == MAX_ENTRIES) throw new IllegalArgumentException("too many settings");
                            String key = reader.nextName();
                            Object value = reader.peek() == JsonToken.BOOLEAN ? reader.nextBoolean() : integer(reader);
                            if (values.put(key, value) != null) throw new IllegalArgumentException(key);
                        }
                        reader.endObject();
                        break;
                    default:
                        throw new IllegalArgumentException(field);
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException();
        }
        // Early unversioned exports could contain just the old appearance / optics settings.
        if (!fields.contains("schema") && fields.size() != 1) throw new IllegalArgumentException("schema");
        boolean edge = values.containsKey(KEY_EDGE_MARGIN_DP) || values.containsKey(KEY_EDGE_TENTHS)
                || values.containsKey(KEY_EDGE_BPS);
        boolean edgeOnly = edge && values.keySet().stream().allMatch(key -> KEY_EDGE_MARGIN_DP.equals(key)
                || KEY_EDGE_TENTHS.equals(key) || KEY_EDGE_BPS.equals(key));
        if (!edgeOnly && !values.containsKey(KEY_GLOBAL_ENABLED) && !values.containsKey(KEY_APPEARANCE)
                && !values.containsKey(KEY_HDR_REFRACTION) && !values.containsKey(KEY_DOLBY_REFRACTION))
            throw new IllegalArgumentException("missing global settings");

        if (values.size() == 1 && values.containsKey(KEY_GLOBAL_ENABLED))
            throw new IllegalArgumentException("incomplete backup");
        if (!edgeOnly && fields.contains("versionCode") && !values.containsKey(KEY_APPEARANCE)
                && !values.containsKey(KEY_DEFAULT_WIDTH_PCT))
            throw new IllegalArgumentException("missing profile");

        // A legacy appearance-only export is a patch, even if it has a version.
        boolean complete = fields.contains("schema") && values.keySet().containsAll(java.util.Arrays.asList(
                KEY_GLOBAL_ENABLED, KEY_MIN_WIDTH_PCT, KEY_DEFAULT_WIDTH_PCT, KEY_MAX_WIDTH_PCT,
                KEY_CORNER_RADIUS_DP, KEY_MENU_STYLE));
        int supplied = values.size();
        if (complete) migrate(values);
        else {
            migrateOptics(values);
            // An explicit legacy dp change supersedes the previous relative/precise unit.
            previous.forEach((key, value) -> {
                if (!edge || (!KEY_EDGE_TENTHS.equals(key) && !KEY_EDGE_BPS.equals(key)))
                    values.putIfAbsent(key, value);
            });
        }
        validate(values);
        return new PrefsStore.ImportPreview(previous, values, supplied, complete, currentLoop, loop);
    }

    static void validate(Map<String, Object> values) {
        if (values.size() > MAX_ENTRIES || !unknownKeys(values).isEmpty()) throw new IllegalArgumentException("unknown preference");
    }

    // Use the import schema to select exportable fields. Never change live preferences.
    static Map<String, Object> exportable(Map<String, ?> prefs) {
        Map<String, Object> values = new HashMap<>();
        prefs.forEach((key, value) -> {
            if (value instanceof Integer || value instanceof Boolean) values.put(key, value);
        });
        values.keySet().removeAll(unknownKeys(values));
        return values;
    }

    private static Set<String> unknownKeys(Map<String, Object> values) {
        Set<String> packages = new HashSet<>();
        for (String key : values.keySet()) {
            if (!key.startsWith(PREFIX_APP)) continue;
            int colon = key.indexOf(':', PREFIX_APP.length());
            if (colon < 0) continue;
            String pkg = key.substring(PREFIX_APP.length(), colon);
            if (pkg.length() > 255 || !PACKAGE.matcher(pkg).matches()) continue;
            packages.add(pkg);
        }
        Set<String> unchecked = new HashSet<>(values.keySet());
        PipConfig.Values candidate = new PipConfig.Values(values, unchecked);
        candidate.number(KEY_APPEARANCE, 0, 0, APPEARANCE_DARK);
        candidate.number(KEY_MENU_APPEARANCE, 0, 0, APPEARANCE_DARK);
        candidate.number("sandbox_scrub_haptic", 0, 0, 2);
        PipConfig.resolve(candidate, null);
        for (String pkg : packages) PipConfig.resolve(candidate, pkg);
        return unchecked;
    }
}
