package com.local.colorpip.xposed;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class TaskReturnProbe {
    static final String PKG = PipConstants.BILI_PACKAGE;
    static final class Task {
        int taskId, mode = 1, userId, displayId, lastParentTaskIdBeforePip = -1, launchIntoPipHostTaskId = -1;
        Object token = new Object();
        Compat appCompatTaskInfo = new Compat();
        boolean isFocused, isVisible;
        ComponentName topActivity = new ComponentName(PKG, "MainActivityV2");
        Task(int id) { taskId = id; }
        int getWindowingMode() { return mode; }
    }
    static final class Compat {
        Rect topActivityLetterboxBounds;
    }
    static final class Expand {
        final Expand mPipDisplayLayoutState = this;
        final Rect display = new Rect(0, 0, 1272, 2772);
        final Task host = new Task(9);
        Expand() {
            host.topActivity = new ComponentName(PKG, "com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3");
            host.appCompatTaskInfo.topActivityLetterboxBounds = new Rect(0, 143, 1272, 2772);
        }
        Rect getDisplayBounds() { return display; }
        Task getTaskInfo() { return host; }
        boolean retain() { return PipTaskReturn.keepLiveExpandBounds(this, new Rect(display), this, 0); }
    }
    static final class Shell {
        final Object mPipScheduler = this, mPipTaskOrganizer = this, mMenuController = this;
        final Object mTransitions = this, mPipTransitionController = this, mShellTaskOrganizer = this;
        Object mPipTransitionState = this;
        Task mTaskInfo = new Task(80), current = new Task(42);
        boolean inPip = true;
        int expanded;
        Runnable ready;
        Shell() {
            mTaskInfo.topActivity = new ComponentName(PKG, "StoryVideoActivity");
            mTaskInfo.lastParentTaskIdBeforePip = 42;
            mTaskInfo.mode = 2;
        }
        Task getRunningTaskInfo(int id) { return current.taskId == id ? current : null; }
        Task getPipTaskInfo() { return mTaskInfo; }
        boolean isInPip() { return inPip; }
        void onPipExpand() { expanded++; }
        void runOnIdle(Runnable r) { ready = r; }
    }
    static final class Starter { Object mController = this, mLastStarter; }
    Shell shell;
    Task front;

    private static void set(String name,Object value) throws Exception {
        Field f = SystemUiPipHook.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null,value);
    }

    @Before public void setup() throws Exception {
        shell = new Shell();
        front = new Task(42);
        front.token = shell.current.token;
        front.isVisible = front.isFocused = true;
        set("activeTouchHandlerRef",new WeakReference<>(shell));
        set("activePipPkg",PKG);
        set("visualScreenReady",true);
        set("cachedConfig",PipConfig.resolve(RuntimeEnvironment.getApplication()
                .getSharedPreferences("return",Context.MODE_PRIVATE),PKG));
    }

    private PipTaskReturn capture() {
        return PipTaskReturn.capture(shell, front, shell);
    }

    private void present() {
        PipTaskReturn request = capture();
        assertNotNull(request);
        shell.current = front;
        request.enqueue();
        assertNotNull(shell.ready);
        assertEquals(0,shell.expanded);
    }

    @Test public void liveRoomCutoutIsAppliedOnlyByTheWindowWhenPipTaskIsAlreadyGone() {
        shell.inPip = false;
        shell.mTaskInfo = null;
        Expand expand = new Expand();
        assertTrue(expand.retain());
        assertEquals(new Rect(0, 143, 1272, 2772), expand.host.appCompatTaskInfo.topActivityLetterboxBounds);
        expand.host.topActivity = new ComponentName(PKG, "com.bilibili.bililive.room.ui.roomv3.LiveRoomTranslucentActivity");
        expand.display.set(0, 0, 1080, 2340);
        expand.host.appCompatTaskInfo.topActivityLetterboxBounds.set(0, 86, 1080, 2340);
        assertTrue(expand.retain());
    }

    @Test public void nativeExpandKeepsOtherLetterboxesRotationsAndPartialBounds() {
        Expand expand = new Expand();
        assertFalse(PipTaskReturn.keepLiveExpandBounds(expand, expand.display, expand, 1));
        assertFalse(PipTaskReturn.keepLiveExpandBounds(expand, new Rect(0, 80, 1272, 2772), expand, 0));
        expand.host.mode = 6;
        assertFalse(expand.retain());
        expand.host.mode = 1;
        for (Rect box : new Rect[]{new Rect(expand.display), new Rect(0, 143, 1272, 2700),
                new Rect(32, 143, 1272, 2772), new Rect(0, 143, 1220, 2772),
                new Rect(0, 0, 1272, 2629), new Rect(0, 2772, 1272, 2772), null}) {
            expand.host.appCompatTaskInfo.topActivityLetterboxBounds = box;
            assertFalse(expand.retain());
        }
        expand.host.appCompatTaskInfo = null;
        assertFalse(expand.retain());
    }

    @Test public void liveExpandNeverAltersVodOtherAppsOrDisabledSessions() throws Exception {
        Expand expand = new Expand();
        ComponentName room = expand.host.topActivity;
        expand.host.topActivity = new ComponentName(PKG, "UnitedBizDetailsActivity");
        assertFalse(expand.retain());
        expand.host.topActivity = new ComponentName("com.other", room.getClassName());
        assertFalse(expand.retain());
        expand.host.topActivity = null;
        assertFalse(expand.retain());
        expand.host.topActivity = room;
        set("activePipPkg", "com.other");
        assertFalse(expand.retain());
        set("activePipPkg", PKG);
        set("cachedConfig", PipConfig.UNAVAILABLE);
        assertFalse(expand.retain());
    }

    @Test public void quickSwitchWithVisibleHostThenFocusExpandsOnce() {
        shell.current.isVisible = true;
        present();
        shell.ready.run();
        assertEquals(1,shell.expanded);
        assertNull(capture());
        PipTaskReturn.expand(shell,shell.mTaskInfo);
        assertEquals(1,shell.expanded);
    }

    @Test public void recentsWithFocusThenVisibilityAlsoWorksOnOlderShell() {
        shell.mPipTransitionState = null;
        shell.current.isFocused = true;
        shell.mTaskInfo.topActivity = new ComponentName(PKG,"VideoDetailsActivity");
        present();
        shell.ready.run();
        assertEquals(1,shell.expanded);
    }

    @Test public void disabledPlayerKeepsNativeSwitchAndAnIconCannotDoubleExpand() throws Exception {
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("return",Context.MODE_PRIVATE);
        prefs.edit().putBoolean(PipConstants.appKey(PKG,PipConstants.SUFFIX_OVERRIDE),true)
                .putBoolean(PipConstants.appKey(PKG,PipConstants.SUFFIX_FALLBACK_PIP),false).commit();
        set("cachedConfig",PipConfig.resolve(prefs,PKG));
        assertNull(SystemUiPipHook.returnTouch(PKG));
        prefs.edit().clear().commit();
        set("cachedConfig",PipConfig.resolve(prefs,PKG));
        assertSame(shell,SystemUiPipHook.returnTouch(PKG));
        assertNull(SystemUiPipHook.returnTouch("com.google.android.youtube"));
        present();
        PipTaskReturn.expand(shell,shell.mTaskInfo);
        shell.ready.run();
        assertEquals(1,shell.expanded);
    }

    @Test public void priorLaunchIsNotEvidenceOfANewIconTap() {
        Starter s = new Starter();
        s.mLastStarter = new Starter();
        assertFalse(PipReturn.historical(s));
        s.mLastStarter = s;
        assertTrue(PipReturn.historical(s));
    }

    @Test public void noExpansionForPreviewOtherTasksOrDeepLinks() {
        front.isFocused = false;
        assertNull(capture());
        front.isFocused = true;
        front.isVisible = false;
        assertNull(capture());
        front.isVisible = true;
        front.mode = 6;
        assertNull(capture());
        front.mode = 1;
        front.taskId++;
        assertNull(capture());
        front.taskId--;
        front.displayId++;
        assertNull(capture());
        front.displayId--;
        front.userId++;
        assertNull(capture());
        front.userId--;
        front.topActivity = new ComponentName(PKG, "NewVideo");
        assertNull(capture());
        front.topActivity = shell.current.topActivity;
        front.token = new Object();
        assertNull(capture());
    }

    @Test public void cancelledSwipeAndStaleCallbacksCannotTakeOver() throws Exception {
        for (int i=0; i<10; i++) {
            setup();
            present();
            switch(i) {
                case 0: front.isFocused = false; break;
                case 1: front.isVisible = false; break;
                case 2: front.topActivity = new ComponentName(PKG,"NewVideo"); break;
                case 3: front.token = new Object(); break;
                case 4: shell.mTaskInfo.token = new Object(); break;
                case 5: shell.inPip = false; break;
                case 6: set("visualScreenReady",false); break;
                case 7: set("cachedConfig",PipConfig.UNAVAILABLE); break;
                case 8: set("activePipPkg","com.other"); break;
                case 9: shell.mTaskInfo.topActivity = new ComponentName(PKG,"NewVideo"); break;
            }
            shell.ready.run();
            assertEquals("case "+i,0,shell.expanded);
        }
    }
}
