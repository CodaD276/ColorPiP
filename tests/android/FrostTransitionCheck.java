package com.local.colorpip.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static com.local.colorpip.ui.StudioCheck.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FrostTransitionCheck {
    @Test public void searchGlassFadesWithItsPageAndSamplesTheMovingSky() throws Exception {
        try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = c.get();
            insets(host);
            StudioChrome root = host.studio;
            root.show(1);
            settle(host);
            View[] pages = field(root, "pages");
            View apps = pages[1];
            ImageView sky = field(root, "sky");
            View dock = field(root, "dock");
            EditText entry = field(host, "searchInputView");
            View box = (View) entry.getParent();
            // Contrasting fixtures isolate the glass contribution from search text and tint.
            box.setBackground(null);
            entry.setHint(null);
            sky.setImageDrawable(new ColorDrawable(Color.BLUE));
            root.staticBackground(sky, new ColorDrawable(Color.RED), dock, 0);
            int[] at = new int[2], offset = new int[2];
            box.getLocationInWindow(at);
            root.getLocationInWindow(offset);
            int left = at[0] - offset[0];
            int x = left + box.getWidth() / 2, y = at[1] - offset[1] + box.getHeight() / 2;
            Bitmap frame = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(frame);
            for (float alpha : new float[]{1, .75f, .5f, .25f, 0}) {
                apps.setAlpha(alpha);
                root.draw(canvas);
                assertEquals(255 * alpha, Color.red(frame.getPixel(x, y)), 2);
                assertEquals(255 * (1 - alpha), Color.blue(frame.getPixel(x, y)), 2);
            }
            apps.setAlpha(1);
            root.staticBackground(sky, new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{Color.BLACK, Color.RED}), dock, 0);
            root.draw(canvas);
            int before = Color.red(frame.getPixel(x, y));
            assertTrue(before > 30);
            apps.setTranslationX(box.getWidth() / 5f);
            root.draw(canvas);
            assertEquals("the search clip moved", Color.BLUE, frame.getPixel(left + box.getWidth() / 10, y));
            assertEquals("the glass texture did not move with the clip", before, Color.red(frame.getPixel(x, y)), 2);
            sky.setTranslationX(sky.getTranslationX() - sky.getWidth() / 10f);
            root.draw(canvas);
            assertEquals("the glass texture follows the sky", before + 25.5f, Color.red(frame.getPixel(x, y)), 2);
        }
    }

    @Test public void interruptedReturnUsesCurrentOpacityAndLeavesOnlyOnePage() throws Exception {
        try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = c.get();
            insets(host);
            StudioChrome root = host.studio;
            View[] pages = field(root, "pages");
            root.show(1);
            settle(host);
            root.show(0);
            pages[1].setAlpha(.4f);
            root.show(1);
            assertEquals(.4f, pages[1].getAlpha(), .001f);
            root.show(2);
            root.show(1);
            root.show(0);
            settle(host);
            assertEquals(0, root.current());
            assertEquals(View.VISIBLE, pages[0].getVisibility());
            assertEquals(1, pages[0].getAlpha(), .001f);
            assertEquals(0, pages[0].getTranslationX(), .001f);
            assertEquals(View.INVISIBLE, pages[1].getVisibility());
            assertEquals(View.INVISIBLE, pages[2].getVisibility());
            recordBlur(root, "settled");
        }
    }
}
