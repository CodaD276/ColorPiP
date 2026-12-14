package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.SurfaceView;
import java.util.function.Supplier;
import org.robolectric.Robolectric;
import android.content.SharedPreferences;
import android.view.View;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ReviewTest {
    private static void set(String name, Object value) throws Exception {
        Field f = NativePipBridgeHook.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    @Test public void landscapeHandoffKeepsVideoAspectUntilMetadataReturns() throws Exception {
        Method remember = NativePipBridgeHook.class.getDeclaredMethod("rememberSubmittedAspect",
                Activity.class, android.util.Rational.class);
        Method ratio = NativePipBridgeHook.class.getDeclaredMethod("buildAspectRational");
        remember.setAccessible(true);
        ratio.setAccessible(true);
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity owner = controller.get();
            SurfaceView video = new SurfaceView(owner);
            owner.setContentView(video);
            set("targetPkg", PipConstants.BILI_PACKAGE);
            set("activePlayerActivityRef", new WeakReference<>(owner));
            set("entryVideo", video);
            set("playbackGeneration", 4L);
            var landscape = new android.util.Rational(16, 9);
            remember.invoke(null, owner, landscape);
            // The surface may still span the whole display, or be partway through rotation.
            for (int[] size : new int[][]{{2772,1272}, {2600,800}, {720,1900}, {0,0}}) {
                video.layout(0,0,size[0],size[1]);
                assertEquals(landscape, ratio.invoke(null));
            }
            // A real change of source dimensions wins over the saved fallback.
            set("lastIjkVideoWidth", 720);
            set("lastIjkVideoHeight", 1280);
            assertEquals(new android.util.Rational(9,16), ratio.invoke(null));
            set("lastIjkVideoWidth", 0);
            set("lastIjkVideoHeight", 0);
            video.layout(0,0,640,480);
            var fallback = new android.util.Rational(4,3);
            set("playbackGeneration", 5L);
            assertEquals(fallback, ratio.invoke(null));
            remember.invoke(null, owner, landscape);
            set("entryVideo", null);
            assertEquals(fallback, ratio.invoke(null));
            video.layout(0,0,2800,840);
            assertTrue(((android.util.Rational)ratio.invoke(null)).floatValue() <= 2.38f);
            video.layout(0,0,640,480);
            set("entryVideo", video);
            set("aspectOwner", new WeakReference<Activity>(null));
            assertEquals(fallback, ratio.invoke(null));
        } finally {
            set("activePlayerActivityRef", new WeakReference<Activity>(null));
            set("aspectOwner", new WeakReference<Activity>(null));
            set("entryVideo", null);
            set("submittedAspect", null);
            set("lastIjkVideoWidth", 0);
            set("lastIjkVideoHeight", 0);
            set("playbackGeneration", 0L);
            set("targetPkg", "");
        }
    }

    @Test @Config(qualifiers="land")
    public void fullscreenBufferMapsOnlyThePictureOnce() throws Exception {
        Method remember = NativePipBridgeHook.class.getDeclaredMethod("rememberSubmittedAspect",
                Activity.class, android.util.Rational.class);
        Method start = NativePipBridgeHook.class.getDeclaredMethod("startEntryReframe",
                Activity.class, SurfaceView.class, Object.class);
        Field buffer = NativePipBridgeHook.class.getDeclaredField("entryBuffer");
        Field frame = NativePipBridgeHook.class.getDeclaredField("entryRenderFrame");
        remember.setAccessible(true);
        start.setAccessible(true);
        buffer.setAccessible(true);
        frame.setAccessible(true);
        android.graphics.Rect held = (android.graphics.Rect)buffer.get(null);
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity owner = controller.get();
            SurfaceView video = new SurfaceView(owner);
            owner.setContentView(video);
            set("entryVideo", video);
            remember.invoke(null, owner, new android.util.Rational(16,9));
            held.set(0,0,1920,1080);
            start.invoke(null, owner, video, null);
            assertNull(frame.get(null));
            held.set(0,0,2772,1272);
            start.invoke(null, owner, video, null);
            assertEquals(new android.graphics.Rect(255,0,2516,1272), frame.get(null));
            assertNull(video.getAnimationMatrix());
            held.set(0,0,2400,1080);
            start.invoke(null, owner, video, null);
            assertEquals(new android.graphics.Rect(240,0,2160,1080), frame.get(null));
        } finally {
            held.setEmpty();
            set("entryVideo", null);
            set("entryRenderFrame", null);
            set("aspectOwner", new WeakReference<Activity>(null));
            set("submittedAspect", null);
        }
    }

    @Test public void realChronosPayload() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        String pkg = PipConstants.BILI_PACKAGE;
        SharedPreferences prefs = ctx.getSharedPreferences("chronos", 0);
        set("targetPkg", pkg);
        Method patch = NativePipBridgeHook.class.getDeclaredMethod("patchChronosConfigJson",
                String.class, boolean.class, boolean.class);
        patch.setAccessible(true);
        View video = new View(ctx);
        set("cachedPipVideoViewRef", new WeakReference<>(video));
        for (int[] size : new int[][]{{0,0},{827,465},{1158,651},{490,871},{224,126}}) {
            set("lastAppliedViewportW", size[0]);
            set("lastAppliedViewportH", size[1]);
            for (boolean avoid : new boolean[]{false,true}) for (int area : new int[]{0,1,2}) {
                prefs.edit().putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE),true)
                        .putInt(PipConstants.appKey(pkg,PipConstants.SUFFIX_DANMAKU_AREA),area)
                        .putBoolean(PipConstants.appKey(pkg,PipConstants.SUFFIX_DANMAKU_AVOID_SUB),avoid).commit();
                set("config", PipConfig.resolve(prefs,pkg));
                for (boolean snake : new boolean[]{false,true}) {
                    String key=snake?"screen_occupancy":"screenOccupancy";
                    String bottom=snake?"block_bottom":"blockBottom";
                    String safe=snake?"block_bottom_area":"blockBottomArea";
                    JSONObject input = new JSONObject().put("args",new JSONObject().put(key,.8)
                            .put(bottom,false).put(safe,false).put("blockTop",false));
                    String original=input.toString();
                    String result=(String)patch.invoke(null,original,true,true);
                    JSONObject obj=new JSONObject(result).getJSONObject("args");
                    double actual=obj.getDouble(key);
                    double cap=area==0?1:area==1?.33:.5;
                    if (avoid && area==0) {
                        assertTrue("Missing subtitle reserve at width " + size[0],actual>.5 && actual<1);
                        if (size[0]==0) assertEquals(.535,actual,1e-5);
                    } else assertEquals(cap,actual,1e-5);
                    assertEquals(avoid,obj.getBoolean(bottom));
                    assertEquals(avoid,obj.getBoolean(safe));
                    assertFalse(obj.getBoolean("blockTop"));
                    assertNull(patch.invoke(null,original,true,false));
                    assertNull(patch.invoke(null,original,false,true));
                    input.getJSONObject("args").put(bottom,true).put(safe,true);
                    obj=new JSONObject((String)patch.invoke(null,input.toString(),true,true)).getJSONObject("args");
                    assertTrue(obj.getBoolean(bottom) && obj.getBoolean(safe));
                }
            }
        }
        String filter = "{\"args\":{\"block_bottom\":false,\"blockBottomArea\":0}}";
        JSONObject flags = new JSONObject((String)patch.invoke(null, filter, true, true)).getJSONObject("args");
        assertTrue(flags.getBoolean("block_bottom"));
        assertEquals(0, flags.getInt("blockBottomArea"));
        assertFalse(flags.has("block_bottom_area"));
        assertNull(patch.invoke(null, filter, true, false));
        assertNull(patch.invoke(null, "{", true, true));
        prefs.edit().putBoolean(PipConstants.appKey(pkg, PipConstants.SUFFIX_DANMAKU_AVOID_SUB),false).commit();
        set("config", PipConfig.resolve(prefs,pkg));
        assertNull(patch.invoke(null, filter, true, true));
    }

    @Test public void exportedSettingsRoundTrip() throws Exception {
        PrefsStore store=new PrefsStore(RuntimeEnvironment.getApplication());
        store.raw().edit().putString("unrelated_text","skip_me").putInt("unknown_integer",5)
                .putBoolean("unrelated_flag",true).commit();
        String data=store.exportToJsonString();
        assertNotNull(store.previewImport(data));
        JSONObject entries=new JSONObject(data).getJSONObject("entries");
        assertFalse(entries.has("unrelated_text"));
        assertFalse(entries.has("unknown_integer"));
        assertFalse(entries.has("unrelated_flag"));
        assertTrue(entries.has(PipConstants.KEY_GLOBAL_ENABLED));
        assertTrue(store.raw().contains("unrelated_text"));
    }

    @Test public void cachedSkipActionsFrom192KeepTheirDrawables() {
        android.content.res.Resources res = RuntimeEnvironment.getApplication().getResources();
        for (int direction = 0; direction < 2; direction++) {
            android.util.TypedValue cached = new android.util.TypedValue();
            android.util.TypedValue current = new android.util.TypedValue();
            res.getValue(0x7f020016 + direction, cached, true);
            res.getValue(0x7f020033 + direction, current, true);
            assertNotNull(current.string);
            assertEquals(current.string.toString(), cached.string.toString());
        }
    }

    @Test public void skipActionsResolveInResourceTable() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        Method icon = SystemUiPipHook.class.getDeclaredMethod("iosSkipIconName", boolean.class, int.class);
        icon.setAccessible(true);
        for (boolean forward : new boolean[]{false,true}) for (int seconds=3; seconds<=60; seconds++) {
            String name = (String)icon.invoke(null,forward,seconds);
            boolean generic = seconds!=5 && seconds!=10 && seconds!=15 && seconds!=30;
            assertEquals("ic_ios_" + (forward ? "fwd" : "back") + (generic ? "" : "_" + seconds), name);
            int id = ctx.getResources().getIdentifier(name,"drawable",ctx.getPackageName());
            assertNotEquals(0,id);
            if (generic) assertEquals(forward ? 0x7f020034 : 0x7f020033,id);
        }
    }

    @Test public void invalidSourceReleasesLateDecoderSurface() throws Exception {
        var constructor = PipGlassSession.class.getDeclaredConstructor(Activity.class, PipConfig.class,
                Supplier.class, Supplier.class);
        constructor.setAccessible(true);
        Method prime = PipGlassSession.class.getDeclaredMethod("primeDecoderSwitch",Surface.class);
        prime.setAccessible(true);
        Field current = PipGlassSession.class.getDeclaredField("active");
        Field view = PipGlassSession.class.getDeclaredField("source");
        Field closed = PipGlassSession.class.getDeclaredField("opticsClosed");
        current.setAccessible(true);
        view.setAccessible(true);
        closed.setAccessible(true);
        Supplier<Object> unexpected = () -> { throw new AssertionError("Decoder accessed after layout loss"); };
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            SurfaceView source = new SurfaceView(activity);
            activity.setContentView(source);
            for (int[] size : new int[][]{{0,360},{640,0},{640,360}}) {
                source.layout(0,0,size[0],size[1]);
                boolean detached = size[0]*size[1] != 0;
                if (detached) activity.setContentView(new View(activity));
                assertEquals(!detached,source.isAttachedToWindow());
                PipGlassSession session = constructor.newInstance(activity,PipConfig.defaults(),unexpected,unexpected);
                current.set(null,session);
                view.set(session,source);
                SurfaceTexture texture = new SurfaceTexture(0);
                // Robolectric has no live producer for this Surface. Count the actual
                // release call instead of relying on its initial isValid() result.
                class LateSurface extends Surface {
                    int releases;
                    LateSurface() { super(texture); }
                    @Override public void release() { releases++; super.release(); }
                }
                LateSurface lateInput = new LateSurface();
                try {
                    prime.invoke(session,lateInput);
                    assertEquals(1,lateInput.releases);
                    assertTrue(closed.getBoolean(session));
                } finally {
                    current.set(null,null);
                    if (lateInput.releases == 0) lateInput.release();
                    texture.release();
                }
            }
        }
    }

    public static class Legacy {
        public void setSurface(Surface target) {}
        public int getVideoWidth() { return 16; }
        public int getVideoHeight() { return 9; }
        public void pause() {}
        public long audioOnly() { return 1L; }
        public int start() { return 1; }
        public boolean unknown() { return true; }
    }

    public static class WrapperPlayer {
        public void setSurface(Object wrapped) {}
        public int getVideoWidth() { return 16; }
        public int getVideoHeight() { return 9; }
        public void seekTo(long value, int mode, long extra) {}
    }

    @Test public void declineUnsupportedOutputBeforeChangingTheSource() {
        assertNotNull(PipGlassSession.DecoderOutput.resolve(Legacy.class));
        assertNull(PipGlassSession.DecoderOutput.resolve(WrapperPlayer.class));
        assertNull(PipGlassSession.DecoderOutput.resolve(Object.class));
        assertFalse(PipBridgeMedia.callable(new WrapperPlayer(), "seekTo", long.class));
    }

    @Test public void ijkSuppressionUsesActualReturnType() throws Exception {
        var param = new de.robv.android.xposed.XC_MethodHook.MethodHookParam();
        Method suppress = NativePipBridgeHook.class.getDeclaredMethod("suppressPlayerCall", param.getClass());
        suppress.setAccessible(true);
        Object sentinel = new Object();
        String[] names = {"pause", "audioOnly", "start", "unknown"};
        Object[] expected = {null, 0L, 0, sentinel};
        for (int i = 0; i < names.length; i++) {
            param.method = Legacy.class.getMethod(names[i]);
            param.setResult(sentinel);
            assertEquals(i < 3, suppress.invoke(null, param));
            assertEquals(expected[i], param.getResult());
        }
    }
}
