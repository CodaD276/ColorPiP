package com.local.colorpip.xposed;

import android.content.ComponentName;
import android.content.Intent;
import static com.local.colorpip.xposed.SystemServerAspectHook.Phase.*;
import static com.local.colorpip.xposed.SystemServerAspectHook.syncActivityRecordPipFlag;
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
        ComponentName mActivityComponent = new ComponentName("tv.danmaku.bili","tv.danmaku.bili.VideoPlayerActivity");
        String launchedFromPackage = PipConstants.SYSTEMUI_PACKAGE;
        Intent intent;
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
        for (Method m : new Method[]{reload,read}) m.setAccessible(true);
        Record record = new Record();
        int original = record.info.flags = 0x20;
        int changes = record.info.configChanges = ActivityInfo.CONFIG_SCREEN_SIZE;
        XSharedPreferences.values = Map.of();
        for (boolean ok : new boolean[]{false,true,false,true}) {
            XSharedPreferences.readable = ok;
            assertEquals(ok, ((PipConfig)reload.invoke(null,true)).globalEnabled);
            assertEquals(ok, ((PipConfig)read.invoke(null,true)).globalEnabled);
            assertEquals(ok, syncActivityRecordPipFlag(record,CHECK));
            assertEquals(ok ? original | 0x400000 : original, record.info.flags);
            if (!ok) assertEquals(changes, record.info.configChanges);
        }
        XSharedPreferences.values = Map.of(PipConstants.KEY_GLOBAL_ENABLED,"invalid");
        assertFalse(((PipConfig)read.invoke(null,true)).globalEnabled);
        assertFalse(syncActivityRecordPipFlag(record,CHECK));
        assertEquals(original,record.info.flags);
        assertEquals(changes,record.info.configChanges);
    }

    private void load(Map<String, Object> prefs) throws Exception {
        XSharedPreferences.readable = true;
        XSharedPreferences.values = prefs;
        Method read = SystemServerAspectHook.class.getDeclaredMethod("reloadPrefs", boolean.class);
        read.setAccessible(true);
        read.invoke(null, true);
    }

    @Test public void onlyPlaybackHostsGetPlaylistGrants() throws Exception {
        load(Map.of());
        String path = "com.bilibili.ship.theseus.playlist.";
        for (String pkg : new String[]{PipConstants.BILI_PACKAGE, PipConstants.BILI_IN_PACKAGE,
                PipConstants.BILI_HD_PACKAGE}) {
            Record record = new Record();
            for (String host : new String[]{path + "UnitedPlaylistActivity", path + "HDUnitedPlaylistActivity",
                    "com.bilibili.multitypeplayerV2.MultiTypeVideoContentActivity",
                    "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity"}) {
                record.mActivityComponent = new ComponentName(pkg, host);
                assertTrue(host, syncActivityRecordPipFlag(record, CREATE));
                assertEquals(0x400000, record.info.flags);
            }
            for (String list : new String[]{"tv.danmaku.bili.ui.main2.WatchLaterActivity",
                    "com.bilibili.ogv.misc.topicplaylist.FavoTopicPlaylistActivity",
                    "com.bilibili.music.podcast.MusicPodcastPlayListActivity",
                    "com.bilibili.playset.PlaySetEditorActivity", "other.UnitedPlaylistActivity", "VertexActivity"}) {
                record.mActivityComponent = new ComponentName(pkg, list);
                assertFalse(list, syncActivityRecordPipFlag(record, CHECK));
                assertEquals(0, record.info.flags);
            }
        }
        assertFalse(PipConstants.isPlayerActivity("other.app", path + "UnitedPlaylistActivity"));
    }

    @Test public void systemMediaCardReusesBiliTaskOnlyAtCreation() throws Exception {
        load(Map.of());
        String main = "tv.danmaku.bili.MainActivityV2";
        Record record = new Record();
        int newTask = Intent.FLAG_ACTIVITY_NEW_TASK;
        for (String pkg : new String[]{PipConstants.BILI_PACKAGE, PipConstants.BILI_IN_PACKAGE,
                PipConstants.BILI_HD_PACKAGE, "other.app"}) {
            record.mActivityComponent = new ComponentName(pkg, main);
            record.intent = Intent.makeMainActivity(record.mActivityComponent).setPackage(pkg).setFlags(newTask);
            assertFalse(syncActivityRecordPipFlag(record, CHECK));
            assertEquals(newTask, record.intent.getFlags());
            assertFalse(syncActivityRecordPipFlag(record, CREATE));
            assertEquals("other.app".equals(pkg) ? newTask : newTask | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                    record.intent.getFlags());
        }
        String pkg = PipConstants.BILI_PACKAGE;
        record.mActivityComponent = new ComponentName(pkg, main);
        Intent base = Intent.makeMainActivity(record.mActivityComponent).setPackage(pkg).setFlags(newTask);
        for (Intent different : new Intent[]{new Intent(base).setAction(Intent.ACTION_VIEW),
                new Intent(base).setData(android.net.Uri.parse("bilibili://video/1")),
                new Intent(base).putExtra("route", "episode"), new Intent(base).addCategory(Intent.CATEGORY_DEFAULT),
                new Intent(base).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), new Intent(base).setFlags(0)}) {
            int flags = different.getFlags();
            record.intent = different;
            assertFalse(syncActivityRecordPipFlag(record, CREATE));
            assertEquals(flags, different.getFlags());
        }
        record.intent = base;
        record.launchedFromPackage = "com.android.shell";
        assertFalse(syncActivityRecordPipFlag(record, CREATE));
        assertEquals(newTask, base.getFlags());
        record.launchedFromPackage = PipConstants.SYSTEMUI_PACKAGE;
        load(Map.of(PipConstants.KEY_GLOBAL_ENABLED, false));
        assertFalse(syncActivityRecordPipFlag(record, CREATE));
        assertEquals(newTask, base.getFlags());
        load(Map.of(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), true,
                PipConstants.appKey(pkg, PipConstants.SUFFIX_FALLBACK_PIP), false));
        assertFalse(syncActivityRecordPipFlag(record, CREATE));
        assertEquals(newTask, base.getFlags());
        record.mActivityComponent = new ComponentName(pkg,"com.bilibili.ship.theseus.playlist.UnitedPlaylistActivity");
        assertFalse(syncActivityRecordPipFlag(record, CREATE));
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
