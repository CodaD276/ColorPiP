package com.local.colorpip.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;
import com.local.colorpip.core.PipLayout;
import com.local.colorpip.core.PrefsStore;
import java.time.Duration;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static com.local.colorpip.core.PipConstants.*;
import static com.local.colorpip.ui.StudioCheck.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
public class ScrubSettingsCheck {
    @Test public void fixedRateOnlyAppearsWhenApplicableAndDrivesPreview() throws Exception {
        try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = c.get();
            insets(host);
            host.prefsStore.putInt(KEY_MENU_STYLE, MENU_STYLE_IOS);
            host.switchPage(2);
            settle(host);
            clickRow(host, "小窗控件与手势");
            View root = dialog().getWindow().getDecorView();
            View label = named(root, "每拖动 100 dp 跳转");
            assertFalse(label.isShown());
            named(root, "固定秒数").performClick();
            settle(host);
            assertTrue(label.isShown());
            SeekBar rate = find((View)label.getParent().getParent(), SeekBar.class);
            assertEquals(30, rate.getProgress() + 1);
            Bundle change = new Bundle();
            change.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 19);
            assertTrue(rate.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), change));
            assertEquals(20, host.prefsStore.getGlobalConfig().scrubSecondsPer100Dp);
            assertEquals(DEFAULT_SEEK_STEP_SEC, host.prefsStore.getGlobalConfig().seekStepSec);
            named(root, "按全片比例").performClick();
            assertFalse(label.isShown());
            named(root, "固定秒数").performClick();
            assertEquals(20, rate.getProgress() + 1);
            dialog().cancel();
            settle(host);
            host.switchPage(0);
            settle(host);
            PipEditor editor = field(host, "editor");
            PipCanvas canvas = field(editor, "preview");
            editor.setTrial(true);
            canvas.layout(0, 0, 1024, 720);
            canvas.draw(new Canvas(Bitmap.createBitmap(1024, 720, Bitmap.Config.ARGB_8888)));
            ControlLayout.Box box = ((ControlLayout)field(canvas, "controls")).get(PipLayout.TRACK);
            float zoom = field(canvas, "zoom");
            float x = (Float)field(canvas, "left") + (box.x + box.w * .5f) * zoom;
            float y = (Float)field(canvas, "top") + (box.y + box.h * .5f) * zoom;
            touch(canvas, 0, x, y);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 30));
            touch(canvas, 1, x + 50 * host.getResources().getDisplayMetrics().density, y);
            assertEquals(50f, (Float)field(canvas, "seconds"), .01f);
        }
    }

    @Test public void restoreLegacyFixedRateAndRejectInvalidInput() throws Exception {
        PrefsStore store = new PrefsStore(RuntimeEnvironment.getApplication());
        store.putInt(KEY_SCRUB_MODE, 0);
        JSONObject old = new JSONObject(store.exportToJsonString());
        old.getJSONObject("entries").remove(KEY_SCRUB_SEC_PER_100_DP);
        store.putInt(KEY_SCRUB_SEC_PER_100_DP, 17);
        String current = store.exportToJsonString();
        assertTrue(store.importBackup(old.toString()).saved());
        assertFalse(store.getGlobalConfig().proportionalScrub);
        assertEquals(30, store.getGlobalConfig().scrubSecondsPer100Dp);
        assertFalse(store.raw().contains(KEY_SCRUB_SEC_PER_100_DP));
        assertTrue(store.importBackup(current).saved());
        String pkg = "org.example.video";
        store.saveAppOverride(pkg, true, true, Map.of(SUFFIX_SEEK_STEP_SEC, 24));
        assertEquals(24, store.getConfigForPackage(pkg).seekStepSec);
        assertEquals(17, store.getConfigForPackage(pkg).scrubSecondsPer100Dp);
        for (Object invalid : new Object[]{0, 121, true}) {
            old.getJSONObject("entries").put(KEY_SCRUB_SEC_PER_100_DP, invalid);
            assertNull(store.previewImport(old.toString()));
        }
        assertEquals(17, store.getGlobalConfig().scrubSecondsPer100Dp);
        store.resetGlobalToDefaults();
        assertTrue(store.getGlobalConfig().proportionalScrub);
        assertEquals(30, store.getGlobalConfig().scrubSecondsPer100Dp);
    }
}
