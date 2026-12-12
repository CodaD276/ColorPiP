package com.local.colorpip.xposed;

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
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XSharedPreferences;

/** ColorOS Launcher 17.5.4. Shell owns the final handoff; Launcher owns the release. */
final class LauncherPipMotion {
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
        try {
            new LauncherPipMotion().bind(loader);
        } catch (ReflectiveOperationException | LinkageError e) {
            XposedBridge.log("[ColorPiP] Launcher PiP motion unavailable: " + e);
        }
    }

    private void bind(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> pip = loader.loadClass("ama");
        Class<?> spring = pip.getSuperclass();
        Method release = spring.getDeclaredMethod("j", Context.class, PointF.class);
        Method draw = pip.getDeclaredMethod("l", SurfaceControl.Transaction.class, RectF.class, float.class);
        Field display = pip.getDeclaredField("D"), rotation = pip.getDeclaredField("M"),
                renderer = pip.getDeclaredField("I"), activity = pip.getDeclaredField("z");
        for (Field field : new Field[]{display,rotation,renderer,activity}) field.setAccessible(true);
        Field source = pip.getDeclaredField("B"), task = pip.getDeclaredField("C"),
                overlay = pip.getDeclaredField("P"), leash = pip.getDeclaredField("A");
        for (Field field : new Field[]{source, task, overlay, leash}) field.setAccessible(true);
        Field homeRect = spring.getDeclaredField("f");
        homeRect.setAccessible(true);
        Method finished = spring.getDeclaredMethod("h");
        Method rotated = renderer.getType().getDeclaredMethod("d",SurfaceControl.Transaction.class,
                SurfaceControl.class, Rect.class, Rect.class, Rect.class, float.class, float.class, float.class);
        XSharedPreferences prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE,PipConstants.PREFS_NAME);
        Class<?> builder = loader.loadClass("zla");
        Field builderContext = builder.getDeclaredField("a"), component = builder.getDeclaredField("c");
        builderContext.setAccessible(true);
        component.setAccessible(true);
        XposedBridge.hookMethod(builder.getDeclaredMethod("a"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                ActivityInfo info = (ActivityInfo)component.get(p.thisObject);
                if (info == null || !PipConstants.isBiliFamilyPackage(info.packageName)) return;
                prefs.reload();
                PipConfig cfg = PipConfig.resolve(prefs, info.packageName);
                if (!cfg.globalEnabled || !cfg.fallbackNativePip) return;
                Context ctx = (Context)builderContext.get(p.thisObject);
                ctx.sendBroadcast(new android.content.Intent(PipConstants.ACTION_PIP_ENTRY_COMMITTED)
                        .setPackage(info.packageName).addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra("activity", info.name).putExtra("time", SystemClock.uptimeMillis()));
            }
        });
        SurfaceUpdates updates = new SurfaceUpdates(loader);
        updates.install();
        XposedBridge.hookMethod(release,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!pip.isInstance(p.thisObject)) return;
                updates.discard();
                animator = null;
                croppedSurface = null;
                Context ctx = (Context)p.args[0];
                prefs.reload();
                ActivityInfo info = (ActivityInfo)activity.get(p.thisObject);
                PipConfig cfg = PipConfig.resolve(prefs,info.packageName);
                if (!cfg.globalEnabled
                        || !ValueAnimator.areAnimatorsEnabled()) return;
                PointF v = (PointF)p.args[1];
                if (!Float.isFinite(v.x) || !Float.isFinite(v.y)) return;
                animator = p.thisObject;
                if (rotation.getInt(animator) == 0 && PipConstants.isBiliFamilyPackage(info.packageName)
                        && overlay.get(animator) == null) {
                    Rect picture = (Rect)source.get(animator);
                    Rect bounds = (Rect)task.get(animator);
                    if (!picture.isEmpty() && bounds.contains(picture) && !bounds.equals(picture)) {
                        videoCrop.set(picture);
                        croppedSurface = (SurfaceControl)leash.get(animator);
                    }
                }
                boolean nativeMotion = cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE;
                int turn = rotation.getInt(animator);
                groupSurfaceUpdates = !nativeMotion;
                slowRotation = !nativeMotion && (turn == 1 || turn == 3);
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
                Object sizeSpring = XposedHelpers.getObjectField(animator, "n");
                if (sizeSpring == null) return;
                Object force = XposedHelpers.getObjectField(sizeSpring, "t");
                double omega = ((Number)XposedHelpers.getObjectField(force, "a")).doubleValue();
                // Rotation and size share this native spring. Extend both by ~50%.
                XposedHelpers.callMethod(force, "b", (float)(omega * omega * 0.44));
            }
        });
        XposedBridge.hookMethod(draw,new XC_MethodHook() {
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
        });
        XposedBridge.hookMethod(rotated,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (rotatedRenderer==p.thisObject) {
                    p.args[6]=(float)p.args[6]+offset[0];
                    p.args[7]=(float)p.args[7]+offset[1];
                }
            }
        });
        Method atRest = spring.getDeclaredMethod("g");
        XposedBridge.hookMethod(finished,new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (animator == p.thisObject && updates.pending != null && Boolean.TRUE.equals(atRest.invoke(animator)))
                    updates.run();
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (animator==p.thisObject && Boolean.FALSE.equals(XposedHelpers.getObjectField(animator,"o"))) {
                    animator = null;
                    croppedSurface = null;
                }
            }
        });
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

        SurfaceUpdates(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> listener = loader.loadClass("wla");
            owner = listener.getDeclaredField("c");
            owner.setAccessible(true);
            submit = listener.getDeclaredMethod("a", RectF.class, float.class);
            submit.setAccessible(true);
            Class<?> clock = android.view.Choreographer.class;
            schedule = clock.getMethod("postCallback", int.class, Runnable.class, Object.class);
            traversal = clock.getField("CALLBACK_TRAVERSAL").getInt(null);
        }

        void install() {
            XposedBridge.hookMethod(submit, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    if (running || animator == null || !groupSurfaceUpdates || owner.get(p.thisObject) != animator) return;
                    if (!scheduled) {
                        schedule.invoke(android.view.Choreographer.getInstance(), traversal, SurfaceUpdates.this, null);
                        scheduled = true;
                    }
                    latest.set((RectF)p.args[0]);
                    progress = (float)p.args[1];
                    pending = p.thisObject;
                    p.setResult(null);
                }
            });
        }

        void discard() { pending = null; }

        @Override public void run() {
            scheduled = false;
            Object target = pending;
            if (target == null) return;
            pending = null;
            running = true;
            try {
                if (owner.get(target) == animator) submit.invoke(target, latest, progress);
            } catch (ReflectiveOperationException e) {
                XposedBridge.log(e);
            } finally {
                running = false;
            }
        }
    }

}
