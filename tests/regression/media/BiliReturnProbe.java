package com.local.colorpip.xposed;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.local.colorpip.xposed.MediaOwnershipProbe.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class BiliReturnProbe {
    private PipBridgeSession<Activity> session;

    @Before public void setup() throws Exception {
        MediaOwnershipProbe env = new MediaOwnershipProbe();
        env.resetApplication();
        session = (PipBridgeSession<Activity>) get(APP, "PIP");
        set(APP, "bridgeInstalled", true);
        set(APP, "targetPkg", BILI);
        set(APP, "config", env.config());
        method(APP, "hookPlayerActivityLifecycle").invoke(null);
    }

    @After public void cleanup() throws Exception {
        if (session.active()) method(APP, "exitBridgePipState", Activity.class, boolean.class, boolean.class)
                .invoke(null, session.owner(), false, false);
        set(AppPipHook.class, "inPip", false);
        set(AppPipHook.class, "pipActivityRef", new WeakReference<>(null));
    }

    private SurfaceView pin(Activity act) throws Exception {
        SurfaceView view = new SurfaceView(act);
        act.setContentView(view);
        act.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
        act.findViewById(android.R.id.content).layout(0, 0, 480, 270);
        view.layout(0, 0, 480, 270);
        set(APP, "activePlayerActivityRef", new WeakReference<>(act));
        set(APP, "cachedPipVideoViewRef", new WeakReference<>(view));
        session.enter(act);
        return view;
    }

    private void viewport(SurfaceView video, boolean owner) throws Throwable {
        XC_MethodHook hook = (XC_MethodHook) get(APP, "VIDEO_VIEWPORT_GUARD_HOOK");
        var p = new XC_MethodHook.MethodHookParam();
        Rect original = new Rect(0, 0, 1080, 2340);
        int width = video.getLayoutParams().width;
        p.thisObject = video;
        p.args = new Object[]{original};
        hook.before(p);
        hook.after(p);
        if (owner) assertTrue(((Rect) p.args[0]).width() <= 480);
        else {
            assertSame(original, p.args[0]);
            assertEquals(width, video.getLayoutParams().width);
        }
    }

    @Test public void otherActivityKeepsItsOwnViewport() throws Throwable {
        try (var owner = Robolectric.buildActivity(Activity.class).setup();
                var other = Robolectric.buildActivity(Activity.class).setup()) {
            SurfaceView playing = pin(owner.get());
            SurfaceView next = new SurfaceView(other.get());
            other.get().setContentView(next);
            next.layout(0, 0, 1080, 2340);
            focus(other.get());
            assertTrue(session.owns(owner.get()));
            viewport(playing, true);
            viewport(next, false);
        }
    }

    @Test public void nextStoryOnSamePageKeepsPlayerBounds() throws Throwable {
        try (var owner = Robolectric.buildActivity(Activity.class).setup()) {
            SurfaceView playing = pin(owner.get());
            SurfaceView next = new SurfaceView(owner.get());
            ((FrameLayout) playing.getParent()).addView(next);
            next.layout(0, 0, 1080, 2340);
            viewport(playing, true);
            viewport(next, false);
        }
    }

    @Test public void sameSizeSwitchUpdatesTargetAndRestoresClipping() throws Throwable {
        try (var owner = Robolectric.buildActivity(Activity.class).setup()) {
            Activity act = owner.get();
            SurfaceView playing = pin(act);
            View content = act.findViewById(android.R.id.content);
            var sync = method(APP, "syncVideoViewViewportAndCenter", View.class, View.class, boolean.class);
            sync.invoke(null, content, playing, false);
            SurfaceView next = new SurfaceView(act);
            ((FrameLayout) playing.getParent()).addView(next);
            next.layout(0, 0, 1080, 2340);
            Rect clip = new Rect(10, 12, 800, 1000);
            next.setClipBounds(clip);
            sync.invoke(null, content, next, false);
            assertSame(next, ((WeakReference<?>) get(APP, "cachedPipVideoViewRef")).get());
            viewport(playing, false);
            viewport(next, true);
            method(APP, "exitBridgePipState", Activity.class, boolean.class, boolean.class)
                    .invoke(null, act, false, false);
            assertEquals(clip, next.getClipBounds());
        }
    }

    private void focus(Activity act) throws Throwable {
        var p = new XC_MethodHook.MethodHookParam();
        p.thisObject = act;
        p.args = new Object[]{true};
        XposedHelpers.registry.get("Activity.onWindowFocusChanged").after(p);
    }

    @Test public void canceledEntryRestoresControlsOnFocus() throws Throwable { cancelEntry(false); }
    @Test public void canceledEntryRespectsModeCallbackOwner() throws Throwable { cancelEntry(true); }

    private void cancelEntry(boolean mode) throws Throwable {
        try (var owner = Robolectric.buildActivity(Activity.class).setup();
                var other = Robolectric.buildActivity(Activity.class).setup()) {
            Activity act = owner.get();
            SurfaceView held = new SurfaceView(act);
            act.setContentView(held);
            set(APP, "activePlayerActivityRef", new WeakReference<>(act));
            method(APP, "prepareVideoEntry", Activity.class).invoke(null, act);
            // Simulate the private player renderer and controller hidden during entry.
            var chrome = new View(act);
            chrome.setAlpha(0f);
            set(APP, "entryVideo", held);
            set(APP, "entryChrome", new WeakReference<>(chrome));
            set(APP, "entryChromeAlpha", .8f);
            if (mode) {
                var p = new XC_MethodHook.MethodHookParam();
                p.args = new Object[]{false};
                var callback = XposedHelpers.registry.get("Activity.onPictureInPictureModeChanged");
                p.thisObject = other.get();
                callback.after(p);
                assertSame(held, get(APP, "entryVideo"));
                p.thisObject = act;
                callback.after(p);
            } else focus(act);
            assertNull(get(APP, "entryVideo"));
            assertEquals(.8f, chrome.getAlpha(), .001f);
        } finally {
            method(APP, "restoreEntryChrome").invoke(null);
        }
    }

    @Test public void focusedListReleasesStaleOwnerWithoutModeCallback() throws Throwable {
        staleOwner(false);
    }

    @Test public void oldPageStopsBeforeListResumesWithoutModeCallback() throws Throwable {
        staleOwner(true);
    }

    private void staleOwner(boolean stopped) throws Throwable {
        try (var owner = Robolectric.buildActivity(Activity.class).setup();
                var other = Robolectric.buildActivity(Activity.class).setup()) {
            Activity act = owner.get();
            session.enter(act);
            set(APP, "activePlayerActivityRef", new WeakReference<>(act));
            set(AppPipHook.class, "inPip", true);
            set(AppPipHook.class, "pipActivityRef", new WeakReference<>(act));
            assertFalse(act.isInPictureInPictureMode());
            if (stopped) {
                var p = new XC_MethodHook.MethodHookParam();
                p.thisObject = act;
                p.args = new Object[0];
                XposedHelpers.registry.get("Activity.onStop").before(p);
            }
            focus(other.get());
            assertFalse(session.active());
            assertEquals(false, get(AppPipHook.class, "inPip"));
        }
    }

    @Test public void playingDecoderOnOldOutputDoesNotQualifyTheNextPage() throws Exception {
        var texture = new SurfaceTexture(false);
        var old = new Surface(texture);
        var shown = new Surface(texture) { @Override public boolean isValid() { return true; } };
        try (var owner = Robolectric.buildActivity(Activity.class).setup()) {
            Activity act = owner.get();
            var holder = new org.robolectric.shadows.ShadowSurfaceView.FakeSurfaceHolder() {
                @Override public Surface getSurface() { return shown; }
            };
            SurfaceView next = new SurfaceView(act) {
                @Override public SurfaceHolder getHolder() { return holder; }
            };
            act.setContentView(next);
            next.layout(0, 0, 640, 360);
            set(APP, "activePlayerActivityRef", new WeakReference<>(act));
            Decoder player = new Decoder("previous");
            set(APP, "activeIjkRef", new WeakReference<>(player));
            var playing = method(APP, "hasPlayingVideo", Activity.class);
            set(APP, "activeIjkSurfaceRef", new WeakReference<>(shown));
            assertEquals(true, playing.invoke(null, act));
            set(APP, "activeIjkSurfaceRef", new WeakReference<>(old));
            assertEquals(false, playing.invoke(null, act));
        } finally {
            shown.release(); old.release(); texture.release();
        }
    }
}
