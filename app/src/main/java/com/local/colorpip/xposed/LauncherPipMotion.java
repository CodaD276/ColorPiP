package com.local.colorpip.xposed;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.SurfaceControl;
import android.animation.ValueAnimator;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Verified ColorOS Launcher entry signatures. Shell owns the final handoff; Launcher owns the release. */
final class LauncherPipMotion {
    private volatile boolean enabled;
    private Object animator;
    private long start;
    private float speed, limit;
    private boolean slowRotation;
    private boolean groupSurfaceUpdates;
    private boolean trace;
    private final RectF frame = new RectF();
    private final float[] offset = new float[2];
    private Object rotatedRenderer;
    private final Rect videoCrop = new Rect();
    private SurfaceControl croppedSurface;

    static void install(ClassLoader loader) {
        boolean attached = false;
        try {
            attached = new LauncherPipMotion().bind(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            XposedBridge.log("[ColorPiP] Launcher PiP motion unavailable: " + e);
        }
        // An unsupported Launcher still reports the loaded build with ready=false.
        final boolean ready = attached;
        try {
            XposedHelpers.findAndHookMethod(Instrumentation.class, "callApplicationOnCreate", Application.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            Application app = (Application) param.args[0];
                            if (param.getThrowable() == null && "com.android.launcher".equals(app.getPackageName()))
                                ProcessProbe.registerOnly(app, ready);
                        }
                    });
        } catch (RuntimeException | LinkageError e) {
            XposedBridge.log("[ColorPiP] Launcher diagnostics unavailable: " + e);
        }
    }

    // These class names are reused by unrelated code on other Launcher builds.
    // The factory return type and the listener owner must identify the same animator.
    static final class Entry {
        final Method create;
        final Field owner;
        final Method submit;
        final Method draw;

        private static final String ANIMATOR = "com.android.quickstep.util.SwipePipToHomeAnimator";

        private Entry(ClassLoader loader, String factory, String listener)
                throws ReflectiveOperationException {
            // On the named Launcher the animator submits its own RectF. The generated
            // OnUpdateListener class is an implementation detail, not a stable entry.
            boolean direct = listener == null;
            create = loader.loadClass(factory).getDeclaredMethod(direct ? "build" : "a");
            Class<?> type = create.getReturnType();
            Class<?> callback = loader.loadClass(direct ? ANIMATOR : listener);
            owner = direct ? null : callback.getDeclaredField("c");
            submit = callback.getDeclaredMethod(direct ? "onAnimationUpdate" : "a", RectF.class, float.class);
            if (type == Object.class || type != (direct ? callback : owner.getType())
                    || submit.getReturnType() != void.class || Modifier.isStatic(create.getModifiers())
                    || (!direct && Modifier.isStatic(owner.getModifiers())) || Modifier.isStatic(submit.getModifiers()))
                throw new NoSuchMethodException("Inconsistent Launcher PiP types");
            draw = type.getDeclaredMethod(direct ? "onAnimationUpdate" : "l",
                    SurfaceControl.Transaction.class, RectF.class, float.class);
            if (Modifier.isStatic(draw.getModifiers()) || draw.getReturnType().isPrimitive())
                throw new NoSuchMethodException("Unexpected launcher draw signature");
        }

        private Field field(Class<?> type, String obfuscated, String named, Class<?> expected)
                throws NoSuchFieldException {
            Field f = type.getDeclaredField(owner == null ? named : obfuscated);
            if (Modifier.isStatic(f.getModifiers()) || (expected == null ? f.getType().isPrimitive()
                    : f.getType() != expected)) throw new NoSuchFieldException(f.toString());
            f.setAccessible(true);
            return f;
        }

        private Method method(Class<?> type, String obfuscated, String named, Class<?> result,
                              Class<?>... args) throws NoSuchMethodException {
            Method m = type.getDeclaredMethod(owner == null ? named : obfuscated, args);
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != result)
                throw new NoSuchMethodException(m.toString());
            return m;
        }

        static Entry resolve(ClassLoader loader) throws ReflectiveOperationException {
            // Different APKs can share a display version but use different obfuscation.
            for (String[] pair : new String[][] {
                    {"kpa", "hpa"}, // 17.6.4
                    {"dna", "ana"}, // 17.6.3 in PMX110 17.0.2.301
                    {"zla", "wla"}, // 17.5.4
                    {"tla", "qla"}  // 17.5.4 in PMX110 17.0.1.202
            }) {
                try { return new Entry(loader, pair[0], pair[1]); }
                catch (ReflectiveOperationException | LinkageError mismatch) { /* check the next pair */ }
            }
            return new Entry(loader, ANIMATOR + "$Builder", null);
        }
    }

    private boolean bind(ClassLoader loader) throws ReflectiveOperationException {
        Entry entry = Entry.resolve(loader);
        Class<?> pip = entry.create.getReturnType();
        Class<?> spring = pip.getSuperclass();
        // Resolve both Launcher layouts once, before any callback can claim a gesture.
        Method release = entry.method(spring, "j", "start", void.class, Context.class, PointF.class);
        Field display = entry.field(pip, "D", "mHomeToWindowPositionMap", Matrix.class);
        Field rotation = entry.field(pip, "M", "mFromRotation", int.class);
        Field renderer = entry.field(pip, "I", "mSurfaceTransactionHelper", null);
        Field activity = entry.field(pip, "z", "mActivityInfo", ActivityInfo.class);
        Field source = entry.field(pip, "B", "mSourceRectHint", Rect.class);
        Field task = entry.field(pip, "C", "mAppBounds", Rect.class);
        Field overlay = entry.field(pip, "P", "mPipContentOverlay", null);
        Field leash = entry.field(pip, "A", "mLeash", SurfaceControl.class);
        Field homeRect = entry.field(spring, "f", "mCurrentRect", RectF.class);
        Method finished = entry.method(spring, "h", "maybeOnEnd", void.class);
        Method cancel = entry.owner == null ? entry.method(spring, "", "cancel", void.class) : null;
        if (!"android.window.PictureInPictureSurfaceTransaction".equals(entry.draw.getReturnType().getName()))
            throw new NoSuchMethodException("Unexpected launcher transaction type");
        Method rotated = entry.method(renderer.getType(), "d", "scaleAndRotate", entry.draw.getReturnType(),
                SurfaceControl.Transaction.class, SurfaceControl.class, Rect.class, Rect.class, Rect.class,
                float.class, float.class, float.class);
        Class<?> builder = entry.create.getDeclaringClass();
        Field builderContext = entry.field(builder, "a", "mContext", Context.class);
        Field component = entry.field(builder, "c", "mActivityInfo", ActivityInfo.class);
        Method atRest = entry.method(spring, "g", "isEnded", boolean.class);
        atRest.setAccessible(true);
        Field running = entry.field(spring, "o", "mAnimsStarted", boolean.class);
        RotationSpring rotationSpring = RotationSpring.resolve(spring, entry.owner == null);
        SurfaceUpdates updates = new SurfaceUpdates(entry);
        // The legacy bridge may return null on native attachment failure. Keep
        // attempting all hooks, but only report a complete pipeline as ready.
        boolean installed = XposedBridge.hookMethod(entry.create, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled) return;
                ActivityInfo info = (ActivityInfo)component.get(p.thisObject);
                if (info == null || !PipConstants.isBiliFamilyPackage(info.packageName)) return;
                PipConfig cfg = HookPreferences.read(info.packageName);
                if (!cfg.globalEnabled || !cfg.fallbackNativePip) return;
                Context ctx = (Context)builderContext.get(p.thisObject);
                ctx.sendBroadcast(new android.content.Intent(PipConstants.ACTION_PIP_ENTRY_COMMITTED)
                        .setPackage(info.packageName).addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra("activity", info.name).putExtra("time", SystemClock.uptimeMillis()));
            }
        }) != null;
        installed &= updates.install();
        installed &= XposedBridge.hookMethod(release,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!enabled || !pip.isInstance(p.thisObject)) return;
                updates.discard();
                animator = null;
                croppedSurface = null;
                Context ctx = (Context)p.args[0];
                ActivityInfo info = (ActivityInfo)activity.get(p.thisObject);
                if (info == null) return;
                PipConfig cfg = HookPreferences.read(info.packageName);
                if (!cfg.globalEnabled
                        || !ValueAnimator.areAnimatorsEnabled()) return;
                PointF v = (PointF)p.args[1];
                if (!Float.isFinite(v.x) || !Float.isFinite(v.y)) return;
                animator = p.thisObject;
                if (rotation.getInt(animator) == 0 && PipConstants.isBiliFamilyPackage(info.packageName)
                        && overlay.get(animator) == null) {
                    Rect picture = (Rect)source.get(animator);
                    Rect bounds = (Rect)task.get(animator);
                    if (picture != null && bounds != null && !picture.isEmpty()
                            && bounds.contains(picture) && !bounds.equals(picture)) {
                        videoCrop.set(picture);
                        croppedSurface = (SurfaceControl)leash.get(animator);
                    }
                }
                boolean nativeMotion = cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE;
                int turn = rotation.getInt(animator);
                groupSurfaceUpdates = !nativeMotion;
                slowRotation = rotationSpring != null && !nativeMotion && (turn == 1 || turn == 3);
                if (nativeMotion && croppedSurface == null) { animator = null; return; }
                start = SystemClock.uptimeMillis();
                // Launcher supplies px/ms. Both landscape gestures move towards the top of Home.
                speed = nativeMotion ? 0f : (float)Math.hypot(v.x,v.y);
                limit = Math.min(ctx.getResources().getDisplayMetrics().widthPixels,
                        ctx.getResources().getDisplayMetrics().heightPixels)*.13f;
                trace = android.util.Log.isLoggable("ColorPiPMotion", android.util.Log.VERBOSE);
                if (trace) XposedBridge.log("[ColorPiP] release " + info.packageName + " rot=" + rotation.getInt(animator) + " px/ms=" + speed);
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (animator != p.thisObject || !slowRotation) return;
                try {
                    rotationSpring.slow(animator);
                } catch (ReflectiveOperationException ignored) {
                    slowRotation = false;
                }
            }
        }) != null;
        installed &= XposedBridge.hookMethod(entry.draw,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (animator != p.thisObject) return;
                float fraction = (float)p.args[2];
                if (fraction < 0f) return;
                float t = (SystemClock.uptimeMillis()-start)/320f;
                t = Math.min(1f,t);
                // Outward initial tangent, zero displacement and slope at settlement.
                float tail = 1f-t;
                float amplitude = Math.min(speed*320f,limit*6.75f);
                float lift = amplitude*t*tail*tail*(1f-fraction)*(1f-fraction);
                // The spring rect is in the outgoing display axes until the handoff.
                int turn = rotation.getInt(animator);
                offset[0] = turn == 1 ? -lift : turn == 3 ? lift : 0f;
                offset[1] = turn == 1 || turn == 3 ? 0f : -lift;
                if (trace) {
                    RectF pose = (RectF)homeRect.get(animator);
                    android.util.Log.v("ColorPiPMotion", "pose " + (SystemClock.uptimeMillis()-start)
                            + " " + (pose.centerX()+offset[0]) + " " + (pose.centerY()+offset[1]) + " " + fraction
                            + " " + lift);
                }
                if (lift == 0f) return;
                ((Matrix)display.get(animator)).mapVectors(offset);
                frame.set((RectF)p.args[1]);
                frame.offset(offset[0],offset[1]);
                p.args[1]=frame;
                if (turn != 0) rotatedRenderer=renderer.get(animator);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                rotatedRenderer = null;
                // Keep the native transform, but expose only video pixels from release.
                // At settlement the native and video crops already coincide.
                if (animator == p.thisObject && croppedSurface != null && p.getResult() != null
                        && (float)p.args[2] < 1f && croppedSurface.isValid()) {
                    ((SurfaceControl.Transaction)p.args[0]).setCrop(croppedSurface, videoCrop);
                }
            }
        }) != null;
        installed &= XposedBridge.hookMethod(rotated,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (rotatedRenderer==p.thisObject) {
                    p.args[6]=(float)p.args[6]+offset[0];
                    p.args[7]=(float)p.args[7]+offset[1];
                }
            }
        }) != null;
        if (cancel != null) installed &= XposedBridge.hookMethod(cancel, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (animator == p.thisObject) {
                    updates.discard();
                    animator = null;
                    croppedSurface = null;
                }
            }
        }) != null;
        installed &= XposedBridge.hookMethod(finished,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (animator == p.thisObject && updates.pending != null && Boolean.TRUE.equals(atRest.invoke(animator)))
                    updates.flush();
            }
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (animator == p.thisObject && !running.getBoolean(animator)) {
                    updates.discard();
                    animator = null;
                    croppedSurface = null;
                }
            }
        }) != null;
        XposedBridge.log("[ColorPiP] Launcher PiP motion " + (installed ? "ready " : "incomplete ")
                + PipConstants.MODULE_VERSION_NAME + " (" + pip.getName() + ")");
        // A partial installation must never take ownership of a surface or a gesture.
        enabled = installed;
        return installed;
    }

    /** Optional on launchers where the rotation spring has a different ABI. */
    static final class RotationSpring {
        private final Field size, force, frequency;
        private final Method stiffness;

        private RotationSpring(Class<?> spring, boolean named) throws ReflectiveOperationException {
            size = spring.getDeclaredField(named ? "mRectScaleAnim" : "n");
            force = size.getType().getDeclaredField(named ? "x" : "t");
            frequency = force.getType().getDeclaredField("a");
            stiffness = force.getType().getDeclaredMethod("b", float.class);
            if (frequency.getType() != double.class || stiffness.getReturnType() != void.class)
                throw new NoSuchMethodException("Unexpected spring types");
            size.setAccessible(true);
            force.setAccessible(true);
            frequency.setAccessible(true);
            stiffness.setAccessible(true);
        }

        static RotationSpring resolve(Class<?> spring) {
            return resolve(spring, false);
        }

        static RotationSpring resolve(Class<?> spring, boolean named) {
            try { return new RotationSpring(spring, named); }
            catch (ReflectiveOperationException | SecurityException | LinkageError missing) { return null; }
        }

        void slow(Object animator) throws ReflectiveOperationException {
            Object current = size.get(animator);
            Object target = current == null ? null : force.get(current);
            if (target == null) return;
            double omega = frequency.getDouble(target);
            stiffness.invoke(target, (float)(omega * omega * .44));
        }
    }

    /** Launcher updates X, Y and size separately during its animation callbacks.
     * Submit their latest combined pose in the traversal phase of that same vsync. */
    private final class SurfaceUpdates implements Runnable {
        private final Method submit, schedule;
        private final int traversal;
        private final Field owner;
        private final RectF latest = new RectF();
        private Object pending;
        private float progress;
        private boolean scheduled, running;

        SurfaceUpdates(Entry entry) throws ReflectiveOperationException {
            owner = entry.owner;
            if (owner != null) owner.setAccessible(true);
            submit = entry.submit;
            submit.setAccessible(true);
            Class<?> clock = android.view.Choreographer.class;
            schedule = clock.getMethod("postCallback", int.class, Runnable.class, Object.class);
            traversal = clock.getField("CALLBACK_TRAVERSAL").getInt(null);
        }

        boolean install() {
            return XposedBridge.hookMethod(submit, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    if (running || animator == null || !groupSurfaceUpdates || !isCurrent(p.thisObject)) return;
                    if (!scheduled) {
                        schedule.invoke(android.view.Choreographer.getInstance(), traversal, SurfaceUpdates.this, null);
                        scheduled = true;
                    }
                    latest.set((RectF)p.args[0]);
                    progress = (float)p.args[1];
                    pending = p.thisObject;
                    p.setResult(null);
                }
            }) != null;
        }

        private boolean isCurrent(Object target) throws IllegalAccessException {
            return (owner == null ? target : owner.get(target)) == animator;
        }

        void discard() { pending = null; }

        @Override public void run() {
            scheduled = false;
            flush();
        }

        void flush() {
            Object target = pending;
            if (target == null) return;
            pending = null;
            running = true;
            try {
                if (isCurrent(target)) submit.invoke(target, latest, progress);
            } catch (ReflectiveOperationException e) {
                XposedBridge.log(e);
            } finally {
                running = false;
            }
        }
    }

}
