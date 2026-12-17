package com.local.colorpip.ui;

import android.content.Context;
import android.os.Build;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe.Reply;
import com.local.colorpip.core.ProcessProbe.State;
import com.local.colorpip.ui.DiagnosticsActivity.AppDiagItem;
import com.local.colorpip.ui.DiagnosticsActivity.DiagReport;

import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text for a single scan. Package labels and individual player replies are for this screen only. */
final class DiagnosticEvidence {
    static final String FRAMEWORK = "android";
    static final String LAUNCHER = "com.android.launcher";

    // Only the main process installs the bridge. Generic [App] logs include secondary processes.
    private static final Pattern BRIDGE = Pattern.compile(
            "\\[ColorPiP\\] \\[Bridge\\] Installed native PiP bridge v"
            + "([0-9][0-9A-Za-z.+_-]{0,47}) for ([A-Za-z0-9_.]+) "
            + "\\(fallbackNativePip=(?:true|false), ijk=(?:true|false), chronos=(?:true|false)\\)");
    private final HashMap<String, String> history = new HashMap<>();

    final String framework, launcher, players, playerDetails;
    final String frameworkCapabilities, menuCapabilities;
    final boolean frameworkUnavailable, aspectFallback;
    final boolean playersPending, hasInstalledApps, permissionsOk;
    final boolean frameworkReady, frameworkChanged, launcherChanged, playersChanged, readinessUnknown;

    DiagnosticEvidence(Context context, DiagReport report) {
        Reply server = report.processes.get(FRAMEWORK);
        Reply home = report.processes.get(LAUNCHER);
        frameworkUnavailable = replied(server) && !server.ready;
        aspectFallback = replied(server) && Boolean.FALSE.equals(server.aspectAttached);
        frameworkReady = replied(server) ? server.ready : report.sysServerLiveProbe;
        frameworkCapabilities = frameworkCapabilities(context, server);
        menuCapabilities = menuCapabilities(context, report);
        frameworkChanged = changed(server);
        launcherChanged = changed(home);
        // A negative Launcher reply selects stock motion. A timeout says nothing about motion.
        readinessUnknown = report.processes.entrySet().stream().anyMatch(entry -> !LAUNCHER.equals(entry.getKey())
                && replied(entry.getValue()) && !entry.getValue().ready);
        framework = describe(context, server, report.sysServerLiveProbe
                ? R.string.diag_live_probe : report.sysServerLogActive ? R.string.diag_history : 0);
        launcher = replied(home) ? loaded(context, home) + " · " + context.getString(
                home.ready ? R.string.diag_motion_ready : R.string.diag_motion_stock)
                : describe(context, home, report.lspFilteredLogs.contains("[ColorPiP] Launcher PiP motion ready ")
                        ? R.string.diag_history : 0);

        Matcher bridge = BRIDGE.matcher(report.lspFilteredLogs);
        while (bridge.find()) history.put(bridge.group(2), bridge.group(1));
        int total = 0, replies = 0;
        boolean different = false, installed = false, allowed = report.appLookupError == 0;
        StringBuilder list = new StringBuilder();
        for (AppDiagItem item : report.appItems) {
            if (!item.installed) continue;
            installed = true;
            allowed &= Boolean.TRUE.equals(item.pipAllowed);
            if (!item.isPlayerTarget()) continue;
            Reply result = report.processes.get(item.pkg);
            if (total++ != 0) list.append('\n');
            if (replied(result)) replies++;
            different |= changed(result);
            list.append(item.label).append(" · ").append(playerStatus(context, item.pkg, result));
        }
        hasInstalledApps = installed;
        permissionsOk = allowed;
        playersPending = replies < total;
        playersChanged = different;
        playerDetails = total == 0 ? context.getString(report.appLookupError == 0
                ? R.string.no_target_installed : report.appLookupError) : list.toString();
        players = total <= 1 ? playerDetails : context.getString(R.string.diag_player_count, replies, total)
                + (different ? " · " + context.getString(R.string.diag_other_version) : "");
    }

    String reloadAdvice(Context context) {
        StringBuilder text = new StringBuilder();
        if (frameworkChanged) text.append(context.getString(R.string.diag_reload_framework)).append('\n');
        if (launcherChanged) text.append(context.getString(R.string.diag_reload_launcher)).append('\n');
        if (playersChanged) text.append(context.getString(R.string.diag_reload_player));
        return text.toString().trim();
    }

    static String menuCapabilities(Context context, DiagReport report) {
        if (!report.sysUiAlive) return "";
        int menu = Boolean.FALSE.equals(report.menuAttached) ? R.string.diag_menu_missing
                : Boolean.TRUE.equals(report.menuUsed) ? R.string.cp_menu_used
                : !Boolean.TRUE.equals(report.menuAttached) ? R.string.diag_menu_unknown
                : report.menuUsed == null ? R.string.diag_menu_attached : R.string.cp_menu_wait;
        StringBuilder result = new StringBuilder(context.getString(menu));
        if (Boolean.FALSE.equals(report.expandSupported))
            result.append('\n').append(context.getString(R.string.cp_stock_expand));
        if (report.customCloseSupported != null)
            result.append('\n').append(context.getString(report.customCloseSupported
                    ? R.string.diag_close_ready : R.string.diag_close_stock));
        if (report.systemUi == SystemUiStatus.READY && "PiP".equals(report.sysUiShellRuntime))
            result.append('\n').append(context.getString(R.string.legacy_return));
        return result.toString();
    }

    private static String frameworkCapabilities(Context context, Reply server) {
        if (!replied(server)) return "";
        StringBuilder text = new StringBuilder();
        if (server.configReadable != null)
            text.append(context.getString(server.configReadable ? R.string.cp_read_ok : R.string.cp_read_fail)).append('\n');
        if (server.aspectAttached != null)
            text.append(context.getString(!server.aspectAttached ? R.string.cp_aspect_fallback
                    : Boolean.TRUE.equals(server.aspectUsed) ? R.string.cp_aspect_used : R.string.cp_aspect_ready)).append('\n');
        return text.toString();
    }

    private static boolean replied(Reply reply) {
        return reply != null && reply.state == State.REPLIED;
    }

    /** ProcessProbe validates the version fields before returning REPLIED. */
    private static boolean changed(Reply reply) {
        return replied(reply) && (reply.versionCode != PipConstants.MODULE_VERSION_CODE
                || !PipConstants.MODULE_VERSION_NAME.equals(reply.versionName));
    }

    String playerStatus(Context context, String pkg, Reply reply) {
        String status = describe(context, reply, 0);
        String previous = history.get(pkg);
        return replied(reply) || previous == null ? status
                : status + " · " + context.getString(R.string.diag_player_history, previous);
    }

    private static String describe(Context context, Reply reply, int fallback) {
        if (!replied(reply)) {
            int reason = reply == null || reply.state == State.UNAVAILABLE ? R.string.diag_unavailable
                    : reply.state == State.TIMEOUT ? R.string.diag_timeout : R.string.diag_no_reply;
            String message = context.getString(reason);
            return fallback == 0 ? message : message + " · " + context.getString(fallback);
        }
        String status = loaded(context, reply);
        return reply.ready ? status : status + " · " + context.getString(
                Boolean.FALSE.equals(reply.configReadable) ? R.string.not_readable : R.string.cp_not_ready);
    }

    private static String loaded(Context context, Reply reply) {
        String version = context.getString(R.string.diag_loaded) + " v" + reply.versionName + " (" + reply.versionCode + ")";
        return changed(reply) ? version + " · " + context.getString(R.string.diag_other_version) : version;
    }

    // Keep the clipboard payload independent of app enumeration, raw logs and free-form strings.
    private static final Pattern SAFE_VERSION = Pattern.compile("[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}(-rc\\.[0-9]{1,3})?");

    static String feedback(DiagReport report) {
        String runtime = report.sysUiShellRuntime;
        Reply framework = report.processes.get(FRAMEWORK);
        Reply launcher = report.processes.get(LAUNCHER);
        return "ColorPiP " + PipConstants.MODULE_VERSION_NAME + " (" + PipConstants.MODULE_VERSION_CODE + ")"
                + "\nAndroid API " + Build.VERSION.SDK_INT
                + "\nSystemUI " + version(report.sysUiVersionName, report.sysUiVersionCode) + " · " + report.systemUi.name()
                + "\nSelf hook=" + flag(report.selfHook) + " localPrefs=" + flag(report.worldReadable)
                + "\nShell " + ("PiP2".equals(runtime) || "PiP".equals(runtime) ? runtime : "?")
                + " supported=" + flag(report.sysUiShellSupported) + " prefs=" + flag(report.sysUiPrefsReadable)
                + "\nMenu attached=" + flag(report.menuAttached) + " used=" + flag(report.menuUsed)
                + " expand=" + flag(report.expandSupported) + " customClose=" + flag(report.customCloseSupported)
                + "\nFramework " + process(framework, "NOT_READY")
                + (replied(framework) ? "" : report.sysServerLiveProbe ? " PROBE_OK" : report.sysServerLogActive ? " HISTORY" : "")
                + "\nLauncher " + process(launcher, "STOCK")
                + "\nControls " + report.controls.name();
    }

    private static String flag(Boolean flag) {
        return flag == null ? "?" : flag ? "yes" : "no";
    }

    private static String version(String name, int code) {
        return (name != null && SAFE_VERSION.matcher(name).matches() ? name : "?")
                + " (" + (code > 0 ? Integer.toString(code) : "?") + ")";
    }

    private static String process(Reply reply, String fallback) {
        if (reply == null) return "UNKNOWN";
        if (!replied(reply)) return reply.state.name();
        return (reply.ready ? "READY" : fallback) + " " + version(reply.versionName, reply.versionCode)
                + (changed(reply) ? " MISMATCH" : "");
    }
}
