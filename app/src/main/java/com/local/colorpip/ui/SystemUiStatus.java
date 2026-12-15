package com.local.colorpip.ui;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import com.local.colorpip.R;
import com.local.colorpip.core.ConfigSignals;
import com.local.colorpip.core.PipConstants;

import java.util.function.BiConsumer;

/** One decision for the home badge and the detailed SystemUI check. Missing fields are unknown. */
enum SystemUiStatus {
    OFFLINE(R.string.offline), TIMEOUT(R.string.diag_timeout), UNAVAILABLE(R.string.diag_unavailable),
    VERSION_MISMATCH(R.string.reload_required), UNREADABLE(R.string.not_readable),
    UNSUPPORTED(R.string.unsupported), UNKNOWN(R.string.unknown), READY(R.string.active);

    static final long TIMEOUT_MS = 1500L;
    final int label;
    SystemUiStatus(int label) { this.label = label; }

    // Self-injection and local file permissions cannot tell us what SystemUI actually loaded.
    static void query(Context context, Handler main, BiConsumer<SystemUiStatus, Bundle> callback) {
        Request request = new Request(main, callback);
        main.postAtTime(request, request.deadline);
        try {
            ConfigSignals.ping(context, request, main);
        } catch (RuntimeException | LinkageError unavailable) {
            request.finish(UNAVAILABLE, null);
        }
    }

    private static final class Request extends BroadcastReceiver implements Runnable {
        private final Handler main;
        private final long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        private BiConsumer<SystemUiStatus, Bundle> callback;

        Request(Handler main, BiConsumer<SystemUiStatus, Bundle> callback) {
            this.main = main;
            this.callback = callback;
        }

        @Override public void run() { finish(TIMEOUT, null); }

        @Override public void onReceive(Context context, Intent intent) {
            if (callback == null) return;
            if (SystemClock.uptimeMillis() >= deadline) {
                run();
                return;
            }
            Bundle result = getResultExtras(false);
            SystemUiStatus status = from(getResultCode() == Activity.RESULT_OK, result);
            finish(status, status == OFFLINE ? null : result);
        }

        void finish(SystemUiStatus status, Bundle extras) {
            if (callback == null) return;
            main.removeCallbacks(this);
            BiConsumer<SystemUiStatus, Bundle> current = callback;
            callback = null;
            current.accept(status, extras);
        }
    }

    @SuppressWarnings("deprecation")
    static Boolean flag(Bundle extras, String key) {
        Object value = extras.get(key);
        return value instanceof Boolean ? (Boolean) value : null;
    }

    static Boolean shellSupported(Bundle extras) {
        return flag(extras, extras.containsKey("shell_supported") ? "shell_supported" : "pip2_ready");
    }

    static String engine(Bundle extras) {
        String shell = extras.getString("shell_runtime", "");
        return "PiP2".equals(shell) || "PiP".equals(shell) ? shell : "";
    }

    static SystemUiStatus from(boolean success, Bundle extras) {
        if (!success || extras == null || !extras.getBoolean("alive")) return OFFLINE;
        int code = extras.getInt("version_code");
        if (code <= 0) return UNKNOWN;
        // Release candidates can share a versionCode while SystemUI still runs an earlier build.
        if (code != PipConstants.MODULE_VERSION_CODE) return VERSION_MISMATCH;
        String name = extras.getString("version_name", "").trim();
        if (name.isEmpty()) return UNKNOWN;
        if (!PipConstants.MODULE_VERSION_NAME.equals(name)) return VERSION_MISMATCH;
        Boolean readable = flag(extras, "prefs_readable");
        if (readable == null) return UNKNOWN;
        if (!readable) return UNREADABLE;
        Boolean supported = shellSupported(extras);
        if (supported == null) return UNKNOWN;
        if (!supported || Boolean.FALSE.equals(flag(extras, "menu_attached"))) return UNSUPPORTED;
        return engine(extras).isEmpty() ? UNKNOWN : READY;
    }
}
