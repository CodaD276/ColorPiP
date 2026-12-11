package com.local.colorpip.xposed;

import android.app.PictureInPictureParams;
import android.content.ComponentName;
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
    private static final WeakHashMap<ActivityInfo, Boolean> DYNAMIC_PIP_INFOS =
            new WeakHashMap<>();

    private static volatile Method forTokenLockedMethod;
    private static volatile Field supportsEnterPipOnTaskSwitchField;
    private static volatile boolean loggedSyncError;

    private SystemServerAspectHook() {}

    public static void install(ClassLoader cl) {
        try {
            prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
        } catch (Throwable ignored) {}
        reloadPrefs(true);
        XposedBridge.log(TAG + "Installing system_server PiP hooks (prefsReadable=" + isPrefsReadable() + ")");

        Class<?> arCls = XposedHelpers.findClassIfExists("com.android.server.wm.ActivityRecord", cl);
        if (arCls != null) {
            cacheActivityRecordReflectors(arCls);
            hookActivityRecordConstructors(arCls);
            hookCheckEnterPipState(arCls);
            hookActivityRecordSupportsPip(arCls);
        } else {
            XposedBridge.log(TAG + "ActivityRecord class not found");
        }
        hookActivityClientController(cl);
        hookAspectRatioValidation(cl);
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
    private static void hookActivityClientController(ClassLoader cl) {
        try {
            Class<?> accCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityClientController", cl);
            if (accCls == null) {
                XposedBridge.log(TAG + "ActivityClientController class not found");
                return;
            }
            XposedHelpers.findAndHookMethod(
                    accCls,
                    "enterPictureInPictureMode",
                    IBinder.class,
                    PictureInPictureParams.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            syncFromTokenArg(param.args, true);
                        }
                    });
            XposedHelpers.findAndHookMethod(
                    accCls,
                    "setPictureInPictureParams",
                    IBinder.class,
                    PictureInPictureParams.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (isDiagProbeToken(param.args)) {
                                param.setResult(null);
                                return;
                            }
                            syncFromTokenArg(param.args, false);
                        }
                    });
            XposedBridge.log(TAG + "Hooked ActivityClientController PiP entrypoints");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookActivityClientController error: " + t);
        }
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

    private static void syncFromTokenArg(Object[] args, boolean allowForceTaskSwitch) {
        if (args == null || args.length == 0 || !(args[0] instanceof IBinder)) {
            return;
        }
        Method m = forTokenLockedMethod;
        if (m == null) {
            return;
        }
        try {
            Object ar = m.invoke(null, (IBinder) args[0]);
            if (ar != null) {
                syncActivityRecordPipFlag(ar, allowForceTaskSwitch);
            }
        } catch (Throwable ignored) {}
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
                    if (Boolean.TRUE.equals(param.getResult()) || param.thisObject == null) {
                        return;
                    }
                    if (syncActivityRecordPipFlag(param.thisObject, false)) {
                        param.setResult(Boolean.TRUE);
                    }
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
            boolean shouldEnable = gCfg.globalEnabled && isBridgeTargetActivity(pkg, clsName);
            if (!shouldEnable) {
                synchronized (DYNAMIC_PIP_INFOS) {
                    if (DYNAMIC_PIP_INFOS.remove(info) != null) {
                        info.flags &= ~FLAG_SUPPORTS_PICTURE_IN_PICTURE;
                    }
                }
                return false;
            }

            Object atms = XposedHelpers.getObjectField(ar, "mAtmService");
            if (atms == null || !Boolean.TRUE.equals(
                    XposedHelpers.getObjectField(atms, "mSupportsPictureInPicture"))) {
                return false;
            }
            Object standardObj = XposedHelpers.callMethod(ar, "isActivityTypeStandardOrUndefined");
            if (!(standardObj instanceof Boolean) || !((Boolean) standardObj)) {
                return false;
            }

            info.configChanges |= PIP_SAFE_CONFIG_CHANGES;
            if ((info.flags & FLAG_SUPPORTS_PICTURE_IN_PICTURE) == 0) {
                info.flags |= FLAG_SUPPORTS_PICTURE_IN_PICTURE;
                synchronized (DYNAMIC_PIP_INFOS) {
                    DYNAMIC_PIP_INFOS.put(info, Boolean.TRUE);
                }
                if (LOGGED_COMPONENTS.add(shortName)) {
                    XposedBridge.log(TAG + "Enabled native PiP flag for " + shortName);
                }
            }

            if (allowForceTaskSwitch && supportsEnterPipOnTaskSwitchField != null) {
                try {
                    supportsEnterPipOnTaskSwitchField.setBoolean(ar, true);
                } catch (Throwable ignored) {}
            }
            return true;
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
        boolean hasOverride = false;
        boolean fallbackPip = PipConstants.defaultFallbackPip(pkg);
        if (isPrefsReadable()) {
            PipConfig pkgCfg = PipConfig.resolve(prefs, pkg);
            hasOverride = pkgCfg.hasAppOverride;
            fallbackPip = pkgCfg.fallbackNativePip;
        }
        if (hasOverride && !fallbackPip) {
            return false;
        }
        String simple = clsName;
        int dot = simple.lastIndexOf('.');
        if (dot >= 0) {
            simple = simple.substring(dot + 1);
        }
        boolean isUtility = simple.contains("Setting")
                || simple.contains("Dialog")
                || simple.contains("Permission")
                || simple.contains("Login")
                || simple.contains("Auth")
                || simple.contains("Splash")
                || simple.contains("About")
                || simple.contains("Preference");
        if (isUtility) {
            return false;
        }
        boolean isBiliExplicit = "UnitedBizDetailsActivity".equals(simple)
                || "BangumiDetailActivityV3".equals(simple)
                || "BiliVideoDetailActivity".equals(simple)
                || "AuthorSpaceHeaderPlayerActivity".equals(simple)
                || "VideoDetailsActivity".equals(simple)
                || "PlayerActivity".equals(simple);
        boolean isBiliDynamic = !simple.contains("Main")
                && !simple.contains("Search")
                && !simple.contains("Web")
                && !simple.contains("Share")
                && (simple.contains("Detail")
                || simple.contains("Player")
                || simple.contains("Video")
                || simple.contains("Bangumi")
                || simple.contains("Live")
                || simple.contains("Room")
                || simple.contains("Story"));
        boolean isBiliActivity = isBiliExplicit || isBiliDynamic;
        if (PipConstants.isBiliFamilyPackage(pkg)
                || ((clsName.startsWith("com.bilibili.") || clsName.startsWith("tv.danmaku.bili.")) && isBiliActivity)) {
            return isBiliActivity;
        }
        return fallbackPip;
    }

    private static void hookAspectRatioValidation(ClassLoader cl) {
        try {
            Class<?> atms = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityTaskManagerService", cl);
            if (atms == null) {
                return;
            }
            XposedBridge.hookAllMethods(atms, "isValidPictureInPictureAspectRatio", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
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
