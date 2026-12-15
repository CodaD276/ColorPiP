package com.local.colorpip.ui;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads public stable releases only. Links are constructed locally from a checked tag. */
final class GitHubRelease {
    static final String AUTHOR = "CodaD276";
    private static final String REPO = AUTHOR + "/ColorPiP";
    static final String PROJECT = "github.com/" + REPO;
    static final String RELEASES = "https://" + PROJECT + "/releases";
    static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final Pattern TAG = Pattern.compile("v(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");

    final String version, page, download, summary;
    final int comparedToInstalled;

    GitHubRelease(JSONObject release, String installed, boolean chinese) throws JSONException {
        this(stableTag(release), installed, release.optString("body", ""), chinese,
                uploaded(release.optJSONArray("assets"), release.getString("tag_name")));
    }

    GitHubRelease(String tag, String installed, String body, boolean chinese, boolean apkPresent)
            throws JSONException {
        comparedToInstalled = compare(tag, installed);
        version = tag.substring(1);
        page = RELEASES + "/tag/" + tag;
        summary = summary(body, chinese);
        download = comparedToInstalled > 0 && apkPresent ? apk(tag) : null;
    }

    private static String stableTag(JSONObject release) throws JSONException {
        String tag = release.getString("tag_name");
        if (!Boolean.FALSE.equals(release.opt("draft")) || !Boolean.FALSE.equals(release.opt("prerelease"))
                || !(RELEASES + "/tag/" + tag).equals(release.opt("html_url"))) {
            throw new JSONException("Invalid release");
        }
        return tag;
    }

    static String apk(String tag) {
        return RELEASES + "/download/" + tag + "/ColorPiP-" + tag + ".apk";
    }

    private static boolean uploaded(JSONArray assets, String tag) {
        String file = "ColorPiP-" + tag + ".apk";
        if (assets == null) return false;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset != null && file.equals(asset.opt("name"))) {
                return apk(tag).equals(asset.opt("browser_download_url"))
                        && "uploaded".equals(asset.opt("state")) && asset.optLong("size") > 0;
            }
        }
        return false;
    }

    // Compare numeric components without integer overflow. A final release supersedes its RC.
    static int compare(String tag, String installed) throws JSONException {
        Matcher remote = TAG.matcher(tag);
        String version = installed.split("\\+", 2)[0];
        int dash = version.indexOf('-');
        Matcher local = TAG.matcher("v" + (dash < 0 ? version : version.substring(0, dash)));
        if (tag.length() > 40 || !remote.matches() || !local.matches()) throw new JSONException("Invalid version");
        for (int i = 1; i <= 3; i++) {
            String a = remote.group(i), b = local.group(i);
            int order = a.length() == b.length() ? a.compareTo(b) : Integer.compare(a.length(), b.length());
            if (order != 0) return order;
        }
        return dash < 0 ? 0 : 1;
    }

    private static final Pattern HEADING = Pattern.compile("^#{1,6}(?:\\s|$)");
    private static final Pattern FIRST_ITEM = Pattern.compile("^(?:[-+*]|[0-9]{1,9}[.)])\\s+");

    // ColorPiP notes put a short introduction directly below each language heading.
    private static String summary(String body, boolean chinese) {
        boolean inside = false;
        for (String line : body.split("\n")) {
            line = line.trim();
            if (line.startsWith("## ")) {
                if (inside) break;
                inside = chinese ? line.equals("## 简体中文") || line.equals("## 中文")
                        : line.equalsIgnoreCase("## English");
            } else if (inside && !line.isEmpty() && !HEADING.matcher(line).find()) {
                String text = FIRST_ITEM.matcher(line).replaceFirst("").replace("**", "").replace("\u0060", "");
                return text.codePointCount(0, text.length()) <= 240 ? text
                        : text.substring(0, text.offsetByCodePoints(0, 240)) + "…";
            }
        }
        return "";
    }
}
