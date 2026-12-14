package com.local.colorpip.xposed;

import android.app.Activity;
import android.os.SystemClock;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class EntryCheck {
    public static class Detail extends Activity {
        int task = 8;
        boolean focus;
        @Override public int getTaskId() { return task; }
        @Override public boolean hasWindowFocus() { return focus; }
    }

    private static Field field(String name) throws Exception {
        Field f = NativePipBridgeHook.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Test @SuppressWarnings("unchecked")
    public void onlyTheUnderlayIsGuardedAcrossReparenting() throws Exception {
        try (var first = Robolectric.buildActivity(Detail.class).setup();
             var next = Robolectric.buildActivity(Detail.class).setup();
             var link = Robolectric.buildActivity(Detail.class).setup()) {
            Detail a = first.get(), b = next.get(), c = link.get();
            String pkg = PipConstants.BILI_PACKAGE;
            field("bridgeInstalled").set(null, true);
            field("config").set(null, PipConfig.resolve(a.getSharedPreferences("entry",0),pkg));
            field("targetPkg").set(null, pkg);
            field("activePlayerActivityRef").set(null, new WeakReference<>(b));
            field("lastIntraAppLaunchMs").set(null, -5000L);
            field("lastPipAttemptMs").set(null, -5000L);
            PipBridgeSession<Activity> pip = (PipBridgeSession<Activity>)field("PIP").get(null);
            PipBridgeLifecycle.rememberPrevious(b, a);
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(a));
            field("lastPipAttemptMs").set(null, SystemClock.uptimeMillis());
            b.task = 50;
            assertTrue(NativePipBridgeHook.isGhostBackgroundResume(a));
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(c));
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(b));
            a.focus = true;
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(a));
            a.focus = false;
            field("lastPipEnteredUptimeMs").set(null, SystemClock.uptimeMillis());
            pip.enter(b);
            assertTrue(NativePipBridgeHook.isGhostBackgroundResume(a));
            // The launcher brings the old host task forward before expanding B.
            field("lastPipEnteredUptimeMs").set(null, SystemClock.uptimeMillis() - 60000L);
            field("lastPipAttemptMs").set(null, -60000L);
            assertTrue(NativePipBridgeHook.isGhostBackgroundResume(a));
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(c));
            a.focus = true;
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(a));
            a.focus = false;
            PipBridgeLifecycle.markGhostResumed(a);
            pip.exit(b);
            assertTrue(PipBridgeLifecycle.isGhostResumed(a));
            PipBridgeLifecycle.clearGhostResumed(a);
            assertFalse(PipBridgeLifecycle.isGhostResumed(a));
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(a));
            field("lastPipAttemptMs").set(null, SystemClock.uptimeMillis());
            field("targetPkg").set(null, "example.player");
            assertFalse(NativePipBridgeHook.isGhostBackgroundResume(a));
            PipBridgeLifecycle.reset();
            PipBridgeLifecycle.rememberPrevious(b, a);
            assertFalse(PipBridgeLifecycle.previousPlayer(b,a));
        }
    }
}
