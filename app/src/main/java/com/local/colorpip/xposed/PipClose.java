package com.local.colorpip.xposed;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.View;

import com.local.colorpip.core.PipConstants;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import de.robv.android.xposed.XposedHelpers;

import static com.local.colorpip.xposed.SystemUiPipHook.callMethodZero;
import static com.local.colorpip.xposed.SystemUiPipHook.getFieldValue;

/** The menu X pauses its own session and puts the still-live player behind the current app. */
final class PipClose {
    private static final String TAG = "ColorPiPClose";
    private static final int TRANSIT_REMOVE_PIP = 1003;
    private static final int TRANSIT_TO_BACK = 4;
    private static Object fadedTaskToken;
    private static PipClose active; // Shell thread, from button press until handoff or detach.

    private final Object controller, touch, state, token, scheduler, transition;
    private final Object page, user, display;
    private final BooleanSupplier sameMedia;
    private PipSoftExit exit;

    private PipClose(Object controller, Object touch, BooleanSupplier sameMedia) {
        this.controller = controller;
        this.sameMedia = sameMedia;
        this.touch = touch;
        state = getFieldValue(controller, "mPipTransitionState");
        token = callMethodZero(state, "getPipTaskToken");
        Object info = callMethodZero(state, "getPipTaskInfo");
        page = getFieldValue(info, "topActivity");
        user = getFieldValue(info, "userId");
        display = getFieldValue(info, "displayId");
        scheduler = getFieldValue(touch, "mPipScheduler");
        transition = getFieldValue(scheduler, "mPipTransitionController");
    }

    static boolean isClosing(Object touch) {
        if (active == null || active.touch != touch) return false;
        if (active.current()) return true;
        detach(active.controller);
        return false;
    }

    static void detach(Object controller) {
        if (active == null || active.controller != controller) return;
        PipClose old = active;
        active = null;
        old.exit.cancel();
    }

    private boolean current() {
        Object info = callMethodZero(state, "getPipTaskInfo");
        return token != null && token.equals(callMethodZero(state, "getPipTaskToken"))
                && page != null && page.equals(getFieldValue(info, "topActivity"))
                && Objects.equals(user, getFieldValue(info, "userId"))
                && Objects.equals(display, getFieldValue(info, "displayId"))
                && Boolean.TRUE.equals(callMethodZero(state, "isInPip"));
    }

    static String owner(Object task) {
        Object component = getFieldValue(task, "topActivity");
        if (component == null) component = getFieldValue(task, "baseActivity");
        return component instanceof ComponentName ? ((ComponentName) component).getPackageName() : null;
    }

    static boolean matches(String pinned, String entry, String session) {
        return session != null && session.equals(pinned) && (entry == null || entry.equals(pinned));
    }

    static boolean begin(View menu, Object controller, Object touch, MediaController media,
            String entry, BooleanSupplier sameMedia) {
        if (active != null) {
            if (active.current()) return active.controller == controller;
            detach(active.controller);
        }
        PipClose close = new PipClose(controller, touch, sameMedia);
        Object info = callMethodZero(close.state, "getPipTaskInfo");
        String pinned = owner(info);
        if (media == null || !matches(pinned, entry, media.getPackageName())
                || getFieldValue(controller, "mCloseAction") != null
                || getFieldValue(menu, "mCloseAction") != null) return false;
        if (close.transition == null || !close.current()
                || getFieldValue(touch, "mPipTransitionState") != close.state) return false;

        Object leash = callMethodZero(close.state, "getPinnedTaskLeash");
        Object bounds = callMethodZero(getFieldValue(controller, "mPipBoundsState"), "getBounds");
        if (!(leash instanceof SurfaceControl) || !(bounds instanceof Rect)
                || !((SurfaceControl) leash).isValid() || ((Rect) bounds).isEmpty()) return false;
        long sent = SystemClock.elapsedRealtimeNanos();
        boolean hold = PipConstants.isBiliFamilyPackage(pinned);
        String item;
        try {
            item = hold ? PipWindow.itemToken(media) : null;
            // A replacement between eligibility and dispatch must not receive Shell's default X either.
            if (!sameMedia.getAsBoolean()) return true;
            media.getTransportControls().pause();
        } catch (RuntimeException gone) {
            Log.w(TAG, "Session disappeared during close", gone);
            return false;
        }
        // Bilibili's lifecycle observer otherwise restarts even a paused player on resume.
        Object top = getFieldValue(info, "topActivity");
        if (hold && top instanceof ComponentName && sameMedia.getAsBoolean()) {
            menu.getContext().sendBroadcast(new Intent(PipConstants.ACTION_PIP_CLOSED)
                    .setPackage(pinned).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra("media_token", media.getSessionToken())
                    .putExtra("item", item).putExtra("sent_ns", sent)
                    .putExtra("activity", ((ComponentName) top).getClassName())
                    .putExtra("time", SystemClock.uptimeMillis()));
        }
        callMethodZero(menu, "cancelDelayedHide");
        callMethodZero(getFieldValue(touch, "mTouchState"), "removeDoubleTapTimeoutCallback");
        callMethodZero(getFieldValue(touch, "mMotionHelper"), "cancelPhysicsAnimation");
        close.exit = new PipSoftExit(menu.getContext(), (SurfaceControl) leash, (Rect) bounds);
        active = close;
        close.exit.start(close::finish);
        return true;
    }

    // On removal WM can move just the player Activity under an opaque transition
    // root. The old PiP leash stays at alpha 0, but no longer clips that Activity.
    // Hide the matching outgoing surface in Shell's start transaction, not a frame later.
    static Object hideTransferredPlayer(Object info, SurfaceControl.Transaction start) {
        Object faded = fadedTaskToken;
        if (faded == null || !Integer.valueOf(TRANSIT_REMOVE_PIP).equals(callMethodZero(info, "getType"))) return null;
        fadedTaskToken = null;
        Object changes = callMethodZero(info, "getChanges");
        if (!(changes instanceof List)) return null;
        Object transferred = null;
        for (Object change : (List<?>) changes) {
            if (!faded.equals(callMethodZero(change, "getLastParent"))
                    || !Integer.valueOf(TRANSIT_TO_BACK).equals(callMethodZero(change, "getMode"))
                    || callMethodZero(change, "getTaskInfo") != null) continue;
            transferred = faded;
            Object surface = callMethodZero(change, "getLeash");
            if (surface instanceof SurfaceControl && ((SurfaceControl) surface).isValid()) {
                start.setVisibility((SurfaceControl) surface, false);
            }
        }
        return transferred;
    }

    // A reparent can leave only an Activity change. If PiP2 declined that removal,
    // its task-based cleanup never ran. Let Shell finish its own exit bookkeeping
    // without claiming the animation or finishing another handler's callback.
    static void finishTransferredExit(Object transition, Object transferred) {
        if (transferred == null) return;
        Object state = getFieldValue(transition, "mPipTransitionState");
        if (!transferred.equals(callMethodZero(state, "getPipTaskToken"))) return;
        Object exiting = getFieldValue(state, "EXITING_PIP");
        if (exiting instanceof Integer && exiting.equals(callMethodZero(state, "getState"))
                && getFieldValue(transition, "mFinishCallback") == null) {
            callMethodZero(transition, "cleanUpState");
        }
    }

    // An app icon restarts the original full-screen task, not the split-out player.
    static boolean isPlayerHost(Object pip, Object host) {
        Object id = getFieldValue(pip, "lastParentTaskIdBeforePip");
        String pkg = owner(pip);
        return id instanceof Integer && (Integer) id >= 0 && !id.equals(getFieldValue(pip, "taskId"))
                && id.equals(getFieldValue(host, "taskId"))
                && Integer.valueOf(-1).equals(getFieldValue(pip, "launchIntoPipHostTaskId"))
                && pkg != null && pkg.equals(owner(host))
                && sameField(pip, host, "userId") && sameField(pip, host, "displayId")
                && Integer.valueOf(1).equals(callMethodZero(host, "getWindowingMode"));
    }

    static boolean shouldExpand(Object controller, Object restarting) {
        if (active != null || controller == null) return false;
        Object state = getFieldValue(controller, "mPipTransitionState");
        if (!Boolean.TRUE.equals(callMethodZero(state, "isInPip"))) return false;
        Object pip = callMethodZero(state, "getPipTaskInfo");
        return isPlayerHost(pip, restarting);
    }

    // For split-out activities the normal remove WCT force-hides the pinned task.
    // That skips WM's reparent-to-last-task step. Change mode as expand would,
    // then send the *original* task behind Home in that same transaction.
    private Object parentToken(Object info) {
        Object id = getFieldValue(info, "lastParentTaskIdBeforePip");
        Object organizer = getFieldValue(transition, "mShellTaskOrganizer");
        if (!(id instanceof Integer) || (Integer) id < 0 || organizer == null) return null;
        Object parent = XposedHelpers.callMethod(organizer, "getRunningTaskInfo", id);
        if (!isPlayerHost(info, parent) || Boolean.TRUE.equals(getFieldValue(parent, "isVisible"))) return null;
        return callMethodZero(parent, "getToken");
    }

    private static boolean sameField(Object first, Object second, String name) {
        Object a = getFieldValue(first, name);
        return a != null && a.equals(getFieldValue(second, name));
    }

    private void finish() {
        if (active != this) return;
        active = null;
        if (!current()) {
            exit.restore();
            return;
        }
        try {
            if (!sameMedia.getAsBoolean()) {
                exit.restore();
                return;
            }
            if (exit.failed) {
                exit.restore();
                callMethodZero(controller, "onPipDismiss");
                return;
            }
            Object parent = parentToken(callMethodZero(state, "getPipTaskInfo"));
            Object wct = callMethodZero(scheduler, parent == null
                    ? "getRemovePipTransaction" : "getExitPipViaExpandTransaction");
            if (wct != null) {
                if (parent != null) XposedHelpers.callMethod(wct, "reorder", parent, false);
                // The visibility callbacks also reset PipTouchHandler for the NEXT task.
                // Shell's NONE animation keeps this bookkeeping out of the visible fade.
                XposedHelpers.callMethod(controller, "hideMenu", 0, false);
                fadedTaskToken = parent != null ? token : null;
                XposedHelpers.callMethod(transition, "startRemoveTransition", wct, false);
                Log.i(TAG, "Closed PiP, restored parent=" + (parent != null) + ", blur=" + exit.blurRadius);
                return;
            }
        } catch (Throwable unsupported) {
            fadedTaskToken = null;
            Log.w(TAG, "Shell close unavailable", unsupported);
        }
        exit.restore();
        if (current()) callMethodZero(controller, "onPipDismiss");
    }
}
