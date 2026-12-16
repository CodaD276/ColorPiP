package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.view.MotionEvent;
import android.view.View;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.ui.IosLiquidGlassDrawable;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.local.colorpip.core.PipConstants.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class RenderModeWindowCheck {
    private static Field field(Class<?> type, String key) throws Exception {
        Field f = type.getDeclaredField(key);
        f.setAccessible(true);
        return f;
    }

    private static class PlayerActivity extends Activity {
        int hides;
        @Override public String getPackageName() { return BILI_PACKAGE; }
        @Override public void sendBroadcast(Intent signal) {
            if (PipGlassSession.ACTION.equals(signal.getAction()) && signal.hasExtra("exit_fade_ms")) hides++;
        }
    }

    private static PipConfig mode(Activity a, int render, boolean refraction) {
        SharedPreferences p = a.getSharedPreferences("materials", 0);
        p.edit().putBoolean(KEY_GLOBAL_ENABLED, true)
                .putInt(KEY_MENU_STYLE, MENU_STYLE_IOS)
                .putInt(KEY_IOS_RENDER_MODE, render)
                .putBoolean(KEY_VIDEO_REFRACTION, refraction).commit();
        return PipConfig.resolve(p, BILI_PACKAGE);
    }

    @Test public void switchingStopsBothMenuSourcesAndIgnoresOldReplies() throws Exception {
        try (var controller = Robolectric.buildActivity(PlayerActivity.class).setup()) {
            PlayerActivity a = controller.get();
            var menu = new WindowStyleCheck.Menu(a);
            menu.mActions = List.of("prev", "pause", "next");
            a.setContentView(menu);
            menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, true);
            var sys = SystemUiPipHook.class;
            var draw = sys.getDeclaredMethod("applyMenuStyleLayout", Object.class, PipConfig.class,
                    int.class, int.class, boolean.class);
            draw.setAccessible(true);
            var cfg = field(sys, "cachedConfig");
            var owner = field(sys, "activePipPkg");
            var shell = field(sys, "activeShell");
            var client = field(PipGlassMenu.class, "biliFrameSource");
            var observer = field(PipGlassMenu.class, "glassPreDraw");
            Object before = cfg.get(null), oldOwner = owner.get(null), oldShell = shell.get(null);
            try {
                owner.set(null, BILI_PACKAGE);
                shell.set(null, "com.android.wm.shell.pip2");
                PipConfig live = mode(a, IOS_RENDER_VISUAL, true);
                PipConfig perf = mode(a, IOS_RENDER_PERFORMANCE, true);
                assertTrue(live.menuOpticsEnabled());
                cfg.set(null, live);
                draw.invoke(null, menu, live, 900, 500, true);
                ResultReceiver previous = (ResultReceiver)client.get(null);
                assertNotNull(previous);
                assertNotNull(observer.get(null));
                View play = menu.mActionsGroup.getChildAt(1);
                int width = play.getLayoutParams().width;
                Drawable old = play.getBackground();
                cfg.set(null, perf);
                draw.invoke(null, menu, perf, 900, 500, true);
                assertEquals(1, a.hides);
                assertNull(client.get(null));
                assertNull(observer.get(null));
                assertFalse(perf.menuOpticsEnabled());
                assertEquals(width, play.getLayoutParams().width);
                var face = (IosLiquidGlassDrawable)play.getBackground();
                assertNotSame(old, face);
                assertFalse(face.supportsBackdrop());
                previous.send(PipOptics.TASK, new Bundle());
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertFalse(field(PipGlassMenu.class, "biliUsesTaskFrame").getBoolean(null));
                owner.set(null, "org.example.player");
                for (int i = 0; i < 3; i++) {
                    draw.invoke(null, menu, perf, 900, 500, true);
                    assertSame(face, play.getBackground());
                    assertNull(observer.get(null));
                    assertNull(field(PipGlassMenu.class, "menuCapture").get(null));
                }
                PipMenuPress.attachSpringTouch(play, .88f, 2f, 250);
                var listener = (View.OnTouchListener)SystemUiPipHook.getFieldValue(
                        SystemUiPipHook.getFieldValue(play, "mListenerInfo"), "mOnTouchListener");
                for (int event : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL}) {
                    MotionEvent e = MotionEvent.obtain(10, 10, event, 5, 5, 0);
                    assertFalse(listener.onTouch(play, e));
                    e.recycle();
                    assertNull(play.getTag(SystemUiPipHook.TAG_GLASS_PRESS_ANIMATOR));
                    assertEquals(event == MotionEvent.ACTION_DOWN ? .84f : 1f, play.getAlpha(), .001f);
                }
                cfg.set(null, live);
                draw.invoke(null, menu, live, 900, 500, true);
                assertNotNull(observer.get(null));
                assertNotSame(face, play.getBackground());
                assertNull(client.get(null));
            } finally {
                PipGlassMenu.dismiss();
                cfg.set(null, before);
                owner.set(null, oldOwner);
                shell.set(null, oldShell);
            }
        }
    }

    @Test public void performanceRetiresPlayerEvenIfTheActivityIsBetweenEntries() throws Exception {
        try (var controller = Robolectric.buildActivity(PlayerActivity.class).setup()) {
            var a = controller.get();
            var hook = NativePipBridgeHook.class;
            var sync = hook.getDeclaredMethod("syncGlassSession", Activity.class, boolean.class);
            sync.setAccessible(true);
            var cfg = field(hook, "config");
            var installed = field(hook, "bridgeInstalled");
            Object before = cfg.get(null), wasInstalled = installed.get(null);
            try {
                installed.set(null, true);
                cfg.set(null, mode(a, IOS_RENDER_VISUAL, true));
                sync.invoke(null, a, true);
                assertTrue(PipGlassSession.activeFor(a));
                for (boolean refraction : new boolean[]{true, false}) {
                    PipConfig next = mode(a, IOS_RENDER_PERFORMANCE, refraction);
                    NativePipBridgeHook.onConfigChanged(next);
                    assertFalse(PipGlassSession.activeFor(a));
                    sync.invoke(null, a, true);
                    assertFalse(PipGlassSession.activeFor(a));
                }
                cfg.set(null, mode(a, IOS_RENDER_VISUAL, true));
                sync.invoke(null, a, true);
                assertTrue(PipGlassSession.activeFor(a));
            } finally {
                PipGlassSession.exit();
                installed.set(null, wasInstalled);
                cfg.set(null, before);
            }
        }
    }
}
