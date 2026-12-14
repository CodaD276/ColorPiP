package com.local.colorpip.ui;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.MotionEvent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewConfiguration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import com.local.colorpip.core.*;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static com.local.colorpip.core.PipConstants.*;
import static com.local.colorpip.core.PrefsStore.ImportResult.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
public final class ProfileUiCheck {
    private static final String PKG = "org.example.player";
    private Context context;
    private PrefsStore store;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        store = new PrefsStore(context);
    }

    @Test public void dormantGroupsAndRestore() throws Exception {
        Map<String, Object> controls = Map.of(SUFFIX_SEEK_STEP_SEC, 24, SUFFIX_FALLBACK_PIP, true,
                SUFFIX_DANMAKU_SCALE_PCT, 256);
        assertTrue(store.saveAppOverride(PKG, true, true, controls).saved());
        assertFalse(store.getConfigForPackage(PKG).hasLayoutOverride);
        assertTrue(store.saveAppOverride(PKG, false, true, Map.of()).saved());
        assertFalse(store.getConfigForPackage(PKG).fallbackNativePip);
        assertEquals(24, store.getSavedConfig(PKG).seekStepSec);
        PipLayout original = store.getSavedConfig(PKG).layout;
        assertTrue(store.saveLayout(PKG, original, original.with(PipLayout.X, 13, true)).saved());
        PipConfig layoutOnly = store.getConfigForPackage(PKG);
        assertTrue(layoutOnly.hasLayoutOverride);
        assertFalse(layoutOnly.hasPlaybackOverride);
        assertEquals(DEFAULT_SEEK_STEP_SEC, layoutOnly.seekStepSec);
        assertEquals(13, layoutOnly.layout.get(PipLayout.X));
        String json = store.exportToJsonString();
        assertTrue(store.clearAppOverride(PKG).saved());
        assertFalse(store.hasSavedProfile(PKG));
        assertTrue(store.importBackup(json).saved());
        assertFalse(store.getConfigForPackage(PKG).hasPlaybackOverride);
        assertTrue(store.saveAppOverride(PKG, true, true, Map.of()).saved());
        PipConfig active = store.getConfigForPackage(PKG);
        assertEquals(24, active.seekStepSec);
        assertEquals(256, active.danmakuScalePct);
        assertEquals(13, active.layout.get(PipLayout.X));
        assertTrue(active.fallbackNativePip);
        assertFalse(store.getConfigForPackage(PKG + ".other").fallbackNativePip);
    }

    @Test public void partialPreviewAndAtomicRestore() throws Exception {
        String original = store.exportToJsonString();
        store.saveAppOverride(PKG, true, true, Map.of(SUFFIX_SEEK_STEP_SEC, 24));
        Map<String, ?> before = store.raw().getAll();
        String patch = "{\"entries\":{\"appearance_mode\":2}}";
        PrefsStore.ImportPreview partial = store.previewImport(patch);
        assertFalse(partial.complete);
        assertEquals(1, partial.supplied);
        assertEquals(0, partial.removed);
        assertEquals(before, store.raw().getAll());
        assertTrue(store.restore(partial).saved());
        assertEquals(24, store.getConfigForPackage(PKG).seekStepSec);
        assertEquals(2, store.raw().getInt(KEY_APPEARANCE, -1));
        assertEquals(before.get(KEY_MENU_APPEARANCE), store.raw().getAll().get(KEY_MENU_APPEARANCE));
        assertEquals(CHANGED, store.restore(partial));
        PrefsStore.ImportPreview full = store.previewImport(original);
        assertTrue(full.complete);
        assertTrue(full.removed > 0);
        assertTrue(store.restore(full).saved());
        assertFalse(store.hasSavedProfile(PKG));
        assertFalse(new PrefsStore(context).hasSavedProfile(PKG));
        JSONObject invalid = new JSONObject(original);
        invalid.getJSONObject("entries").put(appKey(PKG, SUFFIX_DANMAKU_SCALE_PCT), 261);
        assertEquals(INVALID, store.importBackup(invalid.toString()));
        assertEquals(INVALID, store.importBackup("{\"entries\":{\"appearance_mode\":1,\"appearance_mode\":2}}"));
    }

    @Test public void writeFailureRestoresMemoryAndKeepsDraft() {
        // Android can update the in-memory map before commit reports a disk error.
        SharedPreferences delegate = store.raw();
        int[] failures = {1};
        SharedPreferences wrapped = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class}, (obj, method, a) -> {
                    Object result = method.invoke(delegate, a);
                    if (!"edit".equals(method.getName())) return result;
                    return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                            new Class<?>[]{SharedPreferences.Editor.class}, (self, call, args) -> {
                                Object value = call.invoke(result, args);
                                if ("commit".equals(call.getName()) && failures[0]-- > 0) return false;
                                return value == result ? self : value;
                            });
                });
        PrefsStore failing = new PrefsStore(new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String key, int mode) { return wrapped; }
        });
        Map<String, ?> before = new HashMap<>(delegate.getAll());
        PipLayout original = failing.getGlobalConfig().layout;
        PipLayout draft = original.with(PipLayout.X, 22, false);
        assertEquals(WRITE_FAILED, failing.saveLayout(null, original, draft));
        assertEquals(before, delegate.getAll());
        assertEquals(22, draft.get(PipLayout.X));
        failures[0] = 2;
        assertEquals(RESTORE_FAILED, failing.saveAppOverride(PKG, true, true, Map.of(SUFFIX_SEEK_STEP_SEC, 24)));
        assertEquals(before, delegate.getAll());
    }

    @Test public void statusAndPrivateLog() {
        Bundle b = new Bundle();
        assertEquals(SystemUiStatus.OFFLINE, SystemUiStatus.from(true, b));
        b.putBoolean("alive", true);
        assertEquals(SystemUiStatus.UNKNOWN, SystemUiStatus.from(true, b));
        b.putInt("version_code", MODULE_VERSION_CODE - 1);
        assertEquals(SystemUiStatus.VERSION_MISMATCH, SystemUiStatus.from(true, b));
        b.putString("version_name", MODULE_VERSION_NAME);
        assertEquals(SystemUiStatus.VERSION_MISMATCH, SystemUiStatus.from(true, b));
        b.putInt("version_code", MODULE_VERSION_CODE);
        b.putBoolean("prefs_readable", false);
        assertEquals(SystemUiStatus.UNREADABLE, SystemUiStatus.from(true, b));
        b.putBoolean("prefs_readable", true);
        b.putBoolean("shell_supported", false);
        assertEquals(SystemUiStatus.UNSUPPORTED, SystemUiStatus.from(true, b));
        b.putBoolean("shell_supported", true); b.putString("shell_runtime", "PiP2");
        assertEquals(SystemUiStatus.READY, SystemUiStatus.from(true, b));
        assertEquals(SystemUiStatus.OFFLINE, SystemUiStatus.from(false, b));
        b.remove("version_name");
        assertEquals(SystemUiStatus.UNKNOWN, SystemUiStatus.from(true, b));
        b.putString("version_name", "   ");
        assertEquals(SystemUiStatus.UNKNOWN, SystemUiStatus.from(true, b));
        b.putString("version_name", "1.10.0-rc.3");
        assertEquals(SystemUiStatus.VERSION_MISMATCH, SystemUiStatus.from(true, b));
        String log = PKG + " " + PKG + ".long " + BILI_PACKAGE + " " + PKG;
        DiagnosticsActivity.DiagnosticNames names = new DiagnosticsActivity.DiagnosticNames(true);
        assertEquals("app_1 app_2 app_3 app_1", names.mask(log));
        assertEquals("app_1", names.mask(PKG));
        assertEquals(log, new DiagnosticsActivity.DiagnosticNames(false).mask(log));
    }

    private static <T extends View> T find(View v, Class<T> kind) {
        if (kind.isInstance(v)) return kind.cast(v);
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i = 0; i < group.getChildCount(); i++) {
                T match = find(group.getChildAt(i), kind);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void oldPrivatePreferencesMigrateOnce() {
        SharedPreferences target = context.getSharedPreferences("target", 0);
        SharedPreferences old = context.getSharedPreferences("private", 0);
        old.edit().putBoolean(KEY_GLOBAL_ENABLED, true).putInt(appKey(PKG, SUFFIX_SEEK_STEP_SEC), 24)
                .putBoolean(appKey(PKG, SUFFIX_OVERRIDE), true).commit();
        Context split = new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String key, int mode) {
                return mode == 0 ? old : target;
            }
        };
        PrefsStore migrated = new PrefsStore(split);
        assertEquals(24, migrated.getConfigForPackage(PKG).seekStepSec);
        assertTrue(migrated.restore(migrated.previewImport(store.exportToJsonString())).saved());
        assertFalse(new PrefsStore(split).hasSavedProfile(PKG));
        assertEquals(24, old.getInt(appKey(PKG, SUFFIX_SEEK_STEP_SEC), 0));
    }

    @Test public void exactNotificationAndSyncFailure() {
        android.app.Application app = RuntimeEnvironment.getApplication();
        int count = Shadows.shadowOf(app).getBroadcastIntents().size();
        assertTrue(store.saveAppOverride(PKG, true, true, Map.of(SUFFIX_SEEK_STEP_SEC, 24)).saved());
        var signals = Shadows.shadowOf(app).getBroadcastIntents();
        assertEquals(count + 1, signals.size());
        assertEquals(appKey(PKG, ":app_override"), signals.get(count).getStringExtra(EXTRA_CHANGED_KEY));
        PrefsStore broken = new PrefsStore(new ContextWrapper(context) {
            @Override public Context getApplicationContext() { return this; }
            @Override public void sendBroadcast(android.content.Intent i) { throw new SecurityException(); }
            @Override public void sendBroadcast(android.content.Intent i, String p, Bundle b) { throw new SecurityException(); }
        });
        assertEquals(SYNC_FAILED, broken.putInt(KEY_MENU_TIMEOUT_MS, 4200));
        assertEquals(4200, broken.getGlobalConfig().menuTimeoutMs);
    }

    private static Object field(Object owner, String name) throws Exception {
        java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void motion(PipCanvas canvas, int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, x, y, 0);
        canvas.onTouchEvent(event);
        event.recycle();
    }

    @Test public void trialRequiresHoldAndUsesRelativeDelta() throws Exception {
        try (ActivityController<MainActivity> activity = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = activity.get();
            PipEditor ed = (PipEditor)field(main, "editor");
            PipCanvas canvas = (PipCanvas)field(ed, "preview");
            ed.setTrial(true);
            canvas.layout(0, 0, 1024, 720);
            canvas.draw(new Canvas(Bitmap.createBitmap(1024, 720, Bitmap.Config.ARGB_8888)));
            ControlLayout.Box box = ((ControlLayout)field(canvas, "controls")).get(PipLayout.TRACK);
            float zoom = (Float)field(canvas, "zoom");
            float x = (Float)field(canvas, "left") + (box.x + box.w * .5f) * zoom;
            float y = (Float)field(canvas, "top") + (box.y + box.h * .5f) * zoom;
            motion(canvas, 0, x, y);
            motion(canvas, 1, x, y);
            assertEquals(40f, (Float)field(canvas, "seconds"), .01f);
            motion(canvas, 0, x, y);
            assertEquals(PipLayout.TRACK, field(canvas, "target"));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 30));
            assertTrue((Boolean)field(canvas, "armed"));
            float delta = ViewConfiguration.get(main).getScaledTouchSlop() * 3 + 20;
            motion(canvas, 2, x + delta, y);
            motion(canvas, 1, x + delta, y);
            assertTrue((Float)field(canvas, "seconds") > 40f);
            assertFalse(ed.dirty());
            main.prefsStore.putBoolean(KEY_CUSTOM_MENU_SEEK, false);
            ed.reload();
            assertTrue(canvas.hidden(PipLayout.BACK));
            assertTrue(canvas.hidden(PipLayout.FORWARD));
        }
    }

    @Test public void appDraftSurvivesRotationAndSwitchAnnouncesState() throws Exception {
        try (ActivityController<MainActivity> activity = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = activity.get();
            Method open = MainActivity.class.getDeclaredMethod("openAppConfigSheet", AppEntry.class);
            open.setAccessible(true);
            open.invoke(main, new AppEntry(PKG, "播放器", true, false, true));
            IosSwitchView first = find(org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow()
                    .getDecorView(), IosSwitchView.class);
            assertNotNull(first);
            first.performClick();
            assertTrue(first.isChecked());
            assertFalse(store.hasAppOverride(PKG));
            activity.recreate();
            IosSwitchView next = find(org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow()
                    .getDecorView(), IosSwitchView.class);
            assertNotSame(first, next);
            AccessibilityNodeInfo info = next.createAccessibilityNodeInfo();
            assertTrue(info.isCheckable());
            assertTrue(info.isChecked());
            assertFalse(store.hasAppOverride(PKG));
        }
    }
}
