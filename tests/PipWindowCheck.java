package com.local.colorpip.xposed;

import android.content.Intent;
import android.content.pm.ApplicationInfo;

import static android.media.session.PlaybackState.*;
import static com.local.colorpip.core.PipMediaActions.*;

public final class PipWindowCheck {
    private static final class Force {
        private double a = 10;
        private float value;
        private void b(float value) { this.value = value; }
    }
    private static final class Size { private Force t = new Force(); }
    private static final class Spring { private Size n = new Size(); }

    private static final class Animation {
        Object l(android.view.SurfaceControl.Transaction tx, android.graphics.RectF frame, float progress) { return null; }
    }
    private static final class Factory { Animation a() { return null; } }
    private static final class Listener {
        Animation c;
        void a(android.graphics.RectF frame, float progress) {}
    }
    private static final class StaticOwner {
        static Animation c;
        void a(android.graphics.RectF frame, float progress) {}
    }
    private static final class Collision {
        Object c;
        void a(android.graphics.RectF frame, float progress) {}
    }

    private static ClassLoader desktop(boolean older, boolean newer) {
        return new ClassLoader() {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                switch (name) {
                    case "kpa": return Factory.class;
                    case "hpa": return newer ? Listener.class : Collision.class;
                    case "zla": if (older) return Factory.class; break;
                    case "wla": if (older) return Listener.class; break;
                }
                throw new ClassNotFoundException(name);
            }
        };
    }

    private static void checkDesktop() throws ReflectiveOperationException {
        for (boolean old : new boolean[]{true, false}) {
            LauncherPipMotion.Entry entry = LauncherPipMotion.Entry.resolve(desktop(old, !old));
            assert entry.create.getReturnType() == Animation.class;
            assert entry.owner.getType() == entry.draw.getDeclaringClass();
            assert entry.submit.getDeclaringClass() == Listener.class;
        }
        for (String[] pair : new String[][]{{"dna","ana"}, {"tla","qla"}}) {
            ClassLoader stock = new ClassLoader(desktop(false,false)) {
                @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                    if (pair[0].equals(name)) return Factory.class;
                    if (pair[1].equals(name)) return Listener.class;
                    return getParent().loadClass(name);
                }
            };
            assert LauncherPipMotion.Entry.resolve(stock).submit.getDeclaringClass() == Listener.class;
        }
        ClassLoader partial = new ClassLoader(desktop(true, true)) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if ("hpa".equals(name)) return StaticOwner.class;
                return getParent().loadClass(name);
            }
        };
        assert LauncherPipMotion.Entry.resolve(partial).submit.getDeclaringClass() == Listener.class;
        try {
            LauncherPipMotion.Entry.resolve(desktop(false, false));
            throw new AssertionError("Unrelated Launcher classes selected");
        } catch (ReflectiveOperationException expected) {
            // No complete pair of matching classes.
        }
    }

    public static void main(String[] args) throws Exception {
        checkDesktop();
        LauncherPipMotion.RotationSpring rotation = LauncherPipMotion.RotationSpring.resolve(Spring.class);
        assert rotation != null;
        Spring target = new Spring();
        rotation.slow(target);
        assert target.n.t.value == 44f;
        target.n.t = null;
        rotation.slow(target);
        target.n = null;
        rotation.slow(target);
        assert LauncherPipMotion.RotationSpring.resolve(Object.class) == null;
        int launch = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED;
        assert PipReturn.launcher(Intent.ACTION_MAIN, true, false, launch);
        assert !PipReturn.launcher(Intent.ACTION_SEND, true, false, launch);
        assert !PipReturn.launcher(Intent.ACTION_VIEW, true, false, launch);
        assert !PipReturn.launcher(Intent.ACTION_MAIN, true, true, launch);
        assert !PipReturn.launcher(Intent.ACTION_MAIN, false, false, launch);
        assert !PipReturn.launcher(Intent.ACTION_MAIN, true, false, launch | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        assert !PipReturn.launcher(Intent.ACTION_MAIN, true, false, launch | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        assert PipReturn.fresh(1001, 1050);
        assert !PipReturn.fresh(1001, 9999) && !PipReturn.fresh(30, 15);
        assert PipWindow.video("tv.danmaku.bili", -1) && PipWindow.video("com.local.colorpip", -1);
        assert PipWindow.video("com.google.android.youtube", -1);
        assert PipWindow.video("unknown", ApplicationInfo.CATEGORY_VIDEO);
        assert !PipWindow.video("com.android.chrome", ApplicationInfo.CATEGORY_PRODUCTIVITY);
        assert !PipWindow.video("other", -1) && !PipWindow.video(null, ApplicationInfo.CATEGORY_VIDEO);
        assert PipWindow.ownerConfirmed(1, true, true);
        assert !PipWindow.ownerConfirmed(1, true, false);
        assert !PipWindow.ownerConfirmed(1, false, false);
        assert !PipWindow.ownerConfirmed(2, true, true);
        assert !PipWindow.ownerConfirmed(0, false, false);
        long standard = ACTION_SEEK_TO | ACTION_PLAY_PAUSE;
        assert controls(standard, STATE_PLAYING, 9000, 5000) == (PAUSE | SEEK);
        assert controls(standard, STATE_PAUSED, 9000, 5000) == (PLAY | SEEK);
        assert controls(standard, STATE_PLAYING, 0, 5000) == PAUSE;
        assert controls(standard, STATE_PAUSED, 9000, -1) == PLAY;
        assert controls(ACTION_SEEK_TO, STATE_PAUSED, 9000, 0) == SEEK;
        assert controls(ACTION_PAUSE, STATE_BUFFERING, 0, -1) == PAUSE;
        assert controls(ACTION_PLAY, STATE_PLAYING, 0, -1) == 0;
        assert controls(0, STATE_PLAYING, 5000, 345) == 0;
        assert PipCompletion.terminal(STATE_STOPPED, null, standard, 500, 500, true);
        assert !PipCompletion.terminal(STATE_PAUSED, null, standard, 500, 500, true);
        assert !PipCompletion.terminal(STATE_STOPPED, null, ACTION_SKIP_TO_NEXT, 500, 500, true);
        assert !PipCompletion.terminal(STATE_STOPPED, null, standard, 500, 500, false);
        assert !PipCompletion.terminal(STATE_STOPPED, "error", standard, 500, 500, true);
        PipWindow.Sizes sizes = new PipWindow.Sizes();
        sizes.record(0, null, .77f, 65);
        sizes.record(0, "video", .90f, 70);
        assert sizes.resolve(0, null, 40, 65, .90f) == .77f;
        assert sizes.resolve(0, "video", 40, 70, .75f) == .75f;
        assert sizes.resolve(0, "other", 40, 55, .90f) == .55f;
        assert sizes.resolve(0, "video", 40, 73, .95f) == .73f;
        assert sizes.resolve(0, null, 40, 65, .90f) == .77f;
        sizes.record(1, null, 1.5f, 65);
        assert sizes.resolve(1, null, 40, 65, 1.8f) == 1.5f;
        assert sizes.resolve(1, null, 40, 65, .90f) == .90f;
        assert sizes.resolve(0, null, 40, 65, .90f) == .77f;
        sizes.forget(null);
        assert sizes.resolve(1, null, 40, 65, 1.8f) == .65f;
        sizes.clear();
        assert sizes.resolve(0, null, 40, 65, .90f) == .65f;
        System.out.println("Launcher source, media ownership, capabilities, completion and size scopes passed");
    }
}
