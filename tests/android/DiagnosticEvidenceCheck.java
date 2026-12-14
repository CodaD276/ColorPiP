package com.local.colorpip.ui;

import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe.Reply;
import com.local.colorpip.core.ProcessProbe.State;
import com.local.colorpip.ui.DiagnosticsActivity.AppDiagItem;
import com.local.colorpip.ui.DiagnosticsActivity.DiagReport;

import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static com.local.colorpip.ui.StudioCheck.field;
import static com.local.colorpip.ui.StudioCheck.named;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DiagnosticEvidenceCheck {
    private static final String VERSION = PipConstants.MODULE_VERSION_NAME;
    private static final int CODE = PipConstants.MODULE_VERSION_CODE;
    private static final Reply CURRENT = new Reply(State.REPLIED, VERSION, CODE, true);
    private static final Reply OLD = new Reply(State.REPLIED, "1.10.0-rc.3", CODE, true);

    private static AppDiagItem player(String pkg, boolean installed, boolean override) {
        return new AppDiagItem(pkg, "Local " + pkg, installed, true, override, false, null);
    }

    private static DiagReport sample() {
        DiagReport r = new DiagReport();
        r.worldReadable = r.selfHook = true;
        Bundle b = new Bundle();
        b.putBoolean("alive", true);
        b.putInt("version_code", CODE);
        b.putString("version_name", VERSION);
        b.putBoolean("shell_supported", true); b.putString("shell_runtime", "PiP2");
        b.putBoolean("prefs_readable", true);
        r.readSystemUi(true, b);
        r.processes.put(DiagnosticEvidence.FRAMEWORK, CURRENT);
        r.processes.put(DiagnosticEvidence.LAUNCHER, CURRENT);
        r.appItems.add(player(PipConstants.BILI_PACKAGE, true, false));
        return r;
    }

    @Test public void probesOnlyInstalledVideoTargets() {
        for (String pkg : new String[] {PipConstants.BILI_PACKAGE,
                PipConstants.BILI_HD_PACKAGE, PipConstants.BILI_IN_PACKAGE}) {
            assertTrue(player(pkg, true, false).isPlayerTarget());
            assertFalse(player(pkg, false, true).isPlayerTarget());
        }
        assertTrue(player("example.player", true, true).isPlayerTarget());
        assertFalse(player("example.player", true, false).isPlayerTarget());
        for (String pkg : new String[] {"android", "com.android.launcher",
                PipConstants.SYSTEMUI_PACKAGE, PipConstants.MODULE_PACKAGE}) {
            assertFalse(player(pkg, true, true).isPlayerTarget());
        }
    }

    @Test public void activeModuleIsSeparateFromScopePermissionAndFeedback() throws Exception {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity h = host.get();
            DiagReport r = sample();
            String original = r.feedback();
            r.processes.put(PipConstants.BILI_PACKAGE, OLD);
            DiagnosticEvidence e = new DiagnosticEvidence(h, r);
            assertTrue(e.frameworkReady);
            assertTrue(e.playersChanged);
            assertTrue(e.players.contains(OLD.versionName));
            assertTrue(e.players.contains(h.getString(R.string.diag_loaded)));
            assertTrue(e.players.contains(h.getString(R.string.diag_other_version)));
            assertEquals(original, r.feedback());

            h.renderDiagnostics(r);
            TextView title = field(h, "summaryTitleView");
            assertEquals(h.getString(R.string.diag_version_warning), title.getText().toString());
            DiagnosticRoute route = field(h, "topologyContainer");
            assertNotNull(named(route, e.players));
            assertTrue(route.getChildAt(6).performClick());
            TextView note = (TextView) route.getChildAt(8);
            assertTrue(note.getText().toString().contains(h.getString(R.string.diag_scope)));

            String extra = "org.example.privateplayer";
            r.appItems.add(player(extra, true, true));
            r.processes.put(extra, new Reply(State.TIMEOUT, "", 0, false));
            r.processes.put(PipConstants.BILI_PACKAGE, CURRENT);
            h.renderDiagnostics(r);
            assertNotNull(named(route, h.getString(R.string.diag_player_count, 1, 2)));
            assertTrue(note.getText().toString().contains(VERSION));
            assertTrue(note.getText().toString().contains(extra));
            assertTrue(note.getText().toString().contains(h.getString(R.string.diag_timeout)));
            assertFalse(note.getText().toString().contains(OLD.versionName));
            assertEquals(original, r.feedback());
            assertFalse(r.feedback().contains(extra));

            r.processes.put(DiagnosticEvidence.FRAMEWORK, new Reply(State.REPLIED, VERSION, CODE - 1, true));
            r.processes.put(DiagnosticEvidence.LAUNCHER, OLD);
            e = new DiagnosticEvidence(h, r);
            assertTrue(e.launcherChanged && e.frameworkChanged);
            assertFalse(e.playersChanged);
            assertTrue(e.framework.contains("(" + (CODE - 1) + ")"));
        }
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h720dp-night-xxhdpi")
    public void noReplyTimeoutAndUnavailableKeepOnlyIndependentEvidence() {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity h = host.get();
            DiagReport r = sample();
            r.sysServerLiveProbe = true;
            r.lspFilteredLogs = "[ColorPiP] Launcher PiP motion ready before this scan";
            r.processes.put(DiagnosticEvidence.FRAMEWORK, new Reply(State.NO_REPLY, "", 0, false));
            r.processes.put(DiagnosticEvidence.LAUNCHER, new Reply(State.TIMEOUT, "", 0, false));
            r.processes.put(PipConstants.BILI_PACKAGE, new Reply(State.UNAVAILABLE, "", 0, false));
            DiagnosticEvidence e = new DiagnosticEvidence(h, r);
            assertTrue(e.frameworkReady);
            assertTrue(e.framework.contains(h.getString(R.string.diag_no_reply)));
            assertTrue(e.framework.contains(h.getString(R.string.diag_live_probe)));
            assertTrue(e.launcher.contains(h.getString(R.string.diag_timeout)));
            assertTrue(e.launcher.contains(h.getString(R.string.diag_history)));
            assertTrue(e.players.contains(h.getString(R.string.diag_unavailable)));
            assertFalse(e.players.contains(h.getString(R.string.diag_loaded)));
            assertFalse(e.framework.contains(VERSION));
            assertFalse(e.frameworkChanged || e.launcherChanged || e.playersChanged);

            r.processes.put(PipConstants.BILI_PACKAGE, new Reply(State.REPLIED, VERSION, CODE, false));
            e = new DiagnosticEvidence(h, r);
            assertTrue(e.readinessUnknown);
            assertTrue(e.players.contains(h.getString(R.string.cp_not_ready)));
            assertTrue(e.players.contains(h.getString(R.string.diag_loaded)));
            r.appItems.clear();
            assertEquals(h.getString(R.string.no_target_installed), new DiagnosticEvidence(h, r).players);
        }
    }

    @Test public void bridgeHistoryIsOnlySupplementaryForAnExactPlayerWithoutReply() {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity h = host.get();
            DiagReport r = sample();
            String pkg = PipConstants.BILI_PACKAGE;
            String prefix = "[ColorPiP] [Bridge] Installed native PiP bridge v" + OLD.versionName + " for ";
            String tail = " (fallbackNativePip=true, ijk=false, chronos=true)";
            r.processes.put(pkg, new Reply(State.NO_REPLY, "", 0, false));
            r.lspFilteredLogs = "[ColorPiP] [App] Installed hooks v" + OLD.versionName + " for " + pkg
                    + "\n" + prefix + pkg + ":push" + tail + "\n" + prefix + pkg + "hd" + tail
                    + "\n" + prefix + pkg + " (fallbackNativePip=true";
            assertFalse(new DiagnosticEvidence(h, r).players.contains(OLD.versionName));
            r.lspFilteredLogs += "\n" + prefix + pkg + tail;
            DiagnosticEvidence e = new DiagnosticEvidence(h, r);
            assertTrue(e.players.contains(h.getString(R.string.diag_player_history, OLD.versionName)));
            assertTrue(e.players.contains(h.getString(R.string.diag_no_reply)));
            assertFalse(e.playersChanged);
            r.processes.put(pkg, CURRENT);
            e = new DiagnosticEvidence(h, r);
            assertTrue(e.players.contains(VERSION));
            assertFalse(e.players.contains(OLD.versionName));
        }
    }

    @Test public void returningFromAPlayerStartsAFreshScan() throws Exception {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity screen = host.get();
            // A fast reply can complete before setup() returns. Observe published
            // reports, not whether a worker happens to still be running.
            var main = Shadows.shadowOf(Looper.getMainLooper());
            Duration budget = Duration.ofMillis(DiagnosticsActivity.SCAN_TIMEOUT_MS + 1);
            main.idleFor(budget);
            DiagReport initial = field(screen, "currentReport");
            assertTrue(initial.processes.containsKey(DiagnosticEvidence.FRAMEWORK));
            host.pause().stop();
            assertNull(field(screen, "activeScan"));
            host.restart().start().resume();
            main.idleFor(budget);
            DiagReport next = field(screen, "currentReport");
            assertNotSame(initial, next);
            assertTrue(next.processes.containsKey(DiagnosticEvidence.FRAMEWORK));
            assertNull(field(screen, "activeScan"));
        }
    }

    @Test public void staleDeadlineCannotFinishAnotherScan() throws Exception {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity h = host.get();
            var main = Shadows.shadowOf(Looper.getMainLooper());
            main.idleFor(Duration.ofMillis(DiagnosticsActivity.SCAN_TIMEOUT_MS + 1));
            TextView check = field(h, "recheck");
            View button = (View) check.getParent();
            assertTrue(button.performClick());
            Object first = field(h, "activeScan");
            assertNotNull(first);
            Runnable deadline = field(first, "deadline");
            deadline.run();
            DiagReport timedOut = field(h, "currentReport");
            assertEquals(State.TIMEOUT, timedOut.processes.get(DiagnosticEvidence.FRAMEWORK).state);
            assertEquals(State.TIMEOUT, timedOut.processes.get(DiagnosticEvidence.LAUNCHER).state);
            assertEquals(R.string.diag_timeout, timedOut.systemLabel());
            assertEquals(R.string.diag_targets_timeout, timedOut.appLookupError);
            assertTrue(button.performClick());
            Object next = field(h, "activeScan");
            assertNotNull(next);
            assertNotSame(first, next);
            deadline.run();
            assertSame(next, field(h, "activeScan"));
            main.idleFor(Duration.ofMillis(DiagnosticsActivity.SCAN_TIMEOUT_MS + 1));
            assertNull(field(h, "activeScan"));
            assertNotSame(timedOut, field(h, "currentReport"));
            assertEquals(State.TIMEOUT, timedOut.processes.get(DiagnosticEvidence.FRAMEWORK).state);
        }
    }
}
