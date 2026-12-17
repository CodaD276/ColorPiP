package com.local.colorpip.xposed;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import com.local.colorpip.core.PipConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static com.local.colorpip.core.PipConstants.*;
import static com.local.colorpip.xposed.SystemUiPipHook.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class PressAudit {
    private Context context;
    private Field config;
    private Object saved;
    private Method setScale;
    private float animatorScale;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        config = SystemUiPipHook.class.getDeclaredField("cachedConfig");
        config.setAccessible(true);
        saved = config.get(null);
        setScale = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        setScale.setAccessible(true);
        animatorScale = ValueAnimator.getDurationScale();
        setScale.invoke(null, 1f);
        configure(true, IOS_RENDER_VISUAL, SPRING_PRESET_IOS_SILKY);
    }

    private void configure(boolean enabled, int render, int spring) throws Exception {
        var prefs = context.getSharedPreferences("press", 0);
        prefs.edit().clear().putBoolean(KEY_GLOBAL_ENABLED, enabled)
                .putInt(KEY_MENU_STYLE, MENU_STYLE_IOS).putInt(KEY_IOS_RENDER_MODE, render)
                .putInt(KEY_SPRING_PRESET, spring).commit();
        config.set(null, PipConfig.resolve(prefs, BILI_PACKAGE));
    }

    @After public void reset() throws Exception {
        config.set(null, saved);
        setScale.invoke(null, animatorScale);
    }

    private static final class Point implements PressSpring.Receiver {
        float y, v;
        @Override public void apply(float scale, float speed) { y = scale; v = speed; }
    }

    @Test public void releasedControlsHaveTwoDistinctExtremaAtDisplayRates() {
        for (int hz : new int[] {60, 90, 120}) {
            extrema(hz, PressSpring.TRANSPORT_UP, .90f, IOS27_PREVIEW ? .0318f : .0169f,
                    IOS27_PREVIEW ? -.0101f : -.00284f);
            extrema(hz, PressSpring.CORNER_UP, .97f, IOS27_PREVIEW ? .00977f : .00668f,
                    IOS27_PREVIEW ? -.00318f : -.00149f);
            extrema(hz, PressSpring.RAIL_UP, 1.17f, IOS27_PREVIEW ? -.0372f : -.0287f,
                    IOS27_PREVIEW ? .00813f : .00482f);
        }
    }

    private static void extrema(int hz, PressSpring profile, float start, float first, float second) {
        Point p = new Point();
        float high = 0, low = 0;
        for (int frame = 0; frame * 1000 < profile.durationMs * hz; frame++) {
            profile.at(start, 0, 1f, frame / (float)hz, p);
            if (frame == 0) assertEquals(start, p.y, 0);
            float displacement = Math.copySign(1f, first) * (p.y - 1f);
            high = Math.max(high, displacement);
            if (high > 0) low = Math.min(low, displacement);
        }
        assertEquals(Math.abs(first), high, .0011f);
        assertEquals(-Math.abs(second), low, .00045f);
        profile.at(start, 0, 1f, profile.durationMs / 1000f, p);
        assertEquals(1, p.y, 0);
        assertEquals(0, p.v, 0);
    }

    @Test public void rapidRepressCarriesDerivativeInBothDirections() {
        View v = new View(context);
        var motion = PipMenuPress.pressMotion(v);
        motion.transportTarget(true, false, 0);
        motion.running.end();
        motion.transportTarget(false, true, 0);
        motion.running.setCurrentPlayTime(80);
        assertTrue(motion.velocity > 0);
        float y = v.getScaleY(), speed = motion.velocity;
        ValueAnimator old = motion.running;
        motion.transportTarget(true, false, 0);
        assertFalse(old.isRunning());
        assertEquals(y, v.getScaleY(), 0f);
        assertEquals(speed, motion.velocity, .00001f);
        motion.transportTarget(false, true, 0);
        assertEquals(y, v.getScaleY(), 0f);
        assertEquals(IOS27_PREVIEW ? speed : -4.8f, motion.velocity, .00001f);
        motion.running.end();
        assertRest(v);
    }

    @Test public void instantTapHasFeedbackWhileCancelDoesNotInventVelocity() {
        View v = control();
        touch(v, MotionEvent.ACTION_DOWN);
        touch(v, MotionEvent.ACTION_CANCEL);
        var motion = PipMenuPress.pressMotion(v);
        assertEquals(0, motion.velocity, 0f);
        motion.running.end();
        touch(v, MotionEvent.ACTION_DOWN);
        touch(v, MotionEvent.ACTION_UP);
        assertEquals(-4.8f, motion.velocity, .0001f);
        motion.running.setCurrentPlayTime(30);
        assertTrue(v.getScaleY() < .96f && v.getScaleX() > 1f);
        motion.running.end();
        assertRest(v);
    }

    @Test public void railArmingAndReleaseNeverRestartFromRest() {
        View rail = new View(context);
        rail.layout(0, 0, 360, 20);
        rail.setTag(TAG_IOS_PROGRESS_TRACK, true);
        var motion = PipMenuPress.pressMotion(rail);
        motion.railTarget(.92f, false);
        motion.running.end();
        assertEquals(.92f, rail.getScaleY(), 0f);
        assertEquals(1.008f, rail.getScaleX(), .00001f);
        motion.railTarget(1.17f, false);
        assertEquals(400L, motion.running.getDuration());
        motion.running.end();
        assertEquals(1.17f, rail.getScaleY(), 0f);
        motion.railTarget(1f, false);
        assertEquals(IOS27_PREVIEW ? 420L : 400L, motion.running.getDuration());
        motion.running.end();
        assertRest(rail);
    }

    @Test public void leavingButtonBoundsAndRestoringBindingsCancelsEverything() {
        for (int action : new int[]{MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE}) {
            View v = control();
            touch(v, MotionEvent.ACTION_DOWN);
            var motion = PipMenuPress.pressMotion(v);
            motion.running.end();
            touch(v, action);
            assertEquals((long)PressSpring.TRANSPORT_UP.durationMs, motion.running.getDuration());
            motion.running.setCurrentPlayTime(75);
            PipMenuPress.restoreBindings(v);
            assertFalse(motion.running.isRunning());
            assertNull(v.getTag(TAG_GLASS_PRESS_ANIMATOR));
            assertRest(v);
        }
    }

    @Test public void switchOffOrChangeTierDuringPressRestoresHostView() throws Exception {
        View v = control();
        touch(v, MotionEvent.ACTION_DOWN);
        var motion = PipMenuPress.pressMotion(v);
        motion.running.setCurrentPlayTime(75);
        configure(false, IOS_RENDER_VISUAL, SPRING_PRESET_IOS_SILKY);
        touch(v, MotionEvent.ACTION_UP);
        assertFalse(motion.running.isRunning());
        assertRest(v);
        configure(true, IOS_RENDER_PERFORMANCE, SPRING_PRESET_IOS_SILKY);
        v.setAlpha(.7f);
        touch(v, MotionEvent.ACTION_DOWN);
        assertNull(v.getTag(TAG_GLASS_PRESS_ANIMATOR));
        assertEquals(.7f * .84f, v.getAlpha(), .00001f);
        configure(true, IOS_RENDER_VISUAL, SPRING_PRESET_IOS_SILKY);
        touch(v, MotionEvent.ACTION_CANCEL);
        assertEquals(.7f, v.getAlpha(), .00001f);
        assertRest(v);
    }

    @Test public void disabledAnimationsAndNativeCornerDoNotRunSpring() throws Exception {
        View v = new View(context);
        var motion = PipMenuPress.pressMotion(v);
        configure(true, IOS_RENDER_VISUAL, SPRING_PRESET_NATIVE);
        motion.target(true);
        assertEquals(.97f, v.getScaleY(), 0f);
        motion.target(false);
        assertRest(v);
        assertNull(motion.running);
        setScale.invoke(null, 0f);
        motion.transportTarget(true, false, 0);
        motion.transportTarget(false, true, 0);
        assertNull(motion.running);
        assertRest(v);
        assertEquals(0, motion.velocity, 0);
    }

    private View control() {
        View v = new View(context);
        v.layout(0, 0, 80, 80);
        v.setClickable(true);
        v.setTag(TAG_ORIGINAL_ACTION, true);
        PipMenuPress.attachSpringTouch(v, .95f, 0f, 120);
        return v;
    }

    private static void touch(View v, int action) {
        MotionEvent e = MotionEvent.obtain(0, 0, action, action == MotionEvent.ACTION_MOVE ? -1 : 12, 12, 0);
        try { v.dispatchTouchEvent(e); } finally { e.recycle(); }
    }

    private static void assertRest(View v) {
        assertEquals(1f, v.getScaleY(), 0f);
        assertEquals(1f, v.getScaleX(), 0f);
    }
}
