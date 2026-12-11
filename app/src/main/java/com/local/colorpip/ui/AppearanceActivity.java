package com.local.colorpip.ui;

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
        if (mask != 0) {
            Configuration override = new Configuration();
            override.uiMode = mask;
            applyOverrideConfiguration(override);
        }
    }

    int appearance() {
        return prefsStore.raw().getInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM);
    }

    @Override protected void onResume() {
        super.onResume();
        if (appliedAppearance != appearance() && !isInPictureInPictureMode()) recreate();
    }
}
