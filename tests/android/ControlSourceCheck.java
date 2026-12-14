package com.local.colorpip.xposed;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.RemoteAction;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.local.colorpip.core.ControlSource;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.local.colorpip.core.ControlSource.*;
import static com.local.colorpip.xposed.SystemUiPipHook.currentControlSource;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ControlSourceCheck {
    private static final String OWNER = "example.video";

    static class Shell {
        Menu mPipMenuView;
        final Shell mPipTransitionState = this;
        ComponentName topActivity = new ComponentName(OWNER, "Player");
        Shell getPipTaskInfo() { return this; }
    }

    static class Menu extends FrameLayout {
        Object mController;
        final FrameLayout actionsContainer;
        final LinearLayout mActionsGroup;
        List<?> mActions;
        Menu(Activity activity) {
            super(activity);
            actionsContainer = new FrameLayout(activity);
            addView(actionsContainer);
            mActionsGroup = new LinearLayout(activity);
            actionsContainer.addView(mActionsGroup);
            for (int i = 0; i < 4; i++) mActionsGroup.addView(new View(activity), 42, 42);
            setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, true);
        }
    }

    private static Field field(String name) throws Exception {
        Field f = SystemUiPipHook.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static RemoteAction action(Activity activity, String iconPkg, String creator) {
        PendingIntent intent = PendingIntent.getBroadcast(activity, 1, new Intent(creator),
                PendingIntent.FLAG_IMMUTABLE);
        shadowOf(intent).setCreatorPackage(creator);
        // Deliberately identical labels: title and button count cannot prove ownership.
        return new RemoteAction(Icon.createWithResource(iconPkg, android.R.drawable.ic_media_play),
                "Play", "Play", intent);
    }

    @Test public void oldAndUnrecognizedRepliesDoNotInventEvidence() {
        assertEquals(UNKNOWN, ControlSource.parse(null));
        assertEquals(UNKNOWN, ControlSource.parse("player"));
        assertEquals(UNKNOWN, ControlSource.parse("PLAYER\nprivate"));
        for (ControlSource source : values()) assertEquals(source, ControlSource.parse(source.name()));
    }

    @Test public void reportsOnlyVisibleBindingsInTheCurrentTask() throws Exception {
        Field active = field("activeMenuControllerRef"), config = field("cachedConfig"), owner = field("activePipPkg");
        Object oldActive = active.get(null), oldConfig = config.get(null), oldOwner = owner.get(null);
        boolean screen = SystemUiPipHook.visualScreenReady;
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            SharedPreferences prefs = activity.getSharedPreferences("controls", 0);
            prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, true)
                    .putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, true)
                    .putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_IOS).commit();
            config.set(null, PipConfig.resolve(prefs, OWNER));
            owner.set(null, OWNER);
            SystemUiPipHook.visualScreenReady = true;
            Shell controller = new Shell();
            active.set(null, new WeakReference<>(controller));
            assertEquals(UNKNOWN, currentControlSource());
            Menu menu = controller.mPipMenuView = new Menu(activity);
            menu.mController = controller;
            RemoteAction nativeAction = action(activity, OWNER, OWNER);
            RemoteAction module = action(activity, PipConstants.MODULE_PACKAGE, PipConstants.SYSTEMUI_PACKAGE);
            menu.mActions = Collections.nCopies(3, module);
            assertEquals(UNKNOWN, currentControlSource());
            activity.setContentView(menu);
            assertEquals(COLORPIP, currentControlSource());
            FutureTask<ControlSource> offThread = new FutureTask<>(SystemUiPipHook::currentControlSource);
            new Thread(offThread, "control-source-test").start();
            assertEquals(UNKNOWN, offThread.get(5, TimeUnit.SECONDS));
            menu.mActionsGroup.setAlpha(0f);
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActionsGroup.setAlpha(1f);
            menu.actionsContainer.setAlpha(0f);
            assertEquals(UNKNOWN, currentControlSource());
            menu.actionsContainer.setAlpha(1f);
            menu.mActionsGroup.getChildAt(0).setVisibility(View.GONE);
            menu.mActionsGroup.getChildAt(2).setVisibility(View.GONE);
            assertEquals(COLORPIP, currentControlSource()); // Only the center action is visible.
            menu.mActionsGroup.getChildAt(1).setAlpha(0f);
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActionsGroup.getChildAt(1).setAlpha(1f);
            menu.mActionsGroup.getChildAt(0).setVisibility(View.VISIBLE);
            menu.mActionsGroup.getChildAt(2).setVisibility(View.VISIBLE);
            menu.mActions = Collections.singletonList(module);
            assertEquals(COLORPIP, currentControlSource()); // Play/pause only.
            menu.mActions = Collections.nCopies(2, module);
            assertEquals(COLORPIP, currentControlSource()); // Seek pair only.
            menu.mActions = Arrays.asList(nativeAction, module, nativeAction);
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActions = Collections.nCopies(3, action(activity, PipConstants.MODULE_PACKAGE, OWNER));
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActions = Collections.nCopies(3, nativeAction);
            assertEquals(PLAYER, currentControlSource());
            prefs.edit().putInt(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_CLASSIC)
                    .putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, false).commit();
            config.set(null, PipConfig.resolve(prefs, OWNER));
            assertEquals(PLAYER, currentControlSource());
            menu.mActions = Collections.nCopies(3, module);
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActions = Collections.emptyList();
            assertEquals(UNKNOWN, currentControlSource());
            menu.mActions = Collections.singletonList(nativeAction);
            menu.mActionsGroup.getChildAt(0).setVisibility(View.GONE);
            assertEquals(UNKNOWN, currentControlSource()); // Pool entries 1..3 are irrelevant.
            menu.mActionsGroup.getChildAt(0).setVisibility(View.VISIBLE);
            menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, false);
            assertEquals(UNKNOWN, currentControlSource());
            menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, true);
            menu.mController = new Shell();
            assertEquals(UNKNOWN, currentControlSource());
            menu.mController = controller;
            owner.set(null, "example.other");
            assertEquals(UNKNOWN, currentControlSource());
            owner.set(null, OWNER);
            assertEquals(PLAYER, currentControlSource());
            prefs.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, false).commit();
            config.set(null, PipConfig.resolve(prefs, OWNER));
            assertEquals(UNKNOWN, currentControlSource());
        } finally {
            active.set(null, oldActive);
            config.set(null, oldConfig);
            owner.set(null, oldOwner);
            SystemUiPipHook.visualScreenReady = screen;
        }
    }
}
