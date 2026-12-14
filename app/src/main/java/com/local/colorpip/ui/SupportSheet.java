package com.local.colorpip.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Build;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;

final class SupportSheet {
    private SupportSheet() {}

    static void show(MainActivity host, ThemePalette palette, BiliCompatibility app) {
        StudioSheet sheet = new StudioSheet(host, palette, host.getString(R.string.bili_info));
        sheet.detail(app.displayVersion(host), host.getString(app.result))
                .detail(host.getString(R.string.bili_features), host.getString(R.string.bili_summary))
                .note(host.getString(app.assurance()))
                .detail(host.getString(R.string.bili_scope),
                        host.getString(app.mainland() ? R.string.bili_scope_main : R.string.bili_scope_other))
                .note(host.getString(R.string.bili_records));
        if (app.mainland()) {
            for (int group : new int[]{R.string.bili_supported, R.string.bili_checked, R.string.bili_changed}) {
                sheet.detail(host.getString(group), app.versions(group));
            }
            sheet.disclosure(host.getString(R.string.bili_morediff), host.getString(R.string.bili_less),
                    host.getString(R.string.bili_old_records) + "\n" + app.versions(R.string.bili_old_records));
        } else {
            sheet.detail(host.getString(R.string.bili_limited), app.versions(R.string.bili_limited));
        }
        sheet.note(host.getString(R.string.bili_versions_intro))
                .note(host.getString(R.string.bili_feedback))
                .option(host.getString(R.string.bili_copy), R.drawable.ic_cp_info, null, false, () -> {
                    String report = host.getString(R.string.bili_report, PipConstants.MODULE_VERSION_NAME,
                            app.displayVersion(host), Long.toString(app.code));
                    host.getSystemService(ClipboardManager.class).setPrimaryClip(
                            ClipData.newPlainText("ColorPiP", report));
                    if (Build.VERSION.SDK_INT < 33) {
                        Toast.makeText(host, R.string.bili_copied, Toast.LENGTH_SHORT).show();
                    }
                })
                .option(host.getString(R.string.diagnostic_center), R.drawable.ic_cp_diag, null, false,
                        () -> host.startActivity(new Intent(host, DiagnosticsActivity.class)))
                .show();
    }
}
