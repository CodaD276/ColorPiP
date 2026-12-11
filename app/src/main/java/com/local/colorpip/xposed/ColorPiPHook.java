package com.local.colorpip.xposed;

import com.local.colorpip.core.PipConstants;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed module entry point routing hooks cleanly by process:
 *  - self: marks ModuleStatus active + installs AppPipHook for sandbox testing
 *  - com.android.systemui: installs ColorOS PiP2 SystemUI enhancer
 *  - android: optional aspect-ratio bounds unlocker (only when user enables it)
 *  - other video apps: MediaCodec video-spec & frame-rate synergy, HDR & AudioFocus guard
 */
public final class ColorPiPHook implements IXposedHookLoadPackage {

    public static final String TAG = "[ColorPiP] ";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        final String pkg = lpparam.packageName;

        if ("com.android.launcher".equals(pkg) && pkg.equals(lpparam.processName)) {
            LauncherPipMotion.install(lpparam.classLoader);
            return;
        }

        if (PipConstants.MODULE_PACKAGE.equals(pkg)) {
            hookSelfStatus(lpparam.classLoader);
            AppPipHook.install(lpparam);
            return;
        }

        if (PipConstants.SYSTEMUI_PACKAGE.equals(lpparam.processName)) {
            if (PipConstants.SYSTEMUI_PACKAGE.equals(pkg)) {
                SystemUiPipHook.install(lpparam.classLoader);
            }
            return;
        }

        if ("android".equals(pkg)) {
            SystemServerAspectHook.install(lpparam.classLoader);
            return;
        }

        if ("system".equals(lpparam.processName)) {
            return;
        }

        // Ignore secondary/webview APKs loaded into another app's process
        if (!pkg.equals(lpparam.processName)
                && ("system".equals(pkg)
                || "com.google.android.webview".equals(pkg)
                || "com.google.android.gms".equals(pkg)
                || "com.android.webview".equals(pkg))) {
            return;
        }

        AppPipHook.install(lpparam);

        if (pkg.equals(lpparam.processName)) {
            NativePipBridgeHook.install(lpparam);
        }
    }

    private static void hookSelfStatus(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.local.colorpip.core.ModuleStatus",
                    classLoader,
                    "isSelfHookActive",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.TRUE);
                        }
                    });
            XposedBridge.log(TAG + "Self-check hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Self-check hook error: " + t);
        }
    }
}
