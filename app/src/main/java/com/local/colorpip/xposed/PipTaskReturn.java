package com.local.colorpip.xposed;

import android.app.ActivityManager.RunningTaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.os.SystemClock;

import com.local.colorpip.core.PipConstants;

import java.util.concurrent.Executor;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import static com.local.colorpip.xposed.SystemUiPipHook.callMethodZero;
import static com.local.colorpip.xposed.SystemUiPipHook.getFieldValue;

/** Quick switch and Recents can reveal the old host without delivering an Intent. */
final class PipTaskReturn implements Runnable {
    private static final String KEY = "colorpipReturningHost";
    private final Window window;
    private final Page host;

    // Snapshot identities before handing work to Shell. RunningTaskInfo itself is mutable.
    static final class Window {
        final Object touch, controller, pip, organizer, transitions;
        final Page pinned;
        final MediaController media;

        Window(Object touch, Object controller, Object pip, Object organizer, Object transitions,
               MediaController media) {
            this.touch = touch;
            this.controller = controller;
            this.pip = pip;
            this.organizer = organizer;
            this.transitions = transitions;
            this.pinned = new Page(pip);
            this.media = media;
        }

        Window current() {
            Window now = SystemUiPipHook.returnWindow(touch);
            if (now == null || controller != now.controller || organizer != now.organizer
                    || transitions != now.transitions || !pinned.matches(now.pip)) return null;
            // Task callbacks do not require a session, but cannot take over a replacement.
            if (media != null && (now.media == null
                    || !media.getSessionToken().equals(now.media.getSessionToken()))) return null;
            return now;
        }
    }

    // Task IDs can be reused. A new player or a different page in the same app must win.
    private static final class Page {
        final Object token;
        final ComponentName top;
        final int id;
        final Object user, display;

        Page(Object info) {
            Object value = getFieldValue(info, "taskId");
            id = value instanceof Integer ? (Integer)value : -1;
            token = getFieldValue(info, "token");
            user = getFieldValue(info, "userId");
            display = getFieldValue(info, "displayId");
            Object page = getFieldValue(info, "topActivity");
            top = page instanceof ComponentName ? (ComponentName)page : null;
        }

        boolean matches(Object info) {
            return id >= 0 && Integer.valueOf(id).equals(getFieldValue(info, "taskId"))
                    && token != null && top != null && token.equals(getFieldValue(info, "token"))
                    && top.equals(getFieldValue(info, "topActivity"))
                    && user != null && user.equals(getFieldValue(info, "userId"))
                    && display != null && display.equals(getFieldValue(info, "displayId"));
        }
    }

    private PipTaskReturn(Window window, Page host) {
        this.window = window;
        this.host = host;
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

    // Unlike Recents, a reused launcher task (including a media card) may already be focused.
    static void launch(Context context, Intent signal, Object touch) {
        Object executor = getFieldValue(touch, "mMainExecutor");
        int hostId = signal.getIntExtra("host", -1);
        if (!(executor instanceof Executor) || hostId < 0) return;
        Window window = SystemUiPipHook.returnWindow(touch);
        if (window == null || window.media == null) return;
        try {
            ((Executor) executor).execute(() -> {
                Window now = window.current();
                if (now == null) return;
                Object host = task(now.organizer, hostId);
                if (!PipReturn.matches(signal, now.pip, host) || !PipClose.shouldExpand(now.pip, host)) return;
                if (PipWindow.canOwn(context, now.controller, PipClose.owner(now.pip), now.media, now.pip))
                    expand(now.controller, now.pip);
            });
        } catch (RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Native launcher handling retained");
        }
    }

    static PipTaskReturn capture(Object organizer, Object host, Object touch) {
        if (!foreground(host)) return null;
        Window window = SystemUiPipHook.returnWindow(touch);
        if (window == null || window.organizer != organizer || window.transitions == null
                || !PipClose.isPlayerHost(window.pip, host)) return null;
        Page destination = new Page(host);
        Object before = task(organizer, destination.id);
        if (!destination.matches(before) || foreground(before)) return null;
        return new PipTaskReturn(window, destination);
    }

    void enqueue() {
        try {
            XposedHelpers.callMethod(window.transitions, "runOnIdle", this);
        } catch (RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Native return retained during task switch");
        }
    }

    @Override public void run() {
        // A swipe may be canceled, a new video opened, or the original task replaced.
        if (window.touch != SystemUiPipHook.returnTouch(host.top.getPackageName())
                || PipClose.isClosing(window.touch)) return;
        Window now = window.current();
        if (now == null) return;
        Object current = task(now.organizer, host.id);
        if (foreground(current) && host.matches(current)
                && PipClose.isPlayerHost(now.pip, current)) expand(now.controller, now.pip);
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
