package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

/** Track in screen coordinates because the handle moves under the finger. */
final class PanelHandle extends FrameLayout {
    interface Drag {
        void start();
        void move(float dy);
        void release(float velocity, boolean cancelled);
    }
    interface Move { void set(float value); }

    private final Drag drag;
    private final int slop, maxSpeed;
    private float x, y;
    private boolean dragging;
    private VelocityTracker tracker;

    PanelHandle(Context context, Drag drag) {
        super(context);
        this.drag = drag;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        maxSpeed = Math.round(2200 * getResources().getDisplayMetrics().density);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            recycleTracker();
            x = event.getRawX();
            y = event.getRawY();
            tracker = VelocityTracker.obtain();
        }
        if (tracker == null) return true;
        boolean abort = action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN;
        float dy = event.getRawY() - y;
        boolean take = !dragging && action == MotionEvent.ACTION_MOVE && Math.abs(dy) > slop
                && Math.abs(dy) > Math.abs(event.getRawX() - x);
        MotionEvent screen = MotionEvent.obtain(event);
        screen.offsetLocation(event.getRawX() - event.getX(), event.getRawY() - event.getY());
        tracker.addMovement(screen);
        if (!dragging && (take || abort)) {
            screen.setLocation(event.getX(), event.getY());
            screen.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(screen);
        }
        screen.recycle();
        if (take) {
            dragging = true;
            requestDisallowInterceptTouchEvent(true);
            drag.start();
        }
        if (dragging) {
            if (!abort) drag.move(dy);
            if (abort || action == MotionEvent.ACTION_UP) {
                tracker.computeCurrentVelocity(1000, maxSpeed);
                drag.release(abort ? 0 : tracker.getYVelocity(), abort);
            }
        } else if (!abort) super.dispatchTouchEvent(event);
        if (abort || action == MotionEvent.ACTION_UP) recycleTracker();
        return true;
    }

    private void recycleTracker() {
        if (tracker != null) tracker.recycle();
        tracker = null;
        dragging = false;
    }

    @Override protected void onDetachedFromWindow() {
        recycleTracker();
        super.onDetachedFromWindow();
    }

    static float resist(float distance, float limit) {
        return distance * limit / (2 * limit + Math.abs(distance));
    }

    /** Damped spring, with initial velocity in pixels per second. */
    static ValueAnimator spring(float from, float to, float velocity, Move move, Runnable done) {
        if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(from - to) < .5f && Math.abs(velocity) < 1) {
            move.set(to);
            if (done != null) done.run();
            return null;
        }
        float delta = from - to;
        float momentum = (velocity + 17 * delta) / 14;
        ValueAnimator animator = ValueAnimator.ofFloat(0, 1);
        animator.setInterpolator(new LinearInterpolator());
        animator.setDuration(400);
        animator.addUpdateListener(a -> {
            float t = a.getAnimatedFraction() * .4f;
            if (a.getAnimatedFraction() >= 1f) {
                move.set(to);
                if (done != null) done.run();
            } else {
                move.set(to + (float) (Math.exp(-17 * t)
                        * (delta * Math.cos(14 * t) + momentum * Math.sin(14 * t))));
            }
        });
        animator.start();
        return animator;
    }
}