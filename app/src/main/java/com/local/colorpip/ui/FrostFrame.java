package com.local.colorpip.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.util.ArrayMap;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Reuse a hardware display list for the backdrop. Foreground views never enter the blur. */
class FrostFrame extends FrameLayout {
    private final RenderNode source = new RenderNode("ColorPiP backdrop");
    private final RenderNode frost = new RenderNode("ColorPiP blur");
    private final Path mask = new Path();
    private final Rect visible = new Rect();
    private final int[] origin = new int[2], position = new int[2];
    private final ArrayMap<View, Integer> fixed = new ArrayMap<>();
    private View backdrop, pinned;
    private int bleed;
    private Drawable bakedGlass;

    // Static aurora and its defocused variant are shipped as one pair.
    // A scrollable title still needs to sample its live content.
    void staticBackground(View sky, Drawable blurred, View dock, int corners) {
        backdrop = sky;
        bakedGlass = blurred;
        fixed.put(dock, corners);
    }

    FrostFrame(Context context) { super(context); }

    void backgroundLayer(View content, int radiusPx) {
        backdrop = content;
        bleed = 2 * radiusPx;
        frost.setRenderEffect(RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP));
    }

    void pin(View scroll, View header, int radiusPx) {
        backgroundLayer(scroll, radiusPx);
        pinned = header;
    }

    // The mask and page content must be composited together. A root-level union
    // of the masks would keep the outgoing search bar sharp-edged at zero alpha.
    class GlassPage extends LinearLayout {
        private final ArrayMap<View, Integer> panes = new ArrayMap<>();

        GlassPage() { super(FrostFrame.this.getContext()); }

        @Override protected void dispatchDraw(Canvas canvas) {
            drawGlass(canvas, this, panes);
            super.dispatchDraw(canvas);
        }
    }

    static void surface(View view, int corners) {
        view.addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
            GlassPage owner;
            @Override public void onViewAttachedToWindow(View v) {
                for (ViewParent parent = v.getParent(); parent != null; parent = parent.getParent()) {
                    if (parent instanceof GlassPage) {
                        owner = (GlassPage) parent;
                        owner.panes.put(v, corners);
                        owner.invalidate();
                        break;
                    }
                }
            }
            @Override public void onViewDetachedFromWindow(View v) {
                if (owner != null) {
                    owner.panes.remove(v);
                    owner.invalidate();
                    owner = null;
                }
            }
        });
    }

    @Override protected void onDetachedFromWindow() {
        source.discardDisplayList();
        frost.discardDisplayList();
        super.onDetachedFromWindow();
    }

    private void drawGlass(Canvas canvas, View owner, ArrayMap<View, Integer> panes) {
        int width = backdrop.getWidth(), height = backdrop.getHeight();
        if (width == 0 || height == 0) return;
        mask.rewind();
        owner.getLocationInWindow(origin);
        for (int i = 0; i < panes.size(); ++i) {
            View v = panes.keyAt(i);
            if (!v.isShown() || !v.getLocalVisibleRect(visible)) continue;
            v.getLocationInWindow(position);
            int x = position[0] - origin[0], y = position[1] - origin[1];
            int radius = panes.valueAt(i);
            mask.addRoundRect(x + visible.left, y + visible.top, x + visible.right, y + visible.bottom,
                    radius, radius, Path.Direction.CW);
        }
        if (mask.isEmpty()) return;
        // The page slides over the sky. Only the clip moves with the page.
        backdrop.getLocationInWindow(position);
        int saved = canvas.save();
        canvas.clipPath(mask);
        canvas.translate(position[0] - origin[0], position[1] - origin[1]);
        if (canvas.isHardwareAccelerated()) {
            if (!frost.hasDisplayList() || frost.getWidth() != width || frost.getHeight() != height) {
                frost.setPosition(0, 0, width, height);
                bakedGlass.setBounds(0, 0, width, height);
                Canvas recording = frost.beginRecording();
                try { bakedGlass.draw(recording); }
                finally { frost.endRecording(); }
            }
            canvas.drawRenderNode(frost);
        } else {
            bakedGlass.setBounds(0, 0, width, height);
            bakedGlass.draw(canvas);
        }
        canvas.restoreToCount(saved);
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long time) {
        if (child != backdrop) return super.drawChild(canvas, child, time);
        if (bakedGlass != null) {
            boolean more = super.drawChild(canvas, child, time);
            drawGlass(canvas, this, fixed);
            return more;
        }
        if (child.getScrollY() <= 0) return super.drawChild(canvas, child, time);
        int bottom = pinned.getBottom();
        if (!canvas.isHardwareAccelerated()) {
            // A software canvas cannot render a blur. Do not let scrolled text show through the title.
            int save = canvas.save();
            canvas.clipRect(0, bottom, getWidth(), getHeight());
            boolean more = super.drawChild(canvas, child, time);
            canvas.restoreToCount(save);
            return more;
        }
        mask.rewind();
        mask.addRect(0, 0, getWidth(), bottom, Path.Direction.CW);
        int w = getWidth(), h = Math.min(getHeight(), child.getBottom());
        source.setPosition(0, 0, w, h);
        Canvas content = source.beginRecording();
        boolean more;
        try {
            more = super.drawChild(content, child, time);
        } finally {
            source.endRecording();
        }
        int normal = canvas.save();
        canvas.clipOutPath(mask);
        canvas.drawRenderNode(source);
        canvas.restoreToCount(normal);
        // The pinned case only filters a narrow strip plus its sampling margin.
        frost.setPosition(0, 0, w, Math.min(h, bottom + bleed));
        Canvas layer = frost.beginRecording();
        layer.drawRenderNode(source);
        frost.endRecording();
        int save = canvas.save();
        canvas.clipPath(mask);
        canvas.drawRenderNode(frost);
        canvas.restoreToCount(save);
        return more;
    }
}
