package com.local.colorpip.xposed;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Keep the player's framing and opaque suffix intact when rewriting JSON. */
final class ChronosFrame {
    final boolean framed;
    final byte headerByte;
    final String jsonPrefix;
    final String json;
    final String jsonTrailer;
    final byte[] suffix;

    ChronosFrame(boolean framed, byte headerByte, String jsonPrefix,
                 String json, String jsonTrailer, byte[] suffix) {
        this.framed = framed;
        this.headerByte = headerByte;
        this.jsonPrefix = (jsonPrefix != null) ? jsonPrefix : "";
        this.json = json;
        this.jsonTrailer = (jsonTrailer != null) ? jsonTrailer : "";
        this.suffix = suffix;
    }

    static ChronosFrame parse(byte[] raw) {
        if (raw == null || raw.length < 2 || raw.length > 65536) {
            return null;
        }
        if (raw[0] == '{') {
            return new ChronosFrame(
                    false, (byte) 0, "", new String(raw, StandardCharsets.UTF_8), "", null);
        }
        if (raw.length >= 7 && (raw[0] == 0 || raw[0] == 1)) {
            int len = ((raw[1] & 0xff) << 24)
                    | ((raw[2] & 0xff) << 16)
                    | ((raw[3] & 0xff) << 8)
                    | (raw[4] & 0xff);
            if (len >= 2 && len <= raw.length - 5) {
                String payload = new String(raw, 5, len, StandardCharsets.UTF_8);
                int js = payload.indexOf('{');
                int je = payload.lastIndexOf('}');
                if (js >= 0 && je > js) {
                    String prefix = payload.substring(0, js);
                    String json = payload.substring(js, je + 1);
                    String trailer = payload.substring(je + 1);
                    byte[] suffix = (5 + len < raw.length)
                            ? Arrays.copyOfRange(raw, 5 + len, raw.length)
                            : null;
                    return new ChronosFrame(true, raw[0], prefix, json, trailer, suffix);
                }
            }
        }
        return null;
    }

    static byte[] encode(ChronosFrame frame, String newJson) {
        if (newJson == null) {
            return null;
        }
        String combined = (frame != null)
                ? (frame.jsonPrefix + newJson + frame.jsonTrailer)
                : newJson;
        byte[] jb = combined.getBytes(StandardCharsets.UTF_8);
        if (frame == null || !frame.framed) {
            return jb;
        }
        int suffixLen = (frame.suffix != null) ? frame.suffix.length : 0;
        byte[] out = new byte[5 + jb.length + suffixLen];
        out[0] = frame.headerByte;
        out[1] = (byte) ((jb.length >>> 24) & 0xff);
        out[2] = (byte) ((jb.length >>> 16) & 0xff);
        out[3] = (byte) ((jb.length >>> 8) & 0xff);
        out[4] = (byte) (jb.length & 0xff);
        System.arraycopy(jb, 0, out, 5, jb.length);
        if (suffixLen > 0) {
            System.arraycopy(frame.suffix, 0, out, 5 + jb.length, suffixLen);
        }
        return out;
    }
}
