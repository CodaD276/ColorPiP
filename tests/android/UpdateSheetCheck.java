package com.local.colorpip.ui;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.local.colorpip.R;
import com.local.colorpip.ui.ReleaseLookup.Request;
import com.local.colorpip.ui.ReleaseLookup.Result;
import com.local.colorpip.ui.ReleaseLookup.Route;
import com.local.colorpip.ui.ReleaseLookup.Source;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w320dp-h720dp-night-xxhdpi")
public class UpdateSheetCheck {
    private static final String PAGE = "https://github.com/CodaD276/ColorPiP/releases";
    private static final String DOWNLOAD = PAGE + "/download/v1.10.2/ColorPiP-v1.10.2.apk";

    static JSONObject fixture(String tag) throws JSONException {
        JSONObject asset = new JSONObject().put("name", "ColorPiP-" + tag + ".apk").put("size", 1800000)
                .put("state", "uploaded").put("browser_download_url", PAGE + "/download/" + tag + "/ColorPiP-" + tag + ".apk");
        return new JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
                .put("html_url", PAGE + "/tag/" + tag).put("assets", new JSONArray().put(asset))
                .put("body", "# ColorPiP\r\n## 简体中文\r\n\r\n修复**小窗**。\r\n### 详情\r\n## English\n\nFix PiP.\n## SHA-256\n0123");
    }

    @Test public void onlyHigherStableVersionsOfferDownloads() throws Exception {
        JSONObject release = fixture("v1.10.2");
        for (String older : new String[]{"1.10.2-rc.1","1.10.2-beta.2+7","1.9.10","1.10.1","0.20.1"}) {
            GitHubRelease info = new GitHubRelease(release, older, true);
            assertTrue(info.comparedToInstalled > 0);
            assertEquals(DOWNLOAD, info.download);
            assertEquals("修复小窗。", info.summary);
        }
        for (String current : new String[]{"1.10.2","1.10.2+8","1.10.3-rc.1","1.10.20","2.0.0"}) {
            GitHubRelease info = new GitHubRelease(release, current, false);
            assertTrue(info.comparedToInstalled <= 0);
            assertNull(info.download);
            assertEquals("Fix PiP.", info.summary);
        }
    }

    private void reject(JSONObject response) {
        try {
            new GitHubRelease(response, "1.10.1", true);
            fail("Expected invalid metadata");
        } catch (JSONException expected) {}
    }

    @Test public void invalidTagsAndOtherProjectsAreRejected() throws Exception {
        for (String tag : new String[]{"v1.10.3-beta","v01.2.3","v1.10.x","v1.10.2/..","1.10.3","v1.2.3?x"}) {
            reject(fixture(tag));
        }
        reject(fixture("v1.10.2").put("draft", true));
        reject(fixture("v1.10.2").put("prerelease", true));
        reject(fixture("v1.10.2").put("html_url", "https://example.invalid/"));
    }

    @Test public void mismatchedAssetsLeaveReleasePageAvailable() throws Exception {
        for (String key : new String[]{"name","browser_download_url","size","state"}) {
            JSONObject r = fixture("v1.10.2");
            r.getJSONArray("assets").getJSONObject(0).put(key, "https://example.invalid/ColorPiP-v1.10.2.apk");
            GitHubRelease info = new GitHubRelease(r, "1.10.1", false);
            assertEquals(PAGE + "/tag/v1.10.2", info.page);
            assertNull(info.download);
        }
        JSONObject incomplete = fixture("v1.10.2").put("assets", new JSONArray()).put("body","## English\nEnglish only.");
        GitHubRelease info = new GitHubRelease(incomplete, "1.10.1", true);
        assertNull(info.download);
        assertEquals("",info.summary);
    }

    private static class Fake extends HttpURLConnection {
        String remaining, reset, retry, date;
        @Override public String getHeaderField(String name) {
            if ("X-RateLimit-Remaining".equals(name)) return remaining;
            if ("X-RateLimit-Reset".equals(name)) return reset;
            if ("Retry-After".equals(name)) return retry;
            if ("Date".equals(name)) return date;
            return null;
        }
        final int status;
        final byte[] bytes;
        boolean closed;
        Fake(int status, byte[] bytes) throws Exception {
            super(new URL("https://example.invalid/"));
            this.status=status;
            this.bytes=bytes;
        }
        @Override public void connect() {}
        @Override public void disconnect() { closed=true; }
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() { return status; }
        @Override public InputStream getInputStream() throws IOException {
            if (bytes==null) throw new SocketTimeoutException();
            return new ByteArrayInputStream(bytes);
        }
    }

    @Test public void httpLimitsAndFailurePaths() throws Exception {
        Fake ok = new Fake(200,fixture("v1.10.2").toString().getBytes(StandardCharsets.UTF_8));
        assertEquals("修复小窗。",new GitHubRelease(new JSONObject(new ReleaseHttp.Client().read(ok)), "1.10.1", true).summary);
        assertTrue(ok.closed);
        assertTrue(ok.getConnectTimeout()>0 && ok.getReadTimeout()>0);
        assertFalse(ok.getInstanceFollowRedirects());
        assertNull(ok.getRequestProperty("Authorization"));
        for (int code : new int[]{403,429,302,404,500,200}) {
            Fake fake = new Fake(code,null);
            try {
                new JSONObject(new ReleaseHttp.Client().read(fake));
                fail();
            } catch(IOException error) {
                assertEquals(code==429,error instanceof ReleaseHttp.Limited);
                assertEquals(code==403,error instanceof ReleaseHttp.Denied);
                assertEquals(code==200,error instanceof SocketTimeoutException);
            }
            assertTrue(fake.closed);
        }
        for (byte[] invalid : new byte[][]{new byte[0],new byte[530000]}) {
            Fake fake = new Fake(200,invalid);
            try {
                new JSONObject(new ReleaseHttp.Client().read(fake));
                fail();
            } catch(JSONException expected) {}
            assertTrue(fake.closed);
        }
    }

    @Test public void limitHeadersAndAccessDenied() throws Exception {
        Fake api = new Fake(403,null);
        long reset = System.currentTimeMillis()/1000 + 1800;
        api.reset = Long.toString(reset);
        api.remaining = "0";
        try { new ReleaseHttp.Client().read(api); fail(); }
        catch (ReleaseHttp.Limited limit) {
            long delta = limit.retryElapsed - SystemClock.elapsedRealtime();
            assertEquals(reset*1000 - System.currentTimeMillis(), delta, 1000);
        }
        api.remaining = "29";
        try { new ReleaseHttp.Client().read(api); fail(); }
        catch (ReleaseHttp.Denied expected) {}
        api.retry = "60";
        long now = SystemClock.elapsedRealtime();
        try { new ReleaseHttp.Client().read(api); fail(); }
        catch (ReleaseHttp.Limited limit) { assertTrue(limit.retryElapsed>=now+60000); }
        api.retry = "99999999999999999999999999";
        try { new ReleaseHttp.Client().read(api); fail(); }
        catch (ReleaseHttp.Limited limit) { assertEquals(0,limit.retryElapsed); }
    }

    @Test public void cooldownUsesTheServerClockForBothAbsoluteHeaders() throws Exception {
        Fake f = new Fake(429, null);
        long origin = System.currentTimeMillis() / 1000 + 7200;
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(java.time.ZoneOffset.UTC);
        f.date = fmt.format(java.time.Instant.ofEpochSecond(origin));
        f.remaining = "0";
        f.reset = Long.toString(origin + 300);
        for (long wait : new long[]{300_000, 420_000}) {
            long start = SystemClock.elapsedRealtime();
            try { new ReleaseHttp.Client().read(f); fail(); }
            catch (ReleaseHttp.Limited limit) { assertEquals(wait, limit.retryElapsed - start, 100); }
            f.retry = fmt.format(java.time.Instant.ofEpochSecond(origin + 420));
        }
    }

    @Test public void cancelDisconnectsBlockedStreamOffTheUiThread() throws Exception {
        CountDownLatch started = new CountDownLatch(1), released = new CountDownLatch(1);
        AtomicReference<Thread> disconnectThread = new AtomicReference<>();
        Fake f = new Fake(200, null) {
            @Override public int getResponseCode() {
                started.countDown();
                try { released.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException ignored) {}
                return 200;
            }
            @Override public void disconnect() {
                disconnectThread.set(Thread.currentThread());
                released.countDown();
            }
        };
        ReleaseHttp.Client client = new ReleaseHttp.Client();
        Thread worker = new Thread(() -> {
            try { client.read(f); }
            catch (IOException | JSONException expected) {}
        });
        worker.start();
        assertTrue(started.await(3, TimeUnit.SECONDS));
        client.cancel();
        assertTrue(released.await(2, TimeUnit.SECONDS));
        worker.join(3000);
        assertFalse(worker.isAlive());
        assertNotSame(Thread.currentThread(), disconnectThread.get());
    }

    private static TextView named(View view,String name) {
        if (view instanceof TextView && name.contentEquals(((TextView)view).getText())) return (TextView)view;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                TextView found=named(group.getChildAt(i),name);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static StudioSheet open(Activity host,Request source) throws Exception {
        return open(host, Route.AUTO, source);
    }

    private static StudioSheet open(Activity host, Route route, Request source) throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch entered = new CountDownLatch(1);
        UpdateSheet.show(host,ThemePalette.of(host),route,chinese -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            return source.fetch(chinese);
        });
        StudioSheet sheet = (StudioSheet)ShadowDialog.getLatestDialog();
        assertTrue(entered.await(3,TimeUnit.SECONDS));
        assertNotSame(Thread.currentThread(),worker.get());
        worker.get().join(3000);
        assertFalse(worker.get().isAlive());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(sheet.isShowing());
        return sheet;
    }

    @Test public void explicitClickOnlyUsesReleaseBrowserLink() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host=controller.get();
            AboutSheet.show(host,ThemePalette.of(host));
            StudioSheet about=(StudioSheet)ShadowDialog.getLatestDialog();
            assertNotNull(named(about.content(),host.getString(R.string.update_check)+"\n"+host.getString(R.string.update_source)));
            about.dismiss();
            Request source = zh -> new Result(new GitHubRelease(fixture("v1.10.2"),"1.10.1",zh),Source.API);
            StudioSheet sheet=open(host,source);
            assertNotNull(named(sheet.content(),"修复小窗。"));
            assertNull(Shadows.shadowOf(host).getNextStartedActivity());
            named(sheet.content(),host.getString(R.string.update_download)).performClick();
            Intent intent=Shadows.shadowOf(host).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW,intent.getAction());
            assertEquals(DOWNLOAD,intent.getDataString());
            assertTrue(intent.getSelector().hasCategory(Intent.CATEGORY_APP_BROWSER));
            sheet=open(host,source);
            named(sheet.content(),host.getString(R.string.update_copy_apk)).performClick();
            assertEquals(DOWNLOAD, host.getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0).getText());
        }
    }

    @Test @Config(qualifiers="en-rUS-w412dp-h910dp-xxhdpi")
    public void networkFallbackAndNoDowngrade() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host=controller.get();
            StudioSheet sheet=open(host,zh -> new Result(new GitHubRelease(fixture("v1.10.2"),"1.10.3-rc.1",zh),Source.API));
            assertNotNull(named(sheet.content(),"Fix PiP."));
            assertNull(named(sheet.content(), host.getString(R.string.update_download)));
            sheet.dismiss();
            for (int id : new int[]{R.string.update_limited,R.string.update_timeout,R.string.update_network,R.string.update_invalid}) {
                sheet=open(host,zh -> {
                    if(id==R.string.update_limited)throw new ReleaseHttp.Limited(0);
                    if(id==R.string.update_timeout)throw new SocketTimeoutException();
                    if(id==R.string.update_invalid)throw new JSONException("Invalid metadata");
                    throw new IOException();
                });
                assertNotNull(named(sheet.content(),host.getString(id)));
                assertNull(named(sheet.content(),host.getString(R.string.update_download)));
                named(sheet.content(),host.getString(R.string.update_page)).performClick();
                assertEquals(PAGE,Shadows.shadowOf(host).getNextStartedActivity().getDataString());
            }
        }
    }

    @Test public void transportInterruptionDoesNotLeaveAnOpenSheetSpinning() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = controller.get();
            StudioSheet sheet = open(host, zh -> { throw new java.util.concurrent.CancellationException(); });
            assertNotNull(named(sheet.content(), host.getString(R.string.update_network)));
            sheet.dismiss();
        }
    }

    @Test public void manualMirrorWebFallbackStillOffersDirectGitHubCheck() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = controller.get();
            // GitHub confirmed the new tag but the asset HEAD failed on both routes.
            Request web = zh -> new Result(new GitHubRelease("v1.10.2", "1.10.1", "", zh, false), Source.WEB);
            for (Route route : new Route[]{Route.AUTO, Route.MIRROR, Route.GITHUB}) {
                StudioSheet sheet = open(host, route, web);
                assertNotNull(named(sheet.content(), host.getString(R.string.update_web)));
                assertNotNull(named(sheet.content(), host.getString(R.string.update_missing)));
                assertNull(named(sheet.content(), host.getString(R.string.update_download_mirror)));
                assertNull(named(sheet.content(), host.getString(R.string.update_download)));
                assertEquals(route == Route.MIRROR,
                        named(sheet.content(), host.getString(R.string.update_try_official)) != null);
                assertEquals(route != Route.MIRROR,
                        named(sheet.content(), host.getString(R.string.update_try_mirror)) != null);
                sheet.dismiss();
            }
        }
    }

    @Test public void mirrorChoiceKeepsOfficialDownloadAndMarksUnconfirmedVersions() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host=controller.get();
            GitHubRelease release = new GitHubRelease(fixture("v1.10.2"),"1.10.1",true);
            StudioSheet sheet=open(host,zh -> new Result(release,Source.MIRROR));
            assertNotNull(named(sheet.content(),host.getString(R.string.update_download_official)));
            assertNull(Shadows.shadowOf(host).getNextStartedActivity());
            named(sheet.content(),host.getString(R.string.update_download_mirror)).performClick();
            assertEquals(ReleaseLookup.PROXY+DOWNLOAD,Shadows.shadowOf(host).getNextStartedActivity().getDataString());
            sheet=open(host,zh -> new Result(release,Source.MIRROR_ONLY));
            assertNull(named(sheet.content(),"修复小窗。"));
            assertNull(named(sheet.content(),host.getString(R.string.update_download_mirror)));
            assertNull(named(sheet.content(),host.getString(R.string.update_copy_apk)));
            assertNull(named(sheet.content(),host.getString(R.string.update_missing)));
            assertNotNull(named(sheet.content(),host.getString(R.string.update_proxy_only)));
            assertNotNull(named(sheet.content(),host.getString(R.string.update_try_official)));
            sheet.dismiss();
        }
    }

    @Test public void dismissCancelsAndIgnoresLateResponse() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host=controller.get();
            CountDownLatch entered = new CountDownLatch(1), stopped = new CountDownLatch(1);
            UpdateSheet.show(host,ThemePalette.of(host),Route.AUTO,zh -> {
                entered.countDown();
                try { Thread.sleep(4000); }
                catch (InterruptedException cancelled) { stopped.countDown(); }
                return new Result(new GitHubRelease(fixture("v1.10.2"),"1.10.1",zh),Source.API);
            });
            StudioSheet sheet=(StudioSheet)ShadowDialog.getLatestDialog();
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            sheet.dismiss();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(stopped.await(3,TimeUnit.SECONDS));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(sheet.isShowing());
            assertNull(named(sheet.content(),host.getString(R.string.update_download)));
        }
    }
}
