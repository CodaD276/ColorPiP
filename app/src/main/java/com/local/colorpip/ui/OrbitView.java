package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** The home badge, settings tile and diagnostics share a single absolute clock. */
public final class OrbitView extends View {
    private static final float[] IDLE_START = {0, 104, 139, 251};
    private static final float[] IDLE_SWEEP = {80, 11, 88, 85};
    private final MotionData data;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private final MotionVisibility visibility = new MotionVisibility(this::invalidate);
    private final float[] angles = new float[4];
    private float unit;
    private float rim;
    private boolean active;

    public OrbitView(Context context) {
        super(context);
        data = MotionData.get(context);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setColor(ThemePalette.of(context).dark ? 0xff93cbed : 0xff366389);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setActive(boolean enabled) {
        if (active != enabled) {
            active = enabled;
            if (!enabled) visibility.clear();
            invalidate();
        }
    }

    public void setColor(int color) {
        pen.setColor(color);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        unit = Math.min(w, h) * .01f;
        float r = unit * 42f;
        track.set(w * .5f - r, h * .5f - r, w * .5f + r, h * .5f + r);
        rim = Math.min(w, h) <= getResources().getDisplayMetrics().density * 23f ? 12.25f : 13.6f;
    }

    @Override public void onVisibilityAggregated(boolean shown) {
        super.onVisibilityAggregated(shown);
        if (shown) invalidate();
        else visibility.clear();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) invalidate();
        else visibility.clear();
    }

    @Override protected void onDraw(Canvas c) {
        boolean moving = active && ValueAnimator.areAnimatorsEnabled();
        if (moving) data.sampleOrbit(SystemClock.uptimeMillis(), angles);

        pen.setAlpha(41);
        pen.setStrokeWidth(unit * 15f);
        c.drawOval(track, pen);
        for (int layer = 0; layer < 2; ++layer) {
            pen.setAlpha(layer == 0 ? 107 : 224);
            pen.setStrokeWidth(unit * (layer == 0 ? rim : 10.5f));
            if (!active) {
                c.drawArc(track, -90f, 125f, false, pen);
                c.drawArc(track, 59f, 125f, false, pen);
            } else if (!moving) {
                for (int i = 0; i < 4; ++i) {
                    c.drawArc(track, IDLE_START[i] - 90f, IDLE_SWEEP[i], false, pen);
                }
            } else {
                for (int i = 0; i < 4; ++i) {
                    float next = i < 3 ? angles[i + 1] : angles[0] + 360f;
                    c.drawArc(track, angles[i] - 78f, next - angles[i] - 24f, false, pen);
                }
            }
        }
        if (moving) visibility.schedule(this);
    }
}
