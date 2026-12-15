package com.local.colorpip.xposed;

import android.graphics.Rect;
import android.widget.FrameLayout;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class MenuAudit {
    private static final String PIP = "com.android.wm.shell.pip";
    private static final String PIP2 = "com.android.wm.shell.pip2";
    private final XC_MethodHook actions = new XC_MethodHook() {};
    private final XC_MethodHook show = new XC_MethodHook() {};

    // Only signatures are consulted. Do not launch an activity or execute vendor code.
    static class Menu extends FrameLayout { Menu() { super(null); } }
    static class Five extends Menu {
        void updateActionViews(int state, Rect bounds) {}
        void showMenu(int state, Rect bounds, boolean a, boolean b, boolean c) {}
        void dismissPip() {}
    }
    static class Six extends Menu {
        void updateActionViews(int state, Rect bounds) {}
        void showMenu(int state, Rect bounds, boolean a, boolean b, boolean c, boolean d) {}
        void dismissPip() {}
    }
    static class FiveController {
        Five mPipMenuView;
        void hideMenu(int animation, boolean resize) {}
    }
    static class SixController { Six mPipMenuView; }
    static class StaticController { static Five mPipMenuView; }

    static class WrongShow extends Menu {
        void updateActionViews(int state, Rect bounds) {}
        boolean showMenu(int s, Rect r, boolean a, boolean b, boolean c) { return true; }
        void showMenu(int s, Rect r, boolean a, boolean b, boolean c, int d) {}
    }
    static class WrongShowController { WrongShow mPipMenuView; }
    static class WrongAction extends Menu {
        static void updateActionViews(int state, Rect bounds) {}
        void showMenu(int state, Rect bounds, boolean a, boolean b, boolean c) {}
    }
    static class WrongActionController { WrongAction mPipMenuView; }

    static class Transaction {}
    static class Scheduler {
        void scheduleFinishPipBoundsChange(Rect bounds) {}
        Transaction getRemovePipTransaction() { return null; }
        Transaction getExitPipViaExpandTransaction() { return null; }
    }
    static class ResizeOnly { void scheduleFinishResizePip(Rect bounds) {} }
    static abstract class InvalidResize {
        static void scheduleFinishPipBoundsChange(Rect bounds) {}
        abstract void scheduleFinishResizePip(Rect bounds);
    }
    static class WrongTransaction {
        Transaction getRemovePipTransaction() { return null; }
        Object getExitPipViaExpandTransaction() { return null; }
    }
    static class Transition {
        void startRemoveTransition(Transaction t, boolean flag) {}
        void cleanUpState() {}
    }
    static class NativeRemoval {
        void startRemoveTransition() {}
        void cleanUpState() {}
    }

    static class Shell extends ClassLoader {
        final String namespace;
        final Class<?> view, controller;
        Class<?> scheduler = Scheduler.class, transition = Transition.class;
        Shell(String namespace, Class<?> view, Class<?> controller) {
            this.namespace = namespace;
            this.view = view;
            this.controller = controller;
        }
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            String base = namespace + ".phone.";
            if (name.equals(base + "PipMenuView")) return view;
            if (name.equals(base + "PhonePipMenuController")) return controller;
            if (name.equals(base + "PipScheduler")) return scheduler;
            if (name.equals(base + "PipTransition")) return transition;
            if (name.equals("android.window.WindowContainerTransaction")) return Transaction.class;
            throw new ClassNotFoundException(name);
        }
        PhonePipMenu resolve() { return PhonePipMenu.resolve(this, namespace); }
    }

    private final Shell five = new Shell(PIP2, Five.class, FiveController.class);

    @Before public void setup() {
        XposedBridge.hooks.clear();
        XposedBridge.calls = 0;
        XposedBridge.refused = null;
        XposedBridge.throwing = false;
    }

    @Test public void bindsResolvedMembersForBothNamespacesAndArities() {
        for (String ns : new String[] {PIP, PIP2}) {
            for (Shell shell : new Shell[] {new Shell(ns, Five.class, FiveController.class),
                    new Shell(ns, Six.class, SixController.class)}) {
                PhonePipMenu menu = shell.resolve();
                assertNotNull(menu);
                assertSame(shell.view, menu.show.getDeclaringClass());
                assertEquals(shell.view == Five.class ? 5 : 6, menu.show.getParameterCount());
                assertTrue(menu.bind(actions, show));
                assertEquals(2, XposedBridge.hooks.size());
                assertSame(actions, XposedBridge.hooks.get(menu.actions));
                assertSame(show, XposedBridge.hooks.get(menu.show));
                XposedBridge.hooks.clear();
            }
        }
    }

    @Test public void rejectsUnknownMenuAndControllerBeforeHooking() {
        assertNull(PhonePipMenu.resolve(five, PIP));
        assertNull(new Shell(PIP, Five.class, SixController.class).resolve());
        assertNull(new Shell(PIP, Five.class, StaticController.class).resolve());
        assertNull(new Shell(PIP, WrongAction.class, WrongActionController.class).resolve());
        assertNull(new Shell(PIP, WrongShow.class, WrongShowController.class).resolve());
        assertEquals(0, XposedBridge.calls);
    }

    @Test public void nullHookRollsBackOnlyTheAttachedMember() {
        PhonePipMenu menu = five.resolve();
        XposedBridge.refused = menu.actions;
        assertFalse(menu.bind(actions, show));
        assertEquals(1, XposedBridge.calls);
        assertTrue(XposedBridge.hooks.isEmpty());
        XposedBridge.refused = menu.show;
        assertFalse(menu.bind(actions, show));
        assertEquals(3, XposedBridge.calls);
        assertTrue(XposedBridge.hooks.isEmpty());
    }

    @Test public void bridgeExceptionRollsBackAndPreservesFailure() {
        PhonePipMenu menu = five.resolve();
        XposedBridge.refused = menu.show;
        XposedBridge.throwing = true;
        assertThrows(IllegalStateException.class, () -> menu.bind(actions, show));
        assertTrue(XposedBridge.hooks.isEmpty());
    }

    @Test public void resizeUsesOnlyConcreteInstanceMethods() throws Exception {
        assertEquals("scheduleFinishPipBoundsChange", PhonePipMenu.resizeFinish(Scheduler.class).getName());
        assertEquals("scheduleFinishResizePip", PhonePipMenu.resizeFinish(ResizeOnly.class).getName());
        assertThrows(NoSuchMethodException.class, () -> PhonePipMenu.resizeFinish(InvalidResize.class));
    }

    @Test public void cornersUseTheShellDiagonalRatioInEitherOrientation() {
        Rect source = new Rect(0, 0, 400, 300);
        Rect smaller = new Rect(25, 70, 225, 220);
        Rect portrait = new Rect(0, 0, 300, 400);
        assertEquals(48f, SystemUiPipHook.scaledCornerRadius(24f, source, smaller), .001f);
        assertEquals(12f, SystemUiPipHook.scaledCornerRadius(24f, smaller, source), .001f);
        assertEquals(24f, SystemUiPipHook.scaledCornerRadius(24f, source, portrait), .001f);
        assertEquals(48f, SystemUiPipHook.scaledCornerRadius(24f, portrait, smaller), .001f);
        assertEquals(0f, SystemUiPipHook.scaledCornerRadius(0f, source, smaller), 0f);
    }

    @Test public void emptyBoundsLeaveTheNativeRadiusAlone() {
        Rect valid = new Rect(0, 0, 320, 180);
        assertEquals(-1f, SystemUiPipHook.scaledCornerRadius(24f, new Rect(), valid), 0f);
        assertEquals(-1f, SystemUiPipHook.scaledCornerRadius(24f, valid, new Rect(0, 0, 10, 0)), 0f);
    }

    @Test public void customDismissRequiresCompleteTransactionSupport() throws Exception {
        PhonePipMenu menu = five.resolve();
        assertEquals(Five.class.getDeclaredMethod("dismissPip"), menu.closeButton(five, PIP2));
        five.scheduler = WrongTransaction.class;
        assertNull(menu.closeButton(five, PIP2));
        five.scheduler = ResizeOnly.class;
        assertNull(menu.closeButton(five, PIP2));
        five.scheduler = Scheduler.class;
        five.transition = NativeRemoval.class;
        assertNull(menu.closeButton(five, PIP2));
        Shell noHide = new Shell(PIP2, Six.class, SixController.class);
        PhonePipMenu nativeClose = noHide.resolve();
        assertNull(nativeClose.closeButton(noHide, PIP2));
        assertTrue(nativeClose.bind(actions, show));
    }
}
