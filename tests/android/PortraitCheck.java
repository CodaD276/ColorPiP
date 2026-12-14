package com.local.colorpip.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class PortraitCheck {
    @Test public void allLocalScreensRequestPortraitAndSandboxRemainsPrivate() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        for (Class<?> screen : new Class<?>[]{MainActivity.class, DiagnosticsActivity.class, PipSandboxActivity.class}) {
            ActivityInfo info = app.getPackageManager().getActivityInfo(new ComponentName(app, screen), 0);
            assertEquals(screen.getName(), ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, info.screenOrientation);
            if (screen == PipSandboxActivity.class) assertFalse(info.exported);
        }
    }
}
