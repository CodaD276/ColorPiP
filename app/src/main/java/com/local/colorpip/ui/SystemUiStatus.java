package com.local.colorpip.ui;

import com.local.colorpip.R;

import android.os.Bundle;
import com.local.colorpip.core.PipConstants;

/** One decision for the home badge and the detailed SystemUI check. Missing fields are unknown. */
enum SystemUiStatus {
    OFFLINE(R.string.offline), VERSION_MISMATCH(R.string.reload_required), UNREADABLE(R.string.not_readable), UNSUPPORTED(R.string.unsupported),
    UNKNOWN(R.string.unknown), READY(R.string.active);

    final int label;
    SystemUiStatus(int label) { this.label = label; }

    static SystemUiStatus from(boolean success, Bundle extras) {
        if (!success || extras == null || !extras.getBoolean("alive")) return OFFLINE;
        if (!extras.containsKey("version_code")) return UNKNOWN;
        // Release candidates can share a versionCode while SystemUI still runs an earlier build.
        if (extras.getInt("version_code") != PipConstants.MODULE_VERSION_CODE) return VERSION_MISMATCH;
        String name = extras.getString("version_name", "").trim();
        if (name.isEmpty()) return UNKNOWN;
        if (!PipConstants.MODULE_VERSION_NAME.equals(name)) return VERSION_MISMATCH;
        if (!extras.containsKey("prefs_readable")) return UNKNOWN;
        if (!extras.getBoolean("prefs_readable")) return UNREADABLE;
        if (!extras.containsKey("shell_supported") && !extras.containsKey("pip2_ready")) return UNKNOWN;
        if (!extras.getBoolean("shell_supported", extras.getBoolean("pip2_ready"))) return UNSUPPORTED;
        if (extras.containsKey("menu_attached") && !extras.getBoolean("menu_attached")) return UNSUPPORTED;
        String shell = extras.getString("shell_runtime", "");
        if (!"PiP2".equals(shell) && !"PiP".equals(shell)) return UNKNOWN;
        return READY;
    }
}
