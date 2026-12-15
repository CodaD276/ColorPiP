package com.local.colorpip.ui;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class AboutSheet {
    private static final String AUTHOR = GitHubRelease.AUTHOR;
    private static final String REPOSITORY = GitHubRelease.PROJECT;
    private static final String URL = "https://" + REPOSITORY;

    private AboutSheet() {}

    static void show(Activity host, ThemePalette p) {
        StudioSheet sheet = new StudioSheet(host, p, host.getString(R.string.about_colorpip));
        LinearLayout identity = new LinearLayout(host);
        identity.setGravity(Gravity.CENTER_VERTICAL);
        identity.setPadding(p.unit(5), p.dp(6), p.unit(5), p.dp(14));
        ImageView logo = new ImageView(host);
        logo.setImageResource(R.mipmap.ic_launcher);
        identity.addView(logo, new LinearLayout.LayoutParams(p.dp(54), p.dp(54)));
        LinearLayout lines = new LinearLayout(host);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(p.unit(3), 0, 0, 0);
        TextView title = StudioChrome.label(host, p, "ColorPiP  " + PipConstants.MODULE_VERSION_NAME,
                p.type(4.8f), p.label);
        title.setTypeface(p.fontSemibold);
        title.setGravity(Gravity.START);
        title.setSingleLine(false);
        lines.addView(title);
        TextView author = StudioChrome.label(host, p, host.getString(R.string.author_prefix) + AUTHOR, p.type(3.8f), p.secondaryLabel);
        author.setGravity(Gravity.START);
        author.setSingleLine(false);
        author.setPadding(0, p.dp(3), 0, 0);
        lines.addView(author);
        identity.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));
        sheet.content().addView(identity, new LinearLayout.LayoutParams(-1, -2));
        sheet.option(host.getString(R.string.update_check), R.drawable.ic_cp_restore,
                        host.getString(R.string.update_source), false, () -> UpdateSheet.check(host, p, ReleaseLookup.Route.AUTO))
                .option(host.getString(R.string.project_github), R.drawable.ic_cp_link, REPOSITORY, false,
                        () -> openLink(host, p, URL, null))
                .option(host.getString(R.string.open_source_license), R.drawable.ic_cp_info,
                        "GPL-3.0-only", false, () -> license(host, p))
                .option(host.getString(R.string.view_signature), R.drawable.ic_cp_fingerprint, null, false, () -> signer(host, p))
                .note(host.getString(R.string.project_copyright, AUTHOR)).show();
    }

    static void openLink(Activity host, ThemePalette p, String url, Intent selector) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setSelector(selector);
        try {
            host.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            new StudioSheet(host, p, host.getString(R.string.update_no_browser)).note(url)
                    .primary(host.getString(R.string.copy_link), () -> copy(host, url)).show();
        }
    }

    static void copy(Activity host, String text) {
        host.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("ColorPiP", text));
        if (android.os.Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(host, R.string.update_copied, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private static void license(Activity host, ThemePalette p) {
        String text = host.getString(R.string.project_copyright, AUTHOR) + "\n" + URL
                + "\n\n" + host.getString(R.string.open_source_summary);
        try (InputStream input = host.getAssets().open("LICENSE")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            text += "\n\n" + new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            text += "\n\n" + URL + "/blob/main/LICENSE";
        }
        new StudioSheet(host, p, host.getString(R.string.open_source_license)).note(text).show();
    }

    private static void signer(Activity host, ThemePalette p) {
        StudioSheet sheet = new StudioSheet(host, p, host.getString(R.string.signature_title));
        try {
            android.content.pm.SigningInfo info = host.getPackageManager().getPackageInfo(host.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES).signingInfo;
            Signature[] signers = info == null ? null : info.getApkContentsSigners();
            if (signers == null || signers.length == 0) {
                sheet.note(host.getString(R.string.no_signer)).show();
                return;
            }
            for (Signature signer : signers) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray());
                StringBuilder hex = new StringBuilder(64);
                for (byte b : digest) hex.append(Character.forDigit((b >>> 4) & 15, 16))
                        .append(Character.forDigit(b & 15, 16));
                String fingerprint = hex.toString();
                sheet.note(host.getString(R.string.current_fingerprint)).note(fingerprint)
                        .primary(host.getString(R.string.copy_fingerprint), () -> copy(host, fingerprint));
            }
            sheet.note(host.getString(R.string.certificate_hint));
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException | SecurityException unavailable) {
            sheet.note(host.getString(R.string.certificate_error));
        }
        sheet.show();
    }
}
