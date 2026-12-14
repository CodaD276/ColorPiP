package com.local.colorpip.xposed;

import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import com.local.colorpip.core.ConfigSignals;
import com.local.colorpip.core.ProcessProbe;
import java.util.ArrayList;
import android.content.pm.ActivityInfo;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Rational;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hooks inside system_server (android):
 *  - Dynamically grants native PiP support to verified fallback targets (e.g. Bilibili player
 *    activities) when fallbackNativePip is enabled, defeating ART AOT inlining of
 *    ActivityRecord.supportsPictureInPicture() by updating ActivityInfo.flags directly at
 *    ActivityRecord construction and at ActivityClientController Binder entrypoints.
 *  - Optionally unlocks PiP aspect-ratio validation (0.25 .. 4.0) for ultrawide/anamorphic videos.
 */
public final class SystemServerAspectHook {

    private static final String TAG = ColorPiPHook.TAG + "[SysSrv] ";
    private static final int FLAG_SUPPORTS_PICTURE_IN_PICTURE = 0x00400000;
    private static final int PIP_SAFE_CONFIG_CHANGES = ActivityInfo.CONFIG_SCREEN_SIZE
            | ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
            | ActivityInfo.CONFIG_SCREEN_LAYOUT
            | ActivityInfo.CONFIG_ORIENTATION
            | ActivityInfo.CONFIG_COLOR_MODE;
    private static final long RELOAD_INTERVAL_MS = 3000L;

    private static volatile XSharedPreferences prefs;
    private static volatile long lastReloadMs;
    private static volatile PipConfig globalConfig = PipConfig.defaults();
    private static final Set<String> LOGGED_COMPONENTS =
            Collections.synchronizedSet(new HashSet<String>());
    private static final WeakHashMap<Object, Grant> GRANTS = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> ASPECT_REQUEST = new ThreadLocal<>();

    private static final class Grant {
        final ActivityInfo info;
        final int addedChanges;
        final boolean addedFlag;
        boolean addedTaskSwitch;

        Grant(ActivityInfo info) {
            this.info = info;
            addedChanges = PIP_SAFE_CONFIG_CHANGES & ~info.configChanges;
            addedFlag = (info.flags & FLAG_SUPPORTS_PICTURE_IN_PICTURE) == 0;
        }

        void restore(Object record) throws IllegalAccessException {
            info.configChanges &= ~addedChanges;
            if (addedFlag) info.flags &= ~FLAG_SUPPORTS_PICTURE_IN_PICTURE;
            if (addedTaskSwitch && supportsEnterPipOnTaskSwitchField.getBoolean(record))
                supportsEnterPipOnTaskSwitchField.setBoolean(record, false);
        }
    }

    private static volatile Method forTokenLockedMethod;
    private static volatile Field supportsEnterPipOnTaskSwitchField;
    private static volatile boolean loggedSyncError;

    private SystemServerAspectHook() {}

    public static void install(ClassLoader cl) {
        PipReturn.install(cl);
        try {
            prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
        } catch (Throwable ignored) {}
        reloadPrefs(true);
        XposedBridge.log(TAG + "Installing system_server PiP hooks v" + PipConstants.MODULE_VERSION_NAME + " (prefsReadable=" + isPrefsReadable() + ")");

        Class<?> arCls = XposedHelpers.findClassIfExists("com.android.server.wm.ActivityRecord", cl);
        if (arCls != null) {
            cacheActivityRecordReflectors(arCls);
            hookActivityRecordConstructors(arCls);
            hookCheckEnterPipState(arCls);
            hookActivityRecordSupportsPip(arCls);
        } else {
            XposedBridge.log(TAG + "ActivityRecord class not found");
        }
        boolean entrypoints = hookActivityClientController(cl);
        hookAspectRatioValidation(cl, entrypoints && forTokenLockedMethod != null);
    }

    private static boolean isPrefsReadable() {
        XSharedPreferences p = prefs;
        if (p == null) {
            return false;
        }
        try {
            File f = p.getFile();
            return f != null && f.canRead();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static PipConfig reloadPrefs(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && (now - lastReloadMs) < RELOAD_INTERVAL_MS) {
            return globalConfig;
        }
        lastReloadMs = now;
        try {
            if (!isPrefsReadable()) {
                prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
            }
            if (isPrefsReadable()) {
                prefs.reload();
                globalConfig = PipConfig.resolve(prefs, null);
            }
        } catch (Throwable ignored) {}
        return globalConfig;
    }

    private static void cacheActivityRecordReflectors(Class<?> arCls) {
        try {
            Method m = arCls.getDeclaredMethod("forTokenLocked", IBinder.class);
            m.setAccessible(true);
            forTokenLockedMethod = m;
        } catch (Throwable t) {
            try {
                Method m = arCls.getMethod("forTokenLocked", IBinder.class);
                m.setAccessible(true);
                forTokenLockedMethod = m;
            } catch (Throwable ignored) {}
        }
        try {
            Field f = arCls.getDeclaredField("supportsEnterPipOnTaskSwitch");
            f.setAccessible(true);
            supportsEnterPipOnTaskSwitchField = f;
        } catch (Throwable ignored) {}
    }

    /**
     * Hook A: Synchronize ActivityInfo.flags right at ActivityRecord creation so any AOT-inlined
     * checks in services.odex (supportsPictureInPicture / checkEnterPipOnFinish / canAutoEnterPip)
     * observe the updated flag natively.
     */
    private static void hookActivityRecordConstructors(Class<?> arCls) {
        try {
            XposedBridge.hookAllConstructors(arCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) {
                        syncActivityRecordPipFlag(param.thisObject, false);
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked ActivityRecord constructors");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookActivityRecordConstructors error: " + t);
        }
    }

    /**
     * Hook B: Public AIDL Binder entrypoints on ActivityClientController are never inlined into callers.
     */
    private static boolean hookActivityClientController(ClassLoader cl) {
        try {
            Class<?> accCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityClientController", cl);
            if (accCls == null) {
                XposedBridge.log(TAG + "ActivityClientController class not found");
                return false;
            }
            XC_MethodHook request = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    boolean entering = "enterPictureInPictureMode".equals(param.method.getName());
                    if (!entering && isDiagProbeToken(param.args)) {
                        param.setResult(null);
                        return;
                    }
                    ASPECT_REQUEST.set(syncFromTokenArg(param.args, entering));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    ASPECT_REQUEST.remove();
                }
            };
            boolean enter = attached(XposedBridge.hookAllMethods(accCls, "enterPictureInPictureMode", request));
            boolean params = attached(XposedBridge.hookAllMethods(accCls, "setPictureInPictureParams", request));
            if (enter && params) XposedBridge.log(TAG + "Hooked ActivityClientController PiP entrypoints");
            return enter && params;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookActivityClientController error: " + t);
            return false;
        }
    }

    private static boolean attached(Set<XC_MethodHook.Unhook> handles) {
        // hookAllMethods can return a nonempty set containing a failed null handle.
        if (handles.isEmpty()) return false;
        for (XC_MethodHook.Unhook handle : handles) if (handle == null) return false;
        return true;
    }

    private static boolean isDiagProbeToken(Object[] args) {
        if (args == null || args.length == 0 || !(args[0] instanceof IBinder)) {
            return false;
        }
        Method m = forTokenLockedMethod;
        if (m == null) {
            return false;
        }
        try {
            Object ar = m.invoke(null, (IBinder) args[0]);
            if (ar == null) {
                return false;
            }
            Object compObj = XposedHelpers.getObjectField(ar, "mActivityComponent");
            if (compObj instanceof ComponentName) {
                ComponentName cn = (ComponentName) compObj;
                return PipConstants.MODULE_PACKAGE.equals(cn.getPackageName())
                        && cn.getClassName() != null
                        && cn.getClassName().endsWith(".DiagnosticsActivity");
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean syncFromTokenArg(Object[] args, boolean entering) {
        Method m = forTokenLockedMethod;
        if (args == null || args.length == 0 || !(args[0] instanceof IBinder) || m == null) return false;
        try {
            Object ar = m.invoke(null, (IBinder) args[0]);
            if (ar == null) return false;
            if (syncActivityRecordPipFlag(ar, entering)) return true;
            ActivityInfo info = (ActivityInfo) XposedHelpers.getObjectField(ar, "info");
            return info != null && (info.flags & FLAG_SUPPORTS_PICTURE_IN_PICTURE) != 0;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    /**
     * Hook C: Synchronize right before ActivityRecord.checkEnterPictureInPictureState evaluates eligibility.
     */
    private static void hookCheckEnterPipState(Class<?> arCls) {
        try {
            XposedBridge.hookAllMethods(arCls, "checkEnterPictureInPictureState", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) {
                        syncActivityRecordPipFlag(param.thisObject, false);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookCheckEnterPipState error: " + t);
        }
    }

    /**
     * Hook D: Fallback after-hook on ActivityRecord.supportsPictureInPicture() when called virtually.
     */
    private static void hookActivityRecordSupportsPip(Class<?> arCls) {
        try {
            XposedHelpers.findAndHookMethod(arCls, "supportsPictureInPicture", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject == null) return;
                    boolean added;
                    synchronized (GRANTS) {
                        Grant grant = GRANTS.get(param.thisObject);
                        added = grant != null && grant.addedFlag;
                    }
                    if (syncActivityRecordPipFlag(param.thisObject, false)) param.setResult(Boolean.TRUE);
                    else if (added) param.setResult(Boolean.FALSE);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookActivityRecordSupportsPip error: " + t);
        }
    }

    private static boolean syncActivityRecordPipFlag(Object ar, boolean allowForceTaskSwitch) {
        if (ar == null) {
            return false;
        }
        try {
            Object infoObj = XposedHelpers.getObjectField(ar, "info");
            if (!(infoObj instanceof ActivityInfo)) {
                return false;
            }
            ActivityInfo info = (ActivityInfo) infoObj;

            String pkg = null;
            String clsName = null;
            String shortName = null;
            Object compObj = XposedHelpers.getObjectField(ar, "mActivityComponent");
            if (compObj instanceof ComponentName) {
                ComponentName cn = (ComponentName) compObj;
                pkg = cn.getPackageName();
                clsName = cn.getClassName();
                shortName = cn.flattenToShortString();
            } else {
                pkg = info.packageName;
                clsName = info.name;
                shortName = pkg + "/" + clsName;
            }

            PipConfig gCfg = reloadPrefs(false);
            boolean eligible = gCfg.globalEnabled && isBridgeTargetActivity(pkg, clsName);
            if (eligible) {
                Object atms = XposedHelpers.getObjectField(ar, "mAtmService");
                eligible = atms != null && Boolean.TRUE.equals(XposedHelpers.getObjectField(atms, "mSupportsPictureInPicture"))
                        && Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "isActivityTypeStandardOrUndefined"));
            }
            synchronized (GRANTS) {
                Grant grant = GRANTS.get(ar);
                if (grant != null && (!eligible || grant.info != info)) {
                    grant.restore(ar);
                    GRANTS.remove(ar);
                    grant = null;
                }
                if (!eligible) return false;
                if (grant == null) {
                    grant = new Grant(info);
                    GRANTS.put(ar, grant);
                    info.configChanges |= grant.addedChanges;
                    if (grant.addedFlag) {
                        info.flags |= FLAG_SUPPORTS_PICTURE_IN_PICTURE;
                        if (LOGGED_COMPONENTS.add(shortName)) XposedBridge.log(TAG + "Enabled PiP for " + shortName);
                    }
                }
                if (allowForceTaskSwitch && supportsEnterPipOnTaskSwitchField != null
                        && !supportsEnterPipOnTaskSwitchField.getBoolean(ar)) {
                    supportsEnterPipOnTaskSwitchField.setBoolean(ar, true);
                    grant.addedTaskSwitch = true;
                }
                return true;
            }
        } catch (Throwable t) {
            if (!loggedSyncError) {
                loggedSyncError = true;
                XposedBridge.log(TAG + "syncActivityRecordPipFlag error: " + t);
            }
            return false;
        }
    }

    private static boolean isBridgeTargetActivity(String pkg, String clsName) {
        if (pkg == null || clsName == null) {
            return false;
        }
        return PipConfig.fallbackEnabled(prefs, pkg) && PipConstants.isPlayerActivityName(clsName.substring(clsName.lastIndexOf('.') + 1));
    }

    private static void hookAspectRatioValidation(ClassLoader cl, boolean ready) {
        try {
            Class<?> atms = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityTaskManagerService", cl);
            if (atms == null) {
                return;
            }
            XC_MethodHook registerSignals = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Context context = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                    Object lock = XposedHelpers.getObjectField(param.thisObject, "mGlobalLock");
                    ConfigSignals.register(context, new BroadcastReceiver() {
                        @Override public void onReceive(Context ctx, Intent intent) {
                            if (ProcessProbe.respond(this, intent, ready)) return;
                            if (!ConfigSignals.trusted(this)) return;
                            reloadPrefs(true);
                            synchronized (lock) {
                                ArrayList<Object> records;
                                synchronized (GRANTS) { records = new ArrayList<>(GRANTS.keySet()); }
                                for (Object record : records) syncActivityRecordPipFlag(record, false);
                            }
                        }
                    }, ProcessProbe.ACTION);
                }
            };
            // A missing method returns an empty set, not an exception. Register
            // exactly once, including on builds exposing both lifecycle names.
            if (XposedBridge.hookAllMethods(atms, "onSystemReady", registerSignals).isEmpty()
                    && XposedBridge.hookAllMethods(atms, "systemReady", registerSignals).isEmpty()) {
                XposedBridge.log(TAG + "No task manager ready callback");
            }
            XposedBridge.hookAllMethods(atms, "isValidPictureInPictureAspectRatio", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(ASPECT_REQUEST.get())) return;
                    PipConfig gCfg = reloadPrefs(false);
                    if (!gCfg.globalEnabled || !gCfg.unlockAspectRatio) {
                        return;
                    }
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof Rational) {
                        Rational r = (Rational) param.args[0];
                        if (!r.isNaN() && !r.isZero() && r.floatValue() >= 0.25f && r.floatValue() <= 4.0f) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookAspectRatioValidation error: " + t);
        }
    }
}
