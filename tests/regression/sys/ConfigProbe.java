package com.local.colorpip.xposed;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.util.Rational;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import de.robv.android.xposed.XSharedPreferences;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ConfigProbe {
    private static class Record {
        final ComponentName mActivityComponent = new ComponentName("tv.danmaku.bili","tv.danmaku.bili.VideoPlayerActivity");
        final ActivityInfo info = new ActivityInfo();
        final Record mAtmService = this;
        boolean mSupportsPictureInPicture = true;
    }

    @org.junit.After public void reset() {
        XSharedPreferences.values = Map.of("seek_step_sec",15);
        XSharedPreferences.readable = false;
    }

    @Test public void deniedThenGrantedThenRevoked() throws Exception {
        Method reload = SystemUiPipHook.class.getDeclaredMethod("reloadConfig", boolean.class);
        Method read = SystemServerAspectHook.class.getDeclaredMethod("reloadPrefs", boolean.class);
        Method sync = SystemServerAspectHook.class.getDeclaredMethod("syncActivityRecordPipFlag", Object.class, boolean.class);
        for (Method m : new Method[]{reload,read,sync}) m.setAccessible(true);
        Record record = new Record();
        int original = record.info.flags = 0x20;
        int changes = record.info.configChanges = ActivityInfo.CONFIG_SCREEN_SIZE;
        XSharedPreferences.values = Map.of();
        for (boolean ok : new boolean[]{false,true,false,true}) {
            XSharedPreferences.readable = ok;
            assertEquals(ok, ((PipConfig)reload.invoke(null,true)).globalEnabled);
            assertEquals(ok, ((PipConfig)read.invoke(null,true)).globalEnabled);
            assertEquals(ok, sync.invoke(null,record,false));
            assertEquals(ok ? original | 0x400000 : original, record.info.flags);
            if (!ok) assertEquals(changes, record.info.configChanges);
        }
        XSharedPreferences.values = Map.of(PipConstants.KEY_GLOBAL_ENABLED,"invalid");
        assertFalse(((PipConfig)read.invoke(null,true)).globalEnabled);
        assertFalse((boolean)sync.invoke(null,record,false));
        assertEquals(original,record.info.flags);
        assertEquals(changes,record.info.configChanges);
    }

    @Test public void boundsNeedVerifiedSystemSupport() throws Exception {
        Field available = PipAspect.class.getDeclaredField("available");
        available.setAccessible(true);
        try {
            for (boolean connected : new boolean[]{false,true}) {
                available.setBoolean(null,connected);
                for (int n : new int[]{238,239,240,300,400,500,160}) {
                    for (Rational ratio : new Rational[]{new Rational(n,100),new Rational(100,n)}) {
                        for (boolean enabled : new boolean[]{false,true}) {
                            Rational actual = PipAspect.measured(ratio.getNumerator(),ratio.getDenominator(),enabled);
                            assertTrue(actual.floatValue() >= .25f && actual.floatValue() <= 4f);
                            if (connected && enabled && n <= 400) assertEquals(ratio,actual);
                            if (!connected || !enabled) assertTrue(actual.floatValue() >= .42f && actual.floatValue() <= 2.38f);
                        }
                    }
                }
            }
        } finally { available.setBoolean(null,false); }
    }

    @Test public void validationIsLimitedToTheRequestingVideoUid() {
        ActivityInfo info = new ActivityInfo();
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.uid = 10231;
        info.packageName = "com.example.calendar";
        info.flags = 0x400000;
        assertFalse(SystemServerAspectHook.eligible(info,10231));
        info.packageName = PipConstants.BILI_PACKAGE;
        assertFalse(SystemServerAspectHook.eligible(info,20314));
        assertTrue(SystemServerAspectHook.eligible(info,10231));
        info.flags = 0;
        assertFalse(SystemServerAspectHook.eligible(info,10231));
        info.flags = 0x400000;
        info.packageName = "com.example.otherplayer";
        info.applicationInfo.category = ApplicationInfo.CATEGORY_VIDEO;
        assertFalse(SystemServerAspectHook.eligible(info,10231));
        for (float standard : new float[]{16f/9,2.38f,2.39f,1f/2.39f})
            assertFalse(SystemServerAspectHook.matches(standard,standard));
        assertTrue(SystemServerAspectHook.matches(3f,3f));
        assertNull(PipAspect.rejected(new Rational(16,9)));
        assertEquals(new Rational(238,100), PipAspect.rejected(new Rational(3,1)));
        assertFalse(SystemServerAspectHook.matches(null,3f));
        assertFalse(SystemServerAspectHook.matches(3f,2.99f));
        assertFalse(SystemServerAspectHook.matches(Float.NaN,Float.NaN));
        assertFalse(SystemServerAspectHook.matches(4.01f,4.01f));
    }
}
