package com.local.colorpip.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MotionCheck {
    private final Context context = RuntimeEnvironment.getApplication();

    private static Bitmap draw(Drawable d, int w, int h) {
        Bitmap frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, w, h);
        Canvas canvas = new Canvas(frame);
        canvas.drawColor(Color.WHITE);
        d.draw(canvas);
        return frame;
    }

    @Test public void fullFacetsAndOneShot() {
        FacetDrawable.setMode(context, false);
        View a = new View(context), b = new View(context);
        ThemePalette palette = ThemePalette.of(context);
        FacetDrawable.apply(a, palette, 16);
        FacetDrawable.apply(b, palette, 16);
        Bitmap first = draw(a.getBackground(), 224, 174);
        // Opposite triangles alternate at the midline, including behind the label.
        int topLeft = first.getPixel(50, 45);
        int topRight = first.getPixel(100, 45);
        assertNotEquals(topLeft, topRight);
        assertEquals(topLeft, first.getPixel(100, 130));
        assertEquals(topRight, first.getPixel(50, 130));
        assertEquals(Color.WHITE, first.getPixel(0, 0));
        FacetDrawable.pulse(a);
        SystemClock.sleep(1825);
        Bitmap center = draw(a.getBackground(), 224, 174);
        assertFalse(first.sameAs(center));
        assertTrue(first.sameAs(draw(b.getBackground(), 224, 174)));
        SystemClock.sleep(2000);
        assertTrue(first.sameAs(draw(a.getBackground(), 224, 174)));
        FacetDrawable.setMode(context, true);
        assertTrue(FacetDrawable.isLoop(context));
        Bitmap loop = draw(a.getBackground(), 224, 174);
        FacetDrawable.pulse(b);
        assertTrue(loop.sameAs(draw(b.getBackground(), 224, 174)));
    }

    private static class Host extends View {
        int queued;
        boolean focus, attached;
        Host(Context context) {
            super(context);
            layout(0, 0, 224, 174);
        }
        @Override public boolean isShown() { return true; }
        @Override public boolean isAttachedToWindow() { return attached; }
        @Override public boolean hasWindowFocus() { return focus; }
        @Override public int getWindowVisibility() { return VISIBLE; }
        @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { queued++; }
        @Override public void unscheduleDrawable(Drawable who, Runnable what) { queued--; }
        @Override public void unscheduleDrawable(Drawable who) { queued = 0; }
    }

    private static int registrations(Object owner) throws Exception {
        MotionVisibility motion = StudioCheck.field(owner, "visibility");
        java.util.List<?> batch = StudioCheck.field(motion, "next");
        return java.util.Collections.frequency(batch, motion);
    }

    @Test public void hiddenAndReplacedSurfacesStopScheduling() throws Exception {
        FacetDrawable.setMode(context, true);
        Host host = new Host(context);
        FacetDrawable.apply(host, ThemePalette.of(context), 16);
        Drawable plate = host.getBackground();
        plate.setVisible(true, false);
        draw(plate, 224, 174);
        assertEquals(0, host.queued + registrations(plate));
        host.attached = true;
        draw(plate, 224, 174);
        assertEquals(0, host.queued + registrations(plate));
        host.focus = true;
        draw(plate, 224, 174);
        draw(plate, 224, 174);
        assertEquals(1, host.queued + registrations(plate));
        plate.setVisible(false, false);
        assertEquals(0, host.queued + registrations(plate));
        plate.setVisible(true, false);
        draw(plate, 224, 174);
        assertEquals(1, host.queued + registrations(plate));
        FacetDrawable.setMode(context, false);
        assertEquals(0, host.queued + registrations(plate));
        FacetDrawable.pulse(host);
        draw(plate, 224, 174);
        assertEquals(1, host.queued + registrations(plate));
        host.setBackground(null);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        assertEquals(0, host.queued + registrations(plate));
    }

    @Test public void singleBatchForAllVisibleDecorations() throws Exception {
        int[] draws = {0};
        MotionVisibility a = new MotionVisibility(() -> draws[0]++);
        MotionVisibility b = new MotionVisibility(() -> draws[0]++);
        Host owner = new Host(context);
        owner.attached = owner.focus = true;
        a.schedule(owner);
        b.schedule(owner);
        a.schedule(owner);
        java.util.List<?> queue = StudioCheck.field(a, "next");
        assertEquals(1, java.util.Collections.frequency(queue, a));
        assertEquals(1, java.util.Collections.frequency(queue, b));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        assertEquals(2, draws[0]);
        assertFalse(queue.contains(a));
        assertFalse(queue.contains(b));
        try (var c = org.robolectric.Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = c.get();
            StudioCheck.insets(h);
            PipEditor editor = StudioCheck.field(h, "editor");
            OrbitView ring = StudioCheck.field(editor, "orbit");
            c.windowFocusChanged(true);
            ring.setActive(true);
            Bitmap frame = Bitmap.createBitmap(ring.getWidth(), ring.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(frame);
            ring.draw(canvas);
            assertEquals(1, registrations(ring));
            ring.draw(canvas);
            assertEquals(1, registrations(ring));
            ring.setActive(false);
            assertEquals(0, registrations(ring));
            ring.draw(canvas);
            assertEquals(0, registrations(ring));
        }
    }

    @Test public void loopSeamAndOrbit() {
        MotionData m = MotionData.get(context);
        float[] a = new float[4], b = new float[4];
        m.sampleOrbit(0L, a);
        m.sampleOrbit(180_000L, b);
        assertArrayEquals(a, b, 0f);
        m.sampleOrbit(25_714L, b);
        for (int i = 0; i < 4; i++) assertEquals(1800f, b[i] - a[i], .1f);
        OrbitView ring = new OrbitView(context);
        ring.layout(0, 0, 138, 138);
        ring.setActive(true);
        Bitmap bm = Bitmap.createBitmap(138, 138, Bitmap.Config.ARGB_8888);
        ring.draw(new Canvas(bm));
        assertNotEquals(0, Color.alpha(bm.getPixel(69, 11)));
    }
}
