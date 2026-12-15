package com.local.colorpip.xposed;

import android.graphics.Rect;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Resolve each Shell's exact methods once, then attach those same members. */
final class PhonePipMenu {
    final Class<?> view;
    final Class<?> controller;
    final Method actions;
    final Method show;

    private PhonePipMenu(Class<?> view, Class<?> controller) throws ReflectiveOperationException {
        this.view = view;
        this.controller = controller;
        Field field = controller.getDeclaredField("mPipMenuView");
        if (!ViewGroup.class.isAssignableFrom(view) || field.getType() != view
                || Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException("mPipMenuView");
        actions = instanceVoid(view, "updateActionViews", int.class, Rect.class);
        Method display;
        try {
            display = instanceVoid(view, "showMenu", int.class, Rect.class,
                    boolean.class, boolean.class, boolean.class);
        } catch (NoSuchMethodException older) {
            display = instanceVoid(view, "showMenu", int.class, Rect.class,
                    boolean.class, boolean.class, boolean.class, boolean.class);
        }
        show = display;
    }

    static PhonePipMenu resolve(ClassLoader loader, String namespace) {
        try {
            return new PhonePipMenu(loader.loadClass(namespace + ".phone.PipMenuView"),
                    loader.loadClass(namespace + ".phone.PhonePipMenuController"));
        } catch (ReflectiveOperationException | SecurityException | LinkageError missing) {
            return null;
        }
    }

    static Method instanceVoid(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method m = type.getDeclaredMethod(name, parameters);
        if (m.getReturnType() != void.class || Modifier.isStatic(m.getModifiers())
                || Modifier.isAbstract(m.getModifiers())) throw new NoSuchMethodException(name);
        return m;
    }

    static Method resizeFinish(Class<?> scheduler) throws NoSuchMethodException {
        try {
            return instanceVoid(scheduler, "scheduleFinishPipBoundsChange", Rect.class);
        } catch (NoSuchMethodException older) {
            return instanceVoid(scheduler, "scheduleFinishResizePip", Rect.class);
        }
    }

    // Only Shells accepting a caller-supplied transaction can restore the previous task.
    Method closeButton(ClassLoader loader, String namespace) {
        try {
            String phone = namespace + ".phone.";
            Class<?> scheduler = loader.loadClass(phone + "PipScheduler");
            Class<?> transition = loader.loadClass(phone + "PipTransition");
            Class<?> transaction = loader.loadClass("android.window.WindowContainerTransaction");
            for (String name : new String[]{"getRemovePipTransaction", "getExitPipViaExpandTransaction"}) {
                Method factory = scheduler.getDeclaredMethod(name);
                if (factory.getReturnType() != transaction || Modifier.isStatic(factory.getModifiers())) return null;
            }
            instanceVoid(transition, "startRemoveTransition", transaction, boolean.class);
            instanceVoid(transition, "cleanUpState");
            instanceVoid(controller, "hideMenu", int.class, boolean.class);
            return instanceVoid(view, "dismissPip");
        } catch (ReflectiveOperationException | SecurityException | LinkageError missing) {
            return null;
        }
    }

    boolean bind(XC_MethodHook onActions, XC_MethodHook onShow) {
        XC_MethodHook.Unhook first = XposedBridge.hookMethod(actions, onActions);
        if (first == null) return false;
        boolean attached = false;
        try {
            attached = XposedBridge.hookMethod(show, onShow) != null;
            return attached;
        } finally {
            if (!attached) first.unhook();
        }
    }
}
