package com.local.colorpip.xposed;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class LauncherAudit {
    static class Builder {
        Context mContext;
        ActivityInfo mActivityInfo;
        Pip build() { return null; }
    }
    static class Force {
        double a = 10;
        float stiffness;
        void b(float value) { stiffness = value; }
    }
    static class Size { Force x = new Force(); }
    static class Spring {
        final RectF mCurrentRect = new RectF();
        boolean mAnimsStarted = true;
        Size mRectScaleAnim = new Size();
        boolean atRest;
        void start(Context c, PointF velocity) {}
        void cancel() {}
        boolean isEnded() { return atRest; }
        void maybeOnEnd() {}
    }
    static class Renderer {
        PictureInPictureSurfaceTransaction scaleAndRotate(SurfaceControl.Transaction t,
                SurfaceControl leash, Rect one, Rect two, Rect three, float r, float x, float y) {
            return null;
        }
    }
    static class Pip extends Spring {
        int mFromRotation;
        Matrix mHomeToWindowPositionMap = new Matrix();
        Renderer mSurfaceTransactionHelper = new Renderer();
        ActivityInfo mActivityInfo = new ActivityInfo();
        Rect mSourceRectHint = new Rect(10, 20, 60, 80);
        Rect mAppBounds = new Rect(0, 0, 100, 100);
        SurfaceControl mLeash;
        Object mPipContentOverlay;
        final RectF submitted = new RectF();
        float fraction;
        int submits;
        Pip() { mActivityInfo.packageName = PipConstants.BILI_PACKAGE; }
        private void onAnimationUpdate(RectF position, float progress) {
            submits++;
            submitted.set(position);
            fraction = progress;
        }
        private PictureInPictureSurfaceTransaction onAnimationUpdate(
                SurfaceControl.Transaction tx, RectF position, float progress) { return null; }
    }

    private static final ClassLoader DESKTOP = new ClassLoader() {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            switch (name) {
                case "com.android.quickstep.util.SwipePipToHomeAnimator$Builder": return Builder.class;
                case "com.android.quickstep.util.SwipePipToHomeAnimator": return Pip.class;
                default: throw new ClassNotFoundException(name);
            }
        }
    };
    private final LauncherPipMotion hook = new LauncherPipMotion();
    private final Context context = RuntimeEnvironment.getApplication();
    private final RectF rect = new RectF(20, 30, 120, 80);
    private LauncherPipMotion.Entry entry;

    @Before public void setup() throws Exception {
        entry = LauncherPipMotion.Entry.resolve(DESKTOP);
        XposedBridge.hooks.clear();
        XposedBridge.reject = null;
        HookPreferences.config = PipConfig.defaults();
    }

    private boolean bind() throws Exception {
        Method bind = LauncherPipMotion.class.getDeclaredMethod("bind", ClassLoader.class);
        bind.setAccessible(true);
        return (boolean) bind.invoke(hook, DESKTOP);
    }

    private void release(Pip pip) throws Throwable {
        Method start = Spring.class.getDeclaredMethod("start", Context.class, PointF.class);
        XposedBridge.after(XposedBridge.before(start, pip, context, new PointF(0f, -.5f)));
    }

    private void finish(Pip pip) throws Throwable {
        pip.atRest = true;
        var call = XposedBridge.before(Spring.class.getDeclaredMethod("maybeOnEnd"), pip);
        pip.mAnimsStarted = false;
        XposedBridge.after(call);
    }

    @Test public void coalescesOneFrameAndFlushesBeforeHandoff() throws Throwable {
        assertTrue(bind());
        assertEquals(7, XposedBridge.hooks.size());
        Pip pip = new Pip();
        release(pip);
        XposedBridge.before(entry.submit, pip, rect, .2f);
        rect.offset(5, 1);
        XposedBridge.before(entry.submit, pip, rect, .5f);
        rect.setEmpty();
        assertEquals(0, pip.submits);
        finish(pip);
        assertEquals(1, pip.submits);
        assertEquals(new RectF(25,31,125,81), pip.submitted);
        assertEquals(.5f, pip.fraction, 0f);
        finish(pip);
        assertEquals(1, pip.submits);
    }

    @Test public void cancelOrReplacementCannotSubmitOldFrame() throws Throwable {
        assertTrue(bind());
        Pip a = new Pip(), b = new Pip(), c = new Pip();
        release(a);
        XposedBridge.before(entry.submit, a, rect, .1f);
        XposedBridge.before(Spring.class.getDeclaredMethod("cancel"), a);
        finish(a);
        release(b);
        XposedBridge.before(entry.submit, b, rect, .5f);
        release(c);
        XposedBridge.before(entry.submit, c, rect, .8f);
        finish(b);
        finish(c);
        assertEquals(0, a.submits + b.submits);
        assertEquals(1, c.submits);
    }

    @Test public void preservesTrajectoryInBothLandscapeDirectionsAndPortrait() throws Throwable {
        assertTrue(bind());
        Method rotated = Renderer.class.getDeclaredMethod("scaleAndRotate", SurfaceControl.Transaction.class,
                SurfaceControl.class, Rect.class, Rect.class, Rect.class, float.class, float.class, float.class);
        for (int turn : new int[] {0,1,3}) {
            Pip pip = new Pip();
            pip.mFromRotation = turn;
            release(pip);
            assertEquals(turn == 0 ? 0f : 44f, pip.mRectScaleAnim.x.stiffness, 0f);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(80));
            var draw = XposedBridge.before(entry.draw, pip, null, rect, .5f);
            RectF frame = (RectF) draw.args[1];
            float lift = 160f * .25f * .75f * .75f * .25f;
            float dx = turn == 1 ? -lift : turn == 3 ? lift : 0;
            assertEquals(rect.left + dx, frame.left, .01f);
            assertEquals(rect.top - (turn == 0 ? lift : 0), frame.top, .01f);
            var rot = XposedBridge.before(rotated, pip.mSurfaceTransactionHelper,
                    null, null, null, null, null, 0f, 2f, 3f);
            assertEquals(2f + dx, (float) rot.args[6], .01f);
            XposedBridge.after(draw);
            var last = XposedBridge.before(entry.draw, pip, null, rect, 1f);
            assertSame(rect, last.args[1]);
            XposedBridge.after(last);
            finish(pip);
        }
    }

    @Test public void onlyCropPortraitVideoInsideBoundsWithoutOverlay() throws Throwable {
        assertTrue(bind());
        var surface = LauncherPipMotion.class.getDeclaredField("croppedSurface");
        var crop = LauncherPipMotion.class.getDeclaredField("videoCrop");
        surface.setAccessible(true);
        crop.setAccessible(true);
        Pip pip = new Pip();
        pip.mLeash = new SurfaceControl.Builder().setName("PiP").build();
        try {
            release(pip);
            assertSame(pip.mLeash, surface.get(hook));
            assertEquals(pip.mSourceRectHint, crop.get(hook));
            assertNotSame(pip.mSourceRectHint, crop.get(hook));
            finish(pip);
            assertNull(surface.get(hook));
            for (int rotation : new int[] {1, 3}) {
                pip.mFromRotation = rotation;
                release(pip);
                assertNull(surface.get(hook));
            }
            pip.mFromRotation = 0;
            pip.mPipContentOverlay = new Object();
            release(pip);
            assertNull(surface.get(hook));
            pip.mPipContentOverlay = null;
            pip.mSourceRectHint.left = -1;
            release(pip);
            assertNull(surface.get(hook));
            pip.mSourceRectHint = null;
            release(pip);
            assertNull(surface.get(hook));
        } finally {
            pip.mLeash.release();
        }
    }

    @Test public void incompleteBindingDoesNotOwnGesture() throws Throwable {
        XposedBridge.reject = "scaleAndRotate";
        assertFalse(bind());
        Pip pip = new Pip();
        release(pip);
        XposedBridge.before(entry.submit, pip, rect, .3f);
        finish(pip);
        assertEquals(0, pip.submits);
    }
}
