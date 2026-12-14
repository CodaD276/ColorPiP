package com.local.colorpip.ui;

import com.local.colorpip.core.PipLayout;
import static com.local.colorpip.core.PipLayout.*;

/** Pixel geometry shared by the editor and the native Shell views. A missing box is hidden. */
public final class ControlLayout {
    public static final class Box {
        public final int x, y, w, h;
        Box(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
        public int right() { return x + w; }
        public int bottom() { return y + h; }
    }

    private final Box[] boxes = new Box[TRACK + 1];
    private final int width, height, radius;
    public int rowTop, rowBottom;
    private int adjusted;

    public Box get(int object) { return boxes[object]; }
    public boolean adapted(int object) { return (adjusted & (1 << object)) != 0; }

    public ControlLayout(IosPipLayoutMetrics m, PipLayout layout, float density) {
        width = m.winWidthPx;
        height = m.winHeightPx;
        radius = Math.min(Math.round(layout.get(RADIUS) * density), Math.min(width, height) / 2);
        int c = m.cornerBtnSizePx, gap = m.cornerMarginPx;
        boxes[CLOSE] = new Box(gap, gap, c, c);
        boxes[EXPAND] = new Box(width - gap - c, gap, c, c);
        int s = m.skipBtnSizePx, p = m.playBtnSizePx;
        int top = (height - p) / 2 + m.centerVerticalBiasPx;
        int left = (width - p) / 2;
        boxes[PLAY] = new Box(left, top, p, p);
        if (m.showSkipButtons) {
            int y = top + (p - s) / 2;
            boxes[BACK] = new Box(left - m.centerGapPx - s, y, s, s);
            boxes[FORWARD] = new Box(left + p + m.centerGapPx, y, s, s);
        }
        if (m.showProgressTrack) {
            int pad = m.trackHorizMarginPx;
            boxes[TRACK] = new Box(pad, height - m.trackBottomMarginPx - m.trackHeightPx,
                    Math.max(1, width - 2 * pad), m.trackHeightPx);
        }
        if (layout.customControls) {
            // Resolve all requested boxes together so translating a row doesn't depend on edit order.
            Box[] original = boxes.clone();
            for (int i = CLOSE; i <= TRACK; i++) {
                Box b = original[i];
                if (b == null) continue;
                int key = scale(i);
                int w = Math.max(1, Math.round(b.w * layout.get(key) / 100f));
                int h = i == TRACK ? Math.max(1, Math.round(b.h * layout.get(THICKNESS) / 100f)) : w;
                int x = b.x + (b.w - w) / 2 + Math.round(width * layout.get(key + 1) / 100f);
                int y = b.y + (b.h - h) / 2 + Math.round(height * layout.get(key + 2) / 100f);
                if (x != b.x || y != b.y || w != b.w || h != b.h) boxes[i] = new Box(x, y, w, h);
            }
            // A different aspect/size can invalidate an edit. Restore only conflicting targets.
            boolean retry;
            do {
                retry = false;
                for (int i = CLOSE; i <= TRACK; i++) {
                    if (original[i] == boxes[i] || fits(i)) continue;
                    boxes[i] = original[i];
                    adjusted |= 1 << i;
                    retry = true;
                }
            } while (retry);
        }
        rowTop = boxes[PLAY].y;
        rowBottom = boxes[PLAY].bottom();
        if (m.showSkipButtons) {
            rowTop = Math.min(rowTop, Math.min(boxes[BACK].y, boxes[FORWARD].y));
            rowBottom = Math.max(rowBottom, Math.max(boxes[BACK].bottom(), boxes[FORWARD].bottom()));
        }
    }

    private boolean fits(int i) {
        Box a = boxes[i];
        if (a.w < a.h || a.x < 0 || a.y < 0 || a.right() > width || a.bottom() > height) return false;
        // Test the round end caps against the window arcs, not their transparent square corners.
        float arc = Math.max(0, radius - a.h / 2f);
        float dx = Math.max(0, arc - Math.min(a.x, width - a.right()));
        float dy = Math.max(0, arc - Math.min(a.y, height - a.bottom()));
        if (dx * dx + dy * dy > arc * arc) return false;
        for (int j = CLOSE; j <= TRACK; j++) {
            Box b = boxes[j];
            if (i == j || b == null) continue;
            // Keep the linear transport group ordered, including its touch targets.
            if (i >= BACK && i <= FORWARD && j >= BACK && j <= FORWARD) {
                if (i < j ? a.right() > b.x : a.x < b.right()) return false;
            } else if (a.x < b.right() && a.right() > b.x && a.y < b.bottom() && a.bottom() > b.y) {
                return false;
            }
        }
        return true;
    }
}
