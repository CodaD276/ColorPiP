package com.local.colorpip.xposed;

import android.app.ActivityManager.RunningTaskInfo;
import android.content.ComponentName;
import android.graphics.Rect;
import android.os.SystemClock;

import com.local.colorpip.core.PipConstants;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import static com.local.colorpip.xposed.SystemUiPipHook.callMethodZero;
import static com.local.colorpip.xposed.SystemUiPipHook.getFieldValue;

/** Quick switch and Recents can reveal the old host without delivering an Intent. */
final class PipTaskReturn implements Runnable {
    private static final String KEY = "colorpipReturningHost";
    private final Object organizer, touch, controller, state, transitions;
    private final boolean legacy;
    private final Page host, pinned;

    // Task IDs can be reused. A new player or a different page in the same app must win.
    private static final class Page {
        final Object token;
        final ComponentName top;
        final int id;

        Page(Object info) {
            Object value = getFieldValue(info, "taskId");
            id = value instanceof Integer ? (Integer)value : -1;
            token = getFieldValue(info, "token");
            Object page = getFieldValue(info, "topActivity");
            top = page instanceof ComponentName ? (ComponentName)page : null;
        }

        boolean matches(Object info) {
            return id >= 0 && Integer.valueOf(id).equals(getFieldValue(info, "taskId"))
                    && token != null && top != null && token.equals(getFieldValue(info, "token"))
                    && top.equals(getFieldValue(info, "topActivity"));
        }
    }

    private PipTaskReturn(Object organizer, Object touch, Object controller, Object state,
                          Object transitions, boolean legacy, Page host, Page pinned) {
        this.organizer = organizer;
        this.touch = touch;
        this.controller = controller;
        this.state = state;
        this.transitions = transitions;
        this.legacy = legacy;
        this.host = host;
        this.pinned = pinned;
    }

    static void install(ClassLoader loader) {
        installLiveExpand(loader);
        Class<?> type = XposedHelpers.findClassIfExists("com.android.wm.shell.ShellTaskOrganizer", loader);
        if (type == null) return;
        try {
            XposedBridge.hookMethod(PhonePipMenu.instanceVoid(type, "onTaskInfoChanged", RunningTaskInfo.class),
                    new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    RunningTaskInfo info = (RunningTaskInfo)param.args[0];
                    if (info == null || info.topActivity == null) return;
                    Object touch = SystemUiPipHook.returnTouch(info.topActivity.getPackageName());
                    if (touch == null) return;
                    PipTaskReturn request = capture(param.thisObject, info, touch);
                    if (request != null) param.setObjectExtra(KEY, request);
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    // Shell replaces the cached task in onTaskInfoChanged. runOnIdle may run inline.
                    if (param.getThrowable() != null) return;
                    PipTaskReturn request = (PipTaskReturn)param.getObjectExtra(KEY);
                    if (request != null) request.enqueue();
                }
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Native task switch retained");
        }
    }

    private static void installLiveExpand(ClassLoader loader) {
        try {
            Class<?> handler = loader.loadClass("com.android.wm.shell.pip2.phone.transition.PipExpandHandler");
            Class<?> change = loader.loadClass("android.window.TransitionInfo$Change");
            XposedBridge.hookMethod(PhonePipMenu.instanceVoid(handler, "adjustBoundsForAppCompat",
                    Rect.class, change, int.class), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (keepLiveExpandBounds(param.thisObject, (Rect)param.args[0], param.args[1],
                            (Integer)param.args[2])) {
                        param.setResult(null);
                        XposedBridge.log("[ColorPiP] Live room retained fullscreen expand bounds");
                    }
                }
            });
        } catch (ClassNotFoundException | NoSuchMethodException olderShell) {
            // Earlier Shells have no separate letterbox adjustment on expand.
        } catch (RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Native expand bounds retained");
        }
    }

    // Shell has already reparented the player to its host and marked PiP as exiting.
    // The live window accounts for the top cutout itself. Using the inset frame as the
    // Activity leash destination too would shift the entire room down by that inset.
    static boolean keepLiveExpandBounds(Object handler, Rect end, Object parent, int rotation) {
        if (rotation != 0 || end == null || end.isEmpty()) return false;
        Object task = callMethodZero(parent, "getTaskInfo");
        Object top = getFieldValue(task, "topActivity");
        if (!(top instanceof ComponentName)) return false;
        ComponentName room = (ComponentName)top;
        if (!PipConstants.isBiliLiveRoom(room.getPackageName(), room.getClassName())
                || SystemUiPipHook.returnTouch(room.getPackageName()) == null
                || !Integer.valueOf(1).equals(callMethodZero(task, "getWindowingMode"))) return false;
        Object box = getFieldValue(getFieldValue(task, "appCompatTaskInfo"), "topActivityLetterboxBounds");
        if (!(box instanceof Rect)) return false;
        Rect inner = (Rect)box;
        return !inner.isEmpty() && inner.top > end.top && inner.bottom == end.bottom
                && inner.left == end.left && inner.right == end.right
                && end.equals(callMethodZero(getFieldValue(handler, "mPipDisplayLayoutState"), "getDisplayBounds"));
    }

    private static boolean foreground(Object info) {
        return Boolean.TRUE.equals(getFieldValue(info, "isFocused"))
                && Boolean.TRUE.equals(getFieldValue(info, "isVisible"));
    }

    private static Object task(Object organizer, int id) {
        try {
            return XposedHelpers.callMethod(organizer, "getRunningTaskInfo", id);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static Object player(Object state, boolean legacy) {
        return legacy ? getFieldValue(state, "mTaskInfo") : callMethodZero(state, "getPipTaskInfo");
    }

    static PipTaskReturn capture(Object organizer, Object host, Object touch) {
        if (!foreground(host)) return null;
        Object controller = getFieldValue(touch, "mMenuController");
        Object state = getFieldValue(touch, "mPipTransitionState");
        boolean legacy = state == null;
        Object source = getFieldValue(touch, legacy ? "mPipTaskOrganizer" : "mPipScheduler");
        if (legacy) state = source;
        if (controller == null || !Boolean.TRUE.equals(callMethodZero(state, "isInPip"))) return null;
        Object pip = player(state, legacy);
        if (!PipClose.isPlayerHost(pip, host)) return null;
        Page destination = new Page(host);
        Object before = task(organizer, destination.id);
        if (!destination.matches(before) || foreground(before)) return null;
        Object transition = getFieldValue(source, "mPipTransitionController");
        Object transitions = getFieldValue(transition, "mTransitions");
        if (transitions == null || organizer != getFieldValue(transition, "mShellTaskOrganizer")) return null;
        return new PipTaskReturn(organizer, touch, controller, state, transitions, legacy,
                destination, new Page(pip));
    }

    void enqueue() {
        try {
            XposedHelpers.callMethod(transitions, "runOnIdle", this);
        } catch (RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Native return retained during task switch");
        }
    }

    @Override public void run() {
        // A swipe may be canceled, a new video opened, or the original task replaced.
        if (touch != SystemUiPipHook.returnTouch(host.top.getPackageName())
                || controller != getFieldValue(touch, "mMenuController") || PipClose.isClosing(touch)
                || !Boolean.TRUE.equals(callMethodZero(state, "isInPip"))) return;
        Object current = task(organizer, host.id);
        Object pip = player(state, legacy);
        if (foreground(current) && host.matches(current) && pinned.matches(pip)
                && PipClose.isPlayerHost(pip, current)) expand(controller, pip);
    }

    // A single icon tap may also surface the same host. Shell queues expansion asynchronously.
    private static Object lastToken;
    private static long lastTime;
    static void expand(Object controller, Object pip) {
        if (PipConstants.isBiliFamilyPackage(PipClose.owner(pip))) {
            Object token = getFieldValue(pip, "token");
            long now = SystemClock.uptimeMillis();
            if (token != null && token.equals(lastToken) && PipReturn.fresh(lastTime, now)) return;
            lastToken = token;
            lastTime = now;
        }
        callMethodZero(controller, "onPipExpand");
    }
}
