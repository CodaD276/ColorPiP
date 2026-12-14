package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.media.MediaFormat;
import android.media.MediaCodec;
import android.media.session.PlaybackState;
import android.media.session.MediaSession;
import android.media.session.MediaController;
import static org.robolectric.Shadows.shadowOf;
import android.view.*;
import android.os.*;
import android.widget.*;
import android.animation.*;
import java.lang.reflect.*;
import java.util.List;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.ui.IosLiquidGlassDrawable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GlassAudit {
    static Field field(Class<?> type, String name) throws Exception {
        Field f=type.getDeclaredField(name); f.setAccessible(true); return f;
    }
    static Method method(Class<?> type,String name,Class<?>... types) throws Exception {
        Method m=type.getDeclaredMethod(name,types); m.setAccessible(true); return m;
    }
    static final class RenderSurface extends Surface {
        RenderSurface(SurfaceTexture tex) {super(tex);}
        @Override public boolean isValid(){return true;}
    }
    @Test public void changesToFormatWithoutReconfiguration() throws Exception {
        Class<?> hook=AppPipHook.class;
        Method attach=method(hook,"configureSession",MediaCodec.class,Surface.class,MediaFormat.class);
        Method detach=method(hook,"retireSession",MediaCodec.class);
        MediaCodec codec=MediaCodec.createDecoderByType("video/avc");
        SurfaceTexture texture=new SurfaceTexture(false);
        Surface surface=new RenderSurface(texture);
        try {
            for(String input:List.of("video/dolby-vision","video/hevc","video/avc")){
                MediaFormat fmt=MediaFormat.createVideoFormat(input,1920,1080);
                if(input.equals("video/hevc")) fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG);
                if(input.equals("video/avc")) fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                Object session=attach.invoke(null,codec,surface,fmt);
                String before=AppPipHook.surfaceTransfer(surface);
                MediaFormat raw=MediaFormat.createVideoFormat("video/raw",1920,1080);
                int ct = input.equals("video/avc")? MediaFormat.COLOR_TRANSFER_LINEAR: MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
                raw.setInteger(MediaFormat.KEY_COLOR_TRANSFER,ct);
                method(hook,"updateSessionFromFormat",session.getClass(),MediaFormat.class).invoke(null,session,raw);
                String after=AppPipHook.surfaceTransfer(surface);
                assertEquals(input.equals("video/avc")?"unknown":before,after);
                assertFalse(PipOptics.useDecoder(after,0));
                assertFalse(PipOptics.useDecoder(after,80));
                if(input.equals("video/avc")){
                    raw.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                    method(hook,"updateSessionFromFormat",session.getClass(),MediaFormat.class).invoke(null,session,raw);
                    assertTrue(PipOptics.useDecoder(AppPipHook.surfaceTransfer(surface),80));
                    assertFalse(PipOptics.useDecoder(AppPipHook.surfaceTransfer(surface),126));
                }
            }
        } finally {detach.invoke(null,codec);codec.release();surface.release();texture.release();}
    }
    @Test public void disabledWithPending() {
        PipSampling<String> s=new PipSampling<>();
        s.publish("frame A");assertTrue(s.schedule());int token=s.start(true);assertTrue(token>=0);
        s.disable();assertNull(s.lens());boolean accepted=s.complete(token);
        assertFalse(accepted);
        assertNull(s.lens());
        assertFalse(s.coversVideo());
        assertFalse(s.schedule());
        s.invalidate(false);
        assertFalse(s.schedule());
        s.invalidate(true);
        assertTrue(s.schedule());
        assertTrue(s.complete(s.start(true)));
        s.publish("new video");
        assertTrue(s.coversVideo());
        assertEquals("new video",s.lens());
    }
    @Test public void lateHideAfterLocalRestart() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            Class<?> cls=PipGlassSession.class;
            PipGlassSession.enter(a,PipConfig.defaults(),()->null,()->null);
            try {
                Object first=field(cls,"active").get(null);
                field(cls,"menuBounds").set(first,new int[]{0,0,64,64});
                SystemClock.sleep(1);
                long sent=SystemClock.elapsedRealtimeNanos();
                Intent hide=new Intent(PipGlassSession.ACTION).putExtra("sequence",sent).putExtra("exit_fade_ms",140L);
                SystemClock.sleep(1);
                method(cls,"restart").invoke(first);
                Object next=field(cls,"active").get(null);
                assertNotSame(next,first);
                BroadcastReceiver rx=(BroadcastReceiver)field(cls,"menu").get(next);
                rx.onReceive(a,hide);
                assertNull(field(cls,"menuBounds").get(next));
                Intent show=new Intent(PipGlassSession.ACTION)
                        .putExtra("width",400).putExtra("height",250)
                        .putExtra("bounds",new int[]{0,0,64,64});
                rx.onReceive(a,show.putExtra("sequence",sent-1));
                assertNull(field(cls,"menuBounds").get(next));
                rx.onReceive(a,show.putExtra("sequence",SystemClock.elapsedRealtimeNanos()));
                assertNotNull(field(cls,"menuBounds").get(next));
                rx.onReceive(a,hide);
                assertNotNull(field(cls,"menuBounds").get(next));
                PipGlassSession.enter(a,PipConfig.defaults(),()->null,()->null);
                Object other=field(cls,"active").get(null);
                SystemClock.sleep(1);
                rx.onReceive(a,show.putExtra("sequence",SystemClock.elapsedRealtimeNanos()));
                assertNull(field(cls,"menuBounds").get(other));
            } finally {PipGlassSession.exit();}
        }
    }
    static final class MockMenu extends FrameLayout {
        ValueAnimator mMenuContainerAnimator=new ValueAnimator(){@Override public boolean isRunning(){return true;}};
        MockMenu(Context c){super(c);}
    }
    static final class CountingActivity extends Activity {
        int shows, hides;
        @Override public void sendBroadcast(Intent i) {
            if(PipGlassSession.ACTION.equals(i.getAction())){
                if(i.hasExtra("exit_fade_ms"))hides++;else shows++;
            }
        }
    }
    @Test public void reopenDuringFade() throws Exception {
        try(var host=Robolectric.buildActivity(CountingActivity.class).setup()){
            CountingActivity owner=host.get();MockMenu menu=new MockMenu(owner);
            owner.setContentView(menu);
            View control=new View(owner);
            control.setBackground(IosLiquidGlassDrawable.forCircleButton(1,1f));
            menu.addView(control,60,60);menu.layout(0,0,400,250);control.layout(40,20,100,80);
            PipMenuLayer layer=PipMenuLayer.install(menu,null,null,0);
            Class<?> cls=PipGlassMenu.class;
            Method publish=method(cls,"publishMenuGlass",ViewGroup.class,List.class,int.class);
            menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE,true);
            try {
                PipGlassMenu.show(menu,layer,"probe",null,true,List.of(control),PipGlassProfile.DEFAULT);
                publish.invoke(null,menu,List.of(control),3);
                field(cls,"sourceAcknowledged").set(null,true);
                field(cls,"biliUsesTaskFrame").set(null,true);
                PipMenuCapture capture=new PipMenuCapture(menu,layer,null,null,10000);
                field(cls,"menuCapture").set(null,capture);
                assertEquals(1,owner.shows);
                for(int i=1;i<=30;i++) {
                    menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE,false);
                    PipGlassMenu.concealMenuGlass(menu,140);
                    assertTrue(capture.holding);
                    assertEquals(i,owner.hides);
                    menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE,true);
                    if(i%2==0) PipGlassMenu.follow(menu,null,true);
                    else PipGlassMenu.show(menu,layer,"probe",null,true,List.of(control),PipGlassProfile.DEFAULT);
                    publish.invoke(null,menu,List.of(control),3);
                    assertFalse(capture.holding);
                    assertEquals(1+i,owner.shows);
                    field(cls,"sourceAcknowledged").set(null,true);
                    publish.invoke(null,menu,List.of(control),-1);
                    assertEquals(1+i,owner.shows);
                }
            } finally { PipGlassMenu.dismiss(); }
        }
    }
    static class FailingCanvas extends Canvas {
        int underlays, lensDraws;
        @Override public boolean isHardwareAccelerated() {return true;}
        @Override public void drawBitmap(Bitmap b, Rect s, Rect d, Paint p){underlays++;}
        @Override public void drawRenderNode(RenderNode node){
            if(++lensDraws==1)throw new IllegalArgumentException("Injected one-time lens failure");
        }
    }
    @Test public void realPublishAndDrawAfterFallback() throws Exception {
        try(var host=Robolectric.buildActivity(CountingActivity.class).setup()){
            CountingActivity owner=host.get();MockMenu menu=new MockMenu(owner);
            owner.setContentView(menu);menu.layout(0,0,400,250);
            PipMenuLayer layer=PipMenuLayer.install(menu,null,null,0);
            PipMenuCapture capture=new PipMenuCapture(menu,layer,null,null,10000);
            try {
                capture.update(new int[]{10,10,80,80},new float[]{.5f},400,250,PipGlassProfile.DEFAULT);
                PipSampling<?> sampling=(PipSampling<?>)field(PipMenuCapture.class,"sampling").get(capture);
                Class<?> sampleType=Class.forName(PipMenuCapture.class.getName()+"$Sample");
                Constructor<?> ctor=sampleType.getDeclaredConstructor(Bitmap.class,boolean.class);
                ctor.setAccessible(true);
                Method publish=method(PipMenuCapture.class,"publish",int.class,sampleType);
                FailingCanvas canvas=new FailingCanvas();
                int a=sampling.start(true); assertTrue(a>=0);
                publish.invoke(capture,a,ctor.newInstance(Bitmap.createBitmap(400,250,Bitmap.Config.ARGB_8888),true));
                int b=sampling.start(true);assertTrue(b>=0);
                capture.draw(canvas);
                assertNull(sampling.lens());
                String failStatus=PipOptics.status();
                Bitmap late=Bitmap.createBitmap(400,250,Bitmap.Config.ARGB_8888);
                publish.invoke(capture,b,ctor.newInstance(late,true));
                assertNull(sampling.lens());
                assertTrue(late.isRecycled());
                capture.draw(canvas);capture.draw(canvas);
                assertEquals(failStatus,PipOptics.status());
                assertFalse(sampling.coversVideo());
                assertEquals(1,canvas.lensDraws);
                assertEquals(1,canvas.underlays);
                assertFalse(sampling.schedule());
                sampling.invalidate(true);
                assertTrue(sampling.schedule());
                int token=sampling.start(true);
                publish.invoke(capture,token,ctor.newInstance(Bitmap.createBitmap(400,250,Bitmap.Config.ARGB_8888),true));
                capture.draw(canvas);
                assertEquals(2,canvas.underlays);
                assertEquals(2,canvas.lensDraws);
                capture.hold();
                capture.draw(canvas);
                assertEquals(2,canvas.underlays);
                assertEquals(3,canvas.lensDraws);
                capture.resume();
                method(PipMenuCapture.class,"allowVideo",boolean.class).invoke(capture,false);
                int next=sampling.start(true);
                publish.invoke(capture,next,ctor.newInstance(Bitmap.createBitmap(400,250,Bitmap.Config.ARGB_8888),true));
                capture.draw(canvas);
                assertEquals(2,canvas.underlays);
                assertEquals(4,canvas.lensDraws);
            } finally {capture.close();}
        }
    }
    @Test public void refreshWithDisabledAndEnabledVideoSampling() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            Class<?> cls=PipGlassSession.class;
            PipGlassSession.enter(a,PipConfig.defaults(),()->null,()->null);
            try {
                Object first=field(cls,"active").get(null);
                field(cls,"menuBounds").set(first,new int[]{0,0,64,64});
                field(cls,"source").set(first,new SurfaceView(a));
                field(cls,"ijk").set(first,new Object());
                field(cls,"staticReason").set(first,"视频取样已关闭");
                int[] profile=PipGlassProfile.DEFAULT.toVideoValues();
                profile[0]=0;
                field(cls,"glassProfile").set(first,PipGlassProfile.fromValues(profile,PipGlassProfile.DEFAULT));
                SystemClock.sleep(1);
                long sent=SystemClock.elapsedRealtimeNanos();
                Intent next=new Intent(PipGlassSession.ACTION).putExtra("sequence",sent).putExtra("width",400).putExtra("height",250)
                    .putExtra("bounds",new int[]{0,0,64,64}).putExtra("glass_profile",PipGlassProfile.DEFAULT.toVideoValues());
                BroadcastReceiver rx=(BroadcastReceiver)field(cls,"menu").get(first);
                rx.onReceive(a,next);
                Object active=field(cls,"active").get(null);
                assertNotSame(first,active);
                assertTrue(((PipGlassProfile)field(cls,"glassProfile").get(active)).samplesVideo());
                assertNull(field(cls,"staticReason").get(active));
                field(cls,"source").set(active,new SurfaceView(a));
                field(cls,"ijk").set(active,new Object());
                SystemClock.sleep(1);
                next.putExtra("sequence",SystemClock.elapsedRealtimeNanos()).putExtra("glass_profile",profile);
                rx.onReceive(a,next);
                Object last=field(cls,"active").get(null);
                assertNotSame(active,last);
                assertFalse(((PipGlassProfile)field(cls,"glassProfile").get(last)).samplesVideo());
            } finally {PipGlassSession.exit();}
        }
    }
    @Test public void steadyScheduling() throws Exception {
        try(var host=Robolectric.buildActivity(CountingActivity.class).setup()){
            CountingActivity owner=host.get();
            MockMenu menu=new MockMenu(owner);
            owner.setContentView(menu);
            PipMenuLayer layer=PipMenuLayer.install(menu,null,null,0);
            PipMenuCapture capture=new PipMenuCapture(menu,layer,null,null,10000);
            MediaSession session=new MediaSession(owner,"sampling");
            try {
                MediaController controller=session.getController();
                shadowOf(controller).setPlaybackState(new PlaybackState.Builder()
                        .setState(PlaybackState.STATE_STOPPED,0,0f).build());
                capture.follow(controller);
                PipSampling<?> sampling=(PipSampling<?>)field(PipMenuCapture.class,"sampling").get(capture);
                assertTrue(sampling.paused);
                MediaController.Callback cb=(MediaController.Callback)field(PipMenuCapture.class,"changes").get(capture);
                cb.onPlaybackStateChanged(null);
                assertFalse(sampling.paused);
                for(int state:new int[]{PlaybackState.STATE_PAUSED,PlaybackState.STATE_STOPPED,
                        PlaybackState.STATE_ERROR,PlaybackState.STATE_PLAYING,PlaybackState.STATE_BUFFERING}){
                    cb.onPlaybackStateChanged(new PlaybackState.Builder().setState(state,500,1f).build());
                    PipSampling<Object> gate=new PipSampling<>();
                    gate.paused=sampling.paused;
                    int permitted=0;
                    Object same=new Object();
                    for(int i=0;i<1024;i++) {
                        if(!gate.schedule())continue;
                        int token=gate.start(true);
                        assertTrue(token>=0);
                        assertTrue(gate.complete(token));
                        gate.publish(same);
                        permitted++;
                    }
                    boolean moving=state==PlaybackState.STATE_PLAYING || state==PlaybackState.STATE_BUFFERING;
                    assertEquals(moving?1024:1,permitted);
                    assertEquals(moving,gate.coversVideo());
                    System.out.println("SCHEDULE state="+state+" permits="+permitted+"/1024");
                }
                int stale=sampling.start(true);
                assertTrue(stale>=0);
                cb.onSessionDestroyed();
                assertFalse(sampling.complete(stale));
                assertFalse(sampling.schedule());
                assertFalse(sampling.coversVideo());
                MediaSession replacement=new MediaSession(owner,"replacement");
                try {
                    capture.follow(replacement.getController());
                    cb.onSessionDestroyed();
                    assertTrue(sampling.start(true)>=0);
                } finally { replacement.release(); }
            } finally {
                capture.close();
                session.release();
            }
        }
    }
}
