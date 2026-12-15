package com.local.colorpip.ui;

import android.util.Xml;

import org.json.JSONException;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.StringReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The official latest redirect selects the version. The feed can contain prereleases. */
final class ReleaseWeb {
    private static final String PAGE = GitHubRelease.RELEASES + "/tag/";
    private static final String ATOM = "http://www.w3.org/2005/Atom";
    private static final Pattern INTRO = Pattern.compile(
            "<h2>\\s*(简体中文|中文|English)\\s*</h2>\\s*(?:<p>|<[uo]l>\\s*(<li>))",
            Pattern.CASE_INSENSITIVE);
    // GitHub release storage path for CodaD276/ColorPiP. Fail closed if the layout changes.
    private static final Pattern ASSET = Pattern.compile(
            "https://release-assets\\.githubusercontent\\.com/github-production-release-asset/1492335037/"
            + "[a-zA-Z0-9_-][a-zA-Z0-9._~-]*(?:\\?[^\\s#]*)?");

    private ReleaseWeb() {}

    static String latest(ReleaseHttp http) throws IOException, JSONException {
        String location = http.head(GitHubRelease.RELEASES + "/latest");
        if (location == null || !location.startsWith(PAGE)) throw new JSONException("Invalid release redirect");
        String tag = location.substring(PAGE.length());
        GitHubRelease.compare(tag, "0.0.0");
        return tag;
    }

    static GitHubRelease read(ReleaseHttp http, String tag, boolean chinese, String installed)
            throws IOException, JSONException {
        boolean newer = GitHubRelease.compare(tag, installed) > 0;
        boolean present = false;
        if (newer) {
            try {
                String location = http.head(GitHubRelease.apk(tag));
                // Only the permanent GitHub URL will be offered to the browser.
                present = location != null && ASSET.matcher(location).matches();
            } catch (IOException unavailable) {
                // Keep the release page even if GitHub has not finished publishing assets.
            }
        }
        String body = "";
        if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
        try {
            body = introduction(http.get(GitHubRelease.RELEASES + ".atom"), PAGE + tag, chinese);
        } catch (IOException | JSONException | XmlPullParserException unavailable) {
            // The optional summary must never invalidate a verified latest tag.
        }
        return new GitHubRelease(tag, installed, body, chinese, present);
    }

    private static String introduction(String feed, String page, boolean chinese)
            throws XmlPullParserException, IOException {
        if (feed == null || feed.contains("<!DOCTYPE")) return "";
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        parser.setInput(new StringReader(feed));
        boolean entry = false, matched = false;
        String html = "";
        for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (!ATOM.equals(parser.getNamespace())) continue;
            String name = parser.getName();
            int depth = parser.getDepth();
            if (depth == 2 && "entry".equals(name)) {
                entry = event == XmlPullParser.START_TAG;
                if (!entry && matched) return plainText(html, chinese);
                matched = false;
                html = "";
            } else if (entry && depth == 3 && event == XmlPullParser.START_TAG) {
                if ("link".equals(name)) {
                    String rel = parser.getAttributeValue(null, "rel");
                    if (rel == null || "alternate".equals(rel)) {
                        matched |= page.equals(parser.getAttributeValue(null, "href"));
                    }
                } else if ("content".equals(name) && "html".equals(parser.getAttributeValue(null, "type"))) {
                    html = parser.nextText();
                }
            }
        }
        return "";
    }

    // Extract the opening paragraph or first list item. Never render HTML, load images or follow feed links.
    private static String plainText(String html, boolean chinese) {
        Matcher heading = INTRO.matcher(html);
        while (heading.find()) {
            String language = heading.group(1);
            boolean isChinese = !"English".equalsIgnoreCase(language);
            if (isChinese != chinese) continue;
            int start = heading.end();
            int end = html.indexOf(heading.group(2) == null ? "</p>" : "</li>", start);
            if (end < 0 || end - start > 4096) return "";
            String text = html.substring(start, end).replaceAll("<[^>]*>", "")
                    .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<")
                    .replace("&gt;", ">").replace("&amp;", "&").replaceAll("\\s+", " ").trim();
            return "## " + language + "\n" + text;
        }
        return "";
    }
}
