package com.local.colorpip.xposed;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;

import com.local.colorpip.core.PipConstants;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Report a real launcher delivery, never a task's historical baseIntent. */
final class PipReturn {
    private static final String ACTION = "com.local.colorpip.action.PLAYER_RETURN";
    private static final String PERMISSION = "android.permission.MANAGE_ACTIVITY_TASKS";

    private PipReturn() {}

    static boolean launcher(String action, boolean launcher, boolean redirected, int flags) {
        return Intent.ACTION_MAIN.equals(action) && launcher && !redirected
                && (flags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0
                && (flags & (Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_CLEAR_TASK)) == 0;
    }

    // Both START_TASK_TO_FRONT and START_DELIVERED_TO_TOP can reuse a launcher task.
    // The former need not deliver a new intent to the existing ActivityRecord.
    static boolean reused(int result) { return result == 2 || result == 3; }

    static boolean launcherRequest(Intent intent, int result) {
        return reused(result) && intent != null && intent.getComponent() != null
                && launcher(intent.getAction(), intent.hasCategory(Intent.CATEGORY_LAUNCHER),
                intent.getData() != null || intent.getSelector() != null, intent.getFlags());
    }

    static boolean biliMain(String pkg, String cls) {
        return "tv.danmaku.bili.MainActivityV2".equals(cls) && PipConstants.isBiliFamilyPackage(pkg);
    }

    // ColorOS media cards can start MAIN with NEW_TASK alone. Match the icon's
    // task reuse before ActivityStarter reads the flags, never rewrite a route.
    static void prepareCardLaunch(Intent intent, String caller) {
        if (!PipConstants.SYSTEMUI_PACKAGE.equals(caller) || intent == null
                || intent.getFlags() != Intent.FLAG_ACTIVITY_NEW_TASK
                || !Intent.ACTION_MAIN.equals(intent.getAction())
                || !intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.getCategories().size() != 1
                || intent.getData() != null || intent.getType() != null || intent.getSelector() != null
                || intent.getClipData() != null || intent.getExtras() != null) return;
        intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    static boolean shellLaunch(int uid, String callingPackage) {
        return (uid == 0 || uid == 2000) && "com.android.shell".equals(callingPackage);
    }

    static void install(ClassLoader loader) {
        Class<?> starter = XposedHelpers.findClassIfExists("com.android.server.wm.ActivityStarter", loader);
        if (starter == null) return;
        try {
            XposedBridge.hookAllMethods(starter, "postStartActivityProcessing", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.getThrowable() != null || p.args.length < 3 || p.args[0] == null
                            || !(p.args[1] instanceof Integer) || !reused((Integer) p.args[1])) return;
                    try {
                        Intent launch = (Intent) XposedHelpers.getObjectField(p.thisObject, "mIntent");
                        if (!launcherRequest(launch, (Integer) p.args[1])) return;
                        // Recents replays the last starter with its old launch intent and caller.
                        // Task foreground changes are handled in Shell with the real live host.
                        if (PipConstants.isBiliFamilyPackage(launch.getComponent().getPackageName())
                                && historical(p.thisObject)) return;
                        relay(p.thisObject, p.args[0], launch.getComponent());
                    } catch (RuntimeException | LinkageError unavailable) {
                        android.util.Log.d("ColorPiPReturn", "Native task handling retained", unavailable);
                    }
                }
            });
        } catch (RuntimeException | LinkageError unavailable) {
            XposedBridge.log("[ColorPiP] Launcher return unavailable");
        }
    }

    static boolean historical(Object starter) {
        try {
            Object controller = XposedHelpers.getObjectField(starter, "mController");
            return controller != null && starter == XposedHelpers.getObjectField(controller, "mLastStarter");
        } catch (RuntimeException | LinkageError missing) {
            return false; // Preserve existing launcher handling on other framework versions.
        }
    }

    private static void relay(Object starter, Object record, ComponentName component) {
        // A new launch record can remain unattached when an existing task moves to front.
        // Follow the same host selection as ActivityStarter's restart notification.
        Object task = XposedHelpers.callMethod(record, "getTask");
        if (task == null) task = XposedHelpers.getObjectField(starter, "mTargetTask");
        if (task == null) return;
        Object area = XposedHelpers.callMethod(task, "getDisplayArea");
        Object pinned = area == null ? null : XposedHelpers.callMethod(area, "getRootPinnedTask");
        if (pinned == null || pinned == task) return;
        ActivityInfo info = (ActivityInfo) XposedHelpers.getObjectField(record, "info");
        if (info == null || !component.getPackageName().equals(info.packageName)
                || !PipWindow.video(info.packageName, info.applicationInfo.category)) return;
        int hostId = XposedHelpers.getIntField(task, "mTaskId");
        int pipId = XposedHelpers.getIntField(pinned, "mTaskId");
        int user = XposedHelpers.getIntField(task, "mUserId");
        int display = (Integer) XposedHelpers.callMethod(area, "getDisplayId");
        int caller = XposedHelpers.getIntField(starter, "mCallingUid");
        Object request = XposedHelpers.getObjectField(starter, "mRequest");
        String callingPackage = (String) XposedHelpers.getObjectField(request, "callingPackage");
        Object service = XposedHelpers.getObjectField(starter, "mService");
        Context context = (Context) XposedHelpers.getObjectField(service, "mContext");
        Handler queue = (Handler) XposedHelpers.getObjectField(service, "mH");
        // No package lookup or broadcast under the window manager lock.
        Intent signal = new Intent(ACTION).setPackage(PipConstants.SYSTEMUI_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                .putExtra("host", hostId).putExtra("pinned", pipId).putExtra("user", user)
                .putExtra("display", display).putExtra("owner", info.packageName)
                .putExtra("when", SystemClock.uptimeMillis());
        queue.post(() -> {
            try {
                // The trusted shell also drives the standard MAIN/LAUNCHER regression probe.
                if (PipConstants.SYSTEMUI_PACKAGE.equals(callingPackage)
                        && biliMain(component.getPackageName(), component.getClassName())) {
                    if (context.getPackageManager().getPackageUid(callingPackage, 0) != caller) return;
                } else if (!shellLaunch(caller, callingPackage)) {
                    ResolveInfo home = context.getPackageManager().resolveActivity(
                            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                            PackageManager.MATCH_DEFAULT_ONLY);
                    if (home == null || home.activityInfo == null
                            || home.activityInfo.applicationInfo.uid != caller) return;
                }
                context.sendBroadcast(signal);
                android.util.Log.d("ColorPiPReturn", "Launcher task reused");
            } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
                XposedBridge.log("[ColorPiP] Could not relay launcher return");
            }
        });
    }

    static void register(Context context, BroadcastReceiver receiver) {
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(receiver, filter, PERMISSION, null, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(receiver, filter, PERMISSION, null);
    }

    static boolean fresh(long when, long now) {
        return when > 0 && when <= now && now - when <= 1000;
    }

    static boolean matches(Intent signal, Object pip, Object host) {
        return fresh(signal.getLongExtra("when", 0), SystemClock.uptimeMillis())
                && PipClose.owner(pip) != null && PipClose.owner(pip).equals(signal.getStringExtra("owner"))
                && same(signal, "pinned", pip, "taskId") && same(signal, "host", host, "taskId")
                && same(signal, "user", pip, "userId") && same(signal, "display", pip, "displayId");
    }

    private static boolean same(Intent signal, String key, Object info, String field) {
        int value = signal.getIntExtra(key, -1);
        return value >= 0 && Integer.valueOf(value).equals(SystemUiPipHook.getFieldValue(info, field));
    }
}
