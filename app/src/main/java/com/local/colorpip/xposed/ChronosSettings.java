package com.local.colorpip.xposed;

import org.json.JSONException;
import org.json.JSONObject;

/** Separate reversible layout changes from a player's own track, visibility and cue state. */
final class ChronosSettings {
    static final String[] BOTTOM_FILTERS = {"blockBottom","block_bottom","blockBottomArea","block_bottom_area"};
    static final String[] MARGINS = {"bottom_margin","bottomMargin","fixed_bottom_margin","fixedBottomMargin"};
    static final String[] OCCUPANCY = {"screenOccupancy","screen_occupancy"};
    static final String[] SUBTITLES = {"subtitle_config","subtitleConfig"};
    private static final String[] FLAGS = {"switchState","switch_state","enabled","enable","visible"};

    final ChronosFrame tracks, filters, subtitles, story;
    final Boolean enabled;
    final double scale;

    static ChronosSettings read(ChronosFrame frame) {
        try {
            JSONObject event = new JSONObject(frame.json);
            String method = event.optString("method");
            JSONObject args = event.optJSONObject("args");
            if (args == null) return null;
            boolean dm = "OnDanmakuConfigChanged".equals(method);
            boolean visibility = method.contains("DanmakuVisible")
                    || args.has("switchState") || args.has("switch_state");
            boolean occupancy = args.has("screenOccupancy") || args.has("screen_occupancy");
            if (!dm && !visibility && !occupancy && !method.contains("Subtitle")
                    && !args.has("subtitle_config") && !args.has("subtitleConfig")
                    && !has(args, BOTTOM_FILTERS)) return null;
            return new ChronosSettings(frame, event, args, dm, occupancy, visibility);
        } catch (JSONException malformed) {
            return null;
        }
    }

    private ChronosSettings(ChronosFrame frame, JSONObject event, JSONObject args, boolean dm,
                            boolean occupancy, boolean visibility) throws JSONException {
        // The renderer sends partial updates. Replaying a captured subtitle_config
        // wholesale would restore a stale language, track or disabled flag on resize.
        enabled = dm || occupancy || visibility ? flag(args) : null;
        scale = (dm || occupancy) ? args.optDouble("scale", -1) : -1;
        JSONObject area = new JSONObject(args, OCCUPANCY);
        if (scale > .05 && scale < 6) area.put("scale", scale);
        tracks = packet(frame, event, area);
        filters = packet(frame, event, new JSONObject(args, BOTTOM_FILTERS));
        JSONObject sub = new JSONObject(args, MARGINS);
        for (String key : SUBTITLES) {
            JSONObject original = args.optJSONObject(key);
            if (original != null) sub.put(key, new JSONObject(original, MARGINS));
        }
        subtitles = packet(frame, event, sub);
        story = dm && args.optJSONObject("visible_rect") != null
                ? packet(frame, event, new JSONObject().put("visible_rect", args.get("visible_rect"))) : null;
    }

    private static Boolean flag(JSONObject args) {
        for (String key : FLAGS) {
            Object value = args.opt(key);
            if (value instanceof Boolean) return (Boolean) value;
        }
        return null;
    }

    private static boolean has(JSONObject args, String[] keys) {
        for (String key : keys) if (args.has(key)) return true;
        return false;
    }

    private static ChronosFrame packet(ChronosFrame base, JSONObject event, JSONObject args) throws JSONException {
        if (args.length() == 0) return null;
        String json = event.put("args", args).toString();
        return new ChronosFrame(base.framed, base.headerByte, base.jsonPrefix, json, base.jsonTrailer, base.suffix);
    }
}
