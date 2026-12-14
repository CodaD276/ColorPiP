package com.local.colorpip.ui;

import android.content.Context;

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
    final String frameworkCapabilities;
    final boolean frameworkUnavailable, aspectFallback;
    final boolean frameworkReady, frameworkChanged, launcherChanged, playersChanged, readinessUnknown;

    DiagnosticEvidence(Context context, DiagReport report) {
        Reply server = report.processes.get(FRAMEWORK);
        Reply home = report.processes.get(LAUNCHER);
        frameworkUnavailable = replied(server) && !server.ready;
        aspectFallback = replied(server) && Boolean.FALSE.equals(server.aspectAttached);
        frameworkReady = replied(server) ? server.ready : report.sysServerLiveProbe;
        frameworkCapabilities = frameworkCapabilities(context, server);
        frameworkChanged = changed(server);
        launcherChanged = changed(home);
        readinessUnknown = report.processes.values().stream().anyMatch(reply -> replied(reply) && !reply.ready);
        framework = describe(context, server, report.sysServerLiveProbe
                ? R.string.diag_live_probe : report.sysServerLogActive ? R.string.diag_history : 0);
        launcher = describe(context, home, report.lspFilteredLogs.contains("[ColorPiP] Launcher PiP motion ready ")
                ? R.string.diag_history : 0);

        Matcher bridge = BRIDGE.matcher(report.lspFilteredLogs);
        while (bridge.find()) history.put(bridge.group(2), bridge.group(1));
        int total = 0, replies = 0;
        boolean different = false;
        StringBuilder list = new StringBuilder();
        for (AppDiagItem item : report.appItems) {
            if (!item.isPlayerTarget()) continue;
            Reply result = report.processes.get(item.pkg);
            if (total++ != 0) list.append('\n');
            if (replied(result)) replies++;
            different |= changed(result);
            list.append(item.label).append(" · ").append(playerStatus(context, item.pkg, result));
        }
        playersChanged = different;
        playerDetails = total == 0 ? context.getString(report.appLookupError == 0
                ? R.string.no_target_installed : report.appLookupError) : list.toString();
        players = total <= 1 ? playerDetails : context.getString(R.string.diag_player_count, replies, total)
                + (different ? " · " + context.getString(R.string.diag_other_version) : "");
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
        StringBuilder text = new StringBuilder(context.getString(R.string.diag_loaded))
                .append(" v").append(reply.versionName).append(" (").append(reply.versionCode).append(')');
        if (changed(reply)) text.append(" · ").append(context.getString(R.string.diag_other_version));
        if (!reply.ready) text.append(" · ").append(context.getString(
                Boolean.FALSE.equals(reply.configReadable) ? R.string.not_readable : R.string.cp_not_ready));
        return text.toString();
    }
}
