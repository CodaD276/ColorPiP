package com.local.colorpip.ui;

import com.local.colorpip.core.PrefsStore;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** The app editor's blue selection surface. No involvement in SystemUI or PiP playback. */
public final class FacetDrawable extends Drawable implements
        SharedPreferences.OnSharedPreferenceChangeListener {
    private static final long EPOCH = SystemClock.uptimeMillis() - 1080L;
    private static final int LIGHT = 0x99ddff;
    private static final float STEP = .288675135f; // 1 / (2 * sqrt(3))
    private final MotionData data;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mask = new Path();
    private final MotionVisibility visibility = new MotionVisibility(this::invalidateSelf);
    private final int baseColor, radius, threshold;
    private boolean loop;
    private long pulse = -1L;
    private int duration, alpha = 255;
    private float[] vertices;
    private int[] offsets, colors;
    private boolean pending;
    private final Runnable tick = () -> {
        pending = false;
        invalidateSelf();
    };

    private static SharedPreferences preferences(Context context) {
        return PrefsStore.motion(context);
    }

    public static void setMode(Context context, boolean loop) {
        preferences(context).edit().putBoolean(PrefsStore.LOOP_KEY, loop).apply();
    }

    public static boolean isLoop(Context context) {
        return preferences(context).getBoolean(PrefsStore.LOOP_KEY, true);
    }

    public static void apply(View target, ThemePalette palette, int radiusDp) {
        int color = palette.dark ? 0xb1006eb7 : 0xdd0043a3;
        int radius = palette.dp(radiusDp);
        Drawable old = target.getBackground();
        if (old instanceof FacetDrawable) {
            FacetDrawable plate = (FacetDrawable) old;
            if (plate.baseColor == color && plate.radius == radius) return;
        }
        target.setBackground(new FacetDrawable(target.getContext(), color, radius, palette.dp(140)));
    }

    public static void pulse(View target) {
        Drawable background = target.getBackground();
        if (!(background instanceof FacetDrawable)) return;
        FacetDrawable plate = (FacetDrawable) background;
        if (plate.loop || !ValueAnimator.areAnimatorsEnabled()) return;
        plate.pulse = SystemClock.uptimeMillis();
        plate.invalidateSelf();
    }

    private FacetDrawable(Context context, int color, int radius, int threshold) {
        this.radius = radius;
        this.threshold = threshold;
        baseColor = color;
        data = MotionData.get(context);
        SharedPreferences prefs = preferences(context);
        loop = prefs.getBoolean(PrefsStore.LOOP_KEY, true);
        // SharedPreferences stores listeners weakly. No activity or view is retained here.
        prefs.registerOnSharedPreferenceChangeListener(this);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        loop = prefs.getBoolean(PrefsStore.LOOP_KEY, true);
        pulse = -1L;
        stopTick();
        invalidateSelf();
    }

    @Override protected void onBoundsChange(Rect b) {
        mask.rewind();
        if (b.isEmpty()) return;
        float r = Math.min(radius, Math.min(b.width(), b.height()) * .5f);
        mask.addRoundRect(b.left, b.top, b.right, b.bottom, r, r, Path.Direction.CW);
        duration = b.width() > threshold ? 4400 : 3650;
        float step = STEP * b.height(), height = b.height() * .5f;
        int columns = (int) Math.ceil(b.width() / step) + 1;
        vertices = new float[columns * 12];
        colors = new int[columns * 6];
        offsets = new int[columns * 2];
        // Pair both rows at one x. Their tips alternate, so no label mask is needed.
        for (int i = 0; i < columns; ++i) {
            float x = b.left + i * step;
            for (int row = 0; row < 2; ++row) {
                int face = 2 * i + row;
                boolean up = ((i + row) & 1) == 0;
                float y = b.top + row * height;
                int p = 6 * face;
                vertices[p] = x - step;
                vertices[p + 1] = up ? y + height : y;
                vertices[p + 2] = x;
                vertices[p + 3] = up ? y : y + height;
                vertices[p + 4] = x + step;
                vertices[p + 5] = vertices[p + 1];
                float scale = b.width() < threshold ? .84f : 1f;
                offsets[face] = Math.round(512f * (i * step * scale / b.width() + (up ? -.056f : .056f)));
            }
        }
    }

    private void shade(float t) {
        float u = Math.min(1f, Math.min(t, 1f - t) * 4f);
        float power = u * u * (3f - 2f * u) * .8f;
        float scale = getBounds().width() < threshold ? .84f : 1f;
        int center = Math.round(512f * (-.46f + 1.92f * t) * scale);
        for (int i = 0; i < offsets.length; ++i) {
            boolean up = (((i >> 1) + i) & 1) == 0;
            float light = power * data.reflection(offsets[i] - center);
            int a = Math.round(up ? .085f * 255f + .218f * light : .092f * light);
            int v = 3 * i;
            colors[v] = colors[v + 1] = colors[v + 2] = a << 24 | LIGHT;
        }
    }

    @Override public void draw(Canvas canvas) {
        if (getBounds().isEmpty() || alpha == 0) return;
        long now = SystemClock.uptimeMillis();
        long elapsed = loop ? (now - EPOCH) % 5000L : pulse < 0 ? duration : now - pulse;
        boolean enabled = ValueAnimator.areAnimatorsEnabled();
        if (!enabled || elapsed >= duration) pulse = -1L;
        shade(enabled ? Math.min(1f, elapsed / (float) duration) : loop ? .5f : 0f);

        int saved = canvas.save();
        canvas.clipPath(mask);
        paint.setColor(baseColor);
        paint.setAlpha(Color.alpha(baseColor) * alpha / 255);
        canvas.drawRect(getBounds(), paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(alpha);
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.length, vertices, 0,
                null, 0, colors, 0, null, 0, 0, paint);
        canvas.restoreToCount(saved);

        if (!enabled || (!loop && pulse < 0) || pending || !isVisible()) return;
        Callback callback = getCallback();
        if (!(callback instanceof View)) return;
        View owner = (View) callback;
        if (elapsed < duration) {
            visibility.schedule(owner);
        } else if (visibility.canRun(owner)) {
            // Do not tick through the quiet part of the five-second loop.
            pending = true;
            scheduleSelf(tick, now + 5000L - elapsed);
        }
    }

    private void stopTick() {
        visibility.clear();
        if (pending) unscheduleSelf(tick);
        pending = false;
    }

    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (!visible) {
            stopTick();
            pulse = -1L;
        }
        return changed;
    }

    @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(), radius); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
}
