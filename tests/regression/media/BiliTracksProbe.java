package com.local.colorpip.xposed;

import static com.local.colorpip.xposed.MediaOwnershipProbe.*;
import static org.junit.Assert.*;

import android.app.Activity;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.ProcessProbe;
import de.robv.android.xposed.XC_MethodHook;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class BiliTracksProbe {
    final MediaOwnershipProbe env = new MediaOwnershipProbe();
    final DmEngine engine = new DmEngine();
    PipBridgeSession<Activity> session;
    PipConfig config;
    @SuppressWarnings("unchecked")
    @Before public void setup() throws Exception {
        env.resetApplication();
        session=(PipBridgeSession<Activity>)get(APP,"PIP");
        config=env.config();
        set(APP,"targetPkg",BILI);
        set(APP,"config",config);
        set(APP,"bridgeInstalled",true);
        set(APP,"userDanmakuVisibleBeforePip",true);
        set(APP,"chronosDanmakuEnabled",true);
        set(APP,"activeChronosRef",new WeakReference<>(engine));
        set(APP,"activeChronosPtr",11L);
    }
    @After public void clean() throws Exception {
        session.exit(session.owner());
        set(APP,"activeChronosRef",new WeakReference<>(null));
        set(APP,"activeChronosPtr",0L);
        for(String k:new String[]{"lastChronosPlaybackFrame","lastOriginalConfigFrame",
                "lastPrePipSubtitleConfigFrame","lastStoryRectFrame","lastOriginalFilterFrame"})
            set(APP,k,null);
        set(APP,"userDanmakuVisibleBeforePip",true);
        set(APP,"chronosDanmakuEnabled",true);
        set(APP,"prePipDanmakuBaseScale",-1.0);
    }
    static byte[] message(String text) throws Exception {
        return (byte[])method(APP,"processChronosMessage",byte[].class).invoke(null,
                text.getBytes(StandardCharsets.UTF_8));
    }
    static String config(String args) {
        return "{\"method\":\"OnDanmakuConfigChanged\",\"args\":{"+args+"}}";
    }
    static void replay(boolean entering,DmEngine engine,PipConfig config) throws Exception {
        method(APP,"sendChronosOverlays",Object.class,long.class,boolean.class,PipConfig.class)
                .invoke(null,engine,11L,entering,config);
    }
    @Test public void offscreenPreloadCannotWin() {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=host.get();
            FrameLayout root=new FrameLayout(act);
            SurfaceView stale=new SurfaceView(act),visible=new SurfaceView(act);
            root.addView(stale);root.addView(visible);act.setContentView(root);
            root.layout(0,0,480,800);stale.layout(0,-900,480,-100);visible.layout(0,0,480,600);
            assertFalse(stale.getGlobalVisibleRect(new android.graphics.Rect()));
            assertSame(visible,NativePipBridgeHook.findLargestVideoView(root));
            stale.layout(0,-780,480,20);
            assertSame(visible,NativePipBridgeHook.findLargestVideoView(root));
        }
    }
    @Test public void zeroSeekRefreshesBothClocks() throws Exception {
        for(String key:new String[]{"currentTime","current_time"}){
            message("{\"args\":{\"playbackRate\":1,\""+key+"\":12452}}");
            method(APP,"sendChronosPlaybackSync",float.class,long.class).invoke(null,0f,0L);
            JSONObject args=new JSONObject(engine.events.get(0)).getJSONObject("args");
            assertEquals(0,args.getLong(key));assertEquals(0,args.getInt("playbackRate"));
            engine.events.clear();
        }
    }
    @Test public void subtitleScaleAndFlagsAreIndependent() throws Exception {
        String sub="\"subtitle_config\":{\"scale\":0.72,\"enabled\":false,\"bottom_margin\":90}";
        message(config(sub));
        assertTrue((boolean)get(APP,"chronosDanmakuEnabled"));
        assertNull(get(APP,"lastOriginalConfigFrame"));
        session.enter(new Activity());
        byte[] updated=message(config("\"scale\":1.1,\"screen_occupancy\":0.8,"+sub));
        JSONObject args=new JSONObject(ChronosFrame.parse(updated).json).getJSONObject("args");
        assertEquals(.72,args.getJSONObject("subtitle_config").getDouble("scale"),.0001);
        assertTrue(args.getJSONObject("subtitle_config").getDouble("bottom_margin")<90);
        assertTrue((boolean)get(APP,"chronosDanmakuEnabled"));
        assertNull(message("{\"method\":\"Unrelated\",\"args\":{\"scale\":1.2,\"enabled\":false}}"));
    }
    @Test public void disabledDanmakuDoesNotReappearOnResize() throws Exception {
        message(config("\"enabled\":true,\"screen_occupancy\":0.85"));
        session.enter(new Activity());
        message("{\"method\":\"OnDanmakuVisible\",\"args\":{\"visible\": false}}");
        assertFalse((boolean)get(APP,"chronosDanmakuEnabled"));
        replay(true,engine,null);
        replay(false,engine,config);
        for(String event:engine.events)assertFalse(event.contains("\"enabled\":true"));
    }
    @Test public void updateCannotRestoreOldSubtitleLanguageOrCue() throws Exception {
        message(config("\"screen_occupancy\":0.85,\"subtitle_config\":{\"language\":\"old\",\"bottom_margin\":90}"));
        session.enter(new Activity());
        message(config("\"subtitle_config\":{\"language\":\"new\",\"bottom_margin\":105,\"visible\":false}"));
        replay(true,engine,null);replay(false,engine,config);
        assertFalse(engine.events.isEmpty());
        for(String event:engine.events)assertFalse(event.contains("language"));
    }
    @Test public void itemBoundaryClearsReplayedControlsAndClock() throws Exception {
        var old=new Decoder("old");
        set(APP,"activeIjkRef",new WeakReference<>(old));
        message(config("\"subtitle_config\":{\"language\":\"old\",\"bottom_margin\":105}"));
        message(config("\"screen_occupancy\":0.85"));
        message("{\"args\":{\"playbackRate\":2,\"currentTime\":12452}}");
        method(APP,"newPlayback").invoke(null);
        replay(false,engine,config);
        method(APP,"sendChronosPlaybackSync",float.class,long.class).invoke(null,1f,1300L);
        assertTrue(engine.events.isEmpty());
        assertEquals(1f,(float)get(APP,"lastNonZeroPlaybackRate"),0f);
    }
    @Test public void nativeSwitchTracksOnlySuccessfulActiveChanges() throws Throwable {
        Decoder owner=new Decoder("A");
        set(APP,"activeIjkRef",new WeakReference<>(owner));
        set(APP,"userPausedInPip",true);
        long before=(long)get(APP,"playbackGeneration");
        method(APP,"hookBiliSource",Class.class).invoke(null,Decoder.class);
        var callback=de.robv.android.xposed.XposedHelpers.registry.get("Decoder.native_switch_item");
        assertNotNull(callback);
        var p=new XC_MethodHook.MethodHookParam();
        p.thisObject=new Decoder("preload");p.setResult(0L);callback.after(p);
        p.thisObject=owner;p.setResult(-1L);callback.after(p);
        assertEquals(before,get(APP,"playbackGeneration"));
        assertTrue((boolean)get(APP,"userPausedInPip"));
        p.setResult(0L);callback.after(p);
        assertEquals(before+1,get(APP,"playbackGeneration"));
        assertFalse((boolean)get(APP,"userPausedInPip"));
    }

    @Test public void reportContainsOnlyObservedPlaybackEvidence() throws Exception {
        var data=new android.os.Bundle();
        data.putString("version_name","1.10.3");data.putInt("version_code",126);
        data.putBoolean("ready",true);
        var decode=method(ProcessProbe.class,"decode",android.os.Bundle.class);
        var old=(ProcessProbe.Reply)decode.invoke(null,data);
        assertEquals("",old.videoSummary());
        set(APP,"activeIjkRef",new WeakReference<>(new Decoder("do-not-report")));
        message(config("\"subtitle_config\":{\"language\":\"do-not-report\",\"bottom_margin\":120}"));
        message(config("\"screen_occupancy\":0.85"));
        var scripts = new ChronosSubtitleLayout.Scripts();
        scripts.matched = false;
        ChronosSubtitleLayout.bind(engine, 11L, scripts);
        try {
            data.putInt("video_evidence_v1",NativePipBridgeHook.videoEvidence());
            String result=((ProcessProbe.Reply)decode.invoke(null,data)).videoSummary();
            assertTrue(result.contains("decoderOutputContract=unavailable"));
            assertTrue(result.contains("danmakuConfigSeen=true"));
            assertTrue(result.contains("subtitleConfigSeen=true"));
            assertTrue(result.contains("subtitleScriptPair=skipped"));
            assertFalse(result.contains("do-not-report"));
        } finally { ChronosSubtitleLayout.bind(engine,11L,null); }
    }
}
