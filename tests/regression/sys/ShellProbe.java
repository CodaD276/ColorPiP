package com.local.colorpip.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.Size;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ShellProbe {
    private static final Class<?> HOOK = SystemUiPipHook.class;
    private final Context context = RuntimeEnvironment.getApplication();

    private static void set(String key, Object value) throws Exception {
        Field field = HOOK.getDeclaredField(key);
        field.setAccessible(true);
        field.set(null, value);
    }

    static class Host {
        Object mPipTransitionState = this, mPipBoundsState = this;
        final Object token = new Object();
        Rect bounds = new Rect(40, 80, 666, 432);
        Point min = new Point(1044, 587), max = new Point(1656, 932);
        Object getPipTaskToken() { return token; }
        Rect getBounds() { return bounds; }
        Point getMinSize() { return min; }
        Point getMaxSize() { return max; }
        float getAspectRatio() { return 16f/9; }
    }

    @Test public void displayChangeRespectsBothNewLimitsAndPreservesPreference() {
        Host host = new Host();
        Rect candidate = new Rect(0, 0, 1044, 587);
        SystemUiPipHook.fitRotationBounds(host, candidate);
        assertEquals(new Rect(0, 0, 1044, 587), candidate);
        host.bounds.set(candidate);
        host.min.set(420, 236);
        host.max.set(500, 281);
        SystemUiPipHook.fitRotationBounds(host, candidate);
        assertEquals(new Rect(0, 0, 500, 281), candidate);
        host.bounds.set(candidate);
        host.max.set(1020, 574);
        SystemUiPipHook.fitRotationBounds(host, candidate);
        assertEquals(new Rect(0, 0, 626, 352), candidate);
    }

    static class Display {
        Object pipDisplayLayoutState = this, mPipDisplayLayoutState = this;
        int id;
        int getDisplayId() { return id; }
        Rect getDisplayBounds() { return new Rect(0, 0, 1080, 2400); }
        Rect getInsetBounds() { return new Rect(0, 0, 1020, 2170); }
    }

    @Test public void rememberPortraitAreaWithinDisplayAndAspectLimits() throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("sizing", 0);
        prefs.edit().putBoolean(PipConstants.KEY_REMEMBER_PIP_SIZE, true)
                .putInt(PipConstants.KEY_MIN_WIDTH_PCT, 58).putInt(PipConstants.KEY_DEFAULT_WIDTH_PCT, 65)
                .putInt(PipConstants.KEY_MAX_WIDTH_PCT, 92).commit();
        set("cachedConfig", PipConfig.resolve(prefs, null));
        Display source = new Display();
        float tall = 9f / 16;
        SystemUiPipHook.SizeKind normal = SystemUiPipHook.SizeKind.DEFAULT;
        Size first = SystemUiPipHook.computeConfiguredSize(source, tall, normal);
        Size max = SystemUiPipHook.computeConfiguredSize(source, tall, SystemUiPipHook.SizeKind.MAX);
        assertTrue(max.getHeight() >= 1600);
        assertTrue(first.getHeight() < 1600);
        SystemUiPipHook.recordRememberedSize(source, new Rect(0, 0, 900, 1600));
        assertEquals(new Size(900, 1600), SystemUiPipHook.computeConfiguredSize(source, tall, normal));
        source.id = 1;
        assertEquals(first, SystemUiPipHook.computeConfiguredSize(source, tall, normal));
        source.id = 0;
        assertEquals(SystemUiPipHook.computeConfiguredSize(source, 16f/9, SystemUiPipHook.SizeKind.MAX),
                SystemUiPipHook.computeConfiguredSize(source, 16f/9, normal));
    }

    static class Controller {
        Menu mPipMenuView;
        int expansions;
        boolean failed;
        void onPipExpand() {
            expansions++;
            if (failed) throw new IllegalStateException("transition interrupted");
        }
    }

    static class Menu extends FrameLayout {
        final FrameLayout mViewRoot, mMenuContainer;
        final LinearLayout mActionsGroup;
        final ImageButton mDismissButton, stock;
        final GradientDrawable mBackgroundDrawable = new GradientDrawable();
        final GradientDrawable containerBg = new GradientDrawable();
        final java.util.List<?> mActions = java.util.List.of();
        Menu(Context context) {
            super(context);
            mViewRoot = new FrameLayout(context);
            mMenuContainer = new FrameLayout(context);
            mDismissButton = new ImageButton(context);
            mActionsGroup = new LinearLayout(context);
            stock = new ImageButton(context);
            addView(mViewRoot);
            mViewRoot.addView(mMenuContainer);
            mViewRoot.addView(mDismissButton, 32, 32);
            mMenuContainer.setBackground(containerBg);
            FrameLayout row = new FrameLayout(context);
            mMenuContainer.addView(row);
            row.addView(mActionsGroup);
            mMenuContainer.addView(stock);
        }
        void updateActionViews(int state, Rect rect) {}
        void showMenu(int state, Rect rect, boolean a, boolean b, boolean c) {}
        int nativeHides;
        void hideMenu() { nativeHides++; }
    }
    static class Capable extends Menu {
        final Controller mController = new Controller();
        Capable(Context c) { super(c); mController.mPipMenuView = this; }
        int hides;
        boolean failed;
        void hideMenu(Runnable action, boolean a, boolean b, int animation) {
            hides++;
            if (failed) throw new NoSuchMethodError("lost private dependency");
        }
    }
    static class LegacyMenu extends Menu {
        final Controller mController = new Controller();
        LegacyMenu(Context c) { super(c); mController.mPipMenuView = this; }
    }

    private void style(Menu menu, boolean enabled) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("probe", 0);
        prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, enabled)
                .putBoolean(PipConstants.KEY_VIDEO_REFRACTION, false)
                .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_IOS).commit();
        set("activeMenuControllerRef", new WeakReference<>(SystemUiPipHook.getFieldValue(menu,"mController")));
        Method style = HOOK.getDeclaredMethod("applyMenuStyleLayout", Object.class, PipConfig.class,
                int.class, int.class, boolean.class);
        style.setAccessible(true);
        PipConfig cfg = PipConfig.resolve(prefs, null);
        set("cachedConfig", cfg);
        style.invoke(null, menu, cfg, 900, 500, true);
    }

    @Test public void missingHideRetainsWorkingStockAction() throws Exception {
        LegacyMenu menu = new LegacyMenu(context);
        menu.stock.setOnClickListener(v -> menu.mController.onPipExpand());
        style(menu, true);
        assertFalse(SystemUiPipHook.hasExpandAction());
        assertEquals(View.VISIBLE, menu.stock.getVisibility());
        assertTrue(menu.stock.performClick());
        assertEquals(1, menu.mController.expansions);
        for (int i = 2; i < menu.mMenuContainer.getChildCount(); ++i)
            assertFalse(menu.mMenuContainer.getChildAt(i) instanceof ImageButton);
    }

    @Test public void restoreDismissAndScrimExactly() throws Exception {
        Capable menu = new Capable(context);
        menu.mDismissButton.setScaleType(ImageView.ScaleType.CENTER_CROP);
        menu.mDismissButton.setImageTintList(ColorStateList.valueOf(Color.BLUE));
        menu.mBackgroundDrawable.setCornerRadius(23f);
        float[] radii = {2,2,3,3,4,4,5,5};
        menu.containerBg.setCornerRadii(radii.clone());
        GradientDrawable original = new GradientDrawable();
        menu.setBackground(original);
        style(menu, true);
        assertEquals(0f,menu.mBackgroundDrawable.getCornerRadius(),0f);
        assertEquals(View.GONE,menu.stock.getVisibility());
        assertEquals(Color.WHITE,menu.mDismissButton.getImageTintList().getDefaultColor());
        style(menu, true);
        View button = menu.mMenuContainer.getChildAt(2);
        style(menu, false);
        assertSame(original,menu.getBackground());
        assertNull(menu.mViewRoot.getBackground());
        assertEquals(Color.BLUE,menu.mDismissButton.getImageTintList().getDefaultColor());
        assertEquals(ImageView.ScaleType.CENTER_CROP,menu.mDismissButton.getScaleType());
        assertNull(menu.mDismissButton.getDrawable());
        assertEquals(23f,menu.mBackgroundDrawable.getCornerRadius(),0f);
        assertSame(menu.containerBg,menu.mMenuContainer.getBackground());
        assertArrayEquals(radii,menu.containerBg.getCornerRadii(),0);
        assertEquals(2,menu.mMenuContainer.getChildCount());
        assertEquals(View.VISIBLE,menu.stock.getVisibility());
        button.performClick();
        assertEquals(0,menu.mController.expansions);
    }

    @Test public void expandOnlyOnceEvenWithFailingHost() throws Exception {
        for (int failure = 0; failure <= 2; failure++) {
            Capable menu = new Capable(context);
            menu.failed = failure == 1;
            menu.mController.failed = failure == 2;
            style(menu, true);
            assertTrue(SystemUiPipHook.hasExpandAction());
            View expand = menu.mMenuContainer.getChildAt(2);
            assertTrue(expand instanceof ImageButton);
            expand.performClick();
            expand.performClick();
            assertEquals(1,menu.hides);
            assertEquals(1,menu.mController.expansions);
            assertEquals(failure == 0, SystemUiPipHook.hasExpandAction());
            if (failure != 0) {
                assertEquals(View.VISIBLE, menu.stock.getVisibility());
                assertEquals(View.GONE, expand.getVisibility());
            }
        }
    }

    @Test public void staleMenuCannotExpandReplacement() throws Exception {
        Capable menu = new Capable(context);
        style(menu, true);
        menu.mController.mPipMenuView = new Menu(context);
        menu.mMenuContainer.getChildAt(2).performClick();
        assertEquals(0,menu.hides);
        assertEquals(0,menu.mController.expansions);
    }

    @Test public void lockOrDetachDoesNotExpandOrReplayHide() throws Exception {
        LegacyMenu old = new LegacyMenu(context);
        style(old, true);
        SystemUiPipHook.MenuExpansion.hideForLock(old);
        assertEquals(1, old.nativeHides);
        Capable menu = new Capable(context);
        menu.failed = true;
        style(menu, true);
        SystemUiPipHook.MenuExpansion.hideForLock(menu);
        assertEquals(1, menu.hides);
        assertEquals(0, menu.nativeHides);
        assertEquals(0, menu.mController.expansions);
        style(menu, false);
        SystemUiPipHook.MenuExpansion.hideForLock(menu);
        assertEquals(0, menu.nativeHides);
        menu.failed = false;
        style(menu, true);
        menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
        menu.mMenuContainer.getChildAt(2).performClick();
        assertEquals(0, menu.mController.expansions);
    }

    static class Legacy {
        Object mPipTaskOrganizer = this, mMenuController = this;
        boolean pinned = true;
        boolean isInPip() { return pinned; }
        int updateCount;
        void updateMenuActions() { updateCount++; }
    }
    static class Second extends Legacy {
        Object mPipTransitionState = this;
    }

    @Test public void liveUpdateUsesActiveShell() throws Exception {
        Method live = HOOK.getDeclaredMethod("applyLiveConfigUpdate", String.class);
        live.setAccessible(true);
        de.robv.android.xposed.XSharedPreferences.readable = true;
        for (Legacy handler : new Legacy[]{new Legacy(), new Second()}) {
            set("cachedConfig", PipConfig.defaults());
            set("activeTouchHandlerRef", new WeakReference<>(handler));
            live.invoke(null, PipConstants.KEY_SEEK_STEP_SEC);
            assertEquals(15, SystemUiPipHook.getConfig().seekStepSec);
            assertEquals(1, handler.updateCount);
            handler.pinned = false;
            live.invoke(null, PipConstants.KEY_SEEK_STEP_SEC);
            assertEquals(1, handler.updateCount);
        }
    }
}
