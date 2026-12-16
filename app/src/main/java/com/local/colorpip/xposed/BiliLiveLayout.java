package com.local.colorpip.xposed;

import android.graphics.Rect;
import android.util.Rational;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.util.ArrayList;

import de.robv.android.xposed.XposedHelpers;

/** A live room has a video slot and a separate full-page business layer.
 * The slot's normal offset can exceed the entire PiP height after the first resize. */
final class BiliLiveLayout implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final String FEED = "com.bilibili.bililive.room.ui.roomv3.vertical.adapter.LiveFeedItemFrameLayout";
    private final ViewGroup content;
    private final int slotId;
    private ViewGroup slot, page, incoming;
    private View video;
    private final int[] location = new int[2];
    private final Rect frame = new Rect();
    private final ArrayList<View> hidden = new ArrayList<>();
    private final Rational aspect;
    private int width, height;

    static BiliLiveLayout create(ViewGroup content, View video, int slotId, Rational aspect) {
        ViewGroup slot = slotFor(content, video, slotId);
        return slot == null ? null : new BiliLiveLayout(content, slot, video, slotId, aspect);
    }

    private static ViewGroup slotFor(ViewGroup content, View video, int slotId) {
        if (!(video instanceof SurfaceView || video instanceof TextureView) || !video.isShown()) return null;
        ViewGroup slot = null;
        for (View current = video; current != content; ) {
            ViewParent parent = current.getParent();
            if (!(parent instanceof ViewGroup)) return null;
            if (current instanceof ViewGroup && ((slotId > 0 && current.getId() == slotId)
                    || FEED.equals(parent.getClass().getName()))) slot = (ViewGroup)current;
            current = (View) parent;
        }
        return slot;
    }

    private BiliLiveLayout(ViewGroup content, ViewGroup slot, View video, int slotId, Rational aspect) {
        this.slotId = slot.getId() > 0 ? slot.getId() : slotId;
        this.content = content;
        this.slot = slot;
        this.page = (ViewGroup)slot.getParent();
        this.video = video;
        this.aspect = aspect;
    }

    void attach() {
        content.getViewTreeObserver().addOnPreDrawListener(this);
        content.invalidate();
    }

    private void restore(View sibling) {
        sibling.removeOnAttachStateChangeListener(this);
        if (sibling.getVisibility() == View.INVISIBLE) sibling.setVisibility(View.VISIBLE);
    }

    @Override public void onViewAttachedToWindow(View view) {}

    @Override public void onViewDetachedFromWindow(View view) {
        // A stream can recycle thousands of transient views before leaving PiP.
        if (view == incoming) incoming = null;
        if (hidden.remove(view)) restore(view);
    }

    // The room can add and re-show gifts, rankings and chat during playback. Walk only
    // the selected branch. Do not change pager items' sizes, insets or layout parameters.
    private void isolate(View child) {
        while (child != content) {
            ViewGroup group = (ViewGroup)child.getParent();
            for (int i = 0; i < group.getChildCount(); i++) {
                View other = group.getChildAt(i);
                if (other == child || other.getVisibility() != View.VISIBLE) continue;
                if (!hidden.contains(other)) {
                    // A new slot can overlap the old one for a frame. Never adopt
                    // the preloaded neighbours present at the initial isolation.
                    if (width > 0 && group == page && slotId > 0 && other.getId() == slotId
                            && other instanceof ViewGroup) incoming = (ViewGroup)other;
                    hidden.add(other);
                    other.addOnAttachStateChangeListener(this);
                }
                other.setVisibility(View.INVISIBLE);
            }
            child = group;
        }
    }

    private static boolean under(View child, ViewGroup parent) {
        for (View current = child; current != null; ) {
            if (current == parent) return true;
            ViewParent next = current.getParent();
            current = next instanceof View ? (View)next : null;
        }
        return false;
    }

    // Reconnection can replace the surface independently of the room and the PiP
    // lifecycle. Prefer the same page even if its original top margin clips it.
    private void rebind() {
        video = null;
        width = 0;
        if (!under(slot, content)) {
            slot = null;
            if (under(page, content)) {
                if (incoming != null && incoming.getParent() == page && hidden.remove(incoming)) {
                    restore(incoming);
                }
                // A fresh slot may still be clipped below the small window. Search
                // the same page by ID, not the pager including its offscreen rooms.
                for (int i = 0; slotId > 0 && i < page.getChildCount(); i++) {
                    View child = page.getChildAt(i);
                    if (child.getId() == slotId && child instanceof ViewGroup && child.isShown()) {
                        slot = (ViewGroup)child;
                        break;
                    }
                }
            } else {
                page = null;
                View next = NativePipBridgeHook.findLargestVideoView(content);
                slot = slotFor(content, next, slotId);
                if (slot != null) page = (ViewGroup)slot.getParent();
            }
            incoming = null;
        }
        if (slot != null) {
            // The replacement may have been attached just before the old output left.
            for (int i = hidden.size() - 1; i >= 0; i--) {
                if (under(hidden.get(i), slot)) restore(hidden.remove(i));
            }
            video = NativePipBridgeHook.findSlotVideo(slot);
        }
    }

    private static void place(View view, int x, int y, int w, int h) {
        if (view.getLeft() == x && view.getTop() == y && view.getWidth() == w && view.getHeight() == h) return;
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(x, y, x + w, y + h);
    }

    @Override public boolean onPreDraw() {
        if (!under(video, slot) || !under(slot, content) || !video.isShown()) rebind();
        if (slot == null) return true;
        isolate(video != null ? video : slot);
        if (video == null) return true;
        int w = content.getWidth(), h = content.getHeight();
        if (w <= 0 || h <= 0) return true;
        boolean resize = w != width || h != height;
        if (resize) {
            width = w;
            height = h;
            frame.set(NativePipBridgeHook.computeAspectFitRect(w, h, aspect));
        }
        // Account for the actual pager origin (including scroll), not a status bar constant.
        content.getLocationInWindow(location);
        int x = location[0] + frame.left, y = location[1] + frame.top;
        slot.getLocationInWindow(location);
        int vw = frame.width(), vh = frame.height();
        place(slot, slot.getLeft() + x - location[0], slot.getTop() + y - location[1], vw, vh);
        if (resize) {
            // LivePlayerContext reuses its input Rect. Never edit the room's copy in place.
            try {
                XposedHelpers.callMethod(video, "updateViewPort", new Rect(0, 0, vw, vh));
            } catch (RuntimeException | LinkageError unavailable) {
                // Older SurfaceVideoView/TextureVideoView implementations use layout only.
            }
        }
        place(video, 0, 0, vw, vh);
        return true;
    }

    void close() {
        ViewTreeObserver observer = content.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        for (View sibling : hidden) restore(sibling);
        hidden.clear();
        // The host already knows its current orientation and margins. Let it measure
        // again instead of restoring pre-PiP coordinates across a rotation.
        if (video != null) video.requestLayout();
        if (slot != null) slot.requestLayout();
    }
}
