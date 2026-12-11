package com.local.colorpip.ui;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

public final class IosSwitchView extends View {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(IosSwitchView view, boolean isChecked);
    }

    private final ThemePalette palette;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final ArgbEvaluator colorEvaluator = new ArgbEvaluator();

    private boolean checked;
    private float progress;
    private ValueAnimator animator;
    private OnCheckedChangeListener listener;

    public IosSwitchView(Context context, ThemePalette palette) {
        super(context);
        this.palette = palette;
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        knobPaint.setColor(Color.WHITE);
        knobPaint.setShadowLayer(palette.dpF(2.5f), 0f, palette.dpF(1.2f), 0x33000000);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle();
            }
        });
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener listener) {
        this.listener = listener;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean checked, boolean animate) {
        if (this.checked == checked) {
            if (!animate) {
                progress = checked ? 1f : 0f;
                invalidate();
            }
            return;
        }
        this.checked = checked;
        if (animator != null) {
            animator.cancel();
        }
        if (animate) {
            final float start = progress;
            final float end = checked ? 1f : 0f;
            animator = ValueAnimator.ofFloat(start, end);
            animator.setDuration(200);
            animator.setInterpolator(new DecelerateInterpolator(1.5f));
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    progress = (Float) animation.getAnimatedValue();
                    invalidate();
                }
            });
            animator.start();
        } else {
            progress = checked ? 1f : 0f;
            invalidate();
        }
    }

    public void toggle() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        setChecked(!checked, true);
        if (listener != null) {
            listener.onCheckedChanged(this, checked);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(palette.dp(51), palette.dp(31));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float radius = h / 2f;

        int trackColor = (Integer) colorEvaluator.evaluate(
                progress, palette.switchTrackOff, palette.systemGreen);
        trackPaint.setColor(trackColor);
        trackRect.set(0f, 0f, w, h);
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        float margin = palette.dpF(2f);
        float knobRadius = (h - margin * 2f) / 2f;
        float minCx = margin + knobRadius;
        float maxCx = w - margin - knobRadius;
        float cx = minCx + (maxCx - minCx) * progress;
        float cy = h / 2f;
        canvas.drawCircle(cx, cy, knobRadius, knobPaint);
    }
}
