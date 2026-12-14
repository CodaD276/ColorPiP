package com.local.colorpip.xposed;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;

import de.robv.android.xposed.XposedHelpers;

/** Fade the pinned task, including its menu, in one transaction per frame. */
final class PipSoftExit extends AnimatorListenerAdapter {
    private final SurfaceControl task;
    private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
    private final SurfaceControl.Transaction frame = new SurfaceControl.Transaction();
    private SurfaceControl focus;
    private Runnable finish;
    int blurRadius;
    boolean failed;
    private boolean ended;

    PipSoftExit(Context context, SurfaceControl task, Rect bounds) {
        this.task = task;
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        try {
            WindowManager wm = context.getSystemService(WindowManager.class);
            if (wm == null || !wm.isCrossWindowBlurEnabled()) return;
            int w = bounds.width(), h = bounds.height();
            SurfaceControl.Builder builder = new SurfaceControl.Builder()
                    .setName("ColorPiP soft close").setParent(task);
            // A surface with no buffer blurs the composited pixels below it. It inherits
            // the task's rounded crop and never reads the player's video buffer.
            XposedHelpers.callMethod(builder, "setEffectLayer");
            focus = builder.build();
            frame.setLayer(focus, Integer.MAX_VALUE).setCrop(focus, new Rect(0, 0, w, h))
                    .setVisibility(focus, true);
            blurRadius = Math.round(Math.min(18f * context.getResources().getDisplayMetrics().density,
                    Math.min(w, h) * .13f));
        } catch (Throwable unavailable) {
            Log.d("ColorPiPClose", "Using opacity only", unavailable);
        }
    }

    private static float smooth(float t) {
        float x = Math.max(0f, Math.min(1f, t));
        return x * x * (3f - 2f * x);
    }

    static float opacity(float t) { return 1f - smooth((t - .04f) / .96f); }
    static float softness(float t) { return smooth(t / .72f); }

    // SurfaceFlinger attenuates a child blur with the task's alpha. Compensate
    // while details are still visible, then let the desktop resolve in the tail.
    static int radius(int peak, float t) {
        return Math.round(peak * Math.min(3f, softness(t) / Math.max(1f / 3f, opacity(t))));
    }

    void start(Runnable finish) {
        this.finish = finish;
        animator.setDuration(280);
        animator.setInterpolator(new LinearInterpolator());
        animator.addListener(this);
        animator.addUpdateListener(a -> draw(a.getAnimatedFraction()));
        try {
            animator.start();
        } catch (RuntimeException unavailable) {
            failed = true;
            onAnimationEnd(animator);
        }
    }

    private void draw(float t) {
        if (ended || failed) return;
        if (!task.isValid()) {
            failed = true;
            return;
        }
        if (focus != null && blurRadius > 0) {
            try {
                XposedHelpers.callMethod(frame, "setBackgroundBlurRadius", focus,
                        radius(blurRadius, t));
            } catch (Throwable unsupported) {
                blurRadius = 0;
                Log.d("ColorPiPClose", "Using opacity only", unsupported);
            }
        }
        try {
            frame.setAlpha(task, opacity(t)).apply();
        } catch (RuntimeException detached) {
            // An invalidated Surface must not escape the Shell animation callback.
            failed = true;
        }
    }

    void cancel() {
        finish = null;
        animator.cancel();
    }

    void restore() {
        if (!task.isValid()) return;
        try (SurfaceControl.Transaction reset = new SurfaceControl.Transaction()) {
            reset.setAlpha(task, 1f).apply();
        } catch (RuntimeException detached) {
            Log.d("ColorPiPClose", "Surface already detached", detached);
        }
    }

    @Override public void onAnimationEnd(Animator animation) {
        if (ended) return;
        ended = true;
        try {
            if (focus != null) frame.reparent(focus, null).apply();
        } catch (RuntimeException detached) {
            Log.d("ColorPiPClose", "Blur layer already detached", detached);
        } finally {
            if (focus != null) focus.release();
            frame.close();
            if (finish != null) finish.run();
            else restore();
        }
    }
}
