package com.local.colorpip.ui;

import android.graphics.Rect;
import android.view.Choreographer;
import android.view.View;
import java.util.ArrayList;
import android.view.ViewTreeObserver;

/** Wake a clipped or covered indicator on the next relevant event, without polling. */
final class MotionVisibility implements ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnWindowFocusChangeListener {
    // One UI-thread callback for every visible plate and ring. Registrations
    // are consumed at the next frame. Only a visible draw can renew one.
    private static final ArrayList<MotionVisibility> next = new ArrayList<>();
    private static final Choreographer.FrameCallback frame = time -> {
        while (!next.isEmpty()) next.remove(next.size() - 1).redraw.run();
    };

    void schedule(View owner) {
        if (next.contains(this) || !canRun(owner)) return;
        if (next.isEmpty()) Choreographer.getInstance().postFrameCallbackDelayed(frame, 26L);
        next.add(this);
    }

    private final Rect visible = new Rect();
    private final Runnable redraw;
    private ViewTreeObserver waiting;

    MotionVisibility(Runnable redraw) { this.redraw = redraw; }

    boolean canRun(View owner) {
        if (!owner.isAttachedToWindow() || !owner.isShown()
                || owner.getWindowVisibility() != View.VISIBLE) return false;
        boolean focus = owner.hasWindowFocus();
        if (focus && owner.getLocalVisibleRect(visible)) {
            clear();
            return true;
        }
        ViewTreeObserver tree = owner.getViewTreeObserver();
        if (waiting != tree) {
            clear();
            waiting = tree;
            if (focus) tree.addOnScrollChangedListener(this);
            else tree.addOnWindowFocusChangeListener(this);
        }
        return false;
    }

    void clear() {
        if (next.remove(this) && next.isEmpty()) Choreographer.getInstance().removeFrameCallback(frame);
        if (waiting != null && waiting.isAlive()) {
            waiting.removeOnWindowFocusChangeListener(this);
            waiting.removeOnScrollChangedListener(this);
        }
        waiting = null;
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        if (focused) resume();
    }
    @Override public void onScrollChanged() { resume(); }

    private void resume() {
        clear();
        redraw.run();
    }
}
