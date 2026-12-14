package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** The pill follows the host's confirmed selection. Each link handles its own clicks. */
final class DockBar extends LinearLayout {
    private final View pill;
    private int selected;
    private ValueAnimator spring;

    DockBar(Context context, View pill) {
        super(context);
        this.pill = pill;
    }

    void select(int index, boolean animate) {
        selected = index;
        if (spring != null) spring.cancel();
        View link = getChildAt(index);
        float to = getLeft() + (link.getLeft() + link.getRight() - pill.getWidth()) * .5f;
        if (!animate) {
            pill.setX(to);
            return;
        }
        int right = ((View) pill.getParent()).getWidth() - pill.getWidth();
        spring = PanelHandle.spring(pill.getX(), to, 0,
                x -> pill.setX(Math.max(0, Math.min(right, x))), null);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed) select(selected, false);
    }

    @Override protected void onDetachedFromWindow() {
        if (spring != null) spring.cancel();
        super.onDetachedFromWindow();
    }
}
