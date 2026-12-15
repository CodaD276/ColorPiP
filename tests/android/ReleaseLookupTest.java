package com.local.colorpip.ui;

import com.local.colorpip.ui.ReleaseLookup.Result;
import com.local.colorpip.ui.ReleaseLookup.Source;

import android.os.SystemClock;

import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.local.colorpip.ui.ReleaseLookup.Route.*;
import static com.local.colorpip.ui.UpdateSheetCheck.fixture;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ReleaseLookupTest {
    private static final String TAG = "v1.10.2";
    private static final String PAGE = GitHubRelease.RELEASES + "/tag/" + TAG;
    private static final String APK = GitHubRelease.apk(TAG);
    private static final String CN = "h=www.cloudflare.com\r\nloc=CN\r\ntls=TLSv1.3\r\n";
    private final ReleaseLookup check = new ReleaseLookup("1.10.1");
    private final Network http = new Network();

    @Before public void releases() throws Exception {
        http.api = http.proxy = fixture(TAG);
    }

    private static class Network implements ReleaseHttp {
        private final List<String> calls = new ArrayList<>();
        Object region = CN, api, proxy, latest = PAGE;
        Object asset = "https://release-assets.githubusercontent.com/github-production-release-asset/1492335037/apk";

        private String reply(String name, Object response) throws IOException {
            calls.add(name);
            if (response instanceof IOException) throw (IOException) response;
            return response.toString();
        }

        @Override public String get(String url) throws IOException {
            if (REGION.equals(url)) return reply("region", region);
            if (GitHubRelease.API.equals(url)) return reply("api", api);
            if ((ReleaseLookup.PROXY + GitHubRelease.API).equals(url)) return reply("proxy", proxy);
            if ((GitHubRelease.RELEASES + ".atom").equals(url)) return reply("feed", "<feed xmlns='http://www.w3.org/2005/Atom'><entry>"
                    + "<link href='" + PAGE + "'/><content type='html'>&lt;h2&gt;English&lt;/h2&gt;"
                    + "&lt;p&gt;Fix PiP.&lt;/p&gt;</content></entry></feed>");
            throw new AssertionError(url);
        }

        @Override public String head(String url) throws IOException {
            if ((GitHubRelease.RELEASES + "/latest").equals(url)) return reply("latest", latest);
            assertEquals(APK, url);
            return reply("apk", asset);
        }

        void expect(String... order) {
            assertEquals(Arrays.asList(order), calls);
            calls.clear();
        }
    }

    @Test public void mainlandUsesVerifiedMirrorAndOnlyPrefixesTheDownload() throws Exception {
        Result r = check.begin(http, AUTO).fetch(false);
        assertEquals(Source.MIRROR, r.source);
        assertEquals(PAGE, r.release.page);
        assertEquals(APK, r.release.download);
        assertEquals("https://gh-proxy.com/" + APK, r.download());
        assertEquals("Fix PiP.", r.release.summary);
        http.expect("region", "proxy", "latest", "apk", "feed");
    }

    @Test public void unknownAndNonMainlandUseOfficialEvenInChinese() throws Exception {
        for (Object region : new Object[]{"loc=US", "loc=HK", "otherloc=CN", "loc=CNx", "", new IOException()}) {
            http.region = region;
            Result r = new ReleaseLookup("1.10.1").begin(http, AUTO).fetch(true);
            assertEquals(Source.API, r.source);
            assertEquals(APK, r.download());
            http.expect("region", "api");
        }
    }

    @Test public void autoCacheRequiresSameLanguageAndManualChecksBypassIt() throws Exception {
        assertFalse(check.begin(http, AUTO).fetch(true).cached);
        assertTrue(check.begin(http, AUTO).fetch(true).cached);
        http.expect("region", "proxy", "latest", "apk", "feed");
        assertEquals("Fix PiP.", check.begin(http, AUTO).fetch(false).release.summary);
        http.expect("region", "proxy", "latest", "apk", "feed");
        http.region = "loc=DE";
        assertTrue(check.begin(http, AUTO).fetch(false).cached);
        http.expect();
        assertFalse(check.begin(http, GITHUB).fetch(false).cached);
        assertEquals(Source.MIRROR, check.begin(http, MIRROR).fetch(false).source);
        http.expect("api", "proxy", "latest", "apk", "feed");
        assertEquals(Source.API, check.begin(http, AUTO).fetch(false).source);
        http.expect("region", "api");
    }

    @Test public void verifiedFallbackIsReusableUntilExpiryEvenIfTheMirrorIsStale() throws Exception {
        http.proxy = fixture("v1.10.1");
        Result first = check.begin(http, AUTO).fetch(true);
        assertEquals(Source.WEB, first.source);
        http.expect("region", "proxy", "latest", "apk", "feed");
        Result second = check.begin(http, AUTO).fetch(true);
        assertTrue(second.cached);
        assertEquals(first.release.version, second.release.version);
        http.expect();
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(120_001));
        assertFalse(check.begin(http, AUTO).fetch(true).cached);
        http.expect("region", "proxy", "latest", "apk", "feed");
    }

    @Test public void interruptedRegionDoesNotFallbackButSocketTimeoutStillCan() throws Exception {
        http.region = new InterruptedIOException("interrupt bit already cleared");
        try {
            check.begin(http, AUTO).fetch(false);
            fail();
        } catch (CancellationException expected) {}
        http.expect("region");
        http.region = new SocketTimeoutException();
        assertEquals(Source.API, check.begin(http, AUTO).fetch(false).source);
        http.expect("region", "api");
    }

    @Test public void lateResultsCannotReplaceNewCacheOrApplyAnOldRateLimit() throws Exception {
        for (boolean limited : new boolean[]{false, true}) {
            Network old = new Network() {
                @Override public String get(String url) throws IOException {
                    if (!GitHubRelease.API.equals(url)) return super.get(url);
                    try {
                        assertEquals(Source.API, check.begin(http, AUTO).fetch(limited).source);
                    } catch (org.json.JSONException bad) {
                        throw new AssertionError(bad);
                    }
                    if (limited) throw new ReleaseHttp.Limited(SystemClock.elapsedRealtime() + 120_000);
                    return super.get(url);
                }
            };
            http.region = "loc=US";
            old.api = fixture("v1.10.1");
            try {
                check.begin(old, GITHUB).fetch(limited);
                fail();
            } catch (CancellationException expected) {}
            Result newest = check.begin(http, AUTO).fetch(limited);
            assertTrue(newest.cached);
            assertEquals("1.10.2", newest.release.version);
            assertEquals(Source.API, check.begin(http, GITHUB).fetch(limited).source);
            http.expect("region", "api", "api");
        }
    }

    @Test public void denialUsesOfficialWebWithoutBlockingNextManualApiCheck() throws Exception {
        http.api = new ReleaseHttp.Denied();
        Result r = check.begin(http, GITHUB).fetch(true);
        assertEquals(Source.WEB, r.source);
        assertEquals(0, r.retryElapsed);
        assertEquals(APK, r.download());
        http.api = fixture(TAG);
        assertEquals(Source.API, check.begin(http, GITHUB).fetch(true).source);
        http.expect("api", "latest", "apk", "feed", "api");
    }

    @Test public void rateLimitSkipsOnlyTheLimitedApiAndRetainsResetTime() throws Exception {
        long until = SystemClock.elapsedRealtime() + 60_000;
        http.api = new ReleaseHttp.Limited(until);
        Result r = check.begin(http, GITHUB).fetch(false);
        assertEquals(Source.WEB, r.source);
        assertEquals(until, r.retryElapsed);
        assertEquals(until, check.begin(http, GITHUB).fetch(false).retryElapsed);
        assertEquals(Source.MIRROR, check.begin(http, MIRROR).fetch(false).source);
        http.expect("api", "latest", "apk", "feed", "latest", "apk", "feed", "proxy", "latest", "apk", "feed");
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(60_001));
        http.api = fixture(TAG);
        assertEquals(Source.API, check.begin(http, GITHUB).fetch(false).source);
        http.expect("api");
    }

    @Test public void officialRedirectOverridesStaleAheadAndIncompleteCopies() throws Exception {
        for (Object copy : new Object[]{fixture("v1.10.0"), fixture("v2.0.0"), fixture(TAG).put("assets", new JSONArray())}) {
            http.proxy = copy;
            Result r = check.begin(http, MIRROR).fetch(false);
            assertEquals(Source.WEB, r.source);
            assertEquals(PAGE, r.release.page);
            assertEquals(APK, r.download());
            http.expect("proxy", "latest", "apk", "feed");
        }
        http.proxy = fixture("v1.10.0");
        http.asset = new IOException();
        assertNull(check.begin(http, MIRROR).fetch(true).download());
    }

    @Test public void unconfirmedMirrorRemainsDistinctAndIsNotCached() throws Exception {
        http.latest = new IOException();
        http.api = new IOException();
        Result record = check.begin(http, AUTO).fetch(true);
        assertEquals(Source.MIRROR_ONLY, record.source);
        assertNull(record.download());
        assertEquals(GitHubRelease.RELEASES + "/latest", record.page());
        http.latest = PAGE;
        assertEquals(Source.MIRROR, check.begin(http, AUTO).fetch(true).source);
        http.expect("region", "proxy", "latest", "api", "region", "proxy", "latest", "apk", "feed");
    }

    @Test public void mainlandCanVerifyViaApiWhenGitHubWebIsUnreachable() throws Exception {
        http.latest = new IOException();
        assertEquals(Source.MIRROR, check.begin(http, AUTO).fetch(false).source);
        http.expect("region", "proxy", "latest", "api");
        http.proxy = fixture("v2.0.0");
        assertEquals(Source.API, check.begin(http, AUTO).fetch(true).source);
        http.expect("region", "proxy", "latest", "api");
    }

    @Test public void mirrorCannotInventAnOfficialAsset() throws Exception {
        http.asset = new IOException();
        Result r = check.begin(http, MIRROR).fetch(false);
        assertNull(r.download());
        assertEquals(Source.WEB, r.source);
    }

    @Test public void invalidRedirectCannotConfirmMirrorAndAutoTriesOfficialApi() throws Exception {
        http.latest = PAGE + "-beta";
        http.proxy = fixture("v2.0.0");
        assertEquals(Source.API, check.begin(http, AUTO).fetch(false).source);
        http.expect("region", "proxy", "latest", "api");
    }

    @Test public void forcedMirrorDoesNotSwitchAndItsCooldownDoesNotBlockGitHub() throws Exception {
        http.proxy = new ReleaseHttp.Limited(0);
        try {
            check.begin(http, MIRROR).fetch(false);
            fail();
        } catch (ReleaseHttp.Limited expected) {}
        assertEquals(Source.API, check.begin(http, AUTO).fetch(false).source);
        http.expect("proxy", "region", "api");
    }

    @Test public void autoFallsBackFromOfficialAndPreservesOfficialFailureIfBothFail() throws Exception {
        http.region = "loc=US";
        http.api = new ReleaseHttp.Denied();
        http.latest = new IOException();
        assertEquals(Source.MIRROR_ONLY, check.begin(http, AUTO).fetch(false).source);
        http.expect("region", "api", "latest", "proxy");
        http.proxy = new IOException();
        for (String region : new String[]{CN, "loc=US"}) {
            http.region = region;
            try {
                check.begin(http, AUTO).fetch(true);
                fail();
            } catch (ReleaseHttp.Denied expected) {
                assertSame(http.api, expected);
            }
        }
    }
}
