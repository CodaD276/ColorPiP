package com.local.colorpip.ui;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.text.TextUtils;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Offline evidence for the UI. A record never changes the player's feature selection. */
final class BiliCompatibility {
    private enum Architecture { ARM64, LEGACY, BASE_ONLY }

    private static final class Record {
        final int edition, result;
        final String version;
        final long code;
        final Architecture architecture;

        Record(int edition, String version, long code, Architecture architecture, int result) {
            this.edition = edition;
            this.version = version;
            this.code = code;
            this.architecture = architecture;
            this.result = result;
        }

        boolean matches(PackageInfo pkg) {
            if (pkg.getLongVersionCode() != code) return false;
            if (architecture == Architecture.BASE_ONLY) return true;
            ApplicationInfo app = pkg.applicationInfo;
            if (app == null || app.nativeLibraryDir == null) return false;
            String abi = new File(app.nativeLibraryDir).getName();
            if (architecture == Architecture.ARM64) return abi.equals("arm64") || abi.equals("arm64-v8a");
            return abi.equals("arm") || abi.equals("armeabi-v7a") || abi.equals("x86");
        }
    }

    private static Record mainland(String version, long code, Architecture abi, int result) {
        return new Record(R.string.bili_domestic, version, code, abi, result);
    }

    private static final Record[] RECORDS = {
        mainland("9.23.0", 9230300, Architecture.ARM64, R.string.bili_changed),
        mainland("9.22.0", 9220300, Architecture.ARM64, R.string.bili_checked),
        mainland("9.18.0", 9180300, Architecture.ARM64, R.string.bili_checked),
        mainland("9.17.0", 9170300, Architecture.ARM64, R.string.bili_supported),
        mainland("9.16.1", 9161100, Architecture.LEGACY, R.string.bili_old_records),
        mainland("9.14.0", 9140400, Architecture.ARM64, R.string.bili_old_records),
        mainland("9.0.0", 9000200, Architecture.LEGACY, R.string.bili_old_records),
        mainland("8.99.0", 8990400, Architecture.ARM64, R.string.bili_old_records),
        mainland("8.91.1", 8911100, Architecture.LEGACY, R.string.bili_old_records),
        mainland("8.80.0", 8800300, Architecture.LEGACY, R.string.bili_old_records),
        mainland("8.40.0", 8400200, Architecture.ARM64, R.string.bili_old_records),
        mainland("8.0.0", 8000200, Architecture.ARM64, R.string.bili_old_records),
        mainland("7.76.0", 7760700, Architecture.ARM64, R.string.bili_old_records),
        mainland("7.0.0", 7000400, Architecture.LEGACY, R.string.bili_old_records),
        mainland("6.85.0", 6850300, Architecture.LEGACY, R.string.bili_old_records),
        new Record(R.string.bili_hd, "2.5.0", 2050200, Architecture.ARM64, R.string.bili_limited),
        new Record(R.string.bili_international, "6.10.0", 9220200, Architecture.BASE_ONLY, R.string.bili_limited)
    };

    final int edition, result;
    final String version;
    final long code;

    static BiliCompatibility from(PackageInfo pkg) {
        if (!PipConstants.isBiliFamilyPackage(pkg.packageName)) return null;
        int edition = PipConstants.BILI_PACKAGE.equals(pkg.packageName) ? R.string.bili_domestic
                : PipConstants.BILI_HD_PACKAGE.equals(pkg.packageName) ? R.string.bili_hd : R.string.bili_international;
        int result = R.string.bili_unverified;
        for (Record r : RECORDS) {
            if (r.edition == edition && r.version.equals(pkg.versionName)) {
                result = r.matches(pkg) ? r.result : R.string.bili_different;
                break;
            }
        }
        return new BiliCompatibility(edition, pkg.versionName, pkg.getLongVersionCode(), result);
    }

    private BiliCompatibility(int edition, String version, long code, int result) {
        this.edition = edition;
        this.version = version;
        this.code = code;
        this.result = result;
    }

    boolean mainland() { return edition == R.string.bili_domestic; }

    int badge() { return mainland() ? R.string.bili_special : R.string.bili_details; }

    String displayVersion(Context c) {
        return c.getString(R.string.bili_version, c.getString(edition),
                TextUtils.isEmpty(version) ? c.getString(R.string.bili_unknown_version) : version);
    }

    int assurance() {
        if (result == R.string.bili_supported) return R.string.bili_confirmed;
        if (result == R.string.bili_checked) return R.string.bili_match_note;
        if (result == R.string.bili_different) return R.string.bili_build_note;
        if (result == R.string.bili_unverified) return R.string.bili_unknown_note;
        if (result == R.string.bili_limited) return R.string.bili_basic_note;
        return R.string.bili_changed_note;
    }

    String versions(int group) {
        List<String> names = new ArrayList<>();
        for (Record r : RECORDS) if (r.edition == edition && r.result == group) names.add(r.version);
        return TextUtils.join("  ·  ", names);
    }
}
