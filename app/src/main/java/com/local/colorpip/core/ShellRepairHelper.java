package com.local.colorpip.core;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Safe process-level diagnostic & repair helper:
 *  - Never reboots or soft-reboots Zygote/device
 *  - Never modifies /data/adb/lspd/config/
 *  - Gracefully falls back to standard Android Settings pages when Root is unavailable
 */
public final class ShellRepairHelper {

    public static final class CmdResult {
        public final boolean ok;
        public final String output;

        public CmdResult(boolean ok, String output) {
            this.ok = ok;
            this.output = output != null ? output : "";
        }
    }

    private static final Pattern SAFE_PKG_PATTERN = Pattern.compile("^[a-zA-Z0-9._]+$");

    private ShellRepairHelper() {}

    public static CmdResult runSuCommand(String cmd, long timeoutMs) {
        if (cmd == null || cmd.trim().isEmpty()) {
            return new CmdResult(false, "empty command");
        }
        Process proc = null;
        final StringBuilder out = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            final Process started = proc;
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (out.length() > 0) {
                                out.append('\n');
                            }
                            out.append(line);
                        }
                    } catch (Throwable ignored) {}
                }
            }, "ColorPiP-SuReader");
            reader.start();
            boolean finished = proc.waitFor(Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new CmdResult(false, "timeout");
            }
            reader.join(400L);
            int code = proc.exitValue();
            return new CmdResult(code == 0, out.toString().trim());
        } catch (Throwable t) {
            if (proc != null) {
                try {
                    proc.destroyForcibly();
                } catch (Throwable ignored) {}
            }
            return new CmdResult(false, t.getMessage());
        }
    }

    public static CmdResult restartSystemUiOnly() {
        DiagLogBuffer.record("[Repair]", "Request restart com.android.systemui");
        CmdResult res = runSuCommand("killall com.android.systemui || pkill -f '^com.android.systemui$'", 4000L);
        DiagLogBuffer.record("[Repair]", "Restart SystemUI result ok=" + res.ok);
        return res;
    }

    public static CmdResult forceStopPackage(String pkg) {
        if (pkg == null || !SAFE_PKG_PATTERN.matcher(pkg).matches()
                || "android".equals(pkg)
                || PipConstants.MODULE_PACKAGE.equals(pkg)
                || PipConstants.SYSTEMUI_PACKAGE.equals(pkg)) {
            return new CmdResult(false, "invalid target package");
        }
        DiagLogBuffer.record("[Repair]", "Force-stop package " + pkg);
        CmdResult res = runSuCommand("am force-stop " + pkg, 3000L);
        DiagLogBuffer.record("[Repair]", "Force-stop " + pkg + " ok=" + res.ok);
        return res;
    }

    public static String readFilteredLsposedLogs(int maxLines) {
        int clamped = Math.max(10, Math.min(200, maxLines));
        CmdResult res = runSuCommand(
                "grep -h '\\[ColorPiP\\]' /data/adb/lspd/log/modules_*.log 2>/dev/null | tail -n " + clamped,
                2500L);
        if (!res.ok || res.output.isEmpty()) {
            return "";
        }
        StringBuilder filtered = new StringBuilder();
        for (String line : res.output.split("\n")) {
            if (line.contains("[ColorPiP]")) {
                if (filtered.length() > 0) {
                    filtered.append('\n');
                }
                filtered.append(line);
            }
        }
        return filtered.toString();
    }

    public static boolean openAppDetailsSettings(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return false;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + pkg));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean openSystemPipSettings(Context ctx, String pkg) {
        if (ctx == null) {
            return false;
        }
        try {
            Intent intent = new Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS");
            if (pkg != null && !pkg.isEmpty()) {
                intent.setData(Uri.parse("package:" + pkg));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return openAppDetailsSettings(ctx, pkg);
        }
    }
}
