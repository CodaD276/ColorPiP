package com.local.colorpip.ui;

import com.local.colorpip.R;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;

/** Scope the selected resource theme to ColorPiP's own windows. */
abstract class AppearanceActivity extends Activity {
    PrefsStore prefsStore;
    private int appliedAppearance;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        prefsStore = new PrefsStore(base);
        appliedAppearance = appearance();
        int mask = PipConstants.nightMask(appliedAppearance, 0);
        java.util.Locale locale = AppLanguage.override(base, AppLanguage.choice(base));
        if (mask != 0 || locale != null) {
            Configuration override = new Configuration();
            override.uiMode = mask;
            if (locale != null) override.setLocale(locale);
            applyOverrideConfiguration(override);
        }
    }

    boolean reportSave(PrefsStore.ImportResult result) {
        if (result == PrefsStore.ImportResult.SAVED) return true;
        String message;
        switch (result) {
            case SYNC_FAILED: message = getString(R.string.sync_failed); break;
            case RESTORE_FAILED: message = getString(R.string.restore_failed); break;
            case CHANGED: message = getString(R.string.config_changed); break;
            case INVALID: message = getString(R.string.invalid_config); break;
            default: message = getString(R.string.save_failed);
        }
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
        return result.saved();
    }

    int appearance() {
        return prefsStore.raw().getInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM);
    }

    @Override protected void onResume() {
        super.onResume();
        if (appliedAppearance != appearance() && !isInPictureInPictureMode()) recreate();
    }
}
