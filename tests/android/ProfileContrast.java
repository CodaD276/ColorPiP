package com.local.colorpip.ui;
import com.local.colorpip.core.*;
import static com.local.colorpip.core.PipConstants.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ProfileContrast {
    String pkg = "org.example.player";
    @Test public void partialImportKeepsProfiles() {
        PrefsStore store = new PrefsStore(RuntimeEnvironment.getApplication());
        store.raw().edit().putBoolean(appKey(pkg, SUFFIX_OVERRIDE), true)
                .putInt(appKey(pkg, SUFFIX_SEEK_STEP_SEC), 24).commit();
        store.importBackup("{\"entries\":{\"appearance_mode\":2}}");
        assertEquals(2, store.raw().getInt(KEY_APPEARANCE, -1));
        assertEquals(24, store.getConfigForPackage(pkg).seekStepSec);
    }

    @Test public void layoutSaveDoesNotWakeDormantPlayback() {
        PrefsStore store = new PrefsStore(RuntimeEnvironment.getApplication());
        store.raw().edit().putBoolean(appKey(pkg, SUFFIX_OVERRIDE), false)
                .putBoolean(appKey(pkg, SUFFIX_FALLBACK_PIP), true).commit();
        PipLayout old = store.getConfigForPackage(pkg).layout;
        store.saveLayout(pkg,old,old.with(PipLayout.X, 42, true));
        assertEquals(42,store.getConfigForPackage(pkg).layout.get(PipLayout.X));
        assertFalse(store.getConfigForPackage(pkg).fallbackNativePip);
    }
}