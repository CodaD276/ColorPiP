package com.local.colorpip.ui;

import android.graphics.Outline;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import com.local.colorpip.R;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static com.local.colorpip.ui.StudioCheck.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StudioIntegrationCheck {
    @Test public void motionChoiceIsLocalAndPanelCanClip() throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = controller.get();
            insets(h);
            Map<String, ?> before = h.prefsStore.raw().getAll();
            h.switchPage(2);
            settle(h);
            h.showMotion();
            snapSheet(h, "motion-mode");
            StudioSheet sheet = (StudioSheet) dialog();
            View panel = field(sheet, "panel");
            Outline outline = new Outline();
            panel.getOutlineProvider().getOutline(panel, outline);
            assertFalse(outline.isEmpty());
            assertTrue(outline.canClip());
            assertTrue(FacetDrawable.isLoop(h));
            TextView tap = named(panel, h.getString(R.string.rc6_tap) + "\n" + h.getString(R.string.rc6_tap_note));
            assertTrue(tap.performClick());
            assertFalse(FacetDrawable.isLoop(h));
            assertEquals(before, h.prefsStore.raw().getAll());
            assertNull(field(h, "inventory"));
            h.showMotion();
            settle(h);
            TextView loop = named(dialog().getWindow().getDecorView(), h.getString(R.string.rc6_loop) + "\n" + h.getString(R.string.rc6_loop_note));
            assertTrue(loop.performClick());
            assertTrue(FacetDrawable.isLoop(h));
        }
    }

    @Test public void homeAndSettingsSkipInventoryAndPickerSharesIt() throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = controller.get();
            insets(h);
            assertNull(field(h, "inventory"));
            h.switchPage(2);
            settle(h);
            assertNull(field(h, "inventory"));
            List<List<AppEntry>> replies = new ArrayList<>();
            h.editorApps(replies::add);
            Object inventory = field(h, "inventory");
            assertNotNull(inventory);
            h.switchPage(1);
            assertSame(inventory, field(h, "inventory"));
            for (int i = 0; i < 200 && replies.isEmpty(); ++i) {
                Thread.sleep(10);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(1, replies.size());
            assertTrue(replies.get(0).stream().anyMatch(e -> h.getPackageName().equals(e.packageName)));
            h.editorApps(replies::add);
            assertEquals(2, replies.size());
            assertEquals(replies.get(0), replies.get(1));
            assertNotSame(replies.get(0), replies.get(1));
        }
    }
}
