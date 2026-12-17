package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.FrameLayout;
import com.google.android.libraries.youtube.player.subtitles.ui.SubtitleWindowView;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class YouTubeCaptionProbe {
    private static final String YT = "com.google.android.youtube";
    private static class Owner extends FrameLayout {
        Owner(Context c) { super(c); }
        private void dispatch(SubtitleWindowView v) {}
    }
    private static final class Controller extends Owner {
        Controller(Context c) { super(c); }
    }
    private static final class Ambiguous extends FrameLayout {
        float field;
        Ambiguous(Context c) { super(c); }
        public void first(float a) {}
        public void second(float b) {}
    }
    private ActivityController<Activity> host;
    private Activity activity;
    private Controller parent;
    private SubtitleWindowView view;
    private XC_MethodHook callback;

    private static void set(String name, Object value) throws Exception {
        Field f = AppPipHook.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }
    private void configure(boolean enabled, boolean own) throws Exception {
        SharedPreferences p = activity.getSharedPreferences("yt", 0);
        p.edit().putBoolean(PipConstants.KEY_GLOBAL_ENABLED, enabled)
            .putBoolean(PipConstants.appKey(YT, PipConstants.SUFFIX_OVERRIDE), own).commit();
        set("config", PipConfig.resolve(p, YT));
    }
    @Before public void open() throws Exception {
        host = Robolectric.buildActivity(Activity.class).setup();
        activity = host.get();
        parent = new Controller(activity);
        activity.setContentView(parent);
        view = new SubtitleWindowView(activity);
        parent.addView(view);
        set("targetPkg", YT);
        configure(true, false);
        set("pipActivityRef", new WeakReference<>(activity));
        set("inPip", true);
        YouTubeCaptions.install(view.getClass().getClassLoader());
        callback = XposedHelpers.registry.get("SubtitleWindowView.acceptSize");
        assertNotNull(callback);
        measure(236, 133);
    }
    @After public void close() {
        AppPipHook.leavePip(activity);
        host.close();
    }
    private void measure(int w, int h) {
        float density = activity.getResources().getDisplayMetrics().density;
        parent.measure(View.MeasureSpec.makeMeasureSpec(Math.round(w * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(Math.round(h * density), View.MeasureSpec.EXACTLY));
        parent.layout(0, 0, parent.getMeasuredWidth(), parent.getMeasuredHeight());
    }
    private float deliver(float sp) throws Throwable {
        XC_MethodHook.MethodHookParam args = new XC_MethodHook.MethodHookParam();
        args.thisObject = view;
        args.args = new Object[]{sp};
        callback.before(args);
        view.acceptSize((float) args.args[0]);
        return view.current;
    }
    @Test public void scalesTheInputOnceOnEachMeasurement() throws Throwable {
        for (int i = 0; i < 10; i++) {
            measure(236, 133);
            assertEquals(16 * 236f / 330, deliver(16), .03f);
            assertEquals(14 * 236f / 330, deliver(14), .03f);
            measure(331, 186);
            assertEquals(14, deliver(14), 0);
        }
        measure(91, 160);
        assertEquals(9.6f, deliver(16), .001f);
        measure(0, 220);
        assertEquals(16, deliver(16), 0);
        assertTrue(Float.isNaN(deliver(Float.NaN)));
    }
    @Test public void hostRewritesSurviveDisableReenableAndExit() throws Throwable {
        assertTrue(deliver(16) < 16);
        configure(false, false);
        YouTubeCaptions.remeasure(activity);
        assertTrue(parent.isLayoutRequested());
        assertEquals(14, deliver(14), 0);
        configure(true, false);
        measure(236, 133);
        assertTrue(deliver(14) < 14);
        assertFalse(parent.isLayoutRequested());
        AppPipHook.leavePip(activity);
        assertTrue(parent.isLayoutRequested());
        assertEquals(14, deliver(14), 0);
    }
    @Test public void detachedOtherWindowAndLateCaption() throws Throwable {
        parent.removeView(view);
        assertEquals(14, deliver(14), 0);
        try (ActivityController<Activity> other = Robolectric.buildActivity(Activity.class).setup()) {
            Controller foreign = new Controller(other.get());
            other.get().setContentView(foreign);
            foreign.addView(view);
            int spec = View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY);
            foreign.measure(spec, spec);
            assertEquals(14, deliver(14), 0);
            foreign.removeView(view);
        }
        parent.addView(view);
        measure(236, 133);
        assertTrue(deliver(14) < 14);
        parent.removeView(view);
        view = new SubtitleWindowView(activity);
        parent.addView(view);
        assertTrue(deliver(16) < 16);
    }
    @Test public void ownerWithoutBaseCallbackUsesOnlyRealPip() throws Throwable {
        set("inPip", false);
        set("pipActivityRef", new WeakReference<Activity>(null));
        assertEquals(16, deliver(16), 0);  // same dimensions in a normal small player
        activity.enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder().build());
        assertTrue(activity.isInPictureInPictureMode());
        measure(236, 133);
        assertEquals(16 * 236f / 330, deliver(16), .03f);
        configure(false, false);
        YouTubeCaptions.remeasure(null);
        assertTrue(parent.isLayoutRequested());
        assertEquals(16, deliver(16), 0);
        configure(true, false);
        measure(331, 186);
        assertEquals(16, deliver(16), 0);
        measure(211, 119);
        assertEquals(16 * 211f / 330, deliver(16), .03f);
        configure(true, true);
        assertEquals(16, deliver(16), 0);
    }

    @Test public void ignoresUnrelatedOrAmbiguousRenderers() throws Throwable {
        assertNull(YouTubeCaptions.sizeSetter(Ambiguous.class));
        assertNull(YouTubeCaptions.sizeSetter(View.class));
        configure(true, true);
        assertEquals(14, deliver(14), 0);
        configure(true, false);
        set("targetPkg", "other.player");
        assertEquals(14, deliver(14), 0);
        set("targetPkg", YT);
        parent.removeView(view);
        FrameLayout unrelated = new FrameLayout(activity);
        unrelated.addView(view);
        parent.addView(unrelated);
        measure(236, 133);
        assertEquals(14, deliver(14), 0);
    }
}
