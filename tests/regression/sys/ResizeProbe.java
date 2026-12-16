package com.local.colorpip.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.Rect;
import android.util.Size;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import java.lang.reflect.Field;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static com.local.colorpip.xposed.SystemUiPipHook.SizeKind.*;
import static org.junit.Assert.*;

/** Phone-style hosts using the same reflection and geometry as both Shell generations. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ResizeProbe {
    static final class Shell {
        final Context context = RuntimeEnvironment.getApplication();
        final Object mPipBoundsState = this, mSizeSpecSource = this;
        final Object mPipDisplayLayoutState = this, pipDisplayLayoutState = this;
        final Rect bounds = new Rect(0, 0, 827, 465);
        final Point max = new Point(1119, 629);
        final Rect display = new Rect(0, 0, 2772, 1272);
        Rect safe = new Rect(147, 70, 2709, 1188);
        Size mOverrideMinSize;
        float ratio = 16f/9;
        boolean stashed;
        int displayId = 42;
        Rect getBounds() { return bounds; }
        Rect getDisplayBounds() { return display; }
        Rect getInsetBounds() { return safe; }
        int getDisplayId() { return displayId; }
        float getAspectRatio() { return ratio; }
        Point getMaxSize() { return max; }
        boolean isStashed() { return stashed; }
        Size size(float aspect, SystemUiPipHook.SizeKind kind) {
            return SystemUiPipHook.computeConfiguredSize(this, aspect, kind);
        }
        void remember(int w, int h) {
            SystemUiPipHook.recordRememberedSize(this, new Rect(0, 0, w, h));
        }
    }

    private final Shell shell = new Shell();
    private final SharedPreferences prefs = shell.context.getSharedPreferences("resize-probe", 0);
    private final PipConfig original = SystemUiPipHook.getConfig();

    private void config(PipConfig cfg) throws Exception {
        Field config = SystemUiPipHook.class.getDeclaredField("cachedConfig");
        config.setAccessible(true);
        config.set(null, cfg);
    }

    private PipConfig custom(int landscapeDefault) throws Exception {
        prefs.edit().clear().putInt(PipConstants.KEY_DEFAULT_WIDTH_PCT, 65)
                .putInt("landscape_min_width_pct", 58)
                .putInt("landscape_default_width_pct", landscapeDefault)
                .putInt("landscape_max_width_pct", 88)
                .putBoolean(PipConstants.KEY_REMEMBER_PIP_SIZE, true).commit();
        PipConfig next = PipConfig.resolve(prefs, null);
        config(next);
        return next;
    }

    @After public void restore() throws Exception {
        config(original);
        PipResize.history(false, false).clear();
        PipResize.history(true, false).clear();
        PipResize.history(true, true).clear();
    }

    @Test public void landscapeBoundsAndRotationUseIndependentDestinationValues() throws Exception {
        custom(68);
        float movie = 16f/9;
        assertEquals(new Size(738, 415), shell.size(movie, MIN));
        assertEquals(new Size(865, 487), shell.size(movie, DEFAULT));
        assertEquals(new Size(1119, 629), shell.size(movie, MAX));
        Rect candidate = new Rect(0, 0, 1090, 613);
        SystemUiPipHook.fitRotationBounds(shell, candidate);
        assertEquals(new Rect(0, 0, 865, 487), candidate);
        shell.remember(1000, 563);
        shell.display.set(0, 0, 1272, 2772);
        shell.safe.set(35, 113, 1237, 2680);
        assertEquals(new Size(827, 465), shell.size(movie, DEFAULT));
        shell.remember(900, 506);
        shell.display.set(0, 0, 2772, 1272);
        shell.safe.set(147, 70, 2709, 1188);
        SystemUiPipHook.fitRotationBounds(shell, candidate);
        assertEquals(new Rect(0, 0, 1000, 563), candidate);
        assertEquals(new Size(1000, 563), shell.size(movie, DEFAULT));
    }

    @Test public void tallFilmHeightHasSeparateUnitsAndRespectsTheAreaLimit() throws Exception {
        PipConfig old = custom(68);
        shell.remember(1000, 563);
        float film = 9f/16;
        assertEquals(new Size(428, 761), shell.size(film, DEFAULT));
        shell.remember(450, 800);
        assertEquals(new Size(450, 800), shell.size(film, DEFAULT));
        assertEquals(new Size(1000, 563), shell.size(16f/9, DEFAULT));
        shell.safe.set(147, 70, 2709, 1070);
        Size compressed = shell.size(film, DEFAULT);
        assertEquals(716, compressed.getHeight(), 1);
        shell.safe.set(147, 70, 2709, 1188);
        assertEquals(new Size(450, 800), shell.size(film, DEFAULT));
        PipResize.changed(old, custom(72), null);
        assertEquals(new Size(916, 515), shell.size(16f/9, DEFAULT));
        assertEquals(new Size(453, 805), shell.size(film, DEFAULT));
    }

    @Test public void repeatedRotationsKeepEachDisplayAndDirectionIndependent() throws Exception {
        custom(68);
        Rect candidate = new Rect(0, 0, 854, 480);
        shell.remember(1000, 563);
        shell.displayId = 43;
        shell.remember(899, 506);
        for (int i = 0; i < 8; i++) {
            shell.displayId = 42 + i % 2;
            shell.display.set(0, 0, 1272, 2772);
            shell.safe.set(35, 113, 1237, 2680);
            assertTrue(SystemUiPipHook.fitRotationBounds(shell, candidate));
            assertEquals(new Rect(0, 0, 827, 465), candidate);
            shell.display.set(0, 0, 2772, 1272);
            shell.safe.set(147, 70, 2709, 1188);
            assertTrue(SystemUiPipHook.fitRotationBounds(shell, candidate));
            assertEquals(i % 2 == 0 ? 1000 : 899, candidate.width());
        }
    }

    @Test public void invalidLayoutsAndStashedWindowsRetainShellBounds() throws Exception {
        custom(68);
        Rect candidate = new Rect(0, 0, 824, 464);
        shell.stashed = true;
        assertFalse(SystemUiPipHook.fitRotationBounds(shell, candidate));
        shell.stashed = false;
        shell.ratio = Float.NaN;
        assertFalse(SystemUiPipHook.fitRotationBounds(shell, candidate));
        shell.ratio = 16f/9;
        shell.safe.setEmpty();
        assertFalse(SystemUiPipHook.fitRotationBounds(shell, candidate));
        shell.safe.set(35, 105, 1237, 2600); // previous orientation's insets
        assertFalse(SystemUiPipHook.fitRotationBounds(shell, candidate));
        assertFalse(PipResize.place(candidate, new Rect(100, 0, 80, 60), true, false));
        assertEquals(new Rect(0, 0, 824, 464), candidate);
        assertNull(shell.size(16f/9, MAX));
        assertNull(shell.size(Float.POSITIVE_INFINITY, MIN));
    }

    @Test public void reentryIgnoresStaleScaleButLeavesTheAppMinimumToShell() throws Exception {
        custom(68);
        Size previous = new Size(1158, 651);
        assertEquals(new Size(865, 487), PipResize.reentry(shell, previous, 16f/9));
        shell.remember(1000, 563);
        assertEquals(new Size(1000, 563), PipResize.reentry(shell, previous, 16f/9));
        shell.mOverrideMinSize = previous;
        assertNull(PipResize.reentry(shell, previous, 16f/9));
        assertNull(PipResize.reentry(shell, new Size(1090, 613), 16f/9));
    }

    @Test public void landscapeOnlyOverrideDoesNotForkPortraitHistory() throws Exception {
        String pkg = "example.player";
        Field active = SystemUiPipHook.class.getDeclaredField("activePipPkg");
        active.setAccessible(true);
        Object old = active.get(null);
        try {
            active.set(null, pkg);
            PipConfig shared = custom(68);
            shell.remember(1000, 563);
            shell.display.set(0, 0, 1272, 2772);
            shell.safe.set(35, 113, 1237, 2680);
            shell.remember(900, 506);
            String app = PipConstants.PREFIX_APP + pkg;
            String prefix = app + ":landscape_";
            prefs.edit().putBoolean(app + PipConstants.SUFFIX_OVERRIDE, true)
                    .putBoolean(app + ":layout_enabled", false).putBoolean(app + ":playback_enabled", false)
                    .putInt(prefix + "min_width_pct", 58).putInt(prefix + "default_width_pct", 68)
                    .putInt(prefix + "max_width_pct", 88).commit();
            PipConfig own = PipConfig.resolve(prefs, pkg);
            PipResize.changed(shared, own, pkg);
            config(own);
            assertEquals(new Size(900, 506), shell.size(16f/9, DEFAULT));
            shell.display.set(0, 0, 2772, 1272);
            shell.safe.set(147, 70, 2709, 1188);
            assertEquals(new Size(865, 487), shell.size(16f/9, DEFAULT));
            shell.remember(980, 551);
            config(shared);
            assertEquals(new Size(1000, 563), shell.size(16f/9, DEFAULT));
        } finally {
            active.set(null, old);
        }
    }

    @Test public void marginComesFromShellOnceWithFallbackForMissingInsets() throws Exception {
        PipConfig initial = custom(68);
        Rect usable = PipResize.usable(shell, shell.display, initial, 3.5f);
        assertEquals(new Rect(147, 70, 2709, 1188), usable);
        shell.safe = null;
        assertEquals(new Rect(35, 35, 2737, 1237), PipResize.usable(shell, shell.display, initial, 3.5f));
        prefs.edit().putInt(PipConstants.KEY_EDGE_BPS, 200).commit();
        PipConfig relative = PipConfig.resolve(prefs, null);
        assertEquals(new Rect(25, 25, 2747, 1247), PipResize.usable(shell, shell.display, relative, 3.5f));
        assertFalse(relative.sameEdge(initial));
    }

    @Test public void tapExpansionCentersTheFinalRectExactlyOnce() {
        PipResize.Gesture gesture = new PipResize.Gesture(shell, shell.bounds, null);
        Rect travel = new Rect(147, 70, 1590, 559);
        Rect large = new Rect(1590, 284, 2709, 913);
        gesture.snapped(large, travel);
        assertEquals(new Rect(869, 284, 1988, 913), large);
        large.offsetTo(147, 200);
        gesture.snapped(large, travel);
        assertEquals(147, large.left);
        assertEquals(869, gesture.accepted.left);
    }

    @Test public void pinchIgnoresUnrelatedSnapsAndRetainsPlatformsVerticalConstraint() {
        Rect travel = new Rect(147, 70, 1590, 423);
        Rect large = new Rect(1590, 544, 2708, 1173);
        PipResize.Gesture gesture = new PipResize.Gesture(shell, shell.bounds, large);
        Rect unrelated = new Rect(large);
        gesture.snapped(unrelated, travel);
        assertEquals(1590, unrelated.left);
        assertNull(gesture.accepted);
        gesture.snapped(large, travel);
        assertEquals(new Rect(869, 423, 1987, 1052), large);
        large.setEmpty();
        assertFalse(gesture.accepted.isEmpty());
    }

    @Test public void shrinkMovesAndPartialResizesDoNotForceCentering() {
        Rect travel = new Rect(35, 70, 1840, 530);
        Rect shrink = new Rect(35, 240, 773, 655);
        PipResize.Gesture gesture = new PipResize.Gesture(shell, shell.bounds, null);
        gesture.snapped(shrink, travel);
        assertEquals(35, shrink.left);
        assertEquals(shrink, gesture.accepted);
        gesture = new PipResize.Gesture(shell, shell.bounds, null);
        Rect moved = new Rect(shell.bounds);
        moved.offsetTo(35, 70);
        gesture.snapped(moved, travel);
        assertNull(gesture.accepted);
        Rect mid = new Rect(35, 240, 1135, 859);
        gesture.snapped(mid, travel);
        assertEquals(mid, gesture.accepted);
        assertEquals(35, mid.left);
    }

    @Test public void changedEdgesClampFloatingWindowsAndRetainTheNearestSide() {
        Rect allowed = new Rect(71, 60, 1501, 408);
        Rect box = new Rect(40, 444, 840, 894);
        PipResize.place(box, allowed, false, true);
        assertEquals(new Rect(71, 408, 871, 858), box);
        box.offsetTo(977, 86);
        PipResize.place(box, allowed, false, true);
        assertEquals(977, box.left);
        PipResize.place(box, allowed, false, false);
        assertEquals(1501, box.left);
        PipResize.place(box, allowed, true, false);
        assertEquals(786, box.left);
    }
}
