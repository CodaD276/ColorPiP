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
    private ViewGroup slot, page;
    private final boolean allowUnnamed;
    private final ArrayList<View> incoming = new ArrayList<>();
    private View video;
    private final int[] location = new int[2];
    private final Rect frame = new Rect();
    private final ArrayList<View> hidden = new ArrayList<>();
    private Rational aspect;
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
        this.allowUnnamed = slot.getId() <= 0 && FEED.equals(page.getClass().getName());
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
        incoming.remove(view);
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
                    if (width > 0 && group == page && other instanceof ViewGroup
                            && candidate(other)) incoming.add(other);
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

    private boolean candidate(View child) {
        return (slotId > 0 && child.getId() == slotId) || (allowUnnamed && child.getId() <= 0);
    }

    // The resource lookup can succeed even when this version creates an unnamed slot.
    // Never infer ownership from the largest surface across the entire pager.
    private ViewGroup replacement() {
        if (!page.isShown() || page.getAlpha() <= .02f) return null;
        ViewGroup named = null, unnamed = null;
        boolean ambiguous = false;
        for (int i = 0; i < page.getChildCount(); i++) {
            View child = page.getChildAt(i);
            if (!(child instanceof ViewGroup) || !candidate(child) || child.getAlpha() <= .02f
                    || !child.isShown() || hidden.contains(child)) continue;
            ViewGroup group = (ViewGroup)child;
            if (child.getId() > 0) {
                if (named != null) return null;
                named = group;
            } else if (NativePipBridgeHook.findSlotVideo(group) != null) {
                if (unnamed != null) ambiguous = true;
                unnamed = group;
            }
        }
        return named != null ? named : ambiguous ? null : unnamed;
    }

    // Reconnection can replace the surface independently of the room and the PiP
    // lifecycle. Prefer the same page even if its original top margin clips it.
    private void rebind() {
        video = null;
        width = 0;
        if (!under(slot, content)) {
            slot = null;
            if (under(page, content)) {
                for (View pending : incoming) {
                    if (pending.getParent() == page && hidden.remove(pending)) restore(pending);
                }
                slot = replacement();
            } else if (!allowUnnamed) {
                page = null;
                View next = NativePipBridgeHook.findLargestVideoView(content);
                slot = slotFor(content, next, slotId);
                if (slot != null) page = (ViewGroup)slot.getParent();
            } else {
                page = null;
            }
            incoming.clear();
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
        if (slot == null || !slot.isShown()) return true;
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

    // A change in window geometry alone is not a change in the stream.
    void sourceAspectChanged(Rational source) {
        if (source.equals(aspect)) return;
        aspect = source;
        width = 0;
        content.invalidate();
    }

    void close() {
        ViewTreeObserver observer = content.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        for (View sibling : hidden) restore(sibling);
        hidden.clear();
        incoming.clear();
        // The host already knows its current orientation and margins. Let it measure
        // again instead of restoring pre-PiP coordinates across a rotation.
        if (video != null) video.requestLayout();
        if (slot != null) slot.requestLayout();
    }
}
