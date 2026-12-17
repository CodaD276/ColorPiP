package com.local.colorpip.xposed;
import static com.local.colorpip.xposed.MediaOwnershipProbe.*;
import static org.junit.Assert.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import android.view.View;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class BiliScriptStateProbe {
    BiliTracksProbe env=new BiliTracksProbe();
    View video;
    final ChronosSubtitleLayout.Scripts scripts = new ChronosSubtitleLayout.Scripts();
    @Before public void open() throws Exception{
        env.setup();
        ChronosSubtitleLayout.bind(env.engine,11L,scripts);
        video=new View(RuntimeEnvironment.getApplication());
        set(APP,"cachedPipVideoViewRef",new WeakReference<>(video));
        set(APP,"lastAppliedViewportW",700);set(APP,"lastAppliedViewportH",394);
        String config=BiliTracksProbe.config("\"subtitle_config\":{\"bottom_margin\":91}");
        set(APP,"lastPrePipSubtitleConfigFrame",ChronosFrame.parse(config.getBytes(StandardCharsets.UTF_8)));
    }
    @After public void clean() throws Exception { ChronosSubtitleLayout.bind(env.engine,11L,null);env.clean(); }
    void send(Boolean pair,boolean enter) throws Exception {
        scripts.matched=pair;
        method(APP,"sendChronosSubtitlePixels",Object.class,long.class,boolean.class).invoke(null,env.engine,11L,enter);
    }
    @Test public void unconfirmedSkips()throws Exception{
        send(null,true);
        assertEquals(0,env.engine.events.size());
    }
    @Test public void falseInitialSkips()throws Exception{
        send(false,true);assertEquals(0,env.engine.events.size());
    }
    @Test public void stableConfirmedRestores()throws Exception {
        send(true,true);send(true,false);assertEquals(2,env.engine.events.size());
        assertTrue(env.engine.events.get(1).contains("\"colorpip_subtitle_px\":0"));
    }
    @Test public void changedFlagStillRestoresSameEngine()throws Exception{
        send(true,true);assertEquals(1,env.engine.events.size());
        send(false,false);assertEquals(2,env.engine.events.size());
    }

    public static class Rejected {
        int calls;
        public void nativeSendMessageAsync(long pointer,byte[] msg,Object cb){
            calls++;
            if(calls==1)throw new IllegalStateException("synthetic dispatch failure");
        }
    }
    @Test public void failedFirstInvocationAllowsIdenticalRetry()throws Exception{
        scripts.matched=true;
        Rejected engine=new Rejected();
        set(APP,"activeChronosRef",new WeakReference<>(engine));
        set(APP,"activeChronosPtr",99L);
        ChronosSubtitleLayout.bind(engine,99L,scripts);
        var invoke=method(APP,"sendChronosSubtitlePixels",Object.class,long.class,boolean.class);
        invoke.invoke(null,engine,99L,true);
        invoke.invoke(null,engine,99L,true);
        assertEquals(2,engine.calls);
        set(APP,"lastAppliedViewportW",120);
        invoke.invoke(null,engine,99L,true);
        assertEquals(3,engine.calls);
    }

    @Test public void concurrentEngineAndPointerDoNotBorrowAnotherScriptsState() throws Exception {
        send(true,true);
        DmEngine next = new DmEngine();
        var invoke = method(APP,"sendChronosSubtitlePixels",Object.class,long.class,boolean.class);
        set(APP,"activeChronosRef",new WeakReference<>(next));
        invoke.invoke(null,next,11L,true);
        invoke.invoke(null,next,11L,false);
        assertTrue(next.events.isEmpty());
        ChronosSubtitleLayout.bind(next,11L,new ChronosSubtitleLayout.Scripts());
        invoke.invoke(null,next,11L,true);
        assertTrue(next.events.isEmpty());
        set(APP,"activeChronosRef",new WeakReference<>(env.engine));
        set(APP,"activeChronosPtr",12L);
        invoke.invoke(null,env.engine,12L,true);
        invoke.invoke(null,env.engine,11L,false);
        assertEquals(1,env.engine.events.size());
        set(APP,"activeChronosPtr",11L);
        send(null,false);
        assertEquals(2,env.engine.events.size());
        assertTrue(env.engine.events.get(1).contains("\"colorpip_subtitle_px\":0"));
    }

    @Test public void coldRestartRecognizesOnlyCompleteAlreadyPatchedDemandPair() throws Exception {
        Path root=Files.createTempDirectory("bili-scripts").resolve("tv.danmaku.bili/files/cron/test");
        Path entry=Files.createDirectories(root.resolve("res/src/danmaku/business/demand/entry_point"));
        Path main=entry.resolve("index_main.js"),worker=entry.resolve("@cronc.worker.dfm_script.js");
        String cached="class Pe{};Pe.MOVEMENT_KEY=0;const ri=v=>!!v;cron.Action.moveXTo();"
                +"cron.Action.sequence();cron.Action.waitForDuration();colorPipSubtitlePx;colorpip_subtitle_px;"
                +"colorPipResizeTracks(oldSize,newSize){colorPipKeepTracks}";
        String renderer="_topCache.cacheList;_bottomCache;_l2RCache;_r2LCache;_overlapRandomYList;"
                +"a.obtainFormatter();colorPipSubtitlePx;applyColorPipSubtitle(r,secondary);"
                +"colorPipRebaseTrackCache(sx,sy){colorPipKeepTracks}";
        String directory=root.resolve("sandbox").toString();
        Files.writeString(main,cached);
        Files.writeString(worker,renderer);
        assertEquals(Boolean.TRUE, ChronosSubtitleLayout.inspectDirectory(directory,false));
        Files.delete(worker);
        assertNull(ChronosSubtitleLayout.inspectDirectory(directory,false));
        Files.writeString(worker,"unknown");
        assertEquals(Boolean.FALSE,ChronosSubtitleLayout.inspectDirectory(directory,true));
        assertEquals(cached,Files.readString(main));
        assertEquals("unknown",Files.readString(worker));
    }

    @Test public void videoSizeRecordsOnlySuccessfulSubmission() throws Exception {
        Rejected engine=new Rejected();
        set(APP,"activeChronosRef",new WeakReference<>(engine));
        set(APP,"activeChronosPtr",99L);
        set(APP,"deliveredChronosVideoSize",null);
        String size="{\"method\":\"OnVideoSizeChanged\",\"args\":{}}";
        BiliTracksProbe.message(size);
        env.session.enter(new android.app.Activity());
        var resize=method(APP,"syncChronosVideoSizeToPip");
        resize.invoke(null);
        assertNull(get(APP,"deliveredChronosVideoSize"));
        resize.invoke(null);
        assertNotNull(get(APP,"deliveredChronosVideoSize"));
        resize.invoke(null);
        assertEquals(2,engine.calls);
    }

    @Test public void invalidPayloadIsNotSent() throws Exception {
        var send=method(APP,"sendChronosFramePayload",Object.class,long.class,ChronosFrame.class,String.class);
        assertFalse((boolean)send.invoke(null,env.engine,11L,get(APP,"lastPrePipSubtitleConfigFrame"),null));
        assertFalse((boolean)send.invoke(null,env.engine,0L,get(APP,"lastPrePipSubtitleConfigFrame"),"{}"));
        assertTrue(env.engine.events.isEmpty());
    }
}
