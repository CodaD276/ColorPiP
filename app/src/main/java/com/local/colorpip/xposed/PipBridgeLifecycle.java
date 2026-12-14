package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import static com.local.colorpip.xposed.NativePipBridgeHook.bridgeEnabled;
import static com.local.colorpip.xposed.NativePipBridgeHook.isGhostBackgroundResume;
import static com.local.colorpip.xposed.NativePipBridgeHook.isPipActiveOrEntering;

/** Jetpack compatibility during PiP task handoffs. It must never foreground a task. */
final class PipBridgeLifecycle {
    private static final String TAG = ColorPiPHook.TAG + "[Lifecycle] ";
    private PipBridgeLifecycle() {}

    private static final WeakHashMap<Object, WeakReference<Object>> LIFECYCLE_OWNERS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Long> GHOST_RESUMED_ACTIVITIES = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<Activity>> FRAGMENT_HOST_ACTIVITIES = new WeakHashMap<>();
    // A recommendation pushes a second player onto the same task. Android may move
    // the top player to a new task *before* restarting the page underneath it.
    // Record the relationship while both pages still belong to the original task.
    private static final WeakHashMap<Activity, WeakReference<Activity>> PREVIOUS_PLAYERS = new WeakHashMap<>();

    static void rememberPrevious(Activity player, Activity previous) {
        if (previous == player || previous.isFinishing() || previous.isDestroyed()
                || previous.isInPictureInPictureMode() || player.getTaskId() < 0
                || player.getTaskId() != previous.getTaskId()) return;
        PREVIOUS_PLAYERS.put(player, new WeakReference<>(previous));
    }

    static boolean previousPlayer(Activity player, Activity candidate) {
        WeakReference<Activity> previous = PREVIOUS_PLAYERS.get(player);
        return previous != null && previous.get() == candidate && !candidate.hasWindowFocus()
                && !candidate.isFinishing() && !candidate.isDestroyed();
    }

    private static volatile boolean hasGhostResumed;
    private static boolean loggedLifecyclePauseDefer;
    private static volatile boolean loggedGhostResumeSuppress;

    static boolean hasGhost() { return hasGhostResumed; }

    static void reset() {
        PREVIOUS_PLAYERS.clear();
        endTransition();
    }

    static void endTransition() {
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            GHOST_RESUMED_ACTIVITIES.clear();
            hasGhostResumed = false;
        }
        loggedLifecyclePauseDefer = false;
        loggedGhostResumeSuppress = false;
    }

    static boolean isGhostResumed(Activity act) {
        if (!bridgeEnabled() || !hasGhostResumed || act == null) {
            return false;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            Long ts = GHOST_RESUMED_ACTIVITIES.get(act);
            if (ts == null) {
                return false;
            }
            if ((SystemClock.uptimeMillis() - ts) < 5000L) {
                return true;
            }
            GHOST_RESUMED_ACTIVITIES.remove(act);
            hasGhostResumed = !GHOST_RESUMED_ACTIVITIES.isEmpty();
            return false;
        }
    }

    static void markGhostResumed(Activity act) {
        if (act == null) {
            return;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            GHOST_RESUMED_ACTIVITIES.put(act, SystemClock.uptimeMillis());
            hasGhostResumed = true;
        }
    }

    static void clearGhostResumed(Activity act) {
        if (!hasGhostResumed || act == null) {
            return;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            GHOST_RESUMED_ACTIVITIES.remove(act);
            hasGhostResumed = !GHOST_RESUMED_ACTIVITIES.isEmpty();
            if (!hasGhostResumed) loggedGhostResumeSuppress = false;
        }
    }

    static void install(ClassLoader cl) {
        Class<?> regCls = XposedHelpers.findClassIfExists("androidx.lifecycle.LifecycleRegistry", cl);
        if (regCls != null) {
            try {
                XposedBridge.hookAllConstructors(regCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject != null && param.args != null
                                && param.args.length > 0 && param.args[0] != null) {
                            synchronized (LIFECYCLE_OWNERS) {
                                LIFECYCLE_OWNERS.put(param.thisObject, new WeakReference<>(param.args[0]));
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(regCls, "handleLifecycleEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                            return;
                        }
                        if (!bridgeEnabled()) {
                            return;
                        }
                        Activity playerAct = NativePipBridgeHook.currentPlayer();
                        boolean pipWindow = isPipActiveOrEntering(playerAct);
                        if (!hasGhostResumed && !pipWindow) {
                            return;
                        }
                        String eventName = param.args[0].toString();
                        boolean isForward = "ON_START".equals(eventName) || "ON_RESUME".equals(eventName);
                        boolean isPause = "ON_PAUSE".equals(eventName);
                        boolean isStop = "ON_STOP".equals(eventName);
                        if (!isForward && !isPause && !isStop) {
                            return;
                        }
                        Object owner = resolveLifecycleOwner(param.thisObject);
                        Activity ownerAct = extractActivity(owner);
                        if (ownerAct != null) {
                            if (isForward && (isGhostResumed(ownerAct) || isGhostBackgroundResume(ownerAct))) {
                                markGhostResumed(ownerAct);
                                param.setResult(null);
                                if (!loggedGhostResumeSuppress) {
                                    loggedGhostResumeSuppress = true;
                                    XposedBridge.log(TAG + "Suppressed ghost background " + eventName
                                            + " during PiP transition");
                                }
                                return;
                            }
                            if ((isPause || isStop) && isGhostResumed(ownerAct)) {
                                param.setResult(null);
                                return;
                            }
                        }
                        if (!isPause || !pipWindow || !NativePipBridgeHook.guardLifecyclePause(playerAct)) {
                            return;
                        }
                        boolean ownedByPlayer = (ownerAct == playerAct)
                                || (owner != null
                                && owner.getClass().getSimpleName().contains("ProcessLifecycleOwner")
                                && (playerAct.isInPictureInPictureMode() || NativePipBridgeHook.isBridgeActiveFor(playerAct)));
                        if (ownedByPlayer) {
                            param.setResult(null);
                            if (!loggedLifecyclePauseDefer) {
                                loggedLifecyclePauseDefer = true;
                                XposedBridge.log(TAG + "Deferred Jetpack Lifecycle ON_PAUSE while active in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hookJetpackLifecycleForPip error: " + t);
            }
        }
        hookFragmentControllerForPip(cl);
    }

    static Activity extractActivity(Object obj) {
        return extractActivity(obj, 0);
    }

    private static Activity extractActivity(Object obj, int nesting) {
        if (nesting > 2) return null;
        if (obj == null) {
            return null;
        }
        if (obj instanceof Activity) {
            return (Activity) obj;
        }
        if (obj instanceof ContextWrapper) {
            Context ctx = (Context) obj;
            int depth = 0;
            while (ctx instanceof ContextWrapper && depth++ < 8) {
                if (ctx instanceof Activity) {
                    return (Activity) ctx;
                }
                ctx = ((ContextWrapper) ctx).getBaseContext();
            }
            return null;
        }
        try {
            Activity act = extractActivity(XposedHelpers.callMethod(obj, "getActivity"), nesting + 1);
            if (act != null) {
                return act;
            }
        } catch (Throwable ignored) {}
        try {
            Activity act = extractActivity(XposedHelpers.getObjectField(obj, "activity"), nesting + 1);
            if (act != null) {
                return act;
            }
        } catch (Throwable ignored) {}
        try {
            return extractActivity(XposedHelpers.callMethod(obj, "getContext"), nesting + 1);
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object resolveLifecycleOwner(Object reg) {
        if (reg == null) {
            return null;
        }
        Object owner = null;
        synchronized (LIFECYCLE_OWNERS) {
            WeakReference<Object> ref = LIFECYCLE_OWNERS.get(reg);
            if (ref != null) {
                owner = ref.get();
            }
        }
        if (owner == null) {
            try {
                for (Field f : reg.getClass().getDeclaredFields()) {
                    if (WeakReference.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object val = f.get(reg);
                        if (val instanceof WeakReference<?>) {
                            owner = ((WeakReference<?>) val).get();
                            if (owner != null) {
                                synchronized (LIFECYCLE_OWNERS) {
                                    LIFECYCLE_OWNERS.put(reg, new WeakReference<>(owner));
                                }
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return owner;
    }

    private static Activity resolveFragmentControllerActivity(Object fc) {
        if (fc == null) {
            return null;
        }
        synchronized (FRAGMENT_HOST_ACTIVITIES) {
            WeakReference<Activity> cached = FRAGMENT_HOST_ACTIVITIES.get(fc);
            if (cached != null) {
                Activity act = cached.get();
                if (act != null) {
                    return act;
                }
            }
        }
        try {
            Activity act = extractActivity(XposedHelpers.getObjectField(fc, "mHost"));
            if (act != null) {
                synchronized (FRAGMENT_HOST_ACTIVITIES) {
                    FRAGMENT_HOST_ACTIVITIES.put(fc, new WeakReference<>(act));
                }
                return act;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void hookFragmentControllerForPip(ClassLoader cl) {
        Class<?> fcCls = XposedHelpers.findClassIfExists("androidx.fragment.app.FragmentController", cl);
        if (fcCls == null) {
            return;
        }
        try {
            XC_MethodHook forwardGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!hasGhostResumed && !isPipActiveOrEntering(NativePipBridgeHook.currentPlayer())) {
                        return;
                    }
                    Activity hostAct = resolveFragmentControllerActivity(param.thisObject);
                    if (hostAct != null && (isGhostResumed(hostAct) || isGhostBackgroundResume(hostAct))) {
                        markGhostResumed(hostAct);
                        param.setResult(null);
                    }
                }
            };
            XC_MethodHook backwardGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!hasGhostResumed) {
                        return;
                    }
                    Activity hostAct = resolveFragmentControllerActivity(param.thisObject);
                    if (hostAct != null && isGhostResumed(hostAct)) {
                        param.setResult(null);
                    }
                }
            };
            XposedBridge.hookAllMethods(fcCls, "dispatchStart", forwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchResume", forwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchPause", backwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchStop", backwardGuard);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookFragmentControllerForPip error: " + t);
        }
    }
}
