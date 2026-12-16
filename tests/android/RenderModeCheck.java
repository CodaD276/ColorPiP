package com.local.colorpip.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import com.local.colorpip.R;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.core.PipLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.local.colorpip.core.PipConstants.*;
import static com.local.colorpip.ui.StudioCheck.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
public class RenderModeCheck {
    @Test public void staticMaterialKeepsLayoutAndRestoresSettings() throws Exception {
        try (var c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = c.get();
            insets(host);
            var store = host.prefsStore;
            store.putInt(KEY_MENU_STYLE, MENU_STYLE_IOS);
            store.putBoolean(KEY_VIDEO_REFRACTION, true);
            store.putInt(KEY_IOS_RENDER_MODE, IOS_RENDER_VISUAL);
            host.switchPage(2);
            settle(host);
            clickRow(host, host.getString(R.string.menu_gestures));
            View root = dialog().getWindow().getDecorView();
            View refraction = named(root, host.getString(R.string.refraction));
            View blur = named(root, host.getString(PipGlassProfile.Control.BACKDROP_BLUR.label));
            assertTrue(blur.isShown());
            assertTrue(refraction.isShown());
            named(root, host.getString(R.string.prefer_speed)).performClick();
            settle(host);
            assertFalse(blur.isShown());
            assertFalse(refraction.isShown());
            assertTrue(named(root, host.getString(R.string.static_material_note)).isShown());
            var perf = store.getGlobalConfig();
            assertTrue(perf.videoRefraction);
            assertFalse(perf.menuOpticsEnabled());
            named(root, host.getString(R.string.prefer_quality)).performClick();
            assertTrue(blur.isShown());
            assertTrue(refraction.isShown());
            assertTrue(store.getGlobalConfig().menuOpticsEnabled());
            assertEquals(perf.glassProfile, store.getGlobalConfig().glassProfile);
            dialog().cancel();
            settle(host);
            host.switchPage(0);
            settle(host);
            PipEditor editor = field(host, "editor");
            PipCanvas preview = field(editor, "preview");
            Canvas canvas = new Canvas(Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888));
            int previous = 0;
            for (int mode : new int[]{IOS_RENDER_VISUAL, IOS_RENDER_PERFORMANCE, IOS_RENDER_VISUAL}) {
                store.putInt(KEY_IOS_RENDER_MODE, mode);
                editor.open(null, host.getString(R.string.global));
                preview.layout(0, 0, 900, 600);
                boolean live = mode == IOS_RENDER_VISUAL;
                assertEquals(live ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE, preview.getLayerType());
                for (boolean trying : new boolean[]{false, true}) {
                    editor.setTrial(trying);
                    preview.draw(canvas);
                    assertEquals(live, field(preview, "backdrop") != null);
                    Object[] shaders = field(preview, "shaders");
                    IosLiquidGlassDrawable[] glass = field(preview, "glass");
                    for (int i = PipLayout.CLOSE; i <= PipLayout.TRACK; i++) {
                        assertEquals(live, shaders[i] != null);
                        assertNotNull(glass[i]);
                        if (!live) assertFalse(glass[i].supportsBackdrop());
                    }
                    int play = ((ControlLayout)field(preview, "controls")).get(PipLayout.PLAY).w;
                    if (previous > 0) assertEquals(previous, play);
                    previous = play;
                }
            }
        }
    }
}
