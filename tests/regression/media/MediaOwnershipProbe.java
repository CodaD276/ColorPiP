package com.local.colorpip.xposed;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaMetadata;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Looper;
import android.util.Rational;
import android.view.Surface;
import android.graphics.SurfaceTexture;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import de.robv.android.xposed.XC_MethodHook;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class MediaOwnershipProbe {
    static final Class<?> SYS=SystemUiPipHook.class, APP=NativePipBridgeHook.class;
    static final String BILI=PipConstants.BILI_PACKAGE;
    final Context ctx=RuntimeEnvironment.getApplication();
    final MediaSessionManager manager=ctx.getSystemService(MediaSessionManager.class);
    static Field field(Class<?> owner, String key) throws Exception {
        var f=owner.getDeclaredField(key); f.setAccessible(true); return f;
    }
    static void set(Class<?> owner, String key, Object value) throws Exception {field(owner,key).set(null,value);}
    static Object get(Class<?> owner, String key) throws Exception {return field(owner,key).get(null);}
    @org.junit.Before public void resetApplication() throws Exception {
        // Robolectric replaces the Application and clock but reuses our static hook classes.
        ((java.util.concurrent.atomic.AtomicBoolean)get(APP,"CONFIG_RECEIVER_REGISTERED")).set(false);
        for(String key:new String[]{"playbackChangedNs","lastCloseNs"}) {
            try { set(APP,key,0L); } catch(NoSuchFieldException v113) { /* Before item stamps. */ }
        }
        set(APP,"activeIjkRef",new WeakReference<>(null));set(APP,"activeIjkSurfaceRef",new WeakReference<>(null));
        set(APP,"closedPlayback",null);set(APP,"userPausedInPip",false);
        set(APP,"activePlayerActivityRef",new WeakReference<>(null));
    }
    static Method method(Class<?> owner, String key, Class<?>... args) throws Exception {
        var m=owner.getDeclaredMethod(key,args); m.setAccessible(true); return m;
    }
    static class PlayerRef { MediaController mMediaController; }
    static class Shell {
        final PlayerRef mMediaController=new PlayerRef();
        List<?> mAppActions=Collections.emptyList();
        final Object token=new Object();
        final Object mPipTransitionState=this;
        int dismissed;
        Shell(MediaController m) {mMediaController.mMediaController=m;}
        Object getPipTaskToken(){return token;}
        Object getMotionHelper(){return this;}
        void dismissPip(){dismissed++;}
    }
    PipConfig config() {
        SharedPreferences p=ctx.getSharedPreferences("isolated-test",0);
        p.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED,true).putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK,true)
            .putBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION,true).commit();
        return PipConfig.resolve(p,BILI);
    }
    static PlaybackState state(int s,long queueId){
        return new PlaybackState.Builder().setState(s,s==PlaybackState.STATE_STOPPED?120000:10000,1f)
            .setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_SEEK_TO)
            .setActiveQueueItemId(queueId).build();
    }
    static MediaMetadata item(String name){
        return new MediaMetadata.Builder().putLong(MediaMetadata.METADATA_KEY_DURATION,120000)
            .putString(MediaMetadata.METADATA_KEY_TITLE,name).build();
    }
    void activate(MediaController m,String pkg) {
        shadowOf(m).setPackageName(pkg);
        shadowOf(m).setPlaybackState(state(PlaybackState.STATE_PLAYING,10));
        shadowOf(m).setMetadata(item("same title"));
        shadowOf(manager).addController(m);
    }
    @Test public void ambiguousMenu() throws Exception {
        var first=new MediaSession(ctx,"a");var second=new MediaSession(ctx,"b");var third=new MediaSession(ctx,"c");
        MediaController a=first.getController(), b=second.getController(), c=third.getController(); Shell shell=new Shell(a);
        try {
            PipConfig cfg=config(); set(SYS,"activePipPkg",BILI); activate(a,BILI);activate(c,PipWindow.YOUTUBE);
            assertTrue(PipWindow.unique(ctx,BILI,a)); assertEquals(3,SystemUiPipHook.customMenuActions(shell,cfg).size());
            activate(b,BILI); assertFalse(PipWindow.unique(ctx,BILI,a));
            List<RemoteAction> actions=SystemUiPipHook.customMenuActions(shell,cfg);
            boolean toggle=(boolean)method(SYS,"toggle",MediaController.class,Context.class).invoke(null,a,ctx);
            System.out.println("Same-package dual Bili sessions: menu="+(actions==null?0:actions.size())+" unique="+PipWindow.unique(ctx,BILI,a)+" toggle="+toggle+"; distinct-app baseline: menu=3 unique=true");
            assertNull(actions);assertFalse(toggle);
            set(SYS,"activePipPkg",PipWindow.YOUTUBE);shadowOf(a).setPackageName(PipWindow.YOUTUBE);
            assertNull(SystemUiPipHook.customMenuActions(shell,cfg));
            System.out.println("Same-package dual YouTube sessions: preserves original actions");
        } finally {shadowOf(manager).clearControllers(); first.release();second.release();third.release();}
    }
    @Test public void queueChange() throws Exception {
        var first=new MediaSession(ctx,"q");
        var m=first.getController();Shell shell=new Shell(m);
        try {
            set(SYS,"cachedConfig",config());set(SYS,"activePipPkg",BILI);activate(m,BILI);
            for(int i=0;i<4;i++){
                shell.dismissed=0;
                shadowOf(m).setPlaybackState(state(PlaybackState.STATE_PLAYING,10));
                shadowOf(m).setMetadata(item("same title"));
                PipCompletion.bind(m,shell,shell);
                var stop=state(PlaybackState.STATE_STOPPED,i==0||i==3?10:11);shadowOf(m).setPlaybackState(stop);
                if(i==1)shadowOf(m).setMetadata(item("different title"));
                for(var cb:shadowOf(m).getCallbacks()) cb.onPlaybackStateChanged(stop);
                if(i==3)shadowOf(m).setPlaybackState(state(PlaybackState.STATE_STOPPED,11));
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2600));
                System.out.println("Auto-close: queue 10 -> "+ stop.getActiveQueueItemId()+" title="+m.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE)+" dismiss="+shell.dismissed);
                assertEquals(i==0?1:0,shell.dismissed);
                PipCompletion.bind(null,null,null);
            }
        } finally { PipCompletion.bind(null,null,null);shadowOf(manager).clearControllers(); first.release();}
    }
    public static class Decoder {
        final String name; int paused; Decoder(String name){this.name=name;}
        public void start(){} public void pause(){paused++;}
        public void setSurface(Surface s){}
        public long getCurrentPosition(){return 3000;}public long getDuration(){return 90000;}
        public boolean isPlaying(){return paused==0;}
    }
    private static void attach(Decoder decoder,Surface s) throws Throwable {
        var p=new XC_MethodHook.MethodHookParam();p.method=Decoder.class.getMethod("setSurface",Surface.class);
        p.thisObject=decoder;p.args=new Object[]{s};
        var hook=de.robv.android.xposed.XposedHelpers.registry.get("Decoder.setSurface");
        hook.before(p);hook.after(p);
    }
    private static final class TestSurface extends Surface {
        TestSurface(SurfaceTexture texture){super(texture);}
        @Override public boolean isValid(){return true;}
    }
    @Test public void onlyVisibleOutputChangesOwner() throws Throwable {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        var media=(PipBridgeMedia)get(APP,"MEDIA");
        var texture=new SurfaceTexture(false);var other=new TestSurface(texture);
        var mainTexture=new SurfaceTexture(false);var visible=new TestSurface(mainTexture);
        try(var owner=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=owner.get();
            var holder=new org.robolectric.shadows.ShadowSurfaceView.FakeSurfaceHolder() {
                @Override public Surface getSurface() { return visible; }
            };
            var video=new android.view.SurfaceView(act){
                @Override public android.view.SurfaceHolder getHolder() { return holder; }
            };
            act.setContentView(video);video.layout(0,0,640,360);
            assertTrue(video.isShown());assertTrue(visible.isValid());
            act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));pip.enter(act);
            method(APP,"hookIjkMediaPlayer",ClassLoader.class).invoke(null,Decoder.class.getClassLoader());
            Decoder a=new Decoder("pinned"), b=new Decoder("preload");
            attach(a,visible);assertSame(a,((WeakReference<?>)get(APP,"activeIjkRef")).get());
            long before=(Long)get(APP,"playbackGeneration");
            attach(b,other);assertSame(a,((WeakReference<?>)get(APP,"activeIjkRef")).get());
            assertEquals(before,get(APP,"playbackGeneration"));
            attach(b,visible);assertSame(b,((WeakReference<?>)get(APP,"activeIjkRef")).get());
            assertEquals(before+1,get(APP,"playbackGeneration"));
            method(APP,"ijkPause").invoke(null);
            assertEquals(0,a.paused);assertEquals(1,b.paused);
            pip.exit(act);
        } finally { media.release();other.release();texture.release();visible.release();mainTexture.release(); }
    }
    @Test public void focusAfterEarlyStart() throws Throwable { lateVideo("focus"); }
    @Test public void leaveAfterEarlyStart() throws Throwable { lateVideo("leave"); }
    @Test public void postedStartRearmsAutoEnter() throws Throwable { lateVideo("worker"); }
    private void lateVideo(String event) throws Throwable {
        var oldTexture=new SurfaceTexture(false);var oldOutput=new TestSurface(oldTexture);
        var nextTexture=new SurfaceTexture(false);var nextOutput=new TestSurface(nextTexture);
        Surface[] shown={oldOutput};
        try(var owner=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=owner.get();
            var holder=new org.robolectric.shadows.ShadowSurfaceView.FakeSurfaceHolder() {
                @Override public Surface getSurface() { return shown[0]; }
            };
            var video=new android.view.SurfaceView(act){
                @Override public android.view.SurfaceHolder getHolder() { return holder; }
            };
            act.setContentView(video);video.layout(0,0,640,360);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));
            method(APP,"hookIjkMediaPlayer",ClassLoader.class).invoke(null,Decoder.class.getClassLoader());
            Decoder a=new Decoder("paused"), b=new Decoder("recommended");
            a.pause();attach(a,oldOutput);attach(b,nextOutput);
            var hook=de.robv.android.xposed.XposedHelpers.registry.get("Decoder.start");
            var p=new XC_MethodHook.MethodHookParam();p.method=Decoder.class.getMethod("start");p.thisObject=b;p.args=new Object[0];
            Runnable start=()->{
                try {hook.before(p);b.start();hook.after(p);} catch(Throwable t){throw new AssertionError(t);}
            };
            if(event.equals("worker")){
                var task=new java.util.concurrent.FutureTask<Void>(start,null);
                new Thread(task).start();task.get();
            } else start.run();
            assertSame(a,((WeakReference<?>)get(APP,"activeIjkRef")).get());
            assertFalse((Boolean)method(APP,"hasPlayingVideo",Activity.class).invoke(null,act));
            long before=(Long)get(APP,"playbackGeneration");
            shown[0]=nextOutput; // No second setSurface or start.
            if(event.equals("focus")){
                method(APP,"hookPlayerActivityLifecycle").invoke(null);
                var focus=new XC_MethodHook.MethodHookParam();focus.thisObject=act;focus.args=new Object[]{true};
                de.robv.android.xposed.XposedHelpers.registry.get("Activity.onWindowFocusChanged").after(focus);
            } else if(event.equals("leave")) {
                method(APP,"tryEnterNativePip",Activity.class).invoke(null,act);
                assertTrue(act.isInPictureInPictureMode());
            }
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(b,((WeakReference<?>)get(APP,"activeIjkRef")).get());
            assertEquals(before+1,get(APP,"playbackGeneration"));
            assertTrue((Boolean)get(APP,"ijkPlaying"));
            if(!event.equals("leave")) assertEquals(Boolean.TRUE,((Map<?,?>)get(APP,"appliedAutoEnter")).get(act));
        } finally {oldOutput.release();nextOutput.release();oldTexture.release();nextTexture.release();}
    }
    @Test public void disableWhilePinnedRestoresTransport() throws Throwable {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        var media=(PipBridgeMedia)get(APP,"MEDIA");
        try(var owner=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=owner.get();act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));pip.enter(act);
            method(APP,"hookIjkMediaPlayer",ClassLoader.class).invoke(null,Decoder.class.getClassLoader());
            Decoder a=new Decoder("pinned");set(APP,"activeIjkRef",new WeakReference<>(a));
            method(APP,"syncMediaSessionState").invoke(null);
            var fallback=field(PipBridgeMedia.class,"fallback");assertNotNull(fallback.get(media));
            assertTrue(capturePause(a));
            // XSharedPreferences in the isolated classpath is unreadable.
            method(APP,"reloadConfig").invoke(null);
            assertFalse(NativePipBridgeHook.bridgeEnabled());
            assertFalse(pip.active());assertNull(fallback.get(media));assertFalse(capturePause(a));
            assertEquals(1,a.paused);
        } finally {media.release();}
    }
    public static class WakeActivity extends Activity {
        Runnable autoStart;
        @Override protected void onResume() {
            super.onResume();
            if (autoStart != null) autoStart.run();
        }
    }
    public static final class WakeCallback extends MediaSession.Callback {
        boolean intendsPlay;
        int pauses, starts;
        @Override public void onPause() { intendsPlay=false; pauses++; }
        @Override public void onPlay() {
            if (!intendsPlay) { intendsPlay=true; starts++; }
        }
    }
    @Test public void pauseSurvivesActivityResume() throws Throwable {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        var media=(PipBridgeMedia)get(APP,"MEDIA");
        var shared=new MediaSession(ctx,"sleep");
        var callback=new WakeCallback();
        method(APP,"guardMediaSessionCallbackClass",Class.class).invoke(null,WakeCallback.class);
        var play=de.robv.android.xposed.XposedHelpers.registry.get("WakeCallback.onPlay");
        var request=new XC_MethodHook.MethodHookParam();
        request.thisObject=callback;request.args=new Object[0];
        shared.setCallback(callback);media.callback(shared,callback);shared.setActive(true);
        var session=shared.getController();
        activate(session,BILI);
        shadowOf(session).setPlaybackState(state(PlaybackState.STATE_PAUSED,10));
        try(var owner=Robolectric.buildActivity(WakeActivity.class).setup()) {
            WakeActivity act=owner.get();
            act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));pip.enter(act);
            Decoder pinned=new Decoder("pinned");
            set(APP,"activeIjkRef",new WeakReference<>(pinned));
            method(APP,"ijkPause").invoke(null);
            var hook=(XC_MethodHook)method(APP,"playerStartHook",boolean.class).invoke(null,false);
            int[] calls={0};
            act.autoStart=()->{
                try {
                    var p=new XC_MethodHook.MethodHookParam();p.method=Decoder.class.getMethod("start");
                    p.thisObject=pinned;p.args=new Object[0];
                    hook.before(p);
                    if (!Boolean.TRUE.equals(p.getObjectExtra("skipStart"))) calls[0]++;
                    hook.after(p);
                } catch(Throwable e) {throw new AssertionError(e);}
            };
            try {
                owner.pause().resume();
                assertTrue(act.isInPictureInPictureMode());
                assertEquals("Activity resume must not replay the paused item",0,calls[0]);
                assertTrue((Boolean)get(APP,"userPausedInPip"));
                shadowOf(Looper.getMainLooper()).idle();
                var normalize=method(APP,"correctBiliPlaybackState",PlaybackState.class);
                var playing=state(PlaybackState.STATE_PLAYING,10);
                var fixed=(PlaybackState)normalize.invoke(null,playing);
                assertEquals("A blocked restart must not advertise playback",PlaybackState.STATE_PAUSED,fixed.getState());
                assertEquals(10000,fixed.getPosition());
                assertEquals(playing.getActions(),fixed.getActions());
                assertEquals(0f,fixed.getPlaybackSpeed(),0f);
                var next=state(PlaybackState.STATE_PLAYING,11);
                assertSame(next,normalize.invoke(null,next));
                // The app can commit its internal playing flag AFTER a posted pause.
                callback.intendsPlay=true;
                play.before(request);callback.onPlay();
                assertEquals("A single user play must reach the paused decoder",1,callback.starts);
                assertEquals(1,callback.pauses);
                assertSame(playing,normalize.invoke(null,playing));
                play.before(request);callback.onPlay();
                assertEquals("No second synchronization",1,callback.pauses);
                method(APP,"ijkPause").invoke(null);
                owner.pause().resume();
                shadowOf(session).setPlaybackState(state(PlaybackState.STATE_PAUSED,11));
                play.before(request);callback.onPlay();
                assertEquals("Do not pause the next item",1,callback.pauses);
                shadowOf(session).setPlaybackState(state(PlaybackState.STATE_PAUSED,10));
                act.autoStart.run();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("Manual start remains available",1,calls[0]);
                assertFalse((Boolean)get(APP,"userPausedInPip"));
                owner.pause().resume();
                assertEquals("Playing item is not blocked",2,calls[0]);
                method(APP,"ijkPause").invoke(null);
                method(APP,"newPlayback").invoke(null);
                owner.pause().resume();
                assertEquals("Pause must not outlive its source",3,calls[0]);
            } finally {pip.exit(act);}
        } finally {
            media.callback(shared,null);shadowOf(manager).clearControllers();shared.release();media.release();
        }
    }
    public static class StoryVideoActivity extends Activity {}
    public static class DmEngine {
        List<String> events=new ArrayList<>();
        public void nativeSendMessageAsync(long pointer, byte[] msg, Object callback) {
            events.add(ChronosFrame.parse(msg).json);
        }
    }
    @Test public void storyTracksUsePipCanvasAndRestore() throws Exception {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        var message=method(APP,"processChronosMessage",byte[].class);
        var overlays=method(APP,"sendChronosOverlays",Object.class,long.class,boolean.class,PipConfig.class);
        var engine=new DmEngine();
        String rect="{\"origin\":[0,86],\"size\":[360,540]}";
        String frame="{\"method\":\"OnDanmakuConfigChanged\",\"args\":{\"visible_rect\":"+rect+"}}";
        String area=frame.replace("\"visible_rect\":"+rect,"\"screen_occupancy\":0.8");
        try(var owner=Robolectric.buildActivity(StoryVideoActivity.class).setup()) {
            StoryVideoActivity act=owner.get();
            set(APP,"targetPkg",BILI);set(APP,"config",config());
            set(APP,"userDanmakuVisibleBeforePip",true);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));
            assertNull(message.invoke(null,area.getBytes()));
            assertNull(message.invoke(null,frame.getBytes()));
            pip.enter(act);
            try {
                android.view.View surface=new android.view.View(act);
                set(APP,"cachedPipVideoViewRef",new WeakReference<>(surface));
                float density=surface.getResources().getDisplayMetrics().density;
                for(int w:new int[]{490,760,360}){
                    int h=w*16/9;
                    set(APP,"lastAppliedViewportW",w);set(APP,"lastAppliedViewportH",h);
                    byte[] updated=(byte[])message.invoke(null,frame.getBytes());
                    assertNotNull("independent Story rectangle",updated);
                    var box=new org.json.JSONObject(ChronosFrame.parse(updated).json).getJSONObject("args").getJSONObject("visible_rect");
                    double y=box.getJSONArray("origin").getDouble(1);
                    assertTrue(y>=0 && y<=6);
                    assertEquals(w,box.getJSONArray("size").getDouble(0)*density,1);
                    assertEquals(h,(box.getJSONArray("size").getDouble(1)+y)*density,1);
                }
                String both=frame.replace("\"visible_rect\":","\"screen_occupancy\":0.8,\"visible_rect\":");
                byte[] result=(byte[])message.invoke(null,both.getBytes());
                assertNotNull(result);
                assertFalse(ChronosFrame.parse(result).json.contains("[0,86]"));
                assertNull(message.invoke(null,frame.replace("OnDanmakuConfigChanged","OtherEvent").getBytes()));
                assertNull(message.invoke(null,frame.replace("[360,540]","[0,0]").getBytes()));
                set(APP,"userDanmakuVisibleBeforePip",false);
                assertNull(message.invoke(null,frame.getBytes()));
                set(APP,"userDanmakuVisibleBeforePip",true);
                set(APP,"lastAppliedViewportH",200);
                assertNull(message.invoke(null,frame.getBytes()));
                set(APP,"targetPkg",PipConstants.BILI_HD_PACKAGE);set(APP,"lastAppliedViewportH",680);
                assertNull(message.invoke(null,frame.getBytes()));
                set(APP,"targetPkg",BILI);
                overlays.invoke(null,engine,1L,true,null);
                assertTrue(engine.events.stream().anyMatch(v->v.contains("screen_occupancy")));
                assertTrue(engine.events.stream().anyMatch(v->v.contains("visible_rect")&&!v.contains("[0,86]")));
                engine.events.clear();
                pip.exit(act);
                overlays.invoke(null,engine,1L,false,config());
                assertTrue(engine.events.contains(frame));
                try(var other=Robolectric.buildActivity(Activity.class).setup()) {
                    Activity detail=other.get();
                    set(APP,"activePlayerActivityRef",new WeakReference<>(detail));
                    pip.enter(detail);
                    try {
                        assertNull(message.invoke(null,frame.getBytes()));
                        engine.events.clear();
                        overlays.invoke(null,engine,1L,true,null);
                        assertFalse(engine.events.stream().anyMatch(v->v.contains("visible_rect")));
                    } finally { pip.exit(detail); }
                }
            } finally {
                pip.exit(act);
                set(APP,"lastAppliedViewportW",0);set(APP,"lastAppliedViewportH",0);
                set(APP,"cachedPipVideoViewRef",new WeakReference<>(null));
            }
        }
    }
    @Test public void otherDecoder() throws Throwable {
        var session=(PipBridgeSession<Activity>)get(APP,"PIP");
        var media=(PipBridgeMedia)get(APP,"MEDIA");
        try (var owner=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=owner.get();act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());assertTrue(act.isInPictureInPictureMode());
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));session.enter(act);
            Decoder a=new Decoder("pinned"), b=new Decoder("other");
            set(APP,"activeIjkRef",new WeakReference<>(a));set(APP,"userPausedInPip",true);
            method(APP,"syncMediaSessionState").invoke(null);
            var fallback=field(PipBridgeMedia.class,"fallback");
            MediaSession old=(MediaSession)fallback.get(media);assertNotNull(old);
            var hook=(XC_MethodHook)method(APP,"playerStartHook",boolean.class).invoke(null,false);
            var p=new XC_MethodHook.MethodHookParam();p.method=Decoder.class.getMethod("start");p.thisObject=b;p.args=new Object[0];
            hook.before(p);b.start();hook.after(p);
            var active=(Decoder)((WeakReference<?>)get(APP,"activeIjkRef")).get();
            var replacement=(MediaSession)fallback.get(media);assertNotNull(replacement);
            assertTrue(session.owns(act));assertSame(a,active);assertSame(old,replacement);
            assertTrue((Boolean)get(APP,"userPausedInPip"));
            method(APP,"ijkPause").invoke(null);
            System.out.println("Non-owner decoder start: owner unchanged="+session.owns(act)+" activePlayer="+active.name+" fallback replaced="+(old!=replacement)+" pause counts pinned="+a.paused+" other="+b.paused);
            assertEquals(1,a.paused);assertEquals(0,b.paused);
            session.exit(act);
        }finally{media.release();}
    }
    private static String token(MediaController session) throws Exception {
        // v113 has no item stamp. Its receiver ignores both new extras.
        try { return (String)method(PipWindow.class,"itemToken",MediaController.class).invoke(null,session); }
        catch(NoSuchMethodException v113){ return ""; }
    }
    @Test public void delayedCloseAcrossEpisode() throws Throwable { closeAfter(75,true,true); }
    @Test public void closeSameMetadataNewQueue() throws Throwable { closeAfter(75,false,true); }
    @Test public void closeSameQueueNewDecoderSource() throws Throwable { closeAfter(75,true,false); }
    @Test public void immediateClose() throws Throwable { closeAfter(0,false,false); }
    @Test public void closeNearExpiry() throws Throwable { closeAfter(799,false,false); }
    @Test public void closeExpired() throws Throwable { closeAfter(801,false,false); }
    private void closeAfter(int delay,boolean sourceChanged,boolean queueChanged) throws Throwable {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        var media=(PipBridgeMedia)get(APP,"MEDIA");
        var shared=new MediaSession(ctx,"same-player");
        var session=shared.getController();
        try(var owner=Robolectric.buildActivity(Activity.class).setup()) {
            Activity act=owner.get();act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());assertTrue(act.isInPictureInPictureMode());
            set(APP,"bridgeInstalled",true);set(APP,"config",config());set(APP,"targetPkg",BILI);set(SYS,"cachedConfig",config());
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));pip.enter(act);
            Decoder ijk=new Decoder("reused");
            set(APP,"activeIjkRef",new WeakReference<>(ijk));set(APP,"playbackGeneration",10L);
            var cb=new MediaSession.Callback(){};
            shared.setCallback(cb);media.callback(shared,cb);shared.setActive(true);
            activate(session,BILI);Shell shell=new Shell(session);
            set(SYS,"activeMenuControllerRef",new WeakReference<>(shell));set(SYS,"activePipPkg",BILI);
            var generation=(Long)method(SYS,"bindPlayback",MediaController.class,PlaybackState.class,MediaMetadata.class)
                .invoke(null,session,session.getPlaybackState(),session.getMetadata());
            method(APP,"ensureConfigReceiver",Context.class).invoke(null,ctx);
            long now=android.os.SystemClock.uptimeMillis();
            set(APP,"lastPipEnteredUptimeMs",now-100);
            var signal=new android.content.Intent(PipConstants.ACTION_PIP_CLOSED)
                 .setPackage(BILI).addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
                 .putExtra("media_token",session.getSessionToken())
                 .putExtra("item",token(session)).putExtra("sent_ns",android.os.SystemClock.elapsedRealtimeNanos())
                 .putExtra("activity",act.getComponentName().getClassName()).putExtra("time",now);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(delay));
            // Simulate completion of setDataSource() on the same player before app thread receives the broadcast.
            method(APP,"hookIjkMediaPlayer",ClassLoader.class).invoke(null,Decoder.class.getClassLoader());
            var update=new XC_MethodHook.MethodHookParam();update.thisObject=ijk;
            if(sourceChanged)de.robv.android.xposed.XposedHelpers.registry.get("Decoder.setDataSource").before(update);
            assertEquals(sourceChanged?11L:10L,get(APP,"playbackGeneration"));set(APP,"userPausedInPip",false);
            if(queueChanged)shadowOf(session).setPlaybackState(state(PlaybackState.STATE_PLAYING,11));
            if(queueChanged&&sourceChanged)shadowOf(session).setMetadata(item("new episode"));
            var receiver=shadowOf(RuntimeEnvironment.getApplication()).getRegisteredReceivers().stream()
                .filter(r->r.getIntentFilter().hasAction(PipConstants.ACTION_PIP_CLOSED)).findFirst().orElseThrow();
            receiver.getBroadcastReceiver().onReceive(ctx,signal);
            var held=(PipBridgeSession.Pause)get(APP,"closedPlayback");
            boolean same=(Boolean)method(SYS,"samePlayer",Object.class,MediaController.class,long.class)
                .invoke(null,shell,session,generation);
            assertEquals(!queueChanged,same);
            if(queueChanged || sourceChanged || delay>800){
                assertNull(held);assertEquals(0,ijk.paused);
            } else {
                assertNotNull(held);assertTrue(held.owns(act,ijk,10L));assertEquals(1,ijk.paused);
                receiver.getBroadcastReceiver().onReceive(ctx,signal);
                assertSame(held,get(APP,"closedPlayback"));
            }
            pip.exit(act);
        }finally{media.callback(shared,null);media.release();shared.release();shadowOf(manager).clearControllers();}
    }
    public static class AbstractDecoder {}
    public static class ProxyDecoder {
        int paused;
        public void pause(){paused++;}
    }
    static boolean capturePause(Object player) {
        try {
            var p=new XC_MethodHook.MethodHookParam(); p.thisObject=player;p.args=new Object[0];p.method=player.getClass().getMethod("pause");
            p.setResult(Boolean.TRUE);
            var hook=de.robv.android.xposed.XposedHelpers.registry.get(player.getClass().getSimpleName()+".pause");
            if(hook!=null)hook.before(p);
            if(p.getResult()!=null) ((Method)p.method).invoke(player);
            return p.getResult()==null;
        } catch(Throwable ex) { throw new AssertionError(ex); }
    }
    @Test public void focusDisabled() throws Throwable {
        var pip=(PipBridgeSession<Activity>)get(APP,"PIP");
        try(var owner=Robolectric.buildActivity(Activity.class).setup()){
            Activity act=owner.get();act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());assertTrue(act.isInPictureInPictureMode());
            var p=ctx.getSharedPreferences("focus",0);
            p.edit().putBoolean(PipConstants.appKey(BILI,PipConstants.SUFFIX_OVERRIDE),true)
                .putBoolean(PipConstants.appKey(BILI,PipConstants.SUFFIX_AUDIO_GUARD),false).commit();
            var cfg=PipConfig.resolve(p,BILI);assertFalse(cfg.audioFocusGuard);assertTrue(cfg.fallbackNativePip);
            set(APP,"bridgeInstalled",true);set(APP,"config",cfg);set(APP,"targetPkg",BILI);
            set(APP,"activePlayerActivityRef",new WeakReference<>(act));pip.enter(act);
            set(AppPipHook.class,"config",cfg);set(AppPipHook.class,"inPip",true);set(AppPipHook.class,"pipActivityRef",new WeakReference<>(act));
            Decoder a=new Decoder("pinned"),other=new Decoder("other"); ProxyDecoder proxy=new ProxyDecoder();
            set(APP,"activeIjkRef",new WeakReference<>(a));set(APP,"userPausedInPip",false);
            method(APP,"hookIjkMediaPlayer",ClassLoader.class).invoke(null,Decoder.class.getClassLoader());
            assertFalse(AppPipHook.protectsVideoAudio());
            var listener=Class.forName("com.local.colorpip.xposed.PipBridgeAudio$Guard").getDeclaredConstructors()[0];
            listener.setAccessible(true);
            int[] calls={0}; boolean[] blocked={false};
            android.media.AudioManager.OnAudioFocusChangeListener delegate=loss->{calls[0]++;blocked[0]=capturePause(a);};
            var guard=(android.media.AudioManager.OnAudioFocusChangeListener)listener.newInstance(delegate);
            ((Map)get(PipBridgeAudio.class,"granted")).put(guard,true);
            guard.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            assertEquals(1,calls[0]);assertFalse(blocked[0]);assertEquals(1,a.paused);
            assertFalse(capturePause(other));assertFalse(capturePause(proxy));
            System.out.println("Focus guard off, LOSS_TRANSIENT: delegated="+calls[0]+" hooked IJK pause suppressed="+blocked[0]+" pinned pauses="+a.paused+" unrelated direct pauses="+other.paused+" unrelated proxy pauses="+proxy.paused);
            set(APP,"config",config()); set(AppPipHook.class,"config",config());
            assertTrue(AppPipHook.protectsVideoAudio());assertTrue(capturePause(a));
            assertFalse(capturePause(other));assertFalse(capturePause(proxy));
            guard.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            assertEquals(1,calls[0]);
            set(APP,"userPausedInPip",true);assertFalse(capturePause(a));assertEquals(2,a.paused);
            pip.exit(act);
        }
    }
    @Test public void preloadAspect() throws Exception {
        var a=MediaCodec.createDecoderByType("video/avc");var b=MediaCodec.createDecoderByType("video/avc");
        var ta=new SurfaceTexture(false);var tb=new SurfaceTexture(false);var sa=new TestSurface(ta);var sb=new TestSurface(tb);
        try {
            var configure=method(AppPipHook.class,"configureSession",MediaCodec.class,Surface.class,MediaFormat.class);
            var aspect=method(APP,"buildAspectRational");
            set(AppPipHook.class,"pipOutput",new WeakReference<>(sa));
            configure.invoke(null,a,sa,MediaFormat.createVideoFormat("video/avc",1920,1080));
            var before=(Rational)aspect.invoke(null);
            configure.invoke(null,b,sb,MediaFormat.createVideoFormat("video/avc",1080,1920));
            var after=(Rational)aspect.invoke(null);
            System.out.println("Configured second codec, no frame, pip output unchanged. Aspect before="+before+" after="+after);
            assertEquals(new Rational(16,9),before);assertEquals(before,after);
            Object candidate=get(AppPipHook.class,"binding");
            var codec=field(candidate.getClass(),"session").get(candidate);
            var frame=method(AppPipHook.class,"noteFrame",codec.getClass());
            frame.invoke(null,codec);assertEquals(before,aspect.invoke(null));
            set(AppPipHook.class,"pipOutput",new WeakReference<>(sb));
            frame.invoke(null,codec);assertEquals(new Rational(9,16),aspect.invoke(null));
        }finally{a.release();b.release();sa.release();sb.release();ta.release();tb.release();}
    }
}
