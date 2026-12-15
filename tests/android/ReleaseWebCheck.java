package com.local.colorpip.ui;

import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ReleaseWebCheck {
    private static final String ROOT = "https://github.com/CodaD276/ColorPiP/releases";
    private static final String TAG = "v1.10.1";
    private static final String PAGE = ROOT + "/tag/" + TAG;
    private static final String APK = ROOT + "/download/v1.10.1/ColorPiP-v1.10.1.apk";
    private static final String STORAGE =
            "https://release-assets.githubusercontent.com/github-production-release-asset/1492335037/";
    private static final String FEED = "<feed xmlns='http://www.w3.org/2005/Atom'>";
    private static final String NOTES = "&lt;h2&gt;简体中文&lt;/h2&gt;\n&lt;p&gt;修复&lt;b&gt;小窗&lt;/b&gt;。&lt;/p&gt;"
            + "&lt;h2&gt;English&lt;/h2&gt;\n&lt;p&gt;Fix PiP &amp;amp; updates.&lt;/p&gt;";

    private static String entry(String page, String notes) {
        return "<entry><link type='text/html' rel='alternate' href='" + page + "'/>"
                + "<content type='html'>" + notes + "</content></entry>";
    }

    private static class Site implements ReleaseHttp {
        String latest = PAGE, asset = STORAGE + "asset-id?sig=temporary";
        String feed = FEED + entry(ROOT + "/tag/v2.0.0-rc.1", NOTES.replace("Fix", "Preview"))
                + entry(PAGE, NOTES) + "</feed>";
        int assets;

        @Override public String head(String url) throws IOException {
            if (url.equals(ROOT + "/latest")) return latest;
            assertEquals(APK, url);
            assets++;
            if (asset == null) throw new IOException("Not found");
            return asset;
        }

        @Override public String get(String url) throws IOException {
            assertEquals(ROOT + ".atom", url);
            if (feed == null) throw new IOException("Network unavailable");
            return feed;
        }
    }

    @Test public void onlyOfficialStableRedirectsSelectVersion() throws Exception {
        Site site = new Site();
        assertEquals(TAG, ReleaseWeb.latest(site));
        for (String bad : new String[]{null, "", PAGE + "-rc.1", PAGE + "?key=value", PAGE + "#fragment",
                PAGE + "/../v1.2.3", PAGE.replace("CodaD276", "someone"), PAGE.replace("https:", "http:"),
                PAGE.replace("github.com", "github.com.evil.invalid"), ROOT + "/tag/v01.2.3"}) {
            site.latest = bad;
            try {
                ReleaseWeb.latest(site);
                fail("Accepted an invalid redirect");
            } catch (JSONException expected) {}
        }
    }

    @Test public void exactEntryBilingualSummaryAndPermanentDownload() throws Exception {
        Site site = new Site();
        GitHubRelease info = ReleaseWeb.read(site, TAG, false, "1.10.0");
        assertEquals("Fix PiP & updates.", info.summary);
        assertEquals("1.10.1", info.version);
        assertEquals(PAGE, info.page);
        assertEquals(APK, info.download);
        assertEquals(1, site.assets);
        site.asset = STORAGE + "different-id";
        info = ReleaseWeb.read(site, TAG, true, "1.10.1-rc.1");
        assertEquals("修复小窗。", info.summary);
        assertEquals(APK, info.download);
    }

    @Test public void summaryKeepsIssueReferencesAndAgreesAcrossApiAndFeedLists() throws Exception {
        Site site = new Site();
        for (String list : new String[]{"ul", "ol"}) {
            String body = "<![CDATA[<h2>English</h2><" + list + ">\n<li>#42 <b>Fix PiP</b></li>"
                    + "<li>Details</li></" + list + "><h2>中文</h2><p>中文说明</p>]]>";
            site.feed = FEED + entry(PAGE, body).replace("<content ", "<link href='https://example.invalid/'/><content ")
                    + "</feed>";
            assertEquals("#42 Fix PiP", ReleaseWeb.read(site, TAG, false, "1.10.1").summary);
            assertEquals("中文说明", ReleaseWeb.read(site, TAG, true, "1.10.1").summary);
        }
        for (String prefix : new String[]{"- ", "* ", "1. ", ""}) {
            GitHubRelease r = new GitHubRelease(TAG, "1.10.1", "## English\n" + prefix
                    + "#42 **Fix PiP**\n- Details\n## 中文\n中文说明", false, false);
            assertEquals("#42 Fix PiP", r.summary);
        }
    }

    @Test public void noAssetRequestForInstalledOrEarlierRelease() throws Exception {
        Site site = new Site();
        for (String local : new String[]{"1.10.1", "1.10.2-rc.2"}) {
            GitHubRelease info = ReleaseWeb.read(site, TAG, true, local);
            assertNull(info.download);
            assertEquals("修复小窗。", info.summary);
        }
        assertEquals(0, site.assets);
    }

    @Test public void badOrMissingAssetKeepsPage() throws Exception {
        Site site = new Site();
        for (String bad : new String[]{null, STORAGE, STORAGE + "../other", STORAGE + "%2Fother",
                STORAGE.replace("1492335037", "123") + "asset",
                STORAGE.replace("https:", "http:") + "asset",
                STORAGE.replace(".com/", ".com@evil.invalid/") + "asset"}) {
            site.asset = bad;
            GitHubRelease info = ReleaseWeb.read(site, TAG, true, "1.9.2");
            assertNull(info.download);
            assertEquals(PAGE, info.page);
        }
    }

    @Test public void staleUnsafeAndMalformedFeedsCannotChangeRelease() throws Exception {
        Site site = new Site();
        for (String bad : new String[]{null, "Not XML", FEED + "<entry><broken",
                FEED + entry(PAGE + "0", NOTES) + "</feed>",
                FEED + entry(PAGE, "").replace("rel='alternate'", "rel='self'")
                        + entry(PAGE + "-beta", NOTES) + "</feed>",
                "<!DOCTYPE feed [<!ENTITY x SYSTEM 'https://example.invalid/never'>]>" + site.feed}) {
            site.feed = bad;
            GitHubRelease info = ReleaseWeb.read(site, TAG, false, "1.9.2");
            assertEquals("", info.summary);
            assertEquals(PAGE, info.page);
            assertEquals(APK, info.download);
        }
    }
}
