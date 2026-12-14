package com.local.colorpip.xposed;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import de.robv.android.xposed.XSharedPreferences;

import java.io.File;

/** One reader per loaded process. Re-open after a permission or module path change. */
final class HookPreferences {
    private static volatile XSharedPreferences file;

    private HookPreferences() {}

    static synchronized PipConfig read(String pkg) {
        try {
            XSharedPreferences prefs = file;
            if (prefs == null || !readable(prefs)) {
                prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
                if (!readable(prefs)) {
                    file = null;
                    return PipConfig.UNAVAILABLE;
                }
            }
            prefs.reload();
            PipConfig next = PipConfig.resolve(prefs, pkg);
            file = prefs;
            return next;
        } catch (RuntimeException | LinkageError inaccessible) {
            file = null;
            return PipConfig.UNAVAILABLE;
        }
    }

    private static boolean readable(XSharedPreferences prefs) {
        File xml = prefs.getFile();
        return xml != null && xml.canRead();
    }

    static boolean fallbackEnabled(String pkg) {
        XSharedPreferences prefs = file;
        return prefs != null && PipConfig.fallbackEnabled(prefs, pkg);
    }

    static int menuAppearance() {
        XSharedPreferences prefs = file;
        if (prefs != null) {
            try {
                return prefs.getInt(PipConstants.KEY_MENU_APPEARANCE,
                        prefs.getInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM));
            } catch (ClassCastException malformed) {
                // Keep the system theme.
            }
        }
        return PipConstants.APPEARANCE_SYSTEM;
    }
}
