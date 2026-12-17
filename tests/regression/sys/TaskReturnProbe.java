package com.local.colorpip.xposed;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import static org.robolectric.Shadows.shadowOf;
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
        Object pictureInPictureParams;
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
    static final class Organizer {
        Task current = new Task(42);
        Task getRunningTaskInfo(int id) { return current.taskId == id ? current : null; }
    }
    static final class Idle {
        Runnable ready;
        boolean inline;
        void runOnIdle(Runnable r) { if (inline) r.run(); else ready = r; }
    }
    static final class Transition {
        Organizer mShellTaskOrganizer = new Organizer();
        Idle mTransitions = new Idle();
    }
    static final class State {
        boolean inPip = true;
        Task pip = new Task(80);
        Task getPipTaskInfo() { return pip; }
        boolean isInPip() { return inPip; }
    }
    static final class Scheduler {
        Transition mPipTransitionController = new Transition();
    }
    static final class LegacyOrganizer {
        Transition mPipTransitionController = new Transition();
        State mPipTransitionState = new State();
        Task mTaskInfo = mPipTransitionState.pip;
        Object mToken = mTaskInfo.token;
        Task getTaskInfo() { return mTaskInfo; }
        boolean isInPip() { return mPipTransitionState.isInPip(); }
    }
    static final class Media {
        MediaController mMediaController;
    }
    static class Menu {
        final Media mMediaController = new Media();
        Object mCloseAction;
        int expanded;
        void onPipExpand() { expanded++; }
    }
    static final class ModernMenu extends Menu {
        State mPipTransitionState = new State();
    }
    static class Touch {
        Menu mMenuController;
        Executor mMainExecutor = Runnable::run;
    }
    static final class Modern extends Touch {
        State mPipTransitionState;
        Scheduler mPipScheduler = new Scheduler();
        Modern() {
            ModernMenu menu = new ModernMenu();
            mMenuController = menu;
            mPipTransitionState = menu.mPipTransitionState;
        }
    }
    static final class Legacy extends Touch {
        LegacyOrganizer mPipTaskOrganizer = new LegacyOrganizer();
        Legacy() { mMenuController = new Menu(); }
    }
    static final class Starter { Object mController = this, mLastStarter; }
    final Context ctx = RuntimeEnvironment.getApplication();
    final MediaSessionManager sessions = ctx.getSystemService(MediaSessionManager.class);
    Touch touch;
    State state;
    Menu menu;
    Transition transition;
    Organizer organizer;
    Idle idle;
    Task front, pip;
    MediaSession session;

    private static void set(String name,Object value) throws Exception {
        Field f = SystemUiPipHook.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null,value);
    }

    @Before public void setup() throws Exception {
        bind(new Modern());
    }

    private void bind(Touch selected) throws Exception {
        touch = selected;
        menu = touch.mMenuController;
        if (touch instanceof Modern) {
            state = ((Modern)touch).mPipTransitionState;
            transition = ((Modern)touch).mPipScheduler.mPipTransitionController;
            set("activeShell", "com.android.wm.shell.pip2");
        } else {
            LegacyOrganizer older = ((Legacy)touch).mPipTaskOrganizer;
            state = older.mPipTransitionState;
            transition = older.mPipTransitionController;
            set("activeShell", "com.android.wm.shell.pip");
        }
        pip = state.pip;
        pip.topActivity = new ComponentName(PKG, "StoryVideoActivity");
        pip.lastParentTaskIdBeforePip = 42;
        pip.mode = 2;
        organizer = transition.mShellTaskOrganizer;
        idle = transition.mTransitions;
        front = new Task(42);
        front.token = organizer.current.token;
        front.isVisible = front.isFocused = true;
        set("activeMenuControllerRef",new WeakReference<>(menu));
        set("activeTouchHandlerRef",new WeakReference<>(touch));
        set("activePipPkg",PKG);
        set("visualScreenReady",true);
        set("cachedConfig",PipConfig.resolve(ctx.getSharedPreferences("return",Context.MODE_PRIVATE),PKG));
        if (session != null) menu.mMediaController.mMediaController = session.getController();
    }

    @After public void tearDown() {
        shadowOf(sessions).clearControllers();
        if (session != null) session.release();
    }

    private void activate(String pkg) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        shadowOf(ctx.getPackageManager()).installPackage(info);
        session = new MediaSession(ctx, "player");
        MediaController player = session.getController();
        shadowOf(player).setPackageName(pkg);
        shadowOf(player).setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 1000, 1f)
                .setActions(PlaybackState.ACTION_PAUSE).build());
        shadowOf(sessions).addController(player);
        menu.mMediaController.mMediaController = player;
    }

    static final String ACTION = "com.local.colorpip.action.PLAYER_RETURN";
    static final class Receivers extends ContextWrapper {
        BroadcastReceiver player;
        Receivers(Context context) { super(context); }
        @Override public Intent registerReceiver(BroadcastReceiver r, IntentFilter filter,
                String permission, Handler handler) {
            return registerReceiver(r, filter, permission, handler, 0);
        }
        @Override public Intent registerReceiver(BroadcastReceiver r, IntentFilter filter,
                String permission, Handler handler, int flags) {
            if (filter.hasAction(ACTION)) {
                assertEquals("android.permission.MANAGE_ACTIVITY_TASKS", permission);
                player = r;
            }
            return null;
        }
    }
    private BroadcastReceiver receiver(boolean legacyOnly) throws Exception {
        Receivers context = new Receivers(ctx);
        Field flag = SystemUiPipHook.class.getDeclaredField("CONFIG_RECEIVER_REGISTERED");
        flag.setAccessible(true);
        ((AtomicBoolean)flag.get(null)).set(false);
        set("legacyMenuAttached", true);
        set("pip2MenuAttached", !legacyOnly);
        var register = SystemUiPipHook.class.getDeclaredMethod("ensureConfigReceiver",Context.class);
        register.setAccessible(true);
        register.invoke(null,context);
        set("visualScreenReady",true);
        assertNotNull(context.player);
        return context.player;
    }
    private Intent signal() {
        return new Intent(ACTION).putExtra("host",42).putExtra("pinned",80).putExtra("owner",PKG)
                .putExtra("user",0).putExtra("display",0).putExtra("when",SystemClock.uptimeMillis());
    }
    private PipTaskReturn capture() {
        return PipTaskReturn.capture(organizer, front, touch);
    }

    private void present() {
        PipTaskReturn request = capture();
        assertNotNull(request);
        organizer.current = front;
        request.enqueue();
        assertNotNull(idle.ready);
        assertEquals(0,menu.expanded);
    }

    @Test public void liveRoomCutoutIsAppliedOnlyByTheWindowWhenPipTaskIsAlreadyGone() {
        state.inPip = false;
        state.pip = null;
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
        organizer.current.isVisible = true;
        present();
        idle.ready.run();
        assertEquals(1,menu.expanded);
        assertNull(capture());
        PipTaskReturn.expand(menu,pip);
        assertEquals(1,menu.expanded);
    }

    @Test public void recentsWithFocusThenVisibilityAlsoWorksOnOlderShell() throws Exception {
        bind(new Legacy());
        organizer.current.isFocused = true;
        pip.topActivity = new ComponentName(PKG,"VideoDetailsActivity");
        present();
        idle.ready.run();
        assertEquals(1,menu.expanded);
    }

    @Test public void disabledPlayerKeepsNativeSwitchAndAnIconCannotDoubleExpand() throws Exception {
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("return",Context.MODE_PRIVATE);
        prefs.edit().putBoolean(PipConstants.appKey(PKG,PipConstants.SUFFIX_OVERRIDE),true)
                .putBoolean(PipConstants.appKey(PKG,PipConstants.SUFFIX_FALLBACK_PIP),false).commit();
        set("cachedConfig",PipConfig.resolve(prefs,PKG));
        assertNull(SystemUiPipHook.returnTouch(PKG));
        prefs.edit().clear().commit();
        set("cachedConfig",PipConfig.resolve(prefs,PKG));
        assertSame(touch,SystemUiPipHook.returnTouch(PKG));
        assertNull(SystemUiPipHook.returnTouch("com.google.android.youtube"));
        present();
        PipTaskReturn.expand(menu,pip);
        idle.ready.run();
        assertEquals(1,menu.expanded);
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
        front.topActivity = organizer.current.topActivity;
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
                case 4: pip.token = new Object(); break;
                case 5: state.inPip = false; break;
                case 6: set("visualScreenReady",false); break;
                case 7: set("cachedConfig",PipConfig.UNAVAILABLE); break;
                case 8: set("activePipPkg","com.other"); break;
                case 9: pip.topActivity = new ComponentName(PKG,"NewVideo"); break;
            }
            idle.ready.run();
            assertEquals("case "+i,0,menu.expanded);
        }
    }

    @Test public void legacyOnlyReceiverHandlesReusedLauncherWithoutForegroundChange() throws Exception {
        bind(new Legacy());
        activate(PKG);
        organizer.current = front;
        assertNull(capture());
        receiver(true).onReceive(ctx, signal());
        assertEquals(1, menu.expanded);
    }

    @Test public void bothBranchesDeduplicateLaunchAndTaskReturnInEitherOrder() throws Exception {
        activate(PKG);
        BroadcastReceiver receiver = receiver(false);
        for (boolean legacy : new boolean[]{true,false}) {
            for (boolean launchFirst : new boolean[]{true,false}) {
                bind(legacy ? new Legacy() : new Modern());
                PipTaskReturn request = capture();
                assertNotNull(request);
                organizer.current = front;
                idle.inline = !launchFirst;
                request.enqueue();
                receiver.onReceive(ctx, signal());
                assertEquals(1, menu.expanded);
                if (launchFirst) idle.ready.run();
                assertEquals(1, menu.expanded);
            }
        }
    }

    @Test public void rejectExpiredOrMisdirectedSignalsOnBothShells() throws Exception {
        activate(PKG);
        BroadcastReceiver receiver = receiver(false);
        for (Touch branch : new Touch[]{new Legacy(), new Modern()}) {
            bind(branch);
            SystemClock.sleep(1100);
            for (Intent wrong : new Intent[]{
                    signal().putExtra("when", SystemClock.uptimeMillis() - 1001),
                    signal().putExtra("when", SystemClock.uptimeMillis() + 1000),
                    signal().putExtra("host", 43), signal().putExtra("pinned", 81),
                    signal().putExtra("user", 1), signal().putExtra("display", 1),
                    signal().putExtra("owner", PipWindow.YOUTUBE)}) {
                receiver.onReceive(ctx, wrong);
                assertEquals(0,menu.expanded);
            }
            organizer.current.userId = 1;
            receiver.onReceive(ctx,signal());
            organizer.current.userId = 0;
            organizer.current.displayId = 1;
            receiver.onReceive(ctx,signal());
            organizer.current.displayId = 0;
            pip.lastParentTaskIdBeforePip = 41;
            receiver.onReceive(ctx,signal());
            pip.lastParentTaskIdBeforePip = 42;
            state.inPip = false;
            receiver.onReceive(ctx,signal());
            state.inPip = true;
            assertEquals(0,menu.expanded);
            receiver.onReceive(ctx,signal());
            assertEquals(1,menu.expanded);
        }
    }

    @Test public void queuedSignalsAndSwipesCannotClaimAnotherTask() throws Exception {
        activate(PKG);
        BroadcastReceiver receiver = receiver(false);
        for (boolean legacy : new boolean[]{true,false}) {
            for (int i = 0; i < 10; i++) {
                bind(legacy ? new Legacy() : new Modern());
                Runnable[] pending = new Runnable[1];
                touch.mMainExecutor = job -> pending[0] = job;
                present();
                receiver.onReceive(ctx,signal());
                assertNotNull(pending[0]);
                switch (i) {
                    case 0: touch.mMenuController = new Menu(); break;
                    case 1: set("activeTouchHandlerRef", new WeakReference<>(new Touch())); break;
                    case 2: transition.mShellTaskOrganizer = new Organizer(); break;
                    case 3: pip.topActivity = new ComponentName(PKG,"NewVideo"); break;
                    case 4:
                        pip.token = new Object();
                        if (legacy) ((Legacy)touch).mPipTaskOrganizer.mToken = pip.token;
                        break;
                    case 5: set("activeShell", ""); break;
                    case 6: set("activeMenuControllerRef", new WeakReference<>(null)); break;
                    case 7: set("cachedConfig",PipConfig.UNAVAILABLE); break;
                    case 8: state.inPip = false; break;
                    case 9:
                        if (legacy) ((Legacy)touch).mPipTaskOrganizer.mToken = new Object();
                        else ((ModernMenu)menu).mPipTransitionState = new State();
                        break;
                }
                pending[0].run();
                idle.ready.run();
                assertEquals("legacy="+legacy+" case="+i,0,menu.expanded);
            }
        }
    }

    static final class CustomClose {
        Object getCloseAction() { return new Object(); }
    }

    @Test public void legacyLauncherLeavesAmbiguousOrAppControlledSessionsAlone() throws Exception {
        bind(new Legacy());
        activate(PKG);
        BroadcastReceiver receiver = receiver(true);
        menu.mCloseAction = new Object();
        receiver.onReceive(ctx,signal());
        menu.mCloseAction = null;
        pip.pictureInPictureParams = new CustomClose();
        receiver.onReceive(ctx,signal());
        pip.pictureInPictureParams = null;
        var player = session.getController();
        PlaybackState state = player.getPlaybackState();
        shadowOf(player).setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING,1000,1f).build());
        receiver.onReceive(ctx,signal());
        shadowOf(player).setPlaybackState(state);
        var other = new MediaSession(ctx,"second");
        try {
            shadowOf(other.getController()).setPackageName(PKG);
            shadowOf(sessions).addController(other.getController());
            receiver.onReceive(ctx,signal());
            shadowOf(sessions).clearControllers();
            receiver.onReceive(ctx,signal());
            shadowOf(sessions).addController(player);
            assertEquals(0,menu.expanded);
            receiver.onReceive(ctx,signal());
            assertEquals(1,menu.expanded);
        } finally { other.release(); }
    }

    @Test public void onlyPip2KeepsTheExistingYoutubeLaunchPath() throws Exception {
        String pkg = PipWindow.YOUTUBE;
        activate(pkg);
        BroadcastReceiver receiver = receiver(false);
        for (Touch branch : new Touch[]{new Legacy(), new Modern()}) {
            bind(branch);
            set("activePipPkg",pkg);
            pip.topActivity = new ComponentName(pkg,"Player");
            organizer.current.topActivity = new ComponentName(pkg,"Home");
            receiver.onReceive(ctx,signal().putExtra("owner",pkg));
            assertEquals(branch instanceof Modern ? 1 : 0,menu.expanded);
        }
    }

    @Test public void unknownBranchOrMissingFieldsFailClosed() throws Exception {
        activate(PKG);
        BroadcastReceiver receiver = receiver(false);
        ((Modern)touch).mPipScheduler = null;
        receiver.onReceive(ctx,signal());
        assertNull(capture());
        assertEquals(0,menu.expanded);
        bind(new Legacy());
        ((Legacy)touch).mPipTaskOrganizer = null;
        receiver.onReceive(ctx,signal());
        assertNull(capture());
        assertEquals(0,menu.expanded);
        bind(new Legacy());
        touch.mMainExecutor = job -> { throw new java.util.concurrent.RejectedExecutionException(); };
        receiver.onReceive(ctx,signal());
        touch.mMainExecutor = Runnable::run;
        set("activeShell","com.unknown");
        receiver.onReceive(ctx,signal());
        assertNull(capture());
        assertEquals(0,menu.expanded);
    }

    @Test public void sameTaskCannotTransferAnOldRequestToAReplacementSession() throws Exception {
        bind(new Legacy());
        activate(PKG);
        BroadcastReceiver receiver = receiver(true);
        Runnable[] pending = new Runnable[1];
        touch.mMainExecutor = job -> pending[0] = job;
        present();
        receiver.onReceive(ctx,signal());
        shadowOf(sessions).clearControllers();
        session.release();
        activate(PKG);
        pending[0].run();
        idle.ready.run();
        assertEquals(0,menu.expanded);
        touch.mMainExecutor = Runnable::run;
        receiver.onReceive(ctx,signal());
        assertEquals(1,menu.expanded);
    }
}
