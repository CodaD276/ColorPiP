package com.local.colorpip.xposed;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** YouTube measures and paints its own caption rows. The Media3 view is unrelated. */
final class YouTubeCaptions {
    static final String PACKAGE = "com.google.android.youtube";
    private static final String WINDOW =
            "com.google.android.libraries.youtube.player.subtitles.ui.SubtitleWindowView";
    private static final Map<View, Boolean> controllers = new WeakHashMap<>();

    private YouTubeCaptions() {}

    static void install(ClassLoader loader) {
        try {
            Class<?> type = Class.forName(WINDOW, false, loader);
            Method setter = sizeSetter(type);
            if (setter == null) return;
            XposedHelpers.findAndHookMethod(type, setter.getName(), float.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    View window = (View) param.thisObject;
                    if (!window.isAttachedToWindow() || !(window.getParent() instanceof ViewGroup)) return;
                    ViewGroup parent = (ViewGroup) window.getParent();
                    if (!controllers.computeIfAbsent(parent, v -> dispatchesSize(v.getClass(), type))) return;
                    if (!AppPipHook.adaptiveCaptionWindow(parent)) return;
                    // Every parent measurement sends the original sp again, before any
                    // player-specific text multipliers. Never read back the rendered size.
                    float sp = (float) param.args[0];
                    int width = parent.getMeasuredWidth(), height = parent.getMeasuredHeight();
                    if (!(sp > 0f) || !Float.isFinite(sp) || width <= 0 || height <= 0) return;
                    float lengthDp = Math.max(width, height) / parent.getResources().getDisplayMetrics().density;
                    if (lengthDp < 330f) param.args[0] = sp * Math.max(.60f, lengthDp / 330f);
                }
            });
        } catch (ClassNotFoundException | LinkageError | RuntimeException unavailable) {
            // Other builds can use a different renderer. Leave those on the host path.
        }
    }

    // Reject ambiguous shapes instead of hard-coding obfuscated member names.
    static Method sizeSetter(Class<?> type) {
        if (!ViewGroup.class.isAssignableFrom(type)) return null;
        int sizes = 0;
        for (Field f : type.getDeclaredFields()) {
            if (f.getType() == float.class && !Modifier.isStatic(f.getModifiers())) sizes++;
        }
        if (sizes != 1) return null;
        Method setter = null;
        for (Method m : type.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class
                    || m.getParameterCount() != 1 || m.getParameterTypes()[0] != float.class) continue;
            if (setter != null) return null;
            setter = m;
        }
        return setter;
    }

    private static boolean dispatchesSize(Class<?> parent, Class<?> type) {
        try {
            for (Class<?> c = parent; c != ViewGroup.class; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class
                            && m.getParameterCount() == 1 && m.getParameterTypes()[0] == type) return true;
                }
            }
        } catch (LinkageError | RuntimeException unavailable) {
            // A missing optional class also makes this signature check inconclusive.
        }
        return false;
    }

    // MainActivity may handle the two-argument callback without super. Confirm the
    // actual window rather than assuming that a compact player is in PiP.
    static boolean hasPinnedOwner(View parent) {
        Activity owner = PipBridgeLifecycle.extractActivity(parent.getContext());
        return owner != null && owner.isInPictureInPictureMode() && !owner.isDestroyed()
                && !owner.isFinishing() && owner.getWindow() != null
                && parent.getRootView() == owner.getWindow().getDecorView();
    }

    // Null on a config change with no base callback. Reflow only attached PiP owners.
    static void remeasure(Activity activity) {
        if (activity != null && activity.getWindow() == null) return;
        View root = activity == null ? null : activity.getWindow().getDecorView();
        for (Map.Entry<View, Boolean> entry : controllers.entrySet()) {
            View parent = entry.getKey();
            if (entry.getValue() && parent != null && parent.isAttachedToWindow()
                    && (root == null ? hasPinnedOwner(parent) : parent.getRootView() == root)) parent.requestLayout();
        }
    }
}
