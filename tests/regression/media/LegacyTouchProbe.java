package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

import java.lang.ref.WeakReference;
import java.time.Duration;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.local.colorpip.xposed.MediaOwnershipProbe.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class LegacyTouchProbe {
    private final MediaOwnershipProbe fixture = new MediaOwnershipProbe();
    private final MediaSession session = new MediaSession(fixture.ctx, "legacy");
    private final MediaController media = session.getController();
    private final Touch touch = new Touch();
    private final Menu menu = new Menu(fixture.ctx);
    private XC_MethodHook hook;
    private long down;
    private float x, y;

    static class TaskInfo {
        Object token = new Object();
        ComponentName topActivity = new ComponentName(BILI, "Player");
    }

    static class Task extends TaskInfo {}

    static class Organizer {
        final Task task = new Task();
        Object mToken = task.token;
        boolean pinned = true;
        boolean isInPip() { return pinned; }
        Task getTaskInfo() { return task; }
    }

    static class LegacyMedia {
        private MediaController mMediaController;
        private void setActiveMediaController(MediaController next) { mMediaController = next; }
    }

    public static class Touch {
        final Organizer mPipTaskOrganizer = new Organizer();
        final Touch mPipBoundsState = this, mMenuController = this;
        final LegacyMedia mMediaController = new LegacyMedia();
        Menu mPipMenuView;
        int dismissed, replayed;
        Rect getBounds() { return new Rect(100, 200, 1000, 700); }
        Touch getMotionHelper() { return this; }
        void dismissPip() { dismissed++; }
        public boolean handleTouchEvent(InputEvent event) throws Throwable {
            var replay = new XC_MethodHook.MethodHookParam();
            replay.thisObject = this;
            replay.args = new Object[]{event};
            XposedHelpers.registry.get("Touch.handleTouchEvent").before(replay);
            assertNull("Replayed DOWN must reach the original Shell handler", replay.getResult());
            assertEquals(MotionEvent.ACTION_DOWN, ((MotionEvent)event).getActionMasked());
            replayed++;
            return true;
        }
    }

    public static class Menu extends FrameLayout {
        final FrameLayout mMenuContainer;
        int cancelled, restored;
        Menu(Context c) {
            super(c);
            mMenuContainer = new FrameLayout(c);
            addView(mMenuContainer);
        }
        void cancelDelayedHide() { cancelled++; }
        public void repostDelayedHide(int delay) { restored++; }
    }

    @Before public void prepare() throws Exception {
        fixture.activate(media, BILI);
        touch.mMediaController.mMediaController = media;
        touch.mPipMenuView = menu;
        set(SYS, "activePipPkg", BILI);
        set(SYS, "activeMenuControllerRef", new WeakReference<>(touch));
        set(SYS, "activeTouchHandlerRef", new WeakReference<>(touch));
        set(SYS, "cachedConfig", fixture.config());
    }

    @After public void clear() throws Exception {
        PipCompletion.bind(null, null, null);
        shadowOf(fixture.manager).clearControllers();
        set(SYS, "activeShell", "");
        set(SYS, "activePipPkg", null);
        set(SYS, "activeMenuControllerRef", new WeakReference<>(null));
        set(SYS, "activeTouchHandlerRef", new WeakReference<>(null));
        session.release();
    }

    private View display(Activity host, String namespace) throws Exception {
        method(SYS, "hookTouchHandler", ClassLoader.class, String.class)
                .invoke(null, getClass().getClassLoader(), namespace);
        hook = XposedHelpers.registry.get("Touch.handleTouchEvent");
        assertNotNull(hook);
        host.setContentView(menu);
        var prefs = fixture.ctx.getSharedPreferences("rail", 0);
        prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, true)
                .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_IOS)
                .putBoolean(PipConstants.KEY_VIDEO_REFRACTION, false).commit();
        PipConfig config = PipConfig.resolve(prefs, null);
        set(SYS, "cachedConfig", config);
        menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, true);
        method(SYS, "applyMenuStyleLayout", Object.class, PipConfig.class, int.class, int.class, boolean.class)
                .invoke(null, menu, config, 900, 500, true);
        menu.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY));
        menu.layout(0, 0, 900, 500);
        View rail = menu.mMenuContainer.getChildAt(0);
        assertEquals(Boolean.TRUE, rail.getTag(SystemUiPipHook.TAG_IOS_PROGRESS_TRACK));
        assertTrue(rail.isShown());
        x = 100 + rail.getLeft() + rail.getWidth()/2f;
        y = 200 + rail.getTop() + rail.getHeight()/2f;
        return rail;
    }

    private boolean dispatch(int action, float dx) throws Throwable {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) down = now;
        MotionEvent event = MotionEvent.obtain(down, now, action, x + dx, y, 0);
        try {
            var p = new XC_MethodHook.MethodHookParam();
            p.thisObject = touch;
            p.args = new Object[]{event};
            hook.before(p);
            return Boolean.TRUE.equals(p.getResult());
        } finally { event.recycle(); }
    }

    private void drag(boolean modern, boolean replace) throws Throwable {
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            View rail = display(host.get(), "com.android.wm.shell." + (modern ? "pip2" : "pip"));
            assertTrue(dispatch(MotionEvent.ACTION_DOWN, 0));
            assertEquals(1, menu.cancelled);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout()+5));
            assertTrue(rail.isPressed());
            assertTrue(dispatch(MotionEvent.ACTION_MOVE, 90));
            if (replace) touch.mPipTaskOrganizer.mToken = touch.mPipTaskOrganizer.task.token = new Object();
            assertTrue(dispatch(MotionEvent.ACTION_UP, 90));
            assertFalse(rail.isPressed());
            assertEquals(1, menu.restored);
            var transport = shadowOf(media.getTransportControls());
            if (replace) assertNotEquals(PlaybackState.ACTION_SEEK_TO, transport.getLastPerformedAction());
            else {
                assertEquals(PlaybackState.ACTION_SEEK_TO, transport.getLastPerformedAction());
                assertTrue(transport.getSeekToPositionMs() > 10000);
            }
        }
    }

    @Test public void legacyRailSeeksAfterLongPress() throws Throwable { drag(false, false); }
    @Test public void modernRailStillSeeksAfterLongPress() throws Throwable { drag(true, false); }
    @Test public void staleTaskCannotCommitSeek() throws Throwable { drag(false, true); }

    @Test public void legacyQuickDragReturnsDownToShellOnce() throws Throwable {
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            display(host.get(), "com.android.wm.shell.pip");
            assertTrue(dispatch(MotionEvent.ACTION_DOWN, 0));
            assertFalse(dispatch(MotionEvent.ACTION_MOVE, 120));
            assertFalse(dispatch(MotionEvent.ACTION_UP, 120));
            assertEquals(1, touch.replayed);
            assertNotEquals(PlaybackState.ACTION_SEEK_TO,
                    shadowOf(media.getTransportControls()).getLastPerformedAction());
        }
    }

    @Test public void legacyQuickDragDoesNotReplayToReplacement() throws Throwable {
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            display(host.get(), "com.android.wm.shell.pip");
            assertTrue(dispatch(MotionEvent.ACTION_DOWN, 0));
            touch.mPipTaskOrganizer.mToken = touch.mPipTaskOrganizer.task.token = new Object();
            assertTrue(dispatch(MotionEvent.ACTION_MOVE, 120));
            assertTrue(dispatch(MotionEvent.ACTION_UP, 120));
            assertEquals(0, touch.replayed);
        }
    }

    @Test public void legacyKeepsForeignAndNonSeekableTouchesNative() throws Throwable {
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            display(host.get(), "com.android.wm.shell.pip");
            touch.mPipTaskOrganizer.mToken = new Object();
            assertFalse(dispatch(MotionEvent.ACTION_DOWN, 0));
            touch.mPipTaskOrganizer.mToken = touch.mPipTaskOrganizer.task.token;
            touch.mPipTaskOrganizer.task.topActivity = new ComponentName(PipWindow.YOUTUBE, "Other");
            assertFalse(dispatch(MotionEvent.ACTION_DOWN, 0));
            touch.mPipTaskOrganizer.task.topActivity = new ComponentName(BILI, "Player");
            shadowOf(media).setPlaybackState(new PlaybackState.Builder(media.getPlaybackState())
                    .setActions(PlaybackState.ACTION_PAUSE).build());
            assertFalse(dispatch(MotionEvent.ACTION_DOWN, 0));
            assertEquals(0, menu.cancelled);
        }
    }

    @Test public void lateSessionBindsOnlyToCurrentLegacyMenuWithoutOpeningIt() throws Throwable {
        String legacy = "com.android.wm.shell.pip";
        method(SYS, "hookMenuController", Class.class, String.class).invoke(null, Touch.class, legacy);
        var callback = XposedHelpers.registry.get("LegacyMedia.setActiveMediaController");
        assertNotNull(callback);
        var change = new XC_MethodHook.MethodHookParam();
        touch.mMediaController.setActiveMediaController(null);
        change.thisObject = touch.mMediaController;
        change.args = new Object[]{media};
        touch.mMediaController.setActiveMediaController(media);
        set(SYS, "activeShell", "com.android.wm.shell.pip2");
        callback.after(change);
        assertTrue(shadowOf(media).getCallbacks().isEmpty());
        set(SYS, "activeShell", legacy);
        change.thisObject = new LegacyMedia();
        callback.after(change);
        assertTrue(shadowOf(media).getCallbacks().isEmpty());
        change.thisObject = touch.mMediaController;
        callback.after(change);
        callback.after(change);
        assertEquals(1, shadowOf(media).getCallbacks().size());
        PlaybackState stopped = state(PlaybackState.STATE_STOPPED, 10);
        shadowOf(media).setPlaybackState(stopped);
        for (var listener : shadowOf(media).getCallbacks()) listener.onPlaybackStateChanged(stopped);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2600));
        assertEquals(1, touch.dismissed);
        touch.mMediaController.setActiveMediaController(null);
        change.args = new Object[]{null};
        callback.after(change);
        assertTrue(shadowOf(media).getCallbacks().isEmpty());
    }

    @Test public void completionChecksRunningTaskAgainAfterDelay() throws Exception {
        for (int mode = 0; mode < 4; mode++) {
            touch.dismissed = 0;
            Organizer organizer = touch.mPipTaskOrganizer;
            organizer.pinned = true;
            organizer.task.topActivity = new ComponentName(BILI, "Player");
            shadowOf(media).setPlaybackState(state(PlaybackState.STATE_PLAYING, 10));
            method(SYS, "bindCompletion", Object.class, boolean.class).invoke(null, touch, true);
            PlaybackState stopped = state(PlaybackState.STATE_STOPPED, 10);
            shadowOf(media).setPlaybackState(stopped);
            for (var callback : shadowOf(media).getCallbacks()) callback.onPlaybackStateChanged(stopped);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2400));
            assertEquals(0, touch.dismissed);
            if (mode == 1) organizer.mToken = organizer.task.token = new Object();
            if (mode == 2) organizer.pinned = false;
            if (mode == 3) organizer.task.topActivity = new ComponentName(PipWindow.YOUTUBE, "Other");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
            assertEquals(mode == 0 ? 1 : 0, touch.dismissed);
            PipCompletion.bind(null, null, null);
        }
    }
}
