package com.local.colorpip.xposed;

import android.app.Activity;
import android.graphics.Rect;
import android.util.Rational;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class BiliLiveProbe {
    public static class Render extends SurfaceView {
        int calls;
        Rect last;
        public Render(Activity a) { super(a); }
        public void updateViewPort(Rect bounds) { calls++; last = bounds; }
    }
    private static void layout(View v, int w, int h) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
    }
    private static Rect bounds(View v) { return new Rect(v.getLeft(), v.getTop(), v.getRight(), v.getBottom()); }

    @Test public void roomMarginCanExceedEntirePipAndMustSurviveTheReturn() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), page = new FrameLayout(a), slot = new FrameLayout(a);
            a.setContentView(root);
            root.addView(page);
            slot.setId(72);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1,715);
            lp.topMargin = 469;
            page.addView(slot,lp);
            Render video = new Render(a);
            slot.addView(video);
            View chat = new View(a);
            root.addView(chat);
            layout(root,1272,2573);
            BiliLiveLayout live = BiliLiveLayout.create(root,video,72,new Rational(16,9));
            assertNotNull(live);
            layout(root,827,465);
            assertTrue(slot.getTop() > root.getHeight());
            live.onPreDraw();
            assertEquals(new Rect(0,0,827,465),bounds(slot));
            assertEquals(bounds(slot), bounds(video));
            assertEquals(bounds(slot), video.last);
            assertEquals(View.INVISIBLE, chat.getVisibility());
            assertEquals(469,lp.topMargin);
            assertEquals(715,lp.height);
            chat.setVisibility(View.VISIBLE);
            View gift = new View(a);
            page.addView(gift);
            live.onPreDraw();
            assertEquals(View.INVISIBLE, gift.getVisibility());
            assertEquals(View.INVISIBLE, chat.getVisibility());
            assertEquals(1,video.calls);
            layout(root,1158,651);
            live.onPreDraw();
            assertEquals(2,video.calls);
            assertEquals(new Rect(0,0,1158,651),video.last);
            lp.topMargin = 500;
            gift.setVisibility(View.GONE);
            live.close();
            layout(root,1272,2573);
            assertEquals(new Rect(0,500,1272,1215),bounds(slot));
            assertEquals(View.VISIBLE,chat.getVisibility());
            assertEquals(View.GONE,gift.getVisibility());
        }
    }

    @Test public void portraitStreamUsesOnlySelectedPageAndRespectsAspect() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), slot = new FrameLayout(a), preload = new FrameLayout(a);
            a.setContentView(root);
            slot.setId(72);
            preload.setId(72);
            root.addView(preload);
            root.addView(slot);
            TextureView video = new TextureView(a);
            slot.addView(video);
            layout(root,500,800);
            BiliLiveLayout live = BiliLiveLayout.create(root,video,72,new Rational(9,16));
            assertNotNull(live);
            live.onPreDraw();
            assertEquals(new Rect(25,0,475,800),bounds(slot));
            assertEquals(new Rect(0,0,450,800),bounds(video));
            assertEquals(new Rect(0,0,500,800),bounds(preload));
            live.close();
        }
    }

    @Test public void reconnectKeepsChatHiddenAndReappliesSameSizeViewport() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), slot = new FrameLayout(a);
            a.setContentView(root);
            slot.setId(72);
            root.addView(slot);
            View chat = new View(a);
            root.addView(chat);
            Render first = new Render(a), next = new Render(a);
            slot.addView(first);
            layout(root,320,180);
            BiliLiveLayout live = BiliLiveLayout.create(root,first,72,new Rational(16,9));
            live.onPreDraw();
            slot.removeView(first);
            live.onPreDraw();
            assertEquals(View.INVISIBLE,chat.getVisibility());
            slot.addView(next);
            live.onPreDraw();
            live.onPreDraw();
            assertEquals(new Rect(0,0,320,180),next.last);
            assertEquals(1,next.calls);
            assertEquals(1,first.calls);
            live.close();
            assertEquals(View.VISIBLE,chat.getVisibility());
        }
    }

    @Test public void replacedSlotDoesNotSelectPreloadedRoomWithSameId() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), slot = new FrameLayout(a);
            FrameLayout preload = new FrameLayout(a), replacement = new FrameLayout(a);
            a.setContentView(root);
            preload.setId(72);
            slot.setId(72);
            replacement.setId(72);
            Render other = new Render(a), first = new Render(a), next = new Render(a);
            preload.addView(other);
            slot.addView(first);
            replacement.addView(next);
            root.addView(preload);
            root.addView(slot);
            layout(root,320,180);
            BiliLiveLayout live = BiliLiveLayout.create(root,first,72,new Rational(16,9));
            live.onPreDraw();
            root.removeView(slot);
            live.onPreDraw();
            root.addView(replacement);
            layout(root,320,180);
            live.onPreDraw();
            assertEquals(new Rect(0,0,320,180),next.last);
            assertEquals(0,other.calls);
            assertEquals(View.INVISIBLE,preload.getVisibility());
            live.close();
            assertEquals(View.VISIBLE,preload.getVisibility());
        }
    }

    @Test public void handoffToClippedSlotAfterOverlappingFrame() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), slot = new FrameLayout(a), replacement = new FrameLayout(a);
            a.setContentView(root);
            slot.setId(72);
            replacement.setId(72);
            Render first = new Render(a), next = new Render(a);
            slot.addView(first);
            replacement.addView(next);
            root.addView(slot);
            layout(root,320,180);
            BiliLiveLayout live = BiliLiveLayout.create(root,first,72,new Rational(16,9));
            live.onPreDraw();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1,715);
            lp.topMargin = 469;
            root.addView(replacement,lp);
            layout(root,320,180);
            live.onPreDraw();
            assertEquals(View.INVISIBLE,replacement.getVisibility());
            root.removeView(slot);
            live.onPreDraw();
            assertEquals(View.VISIBLE,replacement.getVisibility());
            assertEquals(new Rect(0,0,320,180),next.last);
            assertEquals(0,replacement.getTop());
            live.close();
            layout(root,1272,2573);
            assertEquals(469,replacement.getTop());
        }
    }

    @Test public void transientGiftsAreReleasedWhenDetachedBeforeExit() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a), slot = new FrameLayout(a);
            a.setContentView(root);
            slot.setId(72);
            root.addView(slot);
            Render video = new Render(a);
            slot.addView(video);
            layout(root,320,180);
            BiliLiveLayout live = BiliLiveLayout.create(root,video,72,new Rational(16,9));
            var hidden = (java.util.List<?>)MediaOwnershipProbe.field(BiliLiveLayout.class,"hidden").get(live);
            for (int i = 0; i < 64; i++) {
                View gift = new View(a);
                root.addView(gift);
                live.onPreDraw();
                assertEquals(View.INVISIBLE,gift.getVisibility());
                root.removeView(gift);
                assertTrue(hidden.isEmpty());
                assertEquals(View.VISIBLE,gift.getVisibility());
            }
            live.close();
        }
    }

    @Test public void missingSlotOrUnrelatedWindowDoesNotHideRoom() {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = controller.get();
            FrameLayout root = new FrameLayout(a);
            a.setContentView(root);
            Render other = new Render(a);
            root.addView(other);
            layout(root,320,180);
            assertNull(BiliLiveLayout.create(root,other,72,new Rational(16,9)));
            assertNull(BiliLiveLayout.create(new FrameLayout(a),other,72,new Rational(16,9)));
            assertNull(BiliLiveLayout.create(root,root,72,new Rational(16,9)));
            assertEquals(View.VISIBLE,other.getVisibility());
        }
    }
}
