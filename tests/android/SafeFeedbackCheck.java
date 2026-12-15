package com.local.colorpip.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import com.local.colorpip.R;
import com.local.colorpip.core.ControlSource;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe.Reply;
import com.local.colorpip.core.ProcessProbe.State;
import com.local.colorpip.ui.DiagnosticsActivity.DiagReport;

import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static com.local.colorpip.ui.StudioCheck.dialog;
import static com.local.colorpip.ui.StudioCheck.field;
import static com.local.colorpip.ui.StudioCheck.named;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SafeFeedbackCheck {
    private static final String VERSION = PipConstants.MODULE_VERSION_NAME;
    private static final int CODE = PipConstants.MODULE_VERSION_CODE;
    private static final String PRIVATE = "private-device-id /data/user/0/org.example.secret\n"
            + "https://example.invalid/media?token=private-token\nControls PLAYER";

    private static Bundle reply(String version, String source) {
        Bundle b = new Bundle();
        b.putBoolean("alive", true);
        b.putInt("version_code", CODE);
        b.putString("version_name", version);
        b.putBoolean("prefs_readable", true);
        b.putBoolean("shell_supported", true);
        b.putBoolean("g2_ready", true);
        b.putString("shell_runtime", "PiP2");
        b.putString("optics_status", "SDR · 系统画面");
        b.putString(ControlSource.KEY, source);
        return b;
    }

    private static DiagReport sample() {
        DiagReport r = new DiagReport();
        r.systemUiPackage = r.launcherPackage = PRIVATE;
        r.selfHook = r.worldReadable = r.sysServerLogActive = true;
        r.lspFilteredLogs = "[ColorPiP] Launcher PiP motion ready " + PRIVATE;
        r.appItems.add(new DiagnosticsActivity.AppDiagItem("org.example.secret", "Private Film",
                true, true, true, false, null));
        return r;
    }

    // Exact equality forbids extra fields, including device strings and the full-log payload.
    private static String expected(String runtime, String framework, String controls, String shell) {
        String local = framework.isEmpty() ? "no localPrefs=?" : "yes localPrefs=yes";
        return "ColorPiP " + VERSION + " (" + CODE + ")\nAndroid API " + Build.VERSION.SDK_INT
                + "\nSystemUI " + runtime + "\nSelf hook=" + local
                + "\nShell " + shell
                + "\nMenu attached=? used=? expand=? customClose=?"
                + "\nFramework UNKNOWN" + framework + "\nLauncher UNKNOWN\nControls " + controls;
    }

    private static final String READY_SHELL = "PiP2 supported=yes prefs=yes";
    private static final String NO_SHELL = "? supported=? prefs=?";

    @Test public void feedbackAllowsOnlyKnownFieldsAndVersionSyntax() {
        DiagReport r = sample();
        Bundle b = reply("1.10.0-rc.3\n" + PRIVATE, "COLORPIP\n" + PRIVATE);
        b.putString("shell_runtime", PRIVATE);
        b.putString("optics_status", PRIVATE);
        b.putString("model", PRIVATE);
        r.readSystemUi(true, b);
        assertEquals(expected("? (" + CODE + ") · VERSION_MISMATCH", " HISTORY", "UNKNOWN", "? supported=yes prefs=yes"), r.feedback());
        r.sysServerLiveProbe = true;
        r.readSystemUi(true, reply("1.9.2", "PLAYER"));
        assertEquals(expected("1.9.2 (" + CODE + ") · VERSION_MISMATCH", " PROBE_OK", "PLAYER", READY_SHELL), r.feedback());
    }

    @Test public void legacyAndMissingRepliesClearPriorEvidence() {
        DiagReport r = new DiagReport();
        r.systemUiPackage = r.launcherPackage = PRIVATE;
        Bundle full = reply(VERSION, "COLORPIP");
        r.readSystemUi(true, full);
        assertEquals(expected(VERSION + " (" + CODE + ") · READY", "", "COLORPIP", READY_SHELL), r.feedback());
        Bundle legacy = new Bundle();
        legacy.putBoolean("alive", true);
        r.readSystemUi(true, legacy);
        assertEquals(expected("? (?) · UNKNOWN", "", "UNKNOWN", NO_SHELL), r.feedback());
        assertNull(r.optics);
        assertEquals("", r.sysUiShellRuntime);
        for (boolean success : new boolean[]{false, true}) {
            r.readSystemUi(true, full);
            r.readSystemUi(success, success ? null : full);
            assertEquals(expected("? (?) · OFFLINE", "", "UNKNOWN", NO_SHELL), r.feedback());
            assertFalse(r.sysUiAlive);
            assertNull(r.sysUiPrefsReadable);
            assertNull(r.sysUiShellSupported);
            assertNull(r.sysUiG2Ready);
            assertTrue(r.sysUiVersionName.isEmpty() && r.sysUiShellRuntime.isEmpty());
            assertEquals(0, r.sysUiVersionCode);
            assertNull(r.optics);
        }
    }

    @Test public void processRepliesAreAllowlistedAndStockCloseIsNeverInferred() {
        DiagReport r = sample();
        Bundle b = reply(VERSION, "COLORPIP");
        b.putBoolean("menu_attached", true);
        b.putBoolean("menu_used", false);
        b.putBoolean("custom_close_supported", false);
        b.putString("expand_supported", PRIVATE);
        r.readSystemUi(true, b);
        r.processes.put(DiagnosticEvidence.FRAMEWORK, new Reply(State.REPLIED, PRIVATE, CODE, true));
        r.processes.put(DiagnosticEvidence.LAUNCHER, new Reply(State.REPLIED, VERSION, CODE, false));
        r.processes.put("org.example.secret", new Reply(State.REPLIED, "0.1.2", 2345, true));
        String clean = r.feedback();
        assertTrue(clean.contains("Menu attached=yes used=no expand=? customClose=no"));
        assertTrue(clean.contains("Framework READY ? (" + CODE + ") MISMATCH"));
        assertTrue(clean.contains("Launcher STOCK " + VERSION + " (" + CODE + ")"));
        assertFalse(clean.contains("0.1.2") || clean.contains("private") || clean.contains("secret"));
        r.readSystemUi(SystemUiStatus.TIMEOUT, null);
        assertTrue(r.feedback().contains("SystemUI ? (?) · TIMEOUT"));
        assertTrue(r.feedback().contains("Menu attached=? used=? expand=? customClose=?"));
        assertNull(r.menuAttached);
        assertNull(r.customCloseSupported);
        r.processes.put(DiagnosticEvidence.LAUNCHER, new Reply(State.TIMEOUT, PRIVATE, CODE, false));
        assertTrue(r.feedback().contains("Launcher TIMEOUT"));
        assertFalse(r.feedback().contains("STOCK"));
    }

    @Test public void chineseEvidenceAndFeedback() throws Exception {
        exercise("版本生效详情", "一键复制脱敏反馈");
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h720dp-night-xxhdpi")
    public void englishEvidenceAndFeedback() throws Exception {
        exercise("Active versions", "Copy redacted feedback");
    }

    private static void click(View root, String label) {
        TextView target = named(root, label);
        assertNotNull(label, target);
        assertTrue(label, target.performClick());
    }

    private static String copied(ClipboardManager clipboard) {
        ClipData data = clipboard.getPrimaryClip();
        assertNotNull(data);
        assertEquals(1, data.getItemCount());
        assertNull(data.getItemAt(0).getUri());
        assertNull(data.getItemAt(0).getIntent());
        return data.getItemAt(0).getText().toString();
    }

    private static void exercise(String versionsLabel, String copyLabel) throws Exception {
        try (var host = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
            DiagnosticsActivity h = host.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));
            View card = field(h, "evidenceCard");
            DiagReport r = sample();
            r.sysServerLiveProbe = true;
            r.readSystemUi(true, reply("1.10.0-rc.3", "PLAYER"));
            h.renderDiagnostics(r);
            assertEquals(View.VISIBLE, card.getVisibility());
            ClipboardManager clipboard = h.getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "untouched"));
            click(card, versionsLabel);
            View versions = dialog().getWindow().getDecorView();
            assertNotNull(named(versions, h.getString(R.string.same_installed) + " · v" + VERSION + " (" + CODE + ")"));
            assertNotNull(named(versions, "SystemUI · v1.10.0-rc.3 (" + CODE + ")\n" + h.getString(R.string.reload_required)));
            assertNotNull(named(versions, h.getString(R.string.diag_process_pair,
                    h.getString(R.string.diag_unavailable) + " · " + h.getString(R.string.diag_live_probe),
                    h.getString(R.string.diag_unavailable) + " · " + h.getString(R.string.diag_history))));
            assertNotNull(named(versions, h.getString(R.string.diag_scope)));
            dialog().dismiss();

            for (ControlSource source : ControlSource.values()) {
                r.readSystemUi(true, reply(VERSION, source.name()));
                h.renderDiagnostics(r);
                click(card, h.getString(R.string.source_controls));
                View controls = dialog().getWindow().getDecorView();
                int description = source == ControlSource.COLORPIP ? R.string.source_own
                        : source == ControlSource.PLAYER ? R.string.source_player : R.string.source_unknown;
                assertNotNull(named(controls, h.getString(description)));
                assertNotNull(named(controls, h.getString(R.string.source_at_scan)));
                assertNotNull(named(controls, h.getString(R.string.render_summary).trim() + " " + h.getString(R.string.sdr_task)));
                dialog().dismiss();
            }

            String previewText = r.feedback();
            click(card, h.getString(R.string.feedback_preview));
            View preview = dialog().getWindow().getDecorView();
            assertNotNull(named(preview, previewText));
            assertNotNull(named(preview, h.getString(R.string.safe_fields)));
            assertEquals("untouched", copied(clipboard));
            click(preview, copyLabel);
            assertEquals(previewText, copied(clipboard));
            clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "untouched"));
            click(card, copyLabel);
            assertEquals(previewText, copied(clipboard));

            // A later scan must not change what the already-open preview copies.
            click(card, h.getString(R.string.feedback_preview));
            View prior = dialog().getWindow().getDecorView();
            r.readSystemUi(false, null);
            h.renderDiagnostics(r);
            click(prior, copyLabel);
            assertEquals(previewText, copied(clipboard));
            click(card, copyLabel);
            assertEquals(expected("? (?) · OFFLINE", " PROBE_OK", "UNKNOWN", NO_SHELL), copied(clipboard));
        }
    }
}
