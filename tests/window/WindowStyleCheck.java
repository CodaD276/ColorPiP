package com.local.colorpip.xposed;

import android.app.RemoteAction;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class WindowStyleCheck {
    private final Context context = RuntimeEnvironment.getApplication();

    @Test public void launcherBringsTaskForwardWithoutDelivery() {
        android.content.Intent launch = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setComponent(new android.content.ComponentName("org.example.player", "Home"))
                .setFlags(0x10600000);
        assertTrue(PipReturn.launcherRequest(launch, 2));
        assertTrue(PipReturn.launcherRequest(launch, 3));
        assertFalse(PipReturn.launcherRequest(launch, 0));
        assertFalse(PipReturn.launcherRequest(launch, -1));
        assertFalse(PipReturn.launcherRequest(new android.content.Intent(launch)
                .setData(android.net.Uri.parse("example://watch")), 2));
        assertFalse(PipReturn.launcherRequest(new android.content.Intent(launch)
                .setAction(android.content.Intent.ACTION_VIEW), 2));
        assertTrue(PipReturn.shellLaunch(0, "com.android.shell"));
        assertTrue(PipReturn.shellLaunch(2000, "com.android.shell"));
        assertFalse(PipReturn.shellLaunch(0, "org.example.app"));
        assertFalse(PipReturn.shellLaunch(10007, "com.android.shell"));
    }

    private static Object listener(View view) {
        return SystemUiPipHook.getFieldValue(SystemUiPipHook.getFieldValue(view, "mListenerInfo"), "mOnTouchListener");
    }

    @Test public void restoreOriginalFeedback() {
        FrameLayout view = new FrameLayout(context);
        View.OnTouchListener original = (v, e) -> false;
        view.setOnTouchListener(original);
        Drawable ripple = new RippleDrawable(ColorStateList.valueOf(0xff778899), null, null);
        view.setForeground(ripple);
        view.setClipChildren(true);
        view.setClipToPadding(true);
        PipMenuPress.stripRipple(view, 0);
        PipMenuPress.attachSpringTouch(view, .9f, 0, 100);
        assertNotSame(original, listener(view));
        assertNull(view.getForeground());
        assertFalse(view.getClipChildren());
        View.OnTouchListener installed = (View.OnTouchListener)listener(view);
        PipMenuPress.attachSpringTouch(view, .9f, 0, 100);
        assertSame(installed, listener(view));
        PipMenuPress.restoreBindings(view);
        PipMenuPress.restoreBindings(view);
        assertSame(original, listener(view));
        assertSame(ripple, view.getForeground());
        assertTrue(view.getClipChildren());
        assertTrue(view.getClipToPadding());
    }

    static class Menu extends FrameLayout {
        final Menu mController = this, mPipMenuView = this;
        void hideMenu(Runnable callback, boolean dismiss, boolean resize, int animation) {}
        void onPipExpand() {}
        final FrameLayout mViewRoot, mMenuContainer;
        final LinearLayout mActionsGroup;
        final ImageButton mDismissButton;
        List<?> mActions;
        Menu(Context context) {
            super(context);
            mViewRoot = new FrameLayout(context);
            mMenuContainer = new FrameLayout(context);
            mDismissButton = new ImageButton(context);
            mActionsGroup = new LinearLayout(context);
            addView(mViewRoot);
            mViewRoot.addView(mMenuContainer);
            mViewRoot.addView(mDismissButton, 32, 32);
            FrameLayout row = new FrameLayout(context);
            mMenuContainer.addView(row);
            row.addView(mActionsGroup);
            for (int i = 0; i < 5; i++) mActionsGroup.addView(new ImageButton(context), 32, 32);
        }
    }

    static class Player {
        MediaController mMediaController;
    }

    static class Controller {
        final Player mMediaController = new Player();
        List<?> mAppActions = java.util.Arrays.asList("background", "play", "next");
        Object mCloseAction;
    }

    private static void playback(MediaController media, long flags, int state, long position, long duration) {
        shadowOf(media).setPlaybackState(new PlaybackState.Builder().setActions(flags)
                .setState(state, position, 1f).build());
        shadowOf(media).setMetadata(new MediaMetadata.Builder()
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration).build());
    }

    @Implements(value=de.robv.android.xposed.XposedBridge.class, isInAndroidSdk=false)
    public static class BridgeLog {
        @Implementation protected static void log(String text) {}
    }

    @Test @Config(qualifiers="560dpi", shadows=BridgeLog.class)
    public void youtubeUsesSeekOnlyForItsOwnSeekableSession() throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("youtube-window", 0);
        prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, true)
                .putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, true)
                .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_IOS)
                .putInt(PipConstants.KEY_SEEK_STEP_SEC, 10).commit();
        PipConfig cfg = PipConfig.resolve(prefs, PipWindow.YOUTUBE);
        Controller shell = new Controller();
        Field owner = SystemUiPipHook.class.getDeclaredField("activePipPkg");
        owner.setAccessible(true);
        Object previous = owner.get(null);
        MediaSession session = new MediaSession(context, "pip");
        MediaSession other = new MediaSession(context, "pip-other");
        MediaSessionManager manager = context.getSystemService(MediaSessionManager.class);
        try {
            owner.set(null, PipWindow.YOUTUBE);
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            MediaController media = session.getController();
            shell.mMediaController.mMediaController = media;
            shadowOf(media).setPackageName(PipWindow.YOUTUBE);
            playback(media, 8615, PlaybackState.STATE_PAUSED, 30959, 120000);
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            shadowOf(manager).addController(media);
            List<RemoteAction> actions = SystemUiPipHook.customMenuActions(shell, cfg);
            assertNotNull(actions);
            assertEquals(3, actions.size());
            String[] ops = {PipConstants.ACTION_PIP_SEEK_BACK, PipConstants.ACTION_PIP_PLAY_PAUSE,
                    PipConstants.ACTION_PIP_SEEK_FWD};
            String[] labels = {"-10s", "Play", "+10s"};
            for (int i = 0; i < 3; i++) {
                RemoteAction action = actions.get(i);
                Intent intent = shadowOf(action.getActionIntent()).getSavedIntent();
                assertEquals(ops[i], intent.getAction());
                assertEquals(PipConstants.SYSTEMUI_PACKAGE, intent.getPackage());
                assertEquals(labels[i], action.getTitle());
                assertTrue(action.getActionIntent().isImmutable());
            }
            assertEquals("background", shell.mAppActions.get(0));
            checkTransportLayout(actions, cfg);
            playback(media, 8615, PlaybackState.STATE_PLAYING, 30959, 120000);
            assertEquals("Pause", SystemUiPipHook.customMenuActions(shell, cfg).get(1).getTitle());
            shell.mCloseAction = new Object();
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            shell.mCloseAction = null;
            prefs.edit().putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, false).commit();
            assertNull(SystemUiPipHook.customMenuActions(shell, PipConfig.resolve(prefs, PipWindow.YOUTUBE)));
            for (long[] input : new long[][]{{8615, 0, 0}, {8615, -1, 120000},
                    {PlaybackState.ACTION_PLAY, 0, 120000}, {PlaybackState.ACTION_SEEK_TO, 0, 120000}}) {
                playback(media, input[0], PlaybackState.STATE_PAUSED, input[1], input[2]);
                assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            }
            playback(media, 8615, PlaybackState.STATE_PAUSED, 30959, 120000);
            shadowOf(media).setPackageName(PipConstants.BILI_PACKAGE);
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            owner.set(null, PipConstants.BILI_PACKAGE);
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
            shell.mAppActions = Collections.emptyList();
            assertEquals(3, SystemUiPipHook.customMenuActions(shell, cfg).size());
            owner.set(null, PipWindow.YOUTUBE);
            shadowOf(media).setPackageName(PipWindow.YOUTUBE);
            shadowOf(other.getController()).setPackageName(PipWindow.YOUTUBE);
            shadowOf(manager).addController(other.getController());
            assertNull(SystemUiPipHook.customMenuActions(shell, cfg));
        } finally {
            owner.set(null, previous);
            shadowOf(manager).clearControllers();
            session.release();
            other.release();
        }
    }

    private void checkTransportLayout(List<RemoteAction> actions, PipConfig cfg) throws Exception {
        Method apply = SystemUiPipHook.class.getDeclaredMethod("applyMenuStyleLayout",
                Object.class, PipConfig.class, int.class, int.class, boolean.class);
        apply.setAccessible(true);
        Menu menu = new Menu(context);
        menu.mActions = actions;
        apply.invoke(null, menu, cfg, 1158, 651, true);
        LinearLayout row = menu.mActionsGroup;
        LinearLayout.LayoutParams center = (LinearLayout.LayoutParams) row.getChildAt(1).getLayoutParams();
        assertEquals(182, center.width);
        assertEquals(147, row.getChildAt(0).getLayoutParams().width);
        assertTrue(center.leftMargin > 0);
        assertEquals(center.leftMargin, center.rightMargin);
        apply.invoke(null, menu, cfg, 300, 400, true);
        assertEquals(View.GONE, row.getChildAt(0).getVisibility());
        assertEquals(View.VISIBLE, row.getChildAt(1).getVisibility());
        assertEquals(View.GONE, row.getChildAt(2).getVisibility());
        menu.mActions = Collections.nCopies(3, "app");
        apply.invoke(null, menu, cfg, 300, 400, false);
        assertRowFits(row, 3, 300);
        apply.invoke(null, menu, cfg, 1158, 651, true);
        assertRowFits(row, 3, 1158);
        assertEquals(center.width, row.getChildAt(1).getLayoutParams().width);
    }

    private static void assertRowFits(LinearLayout row, int count, int width) {
        int total = 0, lastMargin = 0;
        for (int i = 0; i < count; i++) {
            View button = row.getChildAt(i);
            assertEquals(View.VISIBLE, button.getVisibility());
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
            if (i > 0) assertTrue(lastMargin + lp.leftMargin > 0);
            assertTrue(lp.width > button.getPaddingLeft() + button.getPaddingRight());
            total += lp.leftMargin + lp.width + lp.rightMargin;
            lastMargin = lp.rightMargin;
        }
        assertTrue(total <= width);
    }

    @Test public void pooledActionCounts() throws Exception {
        Method apply = SystemUiPipHook.class.getDeclaredMethod("applyMenuStyleLayout",
                Object.class, PipConfig.class, int.class, int.class, boolean.class);
        apply.setAccessible(true);
        SharedPreferences prefs = context.getSharedPreferences("synthetic-window", 0);
        prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, true)
                .putBoolean(PipConstants.KEY_VIDEO_REFRACTION, false)
                .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_IOS)
                .putInt("layout_close_scale", 75).putInt("layout_expand_scale", 75).commit();
        PipConfig cfg = PipConfig.resolve(prefs, null);
        Menu menu = new Menu(context);
        int close = -1;
        for (int count : new int[]{3, 0, 2, 1, 5, 3}) {
            menu.mActions = Collections.nCopies(count, "bound");
            apply.invoke(null, menu, cfg, 900, 500, true);
            assertRowFits(menu.mActionsGroup, count, 900);
            int width = menu.mDismissButton.getLayoutParams().width;
            if (close == -1) close = width;
            assertEquals(close, width);
            assertEquals(width, menu.mMenuContainer.getChildAt(1).getLayoutParams().width);
            for (int i = 0; i < 5; i++)
                assertEquals(i < count ? View.VISIBLE : View.GONE, menu.mActionsGroup.getChildAt(i).getVisibility());
        }
        prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, false).commit();
        apply.invoke(null, menu, PipConfig.resolve(prefs, null), 900, 500, true);
        assertEquals(32, menu.mDismissButton.getLayoutParams().width);
        assertNull(listener(menu.mDismissButton));
        assertTrue(menu.mActionsGroup.getClipChildren());
    }
}
