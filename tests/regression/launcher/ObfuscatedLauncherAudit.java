package com.local.colorpip.xposed;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Looper;
import android.view.SurfaceControl;
import android.window.PictureInPictureSurfaceTransaction;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.time.Duration;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** ColorOS 17 has four factory/listener pairs with the same reflected member signatures.
 * Exercise production bind and frame callbacks, with separate owners for interleaved gestures. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ObfuscatedLauncherAudit {
    public static class Builder {
        public Context a;
        public ActivityInfo c;
        public final Pip a() { return new Pip(); }
    }
    public static class Listener {
        public Pip c;
        Listener(Pip pip) { c = pip; }
        public final void a(RectF frame, float progress) {
            c.submits++;
            c.submitted.set(frame);
            c.progress = progress;
        }
    }
    public static class Unrelated {
        public Object c;
        public final Object a() { return null; }
        public final void a(RectF frame, float progress) { fail("Wrong listener"); }
    }
    public static class Size { public LauncherAudit.Force t = new LauncherAudit.Force(); }
    public static class Spring {
        public final RectF f = new RectF();
        public Size n = new Size();
        public boolean o;
        boolean atRest;
        public final void j(Context context, PointF velocity) { o = true; }
        public boolean g() { return atRest; }
        public void h() { if (g()) o = false; }
        // The four DEX samples end the spring through e() -> h(). d() is not cancel().
        public void e() throws Throwable {
            atRest = true;
            XposedBridge.invokeVoid(Spring.class.getDeclaredMethod("h"), this);
        }
    }
    public static class Renderer {
        public final PictureInPictureSurfaceTransaction d(SurfaceControl.Transaction tx,
                SurfaceControl leash, Rect src, Rect dst, Rect inset, float turn, float x, float y) {
            return null;
        }
    }
    public static class Pip extends Spring {
        public SurfaceControl A;
        public Rect B = new Rect(10, 20, 60, 80);
        public Rect C = new Rect(0, 0, 100, 100);
        public Matrix D = new Matrix();
        public Renderer I = new Renderer();
        public int M;
        public Object P;
        public ActivityInfo z = new ActivityInfo();
        public final PictureInPictureSurfaceTransaction l(
                SurfaceControl.Transaction tx, RectF position, float progress) { return null; }

        final Listener listener = new Listener(this);
        final RectF submitted = new RectF();
        float progress;
        int submits;
        Pip() { z.packageName = PipConstants.BILI_PACKAGE; }
    }

    private final Context app = RuntimeEnvironment.getApplication();
    private Intent committed;
    private LauncherPipMotion.Entry entry;

    @Before public void setup() {
        XposedBridge.hooks.clear();
        XposedBridge.reject = null;
        HookPreferences.config = PipConfig.resolve(app.getSharedPreferences("pip", 0), PipConstants.BILI_PACKAGE);
    }

    private boolean bind(String factory, String listener) throws Exception {
        ClassLoader loader = new ClassLoader() {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (factory.equals(name)) return Builder.class;
                if (listener.equals(name)) return Listener.class;
                // All four short-name pairs can exist in one APK. A mismatched owner must be skipped.
                switch (name) {
                    case "kpa": case "dna": case "zla": case "tla":
                    case "hpa": case "ana": case "wla": case "qla": return Unrelated.class;
                    default: throw new ClassNotFoundException(name);
                }
            }
        };
        entry = LauncherPipMotion.Entry.resolve(loader);
        Method bind = LauncherPipMotion.class.getDeclaredMethod("bind", ClassLoader.class);
        bind.setAccessible(true);
        return (boolean) bind.invoke(new LauncherPipMotion(), loader);
    }

    private Pip start(int turn) throws Throwable {
        Builder builder = new Builder();
        builder.a = new ContextWrapper(app) {
            @Override public void sendBroadcast(Intent intent) { committed = intent; }
        };
        builder.c = new ActivityInfo();
        builder.c.packageName = PipConstants.BILI_PACKAGE;
        builder.c.name = "TestPlayer";
        committed = null;
        var call = XposedBridge.before(entry.create, builder);
        Pip pip = builder.a();
        pip.M = turn;
        call.setResult(pip);
        XposedBridge.after(call);
        XposedBridge.invokeVoid(Spring.class.getDeclaredMethod("j", Context.class, PointF.class),
                pip, app, new PointF(0f, -.5f));
        return pip;
    }

    private void update(Pip pip, RectF frame, float progress) throws Throwable {
        XposedBridge.invokeVoid(entry.submit, pip.listener, frame, progress);
    }

    private static void traverse() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48));
    }

    private void lifecycle(String factory, String listener, int turn) throws Throwable {
        assertTrue(bind(factory, listener));
        assertEquals(6, XposedBridge.hooks.size());
        Pip first = start(turn);
        assertEquals(PipConstants.ACTION_PIP_ENTRY_COMMITTED, committed.getAction());
        assertEquals(PipConstants.BILI_PACKAGE, committed.getPackage());
        assertEquals("TestPlayer", committed.getStringExtra("activity"));
        assertEquals(44f, first.n.t.stiffness, 0f);

        // Real Choreographer traversal should submit the newest frame exactly once.
        RectF frame = new RectF(20, 30, 120, 80);
        update(first, frame, .1f);
        frame.offset(4, 1);
        update(first, frame, .3f);
        frame.setEmpty();
        assertEquals(0, first.submits);
        traverse();
        assertEquals(1, first.submits);
        assertEquals(new RectF(24, 31, 124, 81), first.submitted);
        assertEquals(.3f, first.progress, 0f);

        var draw = XposedBridge.before(entry.draw, first, null, first.submitted, .3f);
        float shift = ((RectF)draw.args[1]).left - first.submitted.left;
        assertTrue(turn == 1 ? shift < 0f : shift > 0f);
        Method rotate = Renderer.class.getDeclaredMethod("d", SurfaceControl.Transaction.class,
                SurfaceControl.class, Rect.class, Rect.class, Rect.class, float.class, float.class, float.class);
        var rotated = XposedBridge.before(rotate, first.I, null, null, null, null, null, 0f, 2f, 3f);
        assertEquals(2f + shift, (float)rotated.args[6], .001f);
        XposedBridge.after(draw);

        // An intermediate h() is not an end. A second gesture supersedes the queued frame.
        update(first, first.submitted, .5f);
        XposedBridge.invokeVoid(Spring.class.getDeclaredMethod("h"), first);
        assertEquals(1, first.submits);
        Pip next = start(0);
        assertEquals(0f, next.n.t.stiffness, 0f);
        update(next, first.submitted, .7f);
        // A late event for the old listener must pass through, never displacing the next pose.
        update(first, first.submitted, .6f);
        assertEquals(2, first.submits);
        assertEquals(.6f, first.progress, 0f);
        first.e();
        assertEquals(2, first.submits);
        assertEquals(0, next.submits);
        traverse();
        assertEquals(2, first.submits);
        assertEquals(1, next.submits);
        assertEquals(.7f, next.progress, 0f);

        // Forced end before traversal flushes once. Further callbacks pass through immediately.
        update(next, first.submitted, 1f);
        assertEquals(1, next.submits);
        next.e();
        assertFalse(next.o);
        assertEquals(2, next.submits);
        assertEquals(1f, next.progress, 0f);
        update(next, first.submitted, 1f);
        assertEquals(3, next.submits);
        traverse();
        assertEquals(3, next.submits);
        assertEquals(2, first.submits);
    }

    @Test public void launcher1764() throws Throwable { lifecycle("kpa", "hpa", 1); }
    @Test public void launcher1763() throws Throwable { lifecycle("dna", "ana", 3); }
    @Test public void launcher1754Standalone() throws Throwable { lifecycle("zla", "wla", 1); }
    @Test public void launcher1754System() throws Throwable { lifecycle("tla", "qla", 3); }

    @Test public void rejectedDrawLeavesOriginalCallbacksInControl() throws Throwable {
        XposedBridge.reject = "l";
        assertFalse(bind("kpa", "hpa"));
        Pip pip = start(1);
        assertNull(committed);
        assertEquals(0f, pip.n.t.stiffness, 0f);
        update(pip, new RectF(5, 10, 25, 20), .2f);
        assertEquals(1, pip.submits);
        pip.e();
        traverse();
        assertEquals(1, pip.submits);
    }
}
