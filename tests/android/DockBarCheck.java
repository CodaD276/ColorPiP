package com.local.colorpip.ui;

import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static android.view.MotionEvent.*;
import static com.local.colorpip.ui.StudioCheck.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DockBarCheck {
    private DockBar bar;
    private View pill;
    private long down;

    private void prepare(MainActivity host) throws Exception {
        insets(host);
        bar = field(host.studio, "bar");
        pill = field(host.studio, "selection");
    }

    private void send(int action, float slot) {
        long now = SystemClock.uptimeMillis();
        if (action == ACTION_DOWN) down = now;
        MotionEvent event = MotionEvent.obtain(down, now, action,
                (slot + .5f) * bar.getWidth() / 3, bar.getHeight() / 2f, 0);
        bar.dispatchTouchEvent(event);
        event.recycle();
    }

    private void hold(int slot) {
        send(ACTION_DOWN, slot);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(
                Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 25));
    }

    private void at(int slot) {
        View link = bar.getChildAt(slot);
        assertTrue(link.isSelected());
        assertEquals(bar.getLeft() + (link.getLeft() + link.getRight()) / 2f,
                pill.getX() + pill.getWidth() / 2f, 1f);
        assertEquals(1f, pill.getScaleY(), .001f);
    }

    @Test public void longPressDragKeepsPillAndPageInPlace() throws Exception {
        try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = c.get();
            prepare(h);
            at(0);
            float start = pill.getX();
            hold(0);
            at(0);
            for (float slot : new float[]{.25f, .75f, 1, 1.8f, 1.3f, .5f, 4, 2}) {
                send(ACTION_MOVE, slot);
                assertEquals(start, pill.getX(), .001f);
                assertEquals(0, h.studio.current());
                at(0);
                assertNull("the middle page never started scanning apps", field(h, "inventory"));
            }
            send(ACTION_UP, 2);
            settle(h);
            assertEquals(0, h.studio.current());
            at(0);
            assertNull(field(h, "inventory"));
            hold(0);
            send(ACTION_MOVE, -1);
            at(0);
            send(ACTION_CANCEL, -1);
            settle(h);
            assertEquals(0, h.studio.current());
            at(0);
        }
    }

    @Test public void ordinaryTapAccessibilityAndCancelledSaveStayInSync() throws Exception {
        try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = c.get();
            prepare(h);
            send(ACTION_DOWN, 2);
            send(ACTION_UP, 2);
            settle(h);
            at(2);
            assertTrue(bar.getChildAt(0).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            settle(h);
            at(0);
            send(ACTION_DOWN, 0);
            send(ACTION_MOVE, 1.1f);
            send(ACTION_UP, 1.1f);
            settle(h);
            at(0);
            PipEditor editor = field(h, "editor");
            editor.change(com.local.colorpip.core.PipLayout.RADIUS,
                    editor.draft.get(com.local.colorpip.core.PipLayout.RADIUS) + 1);
            assertTrue(editor.dirty());
            send(ACTION_DOWN, 2);
            send(ACTION_UP, 2);
            settle(h);
            at(0);
            assertEquals(0, h.studio.current());
            dialog().cancel();
            settle(h);
            assertTrue(editor.dirty());
            at(0);
        }
    }
}
