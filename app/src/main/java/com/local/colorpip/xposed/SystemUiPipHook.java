package com.local.colorpip.xposed;

import com.local.colorpip.core.PipDisplay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.local.colorpip.core.ConfigSignals;
import android.os.SystemClock;
import android.util.Size;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.local.colorpip.core.DiagLogBuffer;
import com.local.colorpip.core.PipSizing;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.core.PipPlaybackTimeline;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.ui.IosLiquidGlassDrawable;
import com.local.colorpip.ui.IosPipLayoutMetrics;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hooks ColorOS WMShell phone PiP components inside com.android.systemui:
 *  - PipBoundsState: tracks active PiP package
 *  - PipDisplayLayoutState: custom edge margins
 *  - PhoneSizeSpecSource: min / default / max width scaling bounds
 *  - PipSurfaceTransactionHelper: locked G2 smooth corner radius
 *  - PipMotionHelper: iOS spring stiffness/damping and fling friction
 *  - PipSnapAlgorithm: iOS smart magnetic snap / free-float positioning
 *  - PhonePipMenuController: custom seek (-Ns / Play-Pause / +Ns) via MediaSession
 */
public final class SystemUiPipHook {

    private static final String TAG = ColorPiPHook.TAG + "[SysUI] ";
    private static final long PREFS_RELOAD_INTERVAL_MS = 5000L;
    private static final int TAG_MENU_LIGHT = 0x494f4c54;
    private static final int TAG_GLASS_PRESS_ANIMATOR = 0x494F5041;
    private static final int TAG_SPRING_BOUND = 0x53505247;
    private static final int TAG_SKIP_DIR = 0x494F5344;
    private static final int TAG_IOS_EXPAND_BTN = 0x494F5345;
    private static final int TAG_IOS_PROGRESS_TRACK = 0x494F5350;
    private static final int TAG_IOS_PROGRESS_FILL = 0x494F5346;
    private static final int TAG_ORIG_STYLE = 0x494F534F;
    private static final int TAG_MENU_RESIZE_BOUND = 0x5C010007;
    private static final int TAG_LAST_MENU_WIDTH = 0x5C010008;
    private static final int TAG_LAST_MENU_HEIGHT = 0x5C010009;
    private static final int TAG_LAST_MENU_STYLE_SIG = 0x5C01000A;
    private static final int TAG_LAST_METRICS = 0x5C01000B;
    private static final int TAG_GLASS_RENDER_MODE = 0x5C01000C;
    private static final int TAG_EXPANDING = 0x5C01000F;
    private static final int TAG_MENU_INTENDED_ACTIVE = 0x5C01000D;
    private static final int TAG_ORIGINAL_ACTION = 0x5C01000E;
    private static final float FALLBACK_G2_WEIGHT = 2.45f;

    private static final class OrigMenuSnapshot {
        View viewRoot;
        Drawable origViewRootBg;
        Drawable origMenuBgDrawable;
        Drawable origMenuContainerBg;
        ViewGroup.LayoutParams dismissLp;
        int dismissPadL, dismissPadT, dismissPadR, dismissPadB;
        Drawable dismissBg;
        float dismissElevation, dismissZ;
        Drawable dismissSrc;
        int settingsVis;
        View stockExpandContainer;
        int stockExpandVis;
        ViewGroup.LayoutParams actionsContainerLp;
        int actionsPadL, actionsPadT, actionsPadR, actionsPadB;
        boolean actionsClipChildren, actionsClipToPadding;
    }

    private static final class OriginalAction {
        final ViewGroup.LayoutParams layout;
        final Rect padding;
        final Drawable background;
        final ImageView.ScaleType scaleType;
        final ColorStateList tint;
        final float elevation, translationZ;

        OriginalAction(View view) {
            elevation = view.getElevation(); translationZ = view.getTranslationZ();
            layout = cloneLayoutParams(view.getLayoutParams());
            padding = new Rect(view.getPaddingLeft(), view.getPaddingTop(),
                    view.getPaddingRight(), view.getPaddingBottom());
            background = view.getBackground();
            ImageView image = view instanceof ImageView ? (ImageView)view : null;
            scaleType = image == null ? null : image.getScaleType();
            tint = image == null ? null : image.getImageTintList();
        }

        void restore(View view) {
            if (layout != null) view.setLayoutParams(cloneLayoutParams(layout));
            clearPressMotion(view);
            view.setElevation(elevation); view.setTranslationZ(translationZ);
            view.setBackground(background);
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
            if (view instanceof ImageView) {
                ImageView image = (ImageView)view;
                image.setScaleType(scaleType);
                image.setImageTintList(tint);
            }
            view.setTag(TAG_GLASS_RENDER_MODE, null);
            view.setTag(TAG_ORIGINAL_ACTION, null);
        }
    }

    private static XSharedPreferences prefs;
    private static ClassLoader sysUiClassLoader;
    private static volatile long lastReloadMs;
    private static volatile String activePipPkg;
    private static volatile PipConfig cachedConfig = PipConfig.defaults();
    private static boolean loggedG2Corner;
    private static final String EXTRA_SESSION = "colorpip.media.session";
    private static final PipPlaybackTimeline PLAYBACK = new PipPlaybackTimeline();
    private static final String PIP2 = "com.android.wm.shell.pip2";
    private static final String LEGACY_PIP = "com.android.wm.shell.pip";
    private static volatile String activeShell = "";
    private static boolean pip2Available, legacyAvailable;
    private static volatile float lastRememberedSizeFraction = -1f;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> IN_OVERLAY_FADEOUT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_AUTO_ENTER_BUTTON_NAV = new ThreadLocal<>();
    private static final Map<String, Integer> MODULE_ICON_RES_CACHE = new HashMap<>();
    private static final AtomicBoolean MENU_RECEIVER_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean CONFIG_RECEIVER_REGISTERED = new AtomicBoolean(false);
    private static volatile WeakReference<Object> activeTouchHandlerRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeBoundsStateRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeSurfaceHelperRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeMotionHelperRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeMenuControllerRef = new WeakReference<>(null);

    private SystemUiPipHook() {}

    public static void install(ClassLoader cl) {
        sysUiClassLoader = cl;
        prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
        reloadConfig(true);
        pip2Available = hasPhoneMenu(cl, PIP2);
        legacyAvailable = hasPhoneMenu(cl, LEGACY_PIP);
        Class<?> application = XposedHelpers.findClassIfExists("com.android.systemui.SystemUIApplication", cl);
        if (application != null) {
            XposedBridge.hookAllMethods(application, "onCreate", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Context) ensureConfigReceiver((Context) param.thisObject);
                }
            });
        }
        if (!pip2Available && !legacyAvailable) {
            XposedBridge.log(TAG + "No compatible phone PiP menu in this SystemUI");
            return;
        }
        String initMsg = "Installing phone PiP hooks v" + PipConstants.MODULE_VERSION_NAME
                + " (PiP2=" + pip2Available + ", legacy=" + legacyAvailable + ")";
        XposedBridge.log(TAG + initMsg);
        DiagLogBuffer.record("[SysUI]", initMsg);

        hookBoundsState(cl);
        hookDisplayLayoutState(cl);
        hookSizeSpecSource(cl);
        hookDoubleTapResize(cl);
        hookSnapAlgorithm(cl);
        if (pip2Available) {
            hookPhoneShell(cl, PIP2);
            hookRotationSizing(cl);
            hookDoubleTapPlayPause(cl);
            hookDesktopFreeFloat(cl);
            hookMotionHelper(cl);
            hookDismissTarget(cl);
            hookResizeTransitionSmoothness(cl);
            hookPipTransition(cl);
        }
        if (legacyAvailable) hookPhoneShell(cl, LEGACY_PIP);
    }

    private static boolean hasPhoneMenu(ClassLoader loader, String namespace) {
        Class<?> menu = XposedHelpers.findClassIfExists(namespace + ".phone.PipMenuView", loader);
        Class<?> controller = XposedHelpers.findClassIfExists(namespace + ".phone.PhonePipMenuController", loader);
        if (menu == null || controller == null || !ViewGroup.class.isAssignableFrom(menu)) return false;
        try {
            menu.getDeclaredMethod("updateActionViews", int.class, Rect.class);
            menu.getDeclaredMethod("showMenu", int.class, Rect.class, boolean.class, boolean.class, boolean.class);
            controller.getDeclaredField("mPipMenuView");
            return true;
        } catch (ReflectiveOperationException | LinkageError missing) {
            return false;
        }
    }

    private static boolean hasActionResolver(Class<?> controller) {
        try {
            return List.class.isAssignableFrom(controller.getDeclaredMethod("resolveMenuActions").getReturnType());
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }

    private static void hookPhoneShell(ClassLoader loader, String namespace) {
        hookSurfaceHelper(loader, namespace);
        hookTouchHandler(loader, namespace);
        hookMenuController(loader, namespace);
        hookMenuViewAnimations(loader, namespace);
    }

    private static PipConfig getConfig() {
        return cachedConfig;
    }

    private static PipConfig reloadConfig(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && (now - lastReloadMs) < PREFS_RELOAD_INTERVAL_MS) {
            return cachedConfig;
        }
        lastReloadMs = now;
        try {
            if (prefs != null) {
                File f = prefs.getFile();
                if (f != null && f.canRead()) {
                    prefs.reload();
                    cachedConfig = PipConfig.resolve(prefs, activePipPkg);
                }
            }
        } catch (Throwable ignored) {}
        return cachedConfig;
    }

    private static void hookBoundsState(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PipBoundsState", cl);
            if (cls == null) {
                return;
            }
            // ColorOS rejects a fling above half the display area even if the PiP
            // already has that exact size. Accept a move of this configured window
            // within its current travel bounds so Shell commits the same frame as WM.
            XposedBridge.hookAllMethods(cls, "isOversizedPipBounds", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.getResult()) || param.args.length != 2
                            || !(param.args[0] instanceof Rect) || !(param.args[1] instanceof Rect)
                            || !getConfig().globalEnabled) return;
                    Object state = activeBoundsStateRef.get();
                    if (state == null) return;
                    Rect destination = (Rect) param.args[0];
                    Rect display = (Rect) param.args[1];
                    if (!display.contains(destination) || !display.equals(callMethodZero(state, "getDisplayBounds"))) return;
                    Object current = callMethodZero(state, "getBounds");
                    Object travel = callMethodZero(state, "getMovementBounds");
                    Object maximum = callMethodZero(state, "getMaxSize");
                    if (current instanceof Rect && travel instanceof Rect && maximum instanceof Point
                            && isMoveOfConfiguredPip(destination, (Rect) current, (Rect) travel, (Point) maximum)) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
            XposedBridge.hookAllMethods(cls, "setBoundsStateForEntry", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    activeBoundsStateRef = new WeakReference<>(param.thisObject);
                    // ColorOS also calls this for bounds recalculation in a live task.
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof ComponentName) {
                        ComponentName cn = (ComponentName) param.args[0];
                        if (!cn.getPackageName().equals(activePipPkg)) {
                            PLAYBACK.newTask();
                            if (glassMenu != null) concealMenuGlass(glassMenu, 0);
                        }
                        activePipPkg = cn.getPackageName();
                        PipConfig cfg = reloadConfig(true);
                        XposedBridge.log(TAG + "PiP entry pkg=" + activePipPkg
                                + " corner=" + cfg.cornerRadiusDp + "dp"
                                + " size=[" + cfg.minWidthPct + "," + cfg.defaultWidthPct + "," + cfg.maxWidthPct + "]%"
                                + " freeFloat=" + cfg.freeFloat
                                + " seek=" + cfg.seekStepSec + "s");
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookBoundsState error: " + t);
        }
    }

    static boolean isMoveOfConfiguredPip(Rect destination, Rect current, Rect travel, Point maximum) {
        return !destination.isEmpty() && destination.width() == current.width()
                && destination.height() == current.height()
                && destination.width() <= maximum.x && destination.height() <= maximum.y
                && destination.left >= travel.left && destination.left <= travel.right
                && destination.top >= travel.top && destination.top <= travel.bottom;
    }

    private static void hookDisplayLayoutState(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PipDisplayLayoutState", cl);
            if (cls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(cls, "getScreenEdgeInsets", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled) {
                        return;
                    }
                    int edgePx = dpToPx(resolveContext(param.thisObject), cfg.edgeMarginDp);
                    param.setResult(new Point(edgePx, edgePx));
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDisplayLayoutState error: " + t);
        }
    }

    // Only amend the size of Shell's rotation candidate. Shell still computes its
    // movement bounds, dock position and the transition from this same rectangle.
    private static final ThreadLocal<Object> rotatingController = new ThreadLocal<>();
    private static Object rotationTask;
    private static Size preferredRotationSize;
    private static Size appliedRotationSize;
    private static float rotationAspect;

    private static void hookRotationSizing(ClassLoader cl) {
        Class<?> controller = XposedHelpers.findClassIfExists(
                "com.android.wm.shell.pip2.phone.PipController", cl);
        Class<?> algorithm = XposedHelpers.findClassIfExists(
                "com.android.wm.shell.common.pip.PipBoundsAlgorithm", cl);
        if (controller == null || algorithm == null) return;
        try {
            XposedHelpers.findAndHookMethod(algorithm, "getMovementBounds", Rect.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object owner = rotatingController.get();
                    if (owner == null || getFieldValue(owner, "mPipBoundsAlgorithm") != param.thisObject) return;
                    Rect candidate = (Rect) param.args[0];
                    if (candidate == null || candidate.isEmpty() || candidate.left != 0 || candidate.top != 0) return;
                    Object state = getFieldValue(owner, "mPipBoundsState");
                    Object bounds = callMethodZero(state, "getBounds");
                    Object maximum = callMethodZero(state, "getMaxSize");
                    Object ratio = callMethodZero(state, "getAspectRatio");
                    Object token = callMethodZero(getFieldValue(owner, "mPipTransitionState"), "getPipTaskToken");
                    if (!(bounds instanceof Rect) || !(maximum instanceof Point) || !(ratio instanceof Float)
                            || token == null || ((Rect) bounds).isEmpty()) return;
                    Rect current = (Rect) bounds;
                    Point limit = (Point) maximum;
                    if (limit.x <= 0 || limit.y <= 0) return;
                    rotatingController.remove();
                    Size size = new Size(current.width(), current.height());
                    if (!token.equals(rotationTask) || rotationAspect != (Float) ratio || !size.equals(appliedRotationSize)) {
                        rotationTask = token;
                        rotationAspect = (Float) ratio;
                        preferredRotationSize = size;
                    }
                    double scale = Math.min(1d, Math.min((double) limit.x / preferredRotationSize.getWidth(),
                            (double) limit.y / preferredRotationSize.getHeight()));
                    int w = Math.max(1, (int) Math.round(preferredRotationSize.getWidth() * scale));
                    int h = Math.max(1, (int) Math.round(preferredRotationSize.getHeight() * scale));
                    candidate.set(0, 0, w, h);
                    appliedRotationSize = new Size(w, h);
                }
            });
            XposedHelpers.findAndHookMethod(controller, "updateBoundsOnDisplayChange", float.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (getConfig().globalEnabled) rotatingController.set(param.thisObject);
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    rotatingController.remove();
                }
            });
            Class<?> gestures = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.phone.PipResizeGestureHandler", cl);
            if (gestures != null) XposedHelpers.findAndHookMethod(gestures, "finishResize", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object last = callMethodZero(param.thisObject, "getLastResizeBounds");
                    if (last instanceof Rect && !((Rect) last).isEmpty()) appliedRotationSize = null;
                }
            });
        } catch (Throwable e) {
            XposedBridge.log(TAG + "rotation sizing unavailable: " + e);
        }
    }

    private static void hookSizeSpecSource(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PhoneSizeSpecSource", cl);
            if (cls == null) {
                return;
            }

            try {
                XposedHelpers.findAndHookMethod(cls, "getMPreferredMinimumSizePercent", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        PipConfig cfg = reloadConfig(false);
                        if (cfg.globalEnabled) {
                            param.setResult(cfg.minWidthPct / 100f);
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "getMPreferredMinimumSizePercent hook skip: " + t);
            }

            try {
                XposedHelpers.findAndHookMethod(cls, "getMPreferredDefaultSizePercent", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        PipConfig cfg = reloadConfig(false);
                        if (cfg.globalEnabled) {
                            param.setResult(resolveEffectiveDefaultFraction(cfg));
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "getMPreferredDefaultSizePercent hook skip: " + t);
            }

            XposedHelpers.findAndHookMethod(cls, "getMinSize", float.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled) {
                        return;
                    }
                    float ar = safeAspectRatio(param.args[0]);
                    Size computed = computeConfiguredSize(param.thisObject, ar, cfg.minWidthPct / 100f, false);
                    if (computed != null) {
                        param.setResult(computed);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(cls, "getDefaultSize", float.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled) {
                        return;
                    }
                    float ar = safeAspectRatio(param.args[0]);
                    Size computed = computeConfiguredSize(
                            param.thisObject, ar, cfg.rememberPipSize && lastRememberedSizeFraction > 0f
                                    ? Math.max(cfg.minWidthPct / 100f, lastRememberedSizeFraction)
                                    : cfg.defaultWidthPct / 100f, false);
                    if (computed != null) {
                        param.setResult(computed);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(cls, "getMaxSize", float.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled) {
                        return;
                    }
                    float ar = safeAspectRatio(param.args[0]);
                    Size computed = computeConfiguredSize(param.thisObject, ar, cfg.maxWidthPct / 100f, true);
                    if (computed != null) {
                        param.setResult(computed);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookSizeSpecSource error: " + t);
        }
    }

    private static Size computeConfiguredSize(Object sizeSpecSource, float aspectRatio, float fraction, boolean maximum) {
        try {
            Object layoutState = getFieldValue(sizeSpecSource, "pipDisplayLayoutState");
            if (layoutState == null) {
                return null;
            }
            Object displayBoundsObj = callMethodZero(layoutState, "getDisplayBounds");
            if (!(displayBoundsObj instanceof Rect)) {
                return null;
            }
            Rect db = (Rect) displayBoundsObj;
            int dw = db.width();
            int dh = db.height();
            int shortEdge = Math.min(dw, dh);
            if (shortEdge <= 0) {
                return null;
            }
            PipConfig cfg = getConfig();
            Context ctx = resolveContext(sizeSpecSource);
            int marginPx = dpToPx(ctx, cfg.edgeMarginDp);
            // The old 16:9 reference is the unit of size, so saved percentages still
            // produce the same landscape dimensions. Other shapes share its area.
            int safeW = Math.max(1, dw - marginPx * 2);
            int safeH = Math.max(1, dh - marginPx * 4);
            Object insets = callMethodZero(layoutState, "getInsetBounds");
            if (insets instanceof Rect && !((Rect) insets).isEmpty()) {
                safeW = Math.min(safeW, ((Rect) insets).width());
                safeH = Math.min(safeH, ((Rect) insets).height());
            }
            float density = ctx == null ? 1f : ctx.getResources().getDisplayMetrics().density;
            float textUnit = ctx == null ? 12f : android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, 12f, ctx.getResources().getDisplayMetrics());
            float limit = PipSizing.maximumFraction(dw, dh, aspectRatio, cfg.maxWidthPct / 100f);
            fraction = maximum ? limit : Math.min(fraction, limit);
            int[] size = PipSizing.dimensions(dw, dh, safeW, safeH, aspectRatio, fraction,
                    density, textUnit, cfg.allowTinyPip);
            return new Size(size[0], size[1]);
        } catch (Throwable t) {
            return null;
        }
    }

    private static float resolveEffectiveDefaultFraction(PipConfig cfg) {
        if (cfg.rememberPipSize && lastRememberedSizeFraction > 0f) {
            float minF = cfg.minWidthPct / 100f;
            float maxF = Math.max(minF, cfg.maxWidthPct / 100f);
            return Math.max(minF, Math.min(maxF, lastRememberedSizeFraction));
        }
        return cfg.defaultWidthPct / 100f;
    }

    private static void recordRememberedSize(Rect bounds) {
        if (bounds == null || bounds.width() <= 0) {
            return;
        }
        Object bs = activeBoundsStateRef.get();
        Object dbObj = (bs != null) ? callMethodZero(bs, "getDisplayBounds") : null;
        if (!(dbObj instanceof Rect)) {
            return;
        }
        Rect db = (Rect) dbObj;
        int shortEdge = Math.min(db.width(), db.height());
        if (shortEdge <= 0) {
            return;
        }
        float frac = PipSizing.fractionFor(bounds.width(), bounds.height(), shortEdge);
        if (frac > 0f && Float.isFinite(frac)) {
            lastRememberedSizeFraction = frac;
        }
    }

    private static void hookDoubleTapResize(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PipDoubleTapHelper", cl);
            if (cls == null) {
                return;
            }
            XposedBridge.hookAllMethods(cls, "nextSizeSpec", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled || cfg.doubleTapMode != PipConstants.DOUBLE_TAP_MIN_MAX
                            || param.args == null || param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    Object bs = param.args[0];
                    Object curObj = callMethodZero(bs, "getBounds");
                    if (!(curObj instanceof Rect)) {
                        return;
                    }
                    Rect curBounds = (Rect) curObj;
                    if (curBounds.width() <= 0) {
                        return;
                    }
                    Object maxObj = callMethodZero(bs, "getMaxSize");
                    if (!(maxObj instanceof Point)) return;
                    Point max = (Point) maxObj;
                    if (max.x <= 0 || max.y <= 0) return;
                    // Shell spec 1 animates to maximum. Spec 0 means normal size,
                    // which can be identical to the current (entry) size.
                    if (curBounds.width() < max.x - 1 || curBounds.height() < max.y - 1) {
                        param.setResult(1);
                        return;
                    }
                    Object minObj = callMethodZero(bs, "getMinSize");
                    if (!(minObj instanceof Point)) return;
                    Point min = (Point) minObj;
                    Object handler = activeTouchHandlerRef.get();
                    Object resize = handler == null ? null : getFieldValue(handler, "mPipResizeGestureHandler");
                    if (resize == null || min.x <= 0 || min.y <= 0) return;
                    Rect target = new Rect(curBounds.left, curBounds.top,
                            curBounds.left + min.x, curBounds.top + min.y);
                    XposedHelpers.callMethod(resize, "setUserResizeBounds", target);
                    param.setResult(2); // Shell restores these user bounds and keeps the snap position.
                }
            });
            XposedBridge.log(TAG + "Hooked PipDoubleTapHelper.nextSizeSpec for 2-state Min/Max toggle");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDoubleTapResize error: " + t);
        }
    }

    private static void hookDoubleTapPlayPause(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.phone.PipTouchHandler$DefaultPipTouchGesture", cl);
            if (cls == null) {
                return;
            }
            XposedBridge.hookAllMethods(cls, "onUp", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    PipConfig cfg = reloadConfig(false);
                    if (!cfg.globalEnabled || cfg.doubleTapMode != PipConstants.DOUBLE_TAP_PLAY_PAUSE) {
                        return;
                    }
                    if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    Object touchState = param.args[0];
                    if (!Boolean.TRUE.equals(callMethodZero(touchState, "isUserInteracting"))
                            || Boolean.TRUE.equals(callMethodZero(touchState, "isDragging"))
                            || !Boolean.TRUE.equals(callMethodZero(touchState, "isDoubleTap"))) {
                        return;
                    }
                    Object th = getFieldValue(param.thisObject, "this$0");
                    Object bs = (th != null) ? getFieldValue(th, "mPipBoundsState") : activeBoundsStateRef.get();
                    if (bs != null && Boolean.TRUE.equals(callMethodZero(bs, "isStashed"))) {
                        return; // Preserve native double-tap unstash
                    }
                    Object menu = th != null ? getFieldValue(th, "mMenuController") : null;
                    MediaController mc = currentPipMedia(menu != null ? menu : activeMenuControllerRef.get());
                    if (mc == null) {
                        return;
                    }
                    PLAYBACK.clearSeek();
                    if (isPlaying(mc.getPlaybackState())) {
                        mc.getTransportControls().pause();
                    } else {
                        mc.getTransportControls().play();
                    }
                    callMethodZero(touchState, "removeDoubleTapTimeoutCallback");
                    callMethodZero(param.thisObject, "cleanUpHighPerfSessionMaybe");
                    DiagLogBuffer.record("[SysUI]", "Double-tap toggled Play/Pause");
                    param.setResult(Boolean.TRUE);
                }
            });
            XposedBridge.log(TAG + "Hooked DefaultPipTouchGesture.onUp for Double-Tap Play/Pause");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDoubleTapPlayPause error: " + t);
        }
    }

    private static void hookSurfaceHelper(final ClassLoader cl, String namespace) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    namespace + ".PipSurfaceTransactionHelper", cl);
            if (cls == null) {
                return;
            }

            XposedBridge.hookAllMethods(cls, "round", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    activeSurfaceHelperRef = new WeakReference<>(param.thisObject);
                    PipConfig cfg = getConfig();
                    if (cfg.globalEnabled) {
                        int px = dpToPx(resolveContext(param.thisObject), cfg.cornerRadiusDp);
                        CORNERS.set(param.thisObject, "mCornerRadius", px);
                    }
                }
            });
            if (PIP2.equals(namespace)) {
                XposedBridge.hookAllMethods(cls, "getCornerRadius", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        activeSurfaceHelperRef = new WeakReference<>(param.thisObject);
                        PipConfig cfg = getConfig();
                        if (cfg.globalEnabled) {
                            int px = dpToPx(resolveContext(param.thisObject), cfg.cornerRadiusDp);
                            param.setResult(px);
                        }
                    }
                });

                XposedBridge.hookAllMethods(cls, "reloadResources", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        activeSurfaceHelperRef = new WeakReference<>(param.thisObject);
                        PipConfig cfg = reloadConfig(true);
                        if (cfg.globalEnabled) {
                            int px = dpToPx(resolveContext(param.thisObject), cfg.cornerRadiusDp);
                            CORNERS.set(param.thisObject, "mCornerRadius", px);
                        }
                    }
                });

                XposedHelpers.findAndHookMethod(
                        cls,
                        "setSmoothCornerRadius",
                        SurfaceControl.Transaction.class,
                        SurfaceControl.class,
                        float.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                activeSurfaceHelperRef = new WeakReference<>(param.thisObject);
                                PipConfig cfg = getConfig();
                                if (!cfg.globalEnabled) {
                                    return;
                                }
                                if (param.args != null && param.args.length >= 3 && param.args[2] instanceof Float) {
                                    float radius = (Float) param.args[2];
                                    float targetPx = (radius > 0f)
                                            ? clampCornerRadiusPx(dpToPx(resolveContext(param.thisObject), cfg.cornerRadiusDp))
                                            : 0f;
                                    Object res = invokeHardwareG2Corner(
                                            cl,
                                            (SurfaceControl.Transaction) param.args[0],
                                            (SurfaceControl) param.args[1],
                                            targetPx);
                                    if (res != null) {
                                        param.setResult(res);
                                        return;
                                    }
                                    param.args[2] = targetPx;
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookSurfaceHelper error: " + t);
        }
    }

    private static volatile Method g2SmoothCornerMethod;
    private static volatile int g2CornerType = -1;
    private static volatile float g2SmoothWeight = FALLBACK_G2_WEIGHT;
    private static boolean g2LookupAttempted;

    private static float clampCornerRadiusPx(int requestedPx) {
        if (requestedPx <= 0) {
            return 0f;
        }
        float r = requestedPx;
        Object bs = activeBoundsStateRef.get();
        if (bs != null) {
            Object bObj = callMethodZero(bs, "getBounds");
            if (bObj instanceof Rect) {
                Rect b = (Rect) bObj;
                if (b.width() > 0 && b.height() > 0) {
                    float maxR = Math.min(b.width(), b.height()) * 0.46f;
                    if (r > maxR) {
                        r = maxR;
                    }
                }
            }
        }
        return r;
    }

    private static boolean probeG2Support(ClassLoader cl) {
        if (!g2LookupAttempted) {
            g2LookupAttempted = true;
            try {
                Class<?> mgrCls = XposedHelpers.findClassIfExists(
                        "com.oplus.view.OplusSmoothRoundedManager", cl);
                Class<?> txWrapCls = XposedHelpers.findClassIfExists(
                        "com.oplus.wrapper.view.SurfaceControl$Transaction", cl);
                if (mgrCls != null && txWrapCls != null) {
                    Object tObj = mgrCls.getMethod("getG2CornerType").invoke(null);
                    if (tObj instanceof Integer) {
                        g2CornerType = (Integer) tObj;
                        try {
                            Object wObj = mgrCls.getMethod("getDefaultG2Weight").invoke(null);
                            if (wObj instanceof Float) {
                                float w = (Float) wObj;
                                g2SmoothWeight = Math.max(2.15f, Math.min(3.2f, w));
                            }
                        } catch (Throwable ignored) {}
                        g2SmoothCornerMethod = txWrapCls.getMethod(
                                "setSmoothCornerRadius",
                                SurfaceControl.Transaction.class,
                                SurfaceControl.class,
                                float.class,
                                float.class,
                                int.class);
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "G2 smooth corner lookup fallback: " + t);
            }
        }
        return g2SmoothCornerMethod != null && g2CornerType >= 0;
    }

    private static Object invokeHardwareG2Corner(
            ClassLoader cl,
            SurfaceControl.Transaction tx,
            SurfaceControl leash,
            float radiusPx) {
        if (tx == null || leash == null || !leash.isValid()) {
            return null;
        }
        probeG2Support(cl);
        Method m = g2SmoothCornerMethod;
        int type = g2CornerType;
        if (m == null || type < 0) {
            return null;
        }
        try {
            float safeRadius = Math.max(0f, radiusPx);
            float safeWeight = Math.max(2.15f, g2SmoothWeight);
            Object res = m.invoke(null, tx, leash, safeRadius, safeWeight, type);
            if (!loggedG2Corner && safeRadius > 0f) {
                loggedG2Corner = true;
                XposedBridge.log(TAG + "Applied hardware G2 smooth corner (radius="
                        + Math.round(safeRadius) + "px, weight=" + safeWeight + ", type=" + type + ")");
            }
            return (res != null) ? res : tx;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void hookDesktopFreeFloat(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PipDesktopState", cl);
            if (cls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(cls, "isFreeFloatingPipEnabled", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = getConfig();
                    if (cfg.globalEnabled && cfg.freeFloat) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookMotionHelper(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.phone.PipMotionHelper", cl);
            if (cls == null) {
                return;
            }
            XC_MethodHook applyPhysicsHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    activeMotionHelperRef = new WeakReference<>(param.thisObject);
                    applySpringConfig(param.thisObject);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    applySpringConfig(param.thisObject);
                }
            };
            XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    activeMotionHelperRef = new WeakReference<>(param.thisObject);
                    applySpringConfig(param.thisObject);
                }
            });
            XposedBridge.hookAllMethods(cls, "rebuildFlingConfigs", applyPhysicsHook);
            XposedBridge.hookAllMethods(cls, "flingToSnapTarget", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    activeMotionHelperRef = new WeakReference<>(param.thisObject);
                    applySpringConfig(param.thisObject);
                }
            });
            XposedBridge.hookAllMethods(cls, "movetoTarget", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    activeMotionHelperRef = new WeakReference<>(param.thisObject);
                    PipConfig cfg = getConfig();
                    applySpringConfig(param.thisObject);
                    if (!cfg.globalEnabled || cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE) {
                        return;
                    }
                    if (param.args == null || param.args.length < 4) {
                        return;
                    }
                    boolean isStash = Boolean.TRUE.equals(param.args[3]);
                    if (isStash) {
                        return;
                    }
                    float vx = (param.args[0] instanceof Float) ? (Float) param.args[0] : 0f;
                    float vy = (param.args[1] instanceof Float) ? (Float) param.args[1] : 0f;

                    // Soft-clamp vertical velocity to eliminate harsh bottom/top edge hits
                    param.args[1] = Math.max(-3200f, Math.min(3200f, vy));

                    Object bs = getFieldValue(param.thisObject, "mPipBoundsState");
                    if (bs == null) {
                        return;
                    }
                    activeBoundsStateRef = new WeakReference<>(bs);
                    Object mbs = callMethodZero(bs, "getMotionBoundsState");
                    Object inMotionObj = (mbs != null) ? callMethodZero(mbs, "getBoundsInMotion") : null;
                    Rect inMotion = (inMotionObj instanceof Rect && !((Rect) inMotionObj).isEmpty())
                            ? (Rect) inMotionObj : (Rect) callMethodZero(bs, "getBounds");
                    Object dbObj = callMethodZero(bs, "getDisplayBounds");
                    Object mbObj = callMethodZero(bs, "getMovementBounds");
                    Rect db = (dbObj instanceof Rect) ? (Rect) dbObj : null;
                    Rect mb = (mbObj instanceof Rect) ? (Rect) mbObj : null;
                    Object flingX = getFieldValue(param.thisObject, "mFlingConfigX");

                    if (!cfg.freeFloat && inMotion != null && db != null
                            && inMotion.width() > 0 && db.width() > 0) {
                        if (inMotion.width() >= db.width() * 0.74f && mb != null) {
                            float centerLeft = (mb.left + mb.right) * 0.5f;
                            if (flingX != null) {
                                MOTION.set(flingX, "min", centerLeft);
                                MOTION.set(flingX, "max", centerLeft);
                            }
                        } else {
                            if (flingX != null && mb != null) {
                                MOTION.set(flingX, "min", (float) mb.left);
                                MOTION.set(flingX, "max", (float) mb.right);
                            }
                            float projFactor = (cfg.springPreset == PipConstants.SPRING_PRESET_SNAPPY)
                                    ? 0.11f : 0.14f;
                            float projCenterX = inMotion.centerX() + vx * projFactor;
                            boolean goLeft = projCenterX < db.centerX();
                            float maxVx = (cfg.springPreset == PipConstants.SPRING_PRESET_BOUNCY)
                                    ? 2100f : 2600f;
                            float speed = Math.min(maxVx, Math.abs(vx));
                            param.args[0] = goLeft ? -speed : speed;
                        }
                    } else if (flingX != null && mb != null) {
                        MOTION.set(flingX, "min", (float) mb.left);
                        MOTION.set(flingX, "max", (float) mb.right);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookMotionHelper error: " + t);
        }
    }

    private static void applySpringConfig(Object motionHelper) {
        if (motionHelper == null) {
            return;
        }
        PipConfig cfg = getConfig();
        float stiffness;
        float damping;
        float frictionX;
        float frictionY;
        if (!cfg.globalEnabled || cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE) {
            MOTION.restore();
            return;
        }
        switch (cfg.springPreset) {
            case PipConstants.SPRING_PRESET_SNAPPY:
                stiffness = 620f;
                damping = 0.96f;
                frictionX = 1.72f;
                frictionY = 1.50f;
                break;
            case PipConstants.SPRING_PRESET_BOUNCY:
                stiffness = 290f;
                damping = 0.76f;
                frictionX = 1.22f;
                frictionY = 1.12f;
                break;
            case PipConstants.SPRING_PRESET_IOS_SILKY:
            default:
                stiffness = 385f;
                damping = 0.82f;
                frictionX = 1.32f;
                frictionY = 1.18f;
                break;
        }
        Object spring = getFieldValue(motionHelper, "mSpringConfig");
        MOTION.set(spring, "stiffness", stiffness);
        MOTION.set(spring, "dampingRatio", damping);
        MOTION.set(getFieldValue(motionHelper, "mFlingConfigX"), "friction", frictionX);
        MOTION.set(getFieldValue(motionHelper, "mFlingConfigY"), "friction", frictionY);
    }

    private static void hookTouchHandler(ClassLoader cl, String namespace) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    namespace + ".phone.PipTouchHandler", cl);
            if (cls == null) {
                return;
            }
            // Our adaptive controls already fit the current bounds. Waiting for the
            // shell's optional menu expansion can leave the first tap pending.
            XposedBridge.hookAllMethods(cls, "willResizeMenu", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!PIP2.equals(namespace) || !Boolean.TRUE.equals(param.getResult())) return;
                    PipConfig cfg = getConfig();
                    if (cfg.globalEnabled && cfg.menuStyle == PipConstants.MENU_STYLE_IOS)
                        param.setResult(false);
                }
            });
            XC_MethodHook captureHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if ("onInit".equals(param.method.getName())) activeShell = namespace;
                    activeTouchHandlerRef = new WeakReference<>(param.thisObject);
                    Context ctx = resolveContext(param.thisObject);
                    if (ctx != null) {
                        ensureConfigReceiver(ctx.getApplicationContext());
                    }
                }
            };
            XposedBridge.hookAllMethods(cls, "handleTouchEvent", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 1 && param.args[0] instanceof MotionEvent
                            && PIP2.equals(namespace) && routeTrackGesture(param.thisObject, (MotionEvent)param.args[0]))
                        param.setResult(true);
                }
            });
            XposedBridge.hookAllConstructors(cls, captureHook);
            XposedBridge.hookAllMethods(cls, "onInit", captureHook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookTouchHandler error: " + t);
        }
    }

    private static void ensureConfigReceiver(Context appCtx) {
        if (appCtx == null || !CONFIG_RECEIVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String action = intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_SCREEN_ON.equals(action)
                            || Intent.ACTION_USER_PRESENT.equals(action)) {
                        visualScreenReady = PipDisplay.isVisible(context);
                        Object handler = activeTouchHandlerRef.get();
                        Object executor = handler == null ? null : getFieldValue(handler, "mMainExecutor");
                        if (!visualScreenReady) {
                            Runnable hide = () -> {
                                Object controller = activeMenuControllerRef.get();
                                Object view = controller == null ? null : getFieldValue(controller, "mPipMenuView");
                                if (view instanceof ViewGroup) {
                                    ViewGroup menu = (ViewGroup)view;
                                    if (isMenuActiveOrShowing(menu)) {
                                        try { XposedHelpers.callMethod(menu, "hideMenu", null, false, true, 0); }
                                        catch (RuntimeException ignored) {}
                                    }
                                    concealMenuGlass(menu, 0);
                                }
                            };
                            if (executor instanceof Executor) ((Executor)executor).execute(hide);
                            else MAIN_HANDLER.post(hide);
                        }
                        return;
                    }
                    if (Intent.ACTION_CONFIGURATION_CHANGED.equals(action)) {
                        Object controller = activeMenuControllerRef.get();
                        Object menu = controller == null ? null : getFieldValue(controller, "mPipMenuView");
                        if (menu instanceof ViewGroup && isMenuActiveOrShowing((ViewGroup) menu)) {
                            ((ViewGroup) menu).post(() -> applyMenuStyleLayout(menu, getConfig()));
                        }
                        return;
                    }
                    if (!ConfigSignals.trusted(this)) return;
                    if (PipConstants.ACTION_DIAG_PING.equals(action)) {
                        if (!isOrderedBroadcast()) return;
                        try {
                            Bundle reply = new Bundle();
                            reply.putBoolean("alive", true);
                            reply.putInt("version_code", PipConstants.MODULE_VERSION_CODE);
                            reply.putString("version_name", PipConstants.MODULE_VERSION_NAME);
                            File pf = (prefs != null) ? prefs.getFile() : null;
                            reply.putBoolean("prefs_readable", pf != null && pf.canRead());
                            reply.putBoolean("shell_supported", pip2Available || legacyAvailable);
                            reply.putString("shell_runtime", PIP2.equals(activeShell) ? "PiP2"
                                    : LEGACY_PIP.equals(activeShell) ? "PiP" : "");
                            reply.putBoolean("g2_ready", probeG2Support(sysUiClassLoader));
                            setResult(Activity.RESULT_OK, "OK", reply);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "ACTION_DIAG_PING error: " + t);
                        }
                        return;
                    }
                    final String changedKey = intent.getStringExtra(PipConstants.EXTRA_CHANGED_KEY);
                    Object th = activeTouchHandlerRef.get();
                    Object execObj = (th != null) ? getFieldValue(th, "mMainExecutor") : null;
                    Runnable task = new Runnable() {
                        @Override
                        public void run() {
                            applyLiveConfigUpdate(changedKey);
                        }
                    };
                    if (execObj instanceof Executor) {
                        ((Executor) execObj).execute(task);
                    } else {
                        MAIN_HANDLER.post(task);
                    }
                }
            };
            ConfigSignals.register(appCtx, receiver, true);
            visualScreenReady = PipDisplay.isVisible(appCtx);
            PipDisplay.register(appCtx, receiver, true);
            XposedBridge.log(TAG + "Registered live config & diagnostics BroadcastReceiver");
        } catch (Throwable t) {
            CONFIG_RECEIVER_REGISTERED.set(false);
            XposedBridge.log(TAG + "ensureConfigReceiver error: " + t);
        }
    }

    private static void applyLiveConfigUpdate(String changedKey) {
        try {
            PipConfig cfg = reloadConfig(true);
            bindCompletion(activeMenuControllerRef.get(), cfg.globalEnabled && cfg.closeOnCompletion);
            if (PipConstants.KEY_MENU_APPEARANCE.equals(changedKey)) {
                Object controller = activeMenuControllerRef.get();
                Object menu = controller == null ? null : getFieldValue(controller, "mPipMenuView");
                if (menu instanceof ViewGroup) refreshMenuTint((ViewGroup)menu, cfg);
                return;
            }
            if (PipConstants.KEY_DEFAULT_WIDTH_PCT.equals(changedKey)
                    || PipConstants.KEY_REMEMBER_PIP_SIZE.equals(changedKey)
                    || "reset_defaults".equals(changedKey)
                    || "diag_resync".equals(changedKey)) {
                lastRememberedSizeFraction = -1f;
            }
            Object th = activeTouchHandlerRef.get();
            Object bs = (th != null) ? getFieldValue(th, "mPipBoundsState") : activeBoundsStateRef.get();
            Object sh = (th != null) ? getFieldValue(th, "mSurfaceTransactionHelper") : activeSurfaceHelperRef.get();
            Object mc = (th != null) ? getFieldValue(th, "mMenuController") : activeMenuControllerRef.get();
            Object mh = (th != null) ? callMethodZero(th, "getMotionHelper") : activeMotionHelperRef.get();
            Object ts = (th != null) ? getFieldValue(th, "mPipTransitionState") : null;
            Context ctx = resolveContext(th != null ? th : sh);

            int cornerPx = dpToPx(ctx, cfg.cornerRadiusDp);
            if (cfg.globalEnabled) {
                CORNERS.set(sh, "mCornerRadius", cornerPx);
            } else {
                CORNERS.restore();
                Object actual = getFieldValue(sh, "mCornerRadius");
                cornerPx = actual instanceof Integer ? (Integer) actual : -1;
            }
            if (mh == null) mh = activeMotionHelperRef.get();
            if (!cfg.globalEnabled || cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE) MOTION.restore();
            else if (mh != null) applySpringConfig(mh);

            boolean isInPip = ts != null && Boolean.TRUE.equals(callMethodZero(ts, "isInPip"));
            if (!cfg.globalEnabled) {
                if (glassMenu != null) concealMenuGlass(glassMenu, 0);
                if (mc == null) mc = activeMenuControllerRef.get();
                Object menu = getFieldValue(mc, "mPipMenuView");
                if (menu instanceof View && ((View)menu).getTag(TAG_ORIG_STYLE) != null) {
                    applyMenuStyleLayout(menu, cfg, 0, 0, true);
                    callMethodZero(mc, "updateMenuActions");
                }
                if (bs != null && th != null) callMethodZero(th, "updateMovementBounds");
            }
            if (!isInPip) {
                return;
            }

            boolean affectsSize = PipConstants.KEY_DEFAULT_WIDTH_PCT.equals(changedKey)
                    || PipConstants.KEY_MIN_WIDTH_PCT.equals(changedKey)
                    || PipConstants.KEY_ALLOW_TINY_PIP.equals(changedKey)
                    || PipConstants.KEY_MAX_WIDTH_PCT.equals(changedKey)
                    || PipConstants.KEY_EDGE_MARGIN_DP.equals(changedKey)
                    || PipConstants.KEY_FREE_FLOAT.equals(changedKey)
                    || PipConstants.KEY_GLOBAL_ENABLED.equals(changedKey)
                    || "reset_defaults".equals(changedKey)
                    || "diag_resync".equals(changedKey)
                    || "app_override".equals(changedKey);

            if (cfg.globalEnabled && affectsSize && bs != null && mh != null && th != null) {
                float ar = safeAspectRatio(callMethodZero(bs, "getAspectRatio"));
                XposedHelpers.callMethod(bs, "updateMinMaxSize", ar);
                callMethodZero(th, "updateMovementBounds");

                Object curObj = callMethodZero(bs, "getBounds");
                Object dbObj = callMethodZero(bs, "getDisplayBounds");
                Object mbObj = callMethodZero(bs, "getMovementBounds");
                if (curObj instanceof Rect && dbObj instanceof Rect) {
                    Rect cur = (Rect) curObj;
                    Rect db = (Rect) dbObj;
                    Rect mb = (mbObj instanceof Rect) ? (Rect) mbObj : null;
                    int marginPx = dpToPx(ctx, cfg.edgeMarginDp);
                    boolean resetToDefault = PipConstants.KEY_DEFAULT_WIDTH_PCT.equals(changedKey)
                            || "reset_defaults".equals(changedKey)
                            || "diag_resync".equals(changedKey)
                            || "app_override".equals(changedKey);
                    Object min = callMethodZero(bs, "getMinSize");
                    Object max = callMethodZero(bs, "getMaxSize");
                    Object normal = callMethodZero(bs, "getNormalBounds");
                    int targetW = resetToDefault && normal instanceof Rect && !((Rect) normal).isEmpty()
                            ? ((Rect) normal).width() : cur.width();
                    if (min instanceof Point && max instanceof Point
                            && ((Point) min).x > 0 && ((Point) max).x > 0) {
                        targetW = Math.max(((Point) min).x, Math.min(((Point) max).x, targetW));
                    }
                    int targetH = Math.max(1, Math.round(targetW / ar));

                    int minLeft = marginPx;
                    int maxLeft = Math.max(marginPx, db.width() - marginPx - targetW);
                    int newLeft;
                    if (cfg.freeFloat) {
                        newLeft = Math.max(minLeft, Math.min(maxLeft, cur.left));
                    } else if (targetW >= db.width() * 0.74f) {
                        newLeft = (minLeft + maxLeft) / 2;
                    } else {
                        newLeft = (cur.centerX() <= db.centerX()) ? minLeft : maxLeft;
                    }
                    int minTop = (mb != null && mb.top > 0) ? mb.top : marginPx * 3;
                    int maxTop = Math.max(minTop, db.height() - marginPx * 2 - targetH);
                    int newTop = Math.max(minTop, Math.min(maxTop, cur.top));

                    Rect newBounds = new Rect(newLeft, newTop, newLeft + targetW, newTop + targetH);
                    if (targetW != cur.width() || targetH != cur.height()) {
                        try {
                            XposedHelpers.callMethod(mh, "resizeAndAnimatePipUnchecked", newBounds, 180);
                        } catch (Throwable ignored) {
                            // Native size limits are already refreshed for the next user resize.
                        }
                    }
                }
            }

            Object leashObj = callMethodZero(ts, "getPinnedTaskLeash");
            if (cornerPx >= 0 && leashObj instanceof SurfaceControl) {
                SurfaceControl leash = (SurfaceControl) leashObj;
                if (leash.isValid()) {
                    float effectiveR = cfg.globalEnabled ? clampCornerRadiusPx(cornerPx) : cornerPx;
                    SurfaceControl.Transaction tx = new SurfaceControl.Transaction();
                    try {
                        Object res = invokeHardwareG2Corner(sysUiClassLoader, tx, leash, effectiveR);
                        if (res == null) {
                            try {
                                SurfaceControl.Transaction.class
                                        .getMethod("setCornerRadius", SurfaceControl.class, float.class)
                                        .invoke(tx, leash, effectiveR);
                            } catch (Throwable ignored) {}
                        }
                        tx.apply();
                    } finally {
                        tx.close();
                    }
                }
            }

            if (!cfg.globalEnabled) return;
            boolean affectsMenu = PipConstants.KEY_CUSTOM_MENU_SEEK.equals(changedKey)
                    || PipConstants.KEY_SEEK_STEP_SEC.equals(changedKey)
                    || PipConstants.KEY_MENU_STYLE.equals(changedKey)
                    || PipConstants.KEY_IOS_RENDER_MODE.equals(changedKey)
                    || PipConstants.KEY_GLOBAL_ENABLED.equals(changedKey)
                    || "reset_defaults".equals(changedKey)
                    || "diag_resync".equals(changedKey)
                    || "app_override".equals(changedKey);
            if (affectsMenu && mc != null) {
                callMethodZero(mc, "updateMenuActions");
            }
            if (mc != null) {
                Object menuView = getFieldValue(mc, "mPipMenuView");
                if (menuView != null) {
                    applyMenuScrimCornerRadius(menuView, cornerPx);
                    applyMenuStyleLayout(menuView, cfg, 0, 0, true);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyLiveConfigUpdate error: " + t);
        }
    }

    private static void hookSnapAlgorithm(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.common.pip.PipSnapAlgorithm", cl);
            if (cls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    cls,
                    "snapRectToClosestEdge",
                    Rect.class,
                    Rect.class,
                    Rect.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            PipConfig cfg = getConfig();
                            if (!cfg.globalEnabled) {
                                return;
                            }
                            Object[] args = param.args;
                            if (args == null || args.length < 4
                                    || !(args[0] instanceof Rect)
                                    || !(args[1] instanceof Rect)
                                    || !(args[2] instanceof Rect)) {
                                return;
                            }
                            int stashedState = (Integer) args[3];
                            if (stashedState != 0) {
                                return; // Preserve native edge stash offsets
                            }
                            Rect stackBounds = (Rect) args[0];
                            Rect moveBounds = (Rect) args[1];
                            Rect out = (Rect) args[2];
                            out.set(stackBounds);

                            int clampedTop = Math.max(moveBounds.top, Math.min(moveBounds.bottom, stackBounds.top));
                            int clampedLeft;
                            if (cfg.freeFloat) {
                                clampedLeft = Math.max(moveBounds.left, Math.min(moveBounds.right, stackBounds.left));
                            } else {
                                int displayEstWidth = moveBounds.right + stackBounds.width() + moveBounds.left;
                                if (stackBounds.width() >= displayEstWidth * 0.74f) {
                                    // Oversized PiP centers horizontally like a floating cinema card
                                    clampedLeft = (moveBounds.left + moveBounds.right) / 2;
                                } else {
                                    int distLeft = Math.abs(stackBounds.left - moveBounds.left);
                                    int distRight = Math.abs(moveBounds.right - stackBounds.left);
                                    clampedLeft = (distLeft <= distRight) ? moveBounds.left : moveBounds.right;
                                }
                            }
                            out.offsetTo(clampedLeft, clampedTop);
                            param.setResult(null);
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookSnapAlgorithm error: " + t);
        }
    }

    private static void hookDismissTarget(ClassLoader cl) {
        final String clsName = "com.android.wm.shell.pip2.phone.PipDismissTargetHandler";
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
            if (cls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(cls, "showDismissTargetMaybe", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    PipConfig cfg = getConfig();
                    if (cfg.globalEnabled && cfg.disableDragDismiss) {
                        param.setResult(null);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(
                    cls,
                    "maybeConsumeMotionEvent",
                    MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            PipConfig cfg = getConfig();
                            if (cfg.globalEnabled && cfg.disableDragDismiss) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    });
            XposedBridge.log(TAG + "Hooked dismiss target: " + clsName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDismissTarget error (" + clsName + "): " + t);
        }
    }

    private static void tunePipResizeAnimator(Object animObj) {
        PipConfig cfg = getConfig();
        if (!cfg.globalEnabled || cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE
                || !(animObj instanceof ValueAnimator)) {
            return;
        }
        ValueAnimator va = (ValueAnimator) animObj;
        if (va.getDuration() > 0L) {
            va.setDuration(cfg.springPreset == PipConstants.SPRING_PRESET_SNAPPY ? 240L : 300L);
            va.setInterpolator(new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f));
        }
    }

    private static void tuneOverlayFadeoutAnimator(Object animObj) {
        PipConfig cfg = getConfig();
        if (!cfg.globalEnabled || !(animObj instanceof ValueAnimator)) {
            return;
        }
        ValueAnimator va = (ValueAnimator) animObj;
        if (cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE || !ValueAnimator.areAnimatorsEnabled()) return;
        // Delay 48ms so SurfaceView/Dolby Vision relayout settles behind the frozen snapshot, then cross-fade cleanly
        va.setStartDelay(48L);
        va.setDuration(150L);
        va.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f));
    }

    private static void hookResizeTransitionSmoothness(ClassLoader cl) {
        boolean hookedAny = false;
        try {
            Class<?> resizeAnimCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.animation.PipResizeAnimator", cl);
            if (resizeAnimCls != null) {
                XposedBridge.hookAllConstructors(resizeAnimCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        tunePipResizeAnimator(param.thisObject);
                    }
                });
                hookedAny = true;
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> schedCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.phone.PipScheduler", cl);
            if (schedCls != null) {
                XposedBridge.hookAllMethods(schedCls, "startOverlayFadeoutAnimation", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        IN_OVERLAY_FADEOUT.set(Boolean.TRUE);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        IN_OVERLAY_FADEOUT.remove();
                    }
                });
                XposedBridge.hookAllMethods(schedCls, "scheduleFinishPipBoundsChange", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        PipConfig cfg = getConfig();
                        if (!cfg.globalEnabled || param.args == null || param.args.length == 0
                                || !(param.args[0] instanceof Rect)) {
                            return;
                        }
                        final Rect newBounds = new Rect((Rect) param.args[0]);
                        if (newBounds.isEmpty()) {
                            return;
                        }
                        recordRememberedSize(newBounds);
                    }
                });
                hookedAny = true;
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> alphaAnimCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.animation.PipAlphaAnimator", cl);
            if (alphaAnimCls != null) {
                XposedBridge.hookAllConstructors(alphaAnimCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (Boolean.TRUE.equals(IN_OVERLAY_FADEOUT.get())) {
                            tuneOverlayFadeoutAnimator(param.thisObject);
                        }
                    }
                });
                hookedAny = true;
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> pipAnimCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.animation.PipAnimator", cl);
            if (pipAnimCls != null) {
                XposedBridge.hookAllMethods(pipAnimCls, "setAnimationEndCallback", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.thisObject == null) {
                            return;
                        }
                        if (Boolean.TRUE.equals(IN_OVERLAY_FADEOUT.get())) {
                            tuneOverlayFadeoutAnimator(param.thisObject);
                        } else if (param.thisObject.getClass().getName().endsWith("PipResizeAnimator")) {
                            tunePipResizeAnimator(param.thisObject);
                        }
                    }
                });
                hookedAny = true;
            }
        } catch (Throwable ignored) {}

        if (hookedAny) {
            XposedBridge.log(TAG + "Hooked PipResizeAnimator & PipScheduler overlay crossfade");
        }
    }

    private static void hookPipTransition(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.pip2.phone.PipTransition", cl);
            if (cls == null) {
                return;
            }
            XC_MethodHook buttonNavScopeHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject == null || param.args == null
                            || param.args.length < 2 || param.args[1] == null) {
                        return;
                    }
                    try {
                        Object res = XposedHelpers.callMethod(
                                param.thisObject, "isAutoEnterInButtonNavigation", param.args[1]);
                        if (Boolean.TRUE.equals(res)) {
                            IN_AUTO_ENTER_BUTTON_NAV.set(Boolean.TRUE);
                        }
                    } catch (Throwable ignored) {}
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    IN_AUTO_ENTER_BUTTON_NAV.remove();
                }
            };
            XposedBridge.hookAllMethods(cls, "handleRequest", buttonNavScopeHook);
            XposedBridge.hookAllMethods(cls, "augmentRequest", buttonNavScopeHook);

            XposedBridge.hookAllMethods(cls, "getEnterPipTransaction", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PipConfig cfg = getConfig();
                    if (!cfg.globalEnabled || param.getResult() == null
                            || param.args == null || param.args.length < 2 || param.args[1] == null) {
                        return;
                    }
                    Object taskInfo = callMethodZero(param.args[1], "getTaskInfo");
                    if (taskInfo == null) {
                        return;
                    }
                    boolean isSwipeToHome = Boolean.TRUE.equals(
                            callMethodZero(param.thisObject, "isInSwipePipToHomeTransition"));
                    boolean isButtonHomeAutoEnter = Boolean.TRUE.equals(IN_AUTO_ENTER_BUTTON_NAV.get());
                    Object pipParams = getFieldValue(taskInfo, "pictureInPictureParams");
                    boolean isAutoEnterParams = pipParams != null
                            && Boolean.TRUE.equals(callMethodZero(pipParams, "isAutoEnterEnabled"));
                    if (!isSwipeToHome && !isButtonHomeAutoEnter && !isAutoEnterParams) {
                        return; // Preserve normal in-app PiP button behavior
                    }
                    Object numActObj = getFieldValue(taskInfo, "numActivities");
                    int numActivities = (numActObj instanceof Integer) ? (Integer) numActObj : 1;
                    if (numActivities <= 1) {
                        return;
                    }
                    Object origTaskToken = callMethodZero(taskInfo, "getToken");
                    if (origTaskToken == null) {
                        origTaskToken = getFieldValue(taskInfo, "token");
                    }
                    if (origTaskToken == null) {
                        return;
                    }
                    try {
                        Object origWct = param.getResult();
                        Object newWct = origWct.getClass().getDeclaredConstructor().newInstance();
                        XposedHelpers.callMethod(newWct, "reorder", origTaskToken, Boolean.FALSE);
                        XposedHelpers.callMethod(newWct, "merge", origWct, Boolean.TRUE);
                        param.setResult(newWct);

                        Object topComp = getFieldValue(taskInfo, "topActivity");
                        String pkg = (topComp instanceof ComponentName)
                                ? ((ComponentName) topComp).getPackageName() : "";
                        String msg = "Reordered host task behind Home before PiP split (pkg=" + pkg
                                + ", numActivities=" + numActivities
                                + ", swipe=" + isSwipeToHome
                                + ", autoEnter=" + isAutoEnterParams + ")";
                        XposedBridge.log(TAG + msg);
                        DiagLogBuffer.record("[SysUI]", msg);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "getEnterPipTransaction reorder error: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked PipTransition.getEnterPipTransaction for multi-activity PiP isolation");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookPipTransition error: " + t);
        }
    }

    private static void hookMenuController(ClassLoader cl, String namespace) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    namespace + ".phone.PhonePipMenuController", cl);
            if (cls == null) {
                return;
            }
            XposedBridge.hookAllMethods(cls, "attach", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    activeShell = namespace;
                    activeMenuControllerRef = new WeakReference<>(param.thisObject);
                }
            });
            XposedBridge.hookAllMethods(cls, "detach", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (activeMenuControllerRef.get() != param.thisObject) return;
                    PLAYBACK.newTask();
                    bindCompletion(null, false);
                    if (glassMenu != null) concealMenuGlass(glassMenu, 0);
                    activeMenuControllerRef = new WeakReference<>(null);
                }
            });
            boolean extraActions = hasActionResolver(cls);
            XposedBridge.log(TAG + namespace + " menu=true, extraActions=" + extraActions);
            if (extraActions) XposedHelpers.findAndHookMethod(cls, "resolveMenuActions", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    activeShell = namespace;
                    activeMenuControllerRef = new WeakReference<>(param.thisObject);
                    PipConfig cfg = reloadConfig(true);
                    bindCompletion(param.thisObject, cfg.globalEnabled && cfg.closeOnCompletion);
                    if (!cfg.globalEnabled || !cfg.customMenuSeek) {
                        return;
                    }
                    MediaController mc = currentPipMedia(param.thisObject);
                    if (mc == null) {
                        return; // Keep app-provided custom actions if no MediaSession exists
                    }
                    Context ctx = resolveContext(param.thisObject);
                    if (ctx == null) {
                        return;
                    }
                    ensureMenuReceiver(ctx.getApplicationContext());
                    List<RemoteAction> customActions = buildCustomMenuActions(
                            ctx, mc, cfg.seekStepSec, cfg.menuStyle == PipConstants.MENU_STYLE_IOS);
                    if (customActions != null && !customActions.isEmpty()) {
                        param.setResult(customActions);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(
                    cls,
                    "updateMenuBounds",
                    Rect.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            activeMenuControllerRef = new WeakReference<>(param.thisObject);
                            PipConfig cfg = getConfig();
                            if (!cfg.globalEnabled) {
                                return;
                            }
                            Rect mr = (param.args != null && param.args.length > 0
                                    && param.args[0] instanceof Rect) ? (Rect) param.args[0] : null;
                            int newW = (mr != null) ? mr.width() : 0;
                            int newH = (mr != null) ? mr.height() : 0;
                            Object menuView = getFieldValue(param.thisObject, "mPipMenuView");
                            if (menuView instanceof ViewGroup) {
                                applyMenuStyleLayout(menuView, cfg, newW, newH, true);
                                ((ViewGroup) menuView).requestLayout();
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookMenuController error: " + t);
        }
    }

    private static void hookMenuViewAnimations(ClassLoader cl, String namespace) {
        try {
            Class<?> menuCls = XposedHelpers.findClassIfExists(
                    namespace + ".phone.PipMenuView", cl);
            if (menuCls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    menuCls,
                    "updateActionViews",
                    int.class,
                    Rect.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            PipConfig cfg = getConfig();
                            if (!cfg.globalEnabled || param.thisObject == null) {
                                return;
                            }
                            if (param.thisObject instanceof View) {
                                applyMenuScrimCornerRadius(
                                        param.thisObject,
                                        dpToPx(((View) param.thisObject).getContext(), cfg.cornerRadiusDp));
                            }
                            Object agObj = getFieldValue(param.thisObject, "mActionsGroup");
                            if (agObj instanceof ViewGroup) {
                                ViewGroup ag = (ViewGroup) agObj;
                                ag.setClipChildren(false);
                                ag.setClipToPadding(false);
                                int count = ag.getChildCount();
                                for (int i = 0; i < count; i++) {
                                    View btn = ag.getChildAt(i);
                                    stripRipple(btn, 0);
                                    boolean centerPlayPause = (count == 3 && i == 1);
                                    // Use the bound action, since players can supply their own three buttons.
                                    String label = String.valueOf(btn.getContentDescription());
                                    int skipDir = 0;
                                    if (label.equals("+" + cfg.seekStepSec + "s")) skipDir = 1;
                                    if (label.equals("-" + cfg.seekStepSec + "s")) skipDir = -1;
                                    btn.setTag(TAG_SKIP_DIR, skipDir);
                                    if (centerPlayPause) {
                                        attachSpringTouch(btn, 0.80f, 3.0f, 300L);
                                    } else {
                                        attachSpringTouch(btn, 0.84f, 2.2f, 260L);
                                    }
                                }
                            }
                            for (String fieldName : new String[]{"mDismissButton", "mSettingsButton"}) {
                                Object btnObj = getFieldValue(param.thisObject, fieldName);
                                if (btnObj instanceof View) {
                                    View cornerBtn = (View) btnObj;
                                    cornerBtn.setTag(TAG_SKIP_DIR, 0);
                                    stripRipple(cornerBtn, 0);
                                    attachSpringTouch(cornerBtn, 0.84f, 2.0f, 220L);
                                }
                            }
                            int targetState = (param.args != null && param.args.length > 0 && param.args[0] instanceof Integer)
                                    ? (Integer) param.args[0] : -1;
                            if (param.thisObject instanceof ViewGroup) {
                                ViewGroup mv = (ViewGroup) param.thisObject;
                                if (targetState > 0) {
                                    mv.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.TRUE);
                                } else if (targetState == 0) {
                                    mv.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
                                }
                            }
                            Rect mr = (param.args != null && param.args.length > 1
                                    && param.args[1] instanceof Rect) ? (Rect) param.args[1] : null;
                            applyMenuStyleLayout(param.thisObject, cfg,
                                    mr != null ? mr.width() : 0, mr != null ? mr.height() : 0, true);
                        }
                    });
            XposedHelpers.findAndHookMethod(
                    menuCls,
                    "showMenu",
                    int.class,
                    Rect.class,
                    boolean.class,
                    boolean.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int targetState = (param.args != null && param.args.length > 0 && param.args[0] instanceof Integer)
                                    ? (Integer) param.args[0] : -1;
                            if (param.thisObject instanceof ViewGroup) {
                                if (targetState > 0) ((ViewGroup) param.thisObject).setTag(TAG_EXPANDING, null);
                                ((ViewGroup) param.thisObject).setTag(
                                        TAG_MENU_INTENDED_ACTIVE,
                                        targetState != 0 ? Boolean.TRUE : Boolean.FALSE);
                            }
                            PipConfig cfg = getConfig();
                            if (cfg.globalEnabled && param.thisObject instanceof View) {
                                applyMenuScrimCornerRadius(
                                        param.thisObject,
                                        dpToPx(((View) param.thisObject).getContext(), cfg.cornerRadiusDp));
                                // OEMs may omit USER_PRESENT after a fast unlock.
                                if (targetState > 0 && !visualScreenReady) {
                                    visualScreenReady = PipDisplay.isVisible(((View) param.thisObject).getContext());
                                }
                                // A player can publish its session after entry. Let Shell match the pinned
                                // task and current user again before it binds this menu's action listener.
                                if (targetState > 0 && cfg.customMenuSeek && PIP2.equals(namespace)) {
                                    Object controller = activeMenuControllerRef.get();
                                    if (controller != null && getFieldValue(controller, "mPipMenuView") == param.thisObject
                                            && extractMediaController(controller) == null) {
                                        callMethodZero(getFieldValue(controller, "mMediaController"), "onActivityPinned");
                                    }
                                }
                                Object curStateObj = getFieldValue(param.thisObject, "mMenuState");
                                // When state changes, showMenu calls updateActionViews which handles forced layout below;
                                // when state is unchanged, ensure layout matches current bounds right away.
                                if (curStateObj instanceof Integer && ((Integer) curStateObj) == targetState) {
                                    Rect mr = (param.args != null && param.args.length > 1
                                            && param.args[1] instanceof Rect) ? (Rect) param.args[1] : null;
                                    applyMenuStyleLayout(param.thisObject, cfg,
                                            mr != null ? mr.width() : 0, mr != null ? mr.height() : 0, true);
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            PipConfig cfg = getConfig();
                            int targetState = (param.args != null && param.args.length > 0 && param.args[0] instanceof Integer)
                                    ? (Integer) param.args[0] : -1;
                            if (cfg.globalEnabled && cfg.menuStyle == PipConstants.MENU_STYLE_IOS
                                    && targetState != 0
                                    && param.thisObject instanceof ViewGroup) {
                                final ViewGroup mv = (ViewGroup) param.thisObject;
                                Rect mr = (param.args != null && param.args.length > 1
                                        && param.args[1] instanceof Rect) ? (Rect) param.args[1] : null;
                                final int mrW = (mr != null) ? mr.width() : 0;
                                final int mrH = (mr != null) ? mr.height() : 0;
                                applyMenuStyleLayout(mv, cfg, mrW, mrH, true);
                                tuneMenuDuration(mv, 160);
                                if (cfg.iosRenderMode == PipConstants.IOS_RENDER_VISUAL) {
                                    mv.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            PipConfig latest = getConfig();
                                            if (latest.globalEnabled
                                                    && latest.menuStyle == PipConstants.MENU_STYLE_IOS
                                                    && latest.iosRenderMode == PipConstants.IOS_RENDER_VISUAL
                                                    && isMenuActiveOrShowing(mv)) {
                                                int w = (mv.getWidth() > 0) ? 0 : mrW;
                                                int h = (mv.getHeight() > 0) ? 0 : mrH;
                                                applyMenuStyleLayout(mv, latest, w, h, true);
                                            }
                                        }
                                    });
                                }
                            }
                        }
                    });
            try {
                XposedHelpers.findAndHookMethod(
                        menuCls,
                        "hideMenu",
                        Runnable.class,
                        boolean.class,
                        boolean.class,
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (param.thisObject instanceof ViewGroup) {
                                    ((ViewGroup) param.thisObject).setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
                                }
                            }

                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!(param.thisObject instanceof ViewGroup)) {
                                    return;
                                }
                                final ViewGroup mv = (ViewGroup) param.thisObject;
                                int animType = (param.args != null && param.args.length > 3
                                        && param.args[3] instanceof Integer)
                                        ? (Integer) param.args[3] : 1;
                                if (animType != 0) tuneMenuDuration(mv, 140);
                                Object animObj = getFieldValue(mv, "mMenuContainerAnimator");
                                concealMenuGlass(mv,animType!=0 && animObj instanceof Animator && ((Animator)animObj).isRunning()
                                        ? Math.max(0,((Animator)animObj).getTotalDuration()) : 0);
                            }
                        });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hideMenu 4-arg hook fallback: " + t);
            }
            try {
                XposedHelpers.findAndHookMethod(
                        menuCls,
                        "notifyMenuStateChangeFinish",
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!(param.thisObject instanceof ViewGroup)) {
                                    return;
                                }
                                ViewGroup mv = (ViewGroup) param.thisObject;
                                int finalState = (param.args != null && param.args.length > 0
                                        && param.args[0] instanceof Integer)
                                        ? (Integer) param.args[0] : 0;
                                if (finalState == 0) {
                                    mv.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
                                    concealMenuGlass(mv,0);
                                } else {
                                    mv.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.TRUE);
                                    PipConfig cfg = getConfig();
                                    if (cfg.globalEnabled
                                            && cfg.menuStyle == PipConstants.MENU_STYLE_IOS
                                            && cfg.iosRenderMode == PipConstants.IOS_RENDER_VISUAL) {
                                        applyMenuStyleLayout(mv, cfg, 0, 0, true);
                                    }
                                }
                            }
                        });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "notifyMenuStateChangeFinish hook fallback: " + t);
            }
            try {
                XposedHelpers.findAndHookMethod(
                        menuCls,
                        "fadeOutMenu",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.thisObject instanceof ViewGroup) {
                                    ViewGroup mv = (ViewGroup) param.thisObject;
                                    mv.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
                                    tuneMenuDuration(mv, 140);
                                    Object animator=getFieldValue(mv,"mMenuContainerAnimator");
                                    concealMenuGlass(mv, animator instanceof Animator && ((Animator)animator).isRunning()
                                            ? Math.max(0,((Animator)animator).getTotalDuration()) : 0);
                                }
                            }
                        });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "fadeOutMenu hook fallback: " + t);
            }
            XposedHelpers.findAndHookMethod(
                    menuCls,
                    "repostDelayedHide",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            PipConfig cfg = getConfig();
                            if (cfg.globalEnabled && param.args != null && param.args.length > 0) {
                                if (scrub != null && scrub.menu == param.thisObject) param.setResult(null);
                                else param.args[0] = cfg.menuTimeoutMs;
                            }
                        }
                    });
            XposedBridge.log(TAG + "Hooked PipMenuView spring animations, timeout & ripple suppression");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookMenuViewAnimations error: " + t);
        }
    }

    private static void applyMenuScrimCornerRadius(Object menuViewObj, int radiusPx) {
        if (menuViewObj == null) {
            return;
        }
        // Keep scrim drawable sharp (0px) so the parent PiP leash's hardware G2 smooth corner clips it cleanly
        try {
            Object bgObj = getFieldValue(menuViewObj, "mBackgroundDrawable");
            if (bgObj instanceof GradientDrawable) {
                ((GradientDrawable) ((GradientDrawable) bgObj).mutate()).setCornerRadius(0f);
            }
            Object containerObj = getFieldValue(menuViewObj, "mMenuContainer");
            if (containerObj instanceof View) {
                Drawable cd = ((View) containerObj).getBackground();
                if (cd instanceof GradientDrawable) {
                    ((GradientDrawable) cd.mutate()).setCornerRadius(0f);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isMenuActiveOrShowing(ViewGroup menuView) {
        if (menuView == null) {
            return false;
        }
        if (Boolean.TRUE.equals(menuView.getTag(TAG_MENU_INTENDED_ACTIVE))) {
            return true;
        }
        Object stateObj = getFieldValue(menuView, "mMenuState");
        if (stateObj instanceof Integer) {
            return ((Integer) stateObj) != 0;
        }
        return menuView.getVisibility() == View.VISIBLE;
    }

    private static void applyMenuStyleLayout(final Object menuViewObj, PipConfig cfg) {
        applyMenuStyleLayout(menuViewObj, cfg, 0, 0, false);
    }

    private static void applyMenuStyleLayout(final Object menuViewObj, PipConfig cfg, int overrideWidthPx) {
        applyMenuStyleLayout(menuViewObj, cfg, overrideWidthPx, 0, false);
    }

    private static void applyMenuStyleLayout(
            final Object menuViewObj, PipConfig cfg, int overrideWidthPx, int overrideHeightPx) {
        applyMenuStyleLayout(menuViewObj, cfg, overrideWidthPx, overrideHeightPx, false);
    }

    private static void applyMenuStyleLayout(
            final Object menuViewObj, PipConfig cfg, int overrideWidthPx, int overrideHeightPx, boolean forceApply) {
        if (!(menuViewObj instanceof ViewGroup)) {
            return;
        }
        try {
            final ViewGroup menuView = (ViewGroup) menuViewObj;
            Context ctx = menuView.getContext();
            if (ctx == null) {
                return;
            }
            if (!Boolean.TRUE.equals(menuView.getTag(TAG_MENU_RESIZE_BOUND))) {
                menuView.setTag(TAG_MENU_RESIZE_BOUND, Boolean.TRUE);
                menuView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                               int oldLeft, int oldTop, int oldRight, int oldBottom) {
                        final int newW = right - left;
                        final int newH = bottom - top;
                        int oldW = oldRight - oldLeft;
                        int oldH = oldBottom - oldTop;
                        if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
                            Object lastWObj = menuView.getTag(TAG_LAST_MENU_WIDTH);
                            Object lastHObj = menuView.getTag(TAG_LAST_MENU_HEIGHT);
                            if (lastWObj instanceof Integer && ((Integer) lastWObj) == newW
                                    && lastHObj instanceof Integer && ((Integer) lastHObj) == newH) {
                                return;
                            }
                            menuView.post(new Runnable() {
                                @Override
                                public void run() {
                                    applyMenuStyleLayout(menuView, getConfig(), newW, newH, true);
                                    menuView.requestLayout();
                                }
                            });
                        }
                    }
                });
                menuView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {}

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        menuView.setTag(TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
                        if (scrub != null && scrub.menu == menuView) scrub.finish(false);
                        concealMenuGlass(menuView, 0);
                    }
                });
            }
            Object viewRootObj = getFieldValue(menuViewObj, "mViewRoot");
            Object agObj = getFieldValue(menuViewObj, "mActionsGroup");
            Object dismissObj = getFieldValue(menuViewObj, "mDismissButton");
            Object settingsObj = getFieldValue(menuViewObj, "mSettingsButton");
            Object containerObj = getFieldValue(menuViewObj, "mMenuContainer");

            View viewRoot = (viewRootObj instanceof View) ? (View) viewRootObj : null;
            ViewGroup ag = (agObj instanceof ViewGroup) ? (ViewGroup) agObj : null;
            View dismissBtn = (dismissObj instanceof View) ? (View) dismissObj : null;
            View settingsBtn = (settingsObj instanceof View) ? (View) settingsObj : null;
            ViewGroup menuContainer = (containerObj instanceof ViewGroup) ? (ViewGroup) containerObj : null;
            View actionsContainer = (ag != null && ag.getParent() instanceof View) ? (View) ag.getParent() : null;

            OrigMenuSnapshot snap = (OrigMenuSnapshot) menuView.getTag(TAG_ORIG_STYLE);
            if (snap == null) {
                snap = new OrigMenuSnapshot();
                snap.viewRoot = viewRoot;
                snap.origViewRootBg = (viewRoot != null) ? viewRoot.getBackground() : null;
                Object bgObj = getFieldValue(menuViewObj, "mBackgroundDrawable");
                if (bgObj instanceof Drawable) {
                    snap.origMenuBgDrawable = (Drawable) bgObj;
                } else {
                    snap.origMenuBgDrawable = menuView.getBackground();
                }
                if (menuContainer != null) {
                    snap.origMenuContainerBg = menuContainer.getBackground();
                }
                if (dismissBtn != null) {
                    snap.dismissLp = cloneLayoutParams(dismissBtn.getLayoutParams());
                    snap.dismissPadL = dismissBtn.getPaddingLeft();
                    snap.dismissPadT = dismissBtn.getPaddingTop();
                    snap.dismissPadR = dismissBtn.getPaddingRight();
                    snap.dismissPadB = dismissBtn.getPaddingBottom();
                    snap.dismissBg = dismissBtn.getBackground();
                    snap.dismissElevation = dismissBtn.getElevation();
                    snap.dismissZ = dismissBtn.getTranslationZ();
                    if (dismissBtn instanceof ImageView) {
                        snap.dismissSrc = ((ImageView) dismissBtn).getDrawable();
                    }
                }
                if (settingsBtn != null) {
                    snap.settingsVis = settingsBtn.getVisibility();
                }
                if (menuContainer != null && actionsContainer != null) {
                    for (int i = 0; i < menuContainer.getChildCount(); i++) {
                        View child = menuContainer.getChildAt(i);
                        Object tag = child.getTag(TAG_IOS_EXPAND_BTN);
                        if (child != actionsContainer && tag == null
                                && child.getTag(TAG_IOS_PROGRESS_TRACK) == null) {
                            snap.stockExpandContainer = child;
                            snap.stockExpandVis = child.getVisibility();
                            break;
                        }
                    }
                }
                if (actionsContainer != null) {
                    snap.actionsContainerLp = cloneLayoutParams(actionsContainer.getLayoutParams());
                    snap.actionsPadL = actionsContainer.getPaddingLeft();
                    snap.actionsPadT = actionsContainer.getPaddingTop();
                    snap.actionsPadR = actionsContainer.getPaddingRight();
                    snap.actionsPadB = actionsContainer.getPaddingBottom();
                }
                if (ag != null) {
                    snap.actionsClipChildren = ag.getClipChildren();
                    snap.actionsClipToPadding = ag.getClipToPadding();
                }
                menuView.setTag(TAG_ORIG_STYLE, snap);
            }

            boolean iosMode = cfg.globalEnabled && cfg.menuStyle == PipConstants.MENU_STYLE_IOS;
            View iosExpandBtn = findChildWithKeyTag(menuContainer, TAG_IOS_EXPAND_BTN);
            View iosTrack = findChildWithKeyTag(menuContainer, TAG_IOS_PROGRESS_TRACK);

            if (!iosMode) {
                concealMenuGlass(menuView, 0);
                menuView.setTag(TAG_LAST_MENU_STYLE_SIG, null);
                menuView.setTag(TAG_LAST_METRICS, null);
                View vr = (viewRoot != null) ? viewRoot : snap.viewRoot;
                if (vr != null) {
                    vr.setBackground(snap.origViewRootBg != null ? snap.origViewRootBg : snap.origMenuBgDrawable);
                }
                menuView.setBackground(null);
                if (menuContainer != null) {
                    menuContainer.setBackground(snap.origMenuContainerBg);
                }
                if (ag != null) {
                    ag.setClipChildren(snap.actionsClipChildren);
                    ag.setClipToPadding(snap.actionsClipToPadding);
                    for (int i = 0; i < ag.getChildCount(); i++) {
                        View button = ag.getChildAt(i);
                        Object style = button.getTag(TAG_ORIGINAL_ACTION);
                        if (style instanceof OriginalAction) ((OriginalAction)style).restore(button);
                        button.setVisibility(View.VISIBLE);
                    }
                }
                if (dismissBtn != null) {
                    if (snap.dismissLp != null) {
                        dismissBtn.setLayoutParams(cloneLayoutParams(snap.dismissLp));
                    }
                    dismissBtn.setPadding(snap.dismissPadL, snap.dismissPadT, snap.dismissPadR, snap.dismissPadB);
                    clearPressMotion(dismissBtn);
                    dismissBtn.setElevation(snap.dismissElevation);
                    dismissBtn.setTranslationZ(snap.dismissZ);
                    dismissBtn.setBackground(snap.dismissBg);
                    if (dismissBtn instanceof ImageView && snap.dismissSrc != null) {
                        ((ImageView) dismissBtn).setImageDrawable(snap.dismissSrc);
                    }
                }
                if (settingsBtn != null) {
                    settingsBtn.setVisibility(snap.settingsVis);
                }
                if (snap.stockExpandContainer != null) {
                    snap.stockExpandContainer.setVisibility(snap.stockExpandVis);
                }
                if (actionsContainer != null) {
                    if (snap.actionsContainerLp != null) {
                        actionsContainer.setLayoutParams(cloneLayoutParams(snap.actionsContainerLp));
                    }
                    actionsContainer.setPadding(
                            snap.actionsPadL, snap.actionsPadT, snap.actionsPadR, snap.actionsPadB);
                }
                if (iosExpandBtn != null) {
                    iosExpandBtn.setVisibility(View.GONE);
                }
                if (iosTrack != null) {
                    iosTrack.setVisibility(View.GONE);
                }
                if (overrideWidthPx > 0) {
                    menuView.requestLayout();
                }
                return;
            }

            // Authentic iOS 26 Liquid Glass Picture-in-Picture Menu Layout
            int winW = overrideWidthPx;
            int winH = overrideHeightPx;
            if (winW <= 0) {
                winW = menuView.getWidth();
            }
            if (winH <= 0) {
                winH = menuView.getHeight();
            }
            if (winW <= 0 || winH <= 0) {
                Object bs = activeBoundsStateRef.get();
                Object bObj = (bs != null) ? callMethodZero(bs, "getBounds") : null;
                if (bObj instanceof Rect) {
                    if (winW <= 0) {
                        winW = ((Rect) bObj).width();
                    }
                    if (winH <= 0) {
                        winH = ((Rect) bObj).height();
                    }
                }
            }
            if (winW <= 0) {
                winW = dpToPx(ctx, 220);
            }
            if (winH <= 0) {
                winH = Math.round(winW * 9f / 16f);
            }
            menuView.setTag(TAG_LAST_MENU_WIDTH, winW);
            menuView.setTag(TAG_LAST_MENU_HEIGHT, winH);
            int actionCount = (ag != null) ? ag.getChildCount() : 0;
            Object ctrl = getFieldValue(menuViewObj, "mController");
            MediaController cachedMc = currentPipMedia(ctrl != null ? ctrl : activeMenuControllerRef.get());
            boolean menuActive = isMenuActiveOrShowing(menuView);
            String owner = activePipPkg;
            boolean liveGlass = cfg.menuOpticsEnabled();
            boolean appProvidesFrame = PIP2.equals(activeShell) && PipConstants.BILI_PACKAGE.equals(owner);
            int styleSig = (((((winW * 31) + winH) * 31 + actionCount) * 31 + cfg.iosRenderMode) * 31
                    + cfg.cornerRadiusDp) * 31 + (appProvidesFrame ? 1 : 0);

            styleSig = 31 * styleSig + (cfg.allowTinyPip ? 1 : 0);
            styleSig = 31 * styleSig + cfg.glassProfile.hashCode();
            styleSig = 31 * styleSig + (liveGlass ? 1 : 0);
            float density = Math.max(1f, ctx.getResources().getDisplayMetrics().density);

            Object prevSig = menuView.getTag(TAG_LAST_MENU_STYLE_SIG);
            Object cachedMetricsObj = menuView.getTag(TAG_LAST_METRICS);
            if (!forceApply && prevSig instanceof Integer && ((Integer) prevSig) == styleSig
                    && cachedMetricsObj instanceof IosPipLayoutMetrics
                    && (!liveGlass || !menuActive || owner == null
                        || (glassMenu == menuView && owner.equals(glassMenuOwner)))
                    && iosExpandBtn != null && iosExpandBtn.getVisibility() == View.VISIBLE
                    && iosTrack != null) {
                if (settingsBtn != null && settingsBtn.getVisibility() != View.GONE) {
                    settingsBtn.setVisibility(View.GONE);
                }
                if (snap.stockExpandContainer != null && snap.stockExpandContainer.getVisibility() != View.GONE) {
                    snap.stockExpandContainer.setVisibility(View.GONE);
                }
                refreshMenuTint(menuView, cfg);
                IosPipLayoutMetrics cm = (IosPipLayoutMetrics) cachedMetricsObj;
                updateIosProgressBarInContainer(menuContainer, cachedMc, cm.showProgressTrack);
                return;
            }
            menuView.setTag(TAG_LAST_MENU_STYLE_SIG, styleSig);
            menuView.setTag(TAG_MENU_LIGHT, lightAppearance(ctx));

            IosPipLayoutMetrics m = IosPipLayoutMetrics.compute(
                    winW, winH, density, cfg.cornerRadiusDp, actionCount, cfg.iosRenderMode, cfg.allowTinyPip,
                    cachedMetricsObj instanceof IosPipLayoutMetrics ? (IosPipLayoutMetrics)cachedMetricsObj : null);
            menuView.setTag(TAG_LAST_METRICS, m);

            int scrimColor = liveGlass && appProvidesFrame ? android.graphics.Color.TRANSPARENT : 0x1F000000;
            Drawable scrim = new android.graphics.drawable.ColorDrawable(scrimColor);
            if (menuCapture == null || !menuCapture.ownsBackground(menuView)) menuView.setBackground(null);
            if (viewRoot != null) {
                viewRoot.setBackground(null);
            }
            if (menuContainer != null) {
                menuContainer.setBackground(scrim);
            } else if (viewRoot != null) {
                viewRoot.setBackground(scrim);
            } else {
                menuView.setBackground(scrim);
            }

            if (settingsBtn != null) {
                settingsBtn.setVisibility(View.GONE);
            }
            if (snap.stockExpandContainer != null) {
                snap.stockExpandContainer.setVisibility(View.GONE);
            }

            if (dismissBtn != null) {
                ViewGroup.LayoutParams curDlp = dismissBtn.getLayoutParams();
                if (curDlp instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(m.cornerBtnSizePx, m.cornerBtnSizePx);
                    dlp.gravity = Gravity.TOP | Gravity.START;
                    dlp.setMargins(m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx);
                    dismissBtn.setLayoutParams(dlp);
                } else if (curDlp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) curDlp;
                    mlp.width = m.cornerBtnSizePx;
                    mlp.height = m.cornerBtnSizePx;
                    mlp.setMargins(m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx);
                    dismissBtn.setLayoutParams(mlp);
                }
                dismissBtn.setPadding(m.cornerIconPadPx, m.cornerIconPadPx, m.cornerIconPadPx, m.cornerIconPadPx);
                applyGlassBackground(
                        dismissBtn, IosLiquidGlassDrawable.SHAPE_CIRCLE, cfg.iosRenderMode,
                        density, cfg.glassProfile, liveGlass);
                if (dismissBtn instanceof ImageView) {
                    ImageView iv = (ImageView) dismissBtn;
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
                    Icon closeIcon = loadModuleIosIcon(ctx, "ic_ios_close");
                    if (closeIcon != null) {
                        iv.setImageIcon(closeIcon);
                    }
                }
                dismissBtn.setTag(TAG_SKIP_DIR, 0);
                attachSpringTouch(dismissBtn, m.pressScale, m.overshootTension, m.releaseUpMs);
            }

            if (menuContainer != null) {
                ImageButton expandBtn = (iosExpandBtn instanceof ImageButton)
                        ? (ImageButton) iosExpandBtn : null;
                if (expandBtn == null) {
                    expandBtn = new ImageButton(ctx);
                    expandBtn.setTag(TAG_IOS_EXPAND_BTN, Boolean.TRUE);
                    expandBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    expandBtn.setContentDescription("Restore Fullscreen");
                    expandBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            ViewGroup menu = (ViewGroup) menuViewObj;
                            Object controller = getFieldValue(menu, "mController");
                            if (controller == null || Boolean.TRUE.equals(menu.getTag(TAG_EXPANDING))) return;
                            menu.setTag(TAG_EXPANDING, Boolean.TRUE);
                            // Shell owns both operations. Start expansion in the same click dispatch
                            // so the outgoing menu can fade during the window transition.
                            try {
                                XposedHelpers.callMethod(menu, "hideMenu", null, false, true,
                                        ValueAnimator.areAnimatorsEnabled() ? 1 : 0);
                            } finally {
                                callMethodZero(controller, "onPipExpand");
                            }
                        }
                    });
                    menuContainer.addView(expandBtn);
                }
                FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(m.cornerBtnSizePx, m.cornerBtnSizePx);
                elp.gravity = Gravity.TOP | Gravity.END;
                elp.setMargins(m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx, m.cornerMarginPx);
                expandBtn.setLayoutParams(elp);
                expandBtn.setVisibility(View.VISIBLE);
                expandBtn.setPadding(m.cornerIconPadPx, m.cornerIconPadPx, m.cornerIconPadPx, m.cornerIconPadPx);
                applyGlassBackground(
                        expandBtn, IosLiquidGlassDrawable.SHAPE_CIRCLE, cfg.iosRenderMode,
                        density, cfg.glassProfile, liveGlass);
                expandBtn.setImageTintList(ColorStateList.valueOf(Color.WHITE));
                Icon exitIcon = loadModuleIosIcon(ctx, "ic_ios_pip_exit");
                if (exitIcon != null) {
                    expandBtn.setImageIcon(exitIcon);
                }
                expandBtn.setTag(TAG_SKIP_DIR, 0);
                attachSpringTouch(expandBtn, m.pressScale, m.overshootTension, m.releaseUpMs);
            }

            if (actionsContainer != null && ag != null) {
                FrameLayout.LayoutParams aclp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, m.playBtnSizePx);
                aclp.gravity = Gravity.CENTER;
                aclp.topMargin = m.centerVerticalBiasPx;
                actionsContainer.setLayoutParams(aclp);
                actionsContainer.setPadding(0, 0, 0, 0);

                ag.setClipChildren(false);
                ag.setClipToPadding(false);
                int cnt = ag.getChildCount();
                for (int i = 0; i < cnt; i++) {
                    View btn = ag.getChildAt(i);
                    if (btn.getTag(TAG_ORIGINAL_ACTION) == null) {
                        btn.setTag(TAG_ORIGINAL_ACTION, new OriginalAction(btn));
                    }
                    boolean isSideSkip = (cnt == 3 && i != 1);
                    if (isSideSkip && !m.showSkipButtons) {
                        btn.setVisibility(View.GONE);
                        continue;
                    }
                    btn.setVisibility(View.VISIBLE);
                    boolean center = (cnt == 3 && i == 1) || (cnt == 1);
                    int sz = center ? m.playBtnSizePx : m.skipBtnSizePx;
                    ViewGroup.LayoutParams blp = btn.getLayoutParams();
                    LinearLayout.LayoutParams nb = new LinearLayout.LayoutParams(sz, sz);
                    nb.gravity = Gravity.CENTER_VERTICAL;
                    if (center && cnt == 3 && m.showSkipButtons) {
                        nb.setMargins(m.centerGapPx, 0, m.centerGapPx, 0);
                    } else {
                        nb.setMargins(0, 0, 0, 0);
                    }
                    if (blp != null) {
                        btn.setLayoutParams(nb);
                    }
                    int bPad = center ? m.playIconPadPx : m.skipIconPadPx;
                    btn.setPadding(bPad, bPad, bPad, bPad);
                    applyGlassBackground(
                            btn, IosLiquidGlassDrawable.SHAPE_CIRCLE, cfg.iosRenderMode,
                            density, cfg.glassProfile, liveGlass);
                    if (btn instanceof ImageView) {
                        ImageView iv = (ImageView) btn;
                        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
                    }
                }
            }

            if (menuContainer != null) {
                View existingTrack = findChildWithKeyTag(menuContainer, TAG_IOS_PROGRESS_TRACK);
                ViewGroup track = (existingTrack instanceof ViewGroup) ? (ViewGroup) existingTrack : null;
                if (!m.showProgressTrack) {
                    if (track != null) {
                        track.setVisibility(View.GONE);
                    }
                } else {
                    if (track == null) {
                        FrameLayout shell = new FrameLayout(ctx);
                        shell.setTag(TAG_IOS_PROGRESS_TRACK, Boolean.TRUE);
                        shell.addView(new View(ctx));
                        View fill = new View(ctx);
                        fill.setTag(TAG_IOS_PROGRESS_FILL, Boolean.TRUE);
                        shell.addView(fill, new FrameLayout.LayoutParams(0, 1));

                        menuContainer.addView(shell);
                        track = shell;
                    }
                    FrameLayout.LayoutParams shellParams = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, m.trackHeightPx, Gravity.BOTTOM);
                    shellParams.setMargins(m.trackHorizMarginPx, 0, m.trackHorizMarginPx, m.trackBottomMarginPx);
                    track.setLayoutParams(shellParams);
                    applyGlassBackground(track, IosLiquidGlassDrawable.SHAPE_PILL, cfg.iosRenderMode,
                            density, cfg.glassProfile, liveGlass);
                    int inset = Math.round(m.trackHeightPx / 3f);
                    track.setPadding(inset, inset, inset, inset);
                    android.graphics.drawable.GradientDrawable rail = new android.graphics.drawable.GradientDrawable();
                    rail.setColor(0x55FFFFFF);
                    rail.setCornerRadius(m.trackRadiusPx);
                    track.getChildAt(0).setBackground(rail);
                    track.getChildAt(0).setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                    View fill = track.getChildAt(1);
                    ViewGroup.LayoutParams inner = fill.getLayoutParams();
                    inner.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    fill.setLayoutParams(inner);
                    fill.setBackground(IosLiquidGlassDrawable.makeProgressFillDrawable(m.trackRadiusPx));
                    MediaController mc = cachedMc;
                    updateIosProgressBarInContainer(menuContainer, mc, true);
                }
            }
            if (visualScreenReady && liveGlass && menuActive && owner != null) {
                List<View> controls=new ArrayList<>(6);
                if(dismissBtn!=null)controls.add(dismissBtn);
                if(ag!=null)for(int i=0;i<ag.getChildCount();i++)controls.add(ag.getChildAt(i));
                if(menuContainer!=null){
                    View expand=findChildWithKeyTag(menuContainer,TAG_IOS_EXPAND_BTN);
                    View progress=findChildWithKeyTag(menuContainer,TAG_IOS_PROGRESS_TRACK);
                    if(expand!=null)controls.add(expand);
                    if(progress!=null)controls.add(progress);
                }
                if (menuCapture != null) menuCapture.resume();
                glassControls=controls;
                if (glassMenu != menuView || !owner.equals(glassMenuOwner)) {
                    if (glassMenu != null) concealMenuGlass(glassMenu, 0);
                    glassControls = controls;
                    glassMenu = menuView;
                    glassMenuOwner = owner;
                    biliUsesTaskFrame = false;
                    biliFrameSource = appProvidesFrame ? observeBiliFrameSource(menuView) : null;
                    glassObserver=menuView.getViewTreeObserver();
                    glassPreDraw=()->{
                        if(glassMenu==menuView)publishMenuGlass(menuView,glassControls,-1);
                        return true;
                    };
                    glassObserver.addOnPreDrawListener(glassPreDraw);
                    glassStart=android.os.SystemClock.uptimeMillis();
                }
                glassProfile = cfg.glassProfile;
                if(glassUpdate!=null)menuView.removeCallbacks(glassUpdate);
                glassUpdate=()->publishMenuGlass(menuView,controls,3);
                menuView.postOnAnimation(glassUpdate);
            } else if (menuCapture == null || !menuCapture.holding || !liveGlass) {
                concealMenuGlass(menuView, 0);
            }
        } catch (Throwable ignored) {}
    }

    private static volatile boolean visualScreenReady = true;
    private static ViewGroup glassMenu;
    private static String glassMenuOwner;
    private static PipGlassProfile glassProfile = PipGlassProfile.DEFAULT;
    private static PipGlassProfile sentGlassProfile;
    private static PipMenuCapture menuCapture;
    private static boolean captureUnavailable;
    private static android.os.ResultReceiver biliFrameSource;
    private static boolean biliUsesTaskFrame;

    private static android.os.ResultReceiver observeBiliFrameSource(ViewGroup menu) {
        return new android.os.ResultReceiver(menu.getHandler()) {
            @Override protected void onReceiveResult(int useTask, android.os.Bundle unused) {
                if (this != biliFrameSource || glassMenu != menu || !visualScreenReady
                        || !isMenuActiveOrShowing(menu)) return;
                biliUsesTaskFrame = useTask == 1;
                if (biliUsesTaskFrame && sentGlassBounds != null) {
                    publishCapturedGlass(menu, sentMenuWidth, sentMenuHeight);
                } else if (menuCapture != null) {
                    menuCapture.close();
                    menuCapture = null;
                }
            }
        };
    }
    private static Runnable glassUpdate;
    private static long glassStart;
    private static List<View> glassControls;
    private static android.view.ViewTreeObserver glassObserver;
    private static android.view.ViewTreeObserver.OnPreDrawListener glassPreDraw;
    private static final android.graphics.Matrix controlToMenu = new android.graphics.Matrix();
    private static final android.graphics.RectF visibleGlass = new android.graphics.RectF();
    private static final int[] pendingGlassBounds = new int[24];
    private static int[] sentGlassBounds;
    private static final float[] pendingRoundness = new float[6];
    private static float[] sentRoundness;
    private static int sentMenuWidth, sentMenuHeight;

    private static void detachGlassObserver() {
        if(glassObserver!=null && glassObserver.isAlive() && glassPreDraw!=null)
            glassObserver.removeOnPreDrawListener(glassPreDraw);
        glassObserver=null;
        glassPreDraw=null;
        sentGlassBounds=null;
    }

    private static void fadePlayerGlass(ViewGroup menu, String owner, long duration) {
        menu.getContext().sendBroadcast(new android.content.Intent(PipGlassSession.ACTION).setPackage(owner)
                    .putExtra("sequence",android.os.SystemClock.elapsedRealtimeNanos())
                    .putExtra("start_ms",android.os.SystemClock.uptimeMillis())
                    .putExtra("exit_fade_ms",Math.min(duration,500L)));
    }

    private static void concealMenuGlass(ViewGroup menu,long duration) {
        if (scrub != null && scrub.menu == menu && !Boolean.TRUE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE))) scrub.finish(false);
        if(glassMenu!=menu)return;
        if (duration > 0 && menuCapture != null) {
            Object animation = getFieldValue(menu, "mMenuContainerAnimator");
            if (animation instanceof Animator && ((Animator)animation).isRunning()) {
                PipMenuCapture capture = menuCapture;
                if (!capture.holding) {
                    capture.hold();
                    if (PIP2.equals(activeShell) && PipConstants.BILI_PACKAGE.equals(glassMenuOwner))
                        fadePlayerGlass(menu, glassMenuOwner, duration);
                    ((Animator)animation).addListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator ended) {
                            ended.removeListener(this);
                            if (menuCapture == capture && capture.holding
                                    && Boolean.FALSE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE)))
                                concealMenuGlass(menu, 0);
                        }
                    });
                }
                return;
            }
        }
        if(glassUpdate!=null)menu.removeCallbacks(glassUpdate);
        detachGlassObserver();
        String owner = glassMenuOwner;
        glassUpdate=null;glassMenu=null;glassControls=null;glassMenuOwner=null;
        if (menuCapture != null) {
            menuCapture.close();
            menuCapture = null;
        }
        captureUnavailable = false;
        biliFrameSource = null;
        biliUsesTaskFrame = false;
        if (PIP2.equals(activeShell) && PipConstants.BILI_PACKAGE.equals(owner)) {
            fadePlayerGlass(menu, owner, duration);
        }
    }

    private static void publishMenuGlass(ViewGroup menu,List<View> controls,int retries) {
        if (!visualScreenReady || glassMenu != menu || !isMenuActiveOrShowing(menu)) return;
        int width = menu.getWidth(), height = menu.getHeight();
        int count = 0;
        for (View control : controls) {
            if (!control.isShown() || control.getWidth() <= 0 || control.getHeight() <= 0 || count >= 24) continue;
            controlToMenu.reset();
            control.transformMatrixToGlobal(controlToMenu);
            menu.transformMatrixToLocal(controlToMenu);
            Drawable background = control.getBackground();
            if (!(background instanceof IosLiquidGlassDrawable) || background.getBounds().isEmpty()) continue;
            IosLiquidGlassDrawable material = (IosLiquidGlassDrawable)background;
            visibleGlass.set(material.getBounds());
            pendingRoundness[count / 4] = material.glassCornerRadius()
                    / Math.min(visibleGlass.width(), visibleGlass.height());
            controlToMenu.mapRect(visibleGlass);
            int x = Math.round(visibleGlass.left), y = Math.round(visibleGlass.top);
            pendingGlassBounds[count++] = x;
            pendingGlassBounds[count++] = y;
            pendingGlassBounds[count++] = Math.round(visibleGlass.right) - x;
            pendingGlassBounds[count++] = Math.round(visibleGlass.bottom) - y;
        }
        boolean changed = !glassProfile.equals(sentGlassProfile)
                || sentMenuWidth != width || sentMenuHeight != height
                || sentGlassBounds == null || sentGlassBounds.length != count;
        for (int i=0; !changed && i<count; i++) changed = sentGlassBounds[i] != pendingGlassBounds[i];
        for (int i=0; !changed && i<count/4; i++) changed = sentRoundness[i] != pendingRoundness[i];
        if ((changed || retries >= 0) && width > 0 && height > 0) {
            sentGlassProfile = glassProfile;
            sentMenuWidth = width;
            sentMenuHeight = height;
            sentGlassBounds = java.util.Arrays.copyOf(pendingGlassBounds,count);
            sentRoundness = java.util.Arrays.copyOf(pendingRoundness,count/4);
            if (PIP2.equals(activeShell) && PipConstants.BILI_PACKAGE.equals(glassMenuOwner)) {
                menu.getContext().sendBroadcast(new android.content.Intent(PipGlassSession.ACTION)
                        .setPackage(glassMenuOwner)
                        .putExtra("frame_source_reply", biliFrameSource)
                        .putExtra("sequence", android.os.SystemClock.elapsedRealtimeNanos())
                        .putExtra("start_ms", glassStart).putExtra("width", width).putExtra("height", height)
                        .putExtra("bounds", sentGlassBounds).putExtra("roundness", sentRoundness)
                        .putExtra("glass_profile", sentGlassProfile.toVideoValues()));
                if (biliUsesTaskFrame) publishCapturedGlass(menu, width, height);
            } else {
                publishCapturedGlass(menu, width, height);
            }
        }
        // The player and Shell finish attaching on different frames, including on first entry.
        Runnable generation = glassUpdate;
        if (retries > 0) menu.postDelayed(() -> {
            if (generation == glassUpdate) publishMenuGlass(menu, controls, retries - 1);
        }, retries == 3 ? 32 : 180);
    }

    private static void publishCapturedGlass(ViewGroup menu, int width, int height) {
        if (!sentGlassProfile.samplesVideo() || sentGlassBounds.length == 0) {
            if (menuCapture != null) {
                menuCapture.close();
                menuCapture = null;
            }
            return;
        }
        if (Build.VERSION.SDK_INT < 33 || captureUnavailable) return;
        if (menuCapture == null) {
            Object handler = activeTouchHandlerRef.get();
            Object transition = handler == null ? null : getFieldValue(handler, "mPipTransitionState");
            Object task = transition == null ? null : callMethodZero(transition, "getPinnedTaskLeash");
            if (LEGACY_PIP.equals(activeShell)) task = getFieldValue(activeMenuControllerRef.get(), "mLeash");
            Object root = callMethodZero(menu, "getViewRootImpl");
            Object controls = root == null ? null : callMethodZero(root, "getSurfaceControl");
            if (!(task instanceof SurfaceControl) || !(controls instanceof SurfaceControl)
                    || !((SurfaceControl)task).isValid() || !((SurfaceControl)controls).isValid()
                    || task == controls) return;
            try {
                int uid = menu.getContext().getPackageManager().getPackageUid(glassMenuOwner, 0);
                menuCapture = new PipMenuCapture(menu, (View)getFieldValue(menu,"mMenuContainer"), (SurfaceControl)task, (SurfaceControl)controls, uid);
            } catch (Exception | LinkageError unavailable) {
                captureUnavailable = true;
                android.util.Log.d("ColorPiPMenuCapture", "PiP task source unavailable", unavailable);
                return;
            }
        }
        menuCapture.update(sentGlassBounds, sentRoundness, width, height, sentGlassProfile);
    }

    private static void refreshMenuTint(ViewGroup menu, PipConfig cfg) {
        if (!cfg.globalEnabled || cfg.menuStyle != PipConstants.MENU_STYLE_IOS) return;
        boolean light = lightAppearance(menu.getContext());
        if (Boolean.valueOf(light).equals(menu.getTag(TAG_MENU_LIGHT))) return;
        tintControls(menu, light, cfg.glassProfile);
        menu.setTag(TAG_MENU_LIGHT, light);
    }

    private static void tintControls(View view, boolean light, PipGlassProfile profile) {
        Drawable face = view.getBackground();
        if (face instanceof IosLiquidGlassDrawable) {
            ((IosLiquidGlassDrawable)face).setLightAppearance(light);
        } else if (Integer.valueOf(-1).equals(view.getTag(TAG_GLASS_RENDER_MODE))
                && face instanceof android.graphics.drawable.GradientDrawable) {
            ((android.graphics.drawable.GradientDrawable)face).setColor(
                    Math.min(255, Math.round(128f * profile.tintGain(light))) << 24);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) tintControls(group.getChildAt(i), light, profile);
        }
    }

    private static boolean lightAppearance(Context ctx) {
        int mode = ctx.getResources().getConfiguration().uiMode;
        int choice = prefs.getInt(PipConstants.KEY_MENU_APPEARANCE,
                prefs.getInt(PipConstants.KEY_APPEARANCE, PipConstants.APPEARANCE_SYSTEM));
        return PipConstants.nightMask(choice, mode)
                == android.content.res.Configuration.UI_MODE_NIGHT_NO;
    }

    private static void applyGlassBackground(View target, int shapeType, int renderMode,
            float density, PipGlassProfile profile, boolean opticsEnabled) {
        if (target == null) return;
        Object currentMode = target.getTag(TAG_GLASS_RENDER_MODE);
        if (!opticsEnabled) {
            target.setElevation(0f);
            target.setTranslationZ(0f);
            android.graphics.drawable.GradientDrawable face;
            if (Integer.valueOf(-1).equals(currentMode) && target.getBackground() instanceof android.graphics.drawable.GradientDrawable) {
                face = (android.graphics.drawable.GradientDrawable) target.getBackground();
            } else {
                face = new android.graphics.drawable.GradientDrawable();
                if (shapeType == IosLiquidGlassDrawable.SHAPE_CIRCLE) face.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                else face.setCornerRadius(Float.MAX_VALUE);
                target.setBackground(face);
                target.setTag(TAG_GLASS_RENDER_MODE, -1);
            }
            int color = Math.min(255, Math.round(128f * profile.tintGain(lightAppearance(target.getContext())))) << 24;
            if (face.getColor() == null || face.getColor().getDefaultColor() != color) face.setColor(color);
            return;
        }
        IosLiquidGlassDrawable material;
        if (target.getBackground() instanceof IosLiquidGlassDrawable && currentMode instanceof Integer
                && ((Integer) currentMode) == renderMode) {
            material = (IosLiquidGlassDrawable)target.getBackground();
        } else {
            material = shapeType == IosLiquidGlassDrawable.SHAPE_CIRCLE
                    ? IosLiquidGlassDrawable.forCircleButton(renderMode, density)
                    : IosLiquidGlassDrawable.forPillTrack(renderMode, density);
            target.setTag(TAG_GLASS_RENDER_MODE, renderMode);
            target.setBackground(material);
        }
        if (shapeType == IosLiquidGlassDrawable.SHAPE_CIRCLE) target.setElevation(1.25f * density);
        material.setLightAppearance(lightAppearance(target.getContext()));
        material.setGlassProfile(profile);
    }

    private static void tuneMenuDuration(ViewGroup menu, long duration) {
        PipConfig cfg = getConfig();
        if (!cfg.globalEnabled || cfg.menuStyle != PipConstants.MENU_STYLE_IOS
                || cfg.springPreset == PipConstants.SPRING_PRESET_NATIVE) return;
        Object value = getFieldValue(menu, "mMenuContainerAnimator");
        if (value instanceof Animator) ((Animator)value).setDuration(duration);
    }

    private static RailGesture scrub;
    private static boolean replayingDown, drainTouch;
    private static final android.graphics.RectF scrubBounds = new android.graphics.RectF();

    // Shell owns the display input channel and normally converts a move into a window drag.
    // Claim only gestures starting on the visible progress rail of the current pinned task.
    private static boolean routeTrackGesture(Object handler, MotionEvent event) {
        if (replayingDown) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (scrub != null) scrub.finish(false);
            drainTouch = false;
            Object controller = getFieldValue(handler, "mMenuController");
            Object menuObject = controller == null ? null : getFieldValue(controller, "mPipMenuView");
            if (!(menuObject instanceof ViewGroup)) return false;
            ViewGroup menu = (ViewGroup)menuObject;
            if (!Boolean.TRUE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE))) return false;
            Object container = getFieldValue(menu, "mMenuContainer");
            if (!(container instanceof ViewGroup) || ((ViewGroup)container).getAlpha() < .1f) return false;
            View rail = findChildWithKeyTag((ViewGroup)container, TAG_IOS_PROGRESS_TRACK);
            if (rail == null || !rail.isShown() || rail.getWidth() == 0 || menu.getWidth() == 0 || menu.getHeight() == 0)
                return false;
            Object state = getFieldValue(handler, "mPipBoundsState");
            Object rect = state == null ? null : callMethodZero(state, "getBounds");
            if (!(rect instanceof Rect) || ((Rect)rect).isEmpty()) return false;
            Rect task = (Rect)rect;
            android.graphics.Matrix matrix = new android.graphics.Matrix();
            rail.transformMatrixToGlobal(matrix);
            menu.transformMatrixToLocal(matrix);
            scrubBounds.set(0, 0, rail.getWidth(), rail.getHeight());
            matrix.mapRect(scrubBounds);
            float sx = (float)task.width()/menu.getWidth(), sy = (float)task.height()/menu.getHeight();
            scrubBounds.set(task.left+sx*scrubBounds.left, task.top+sy*scrubBounds.top,
                    task.left+sx*scrubBounds.right, task.top+sy*scrubBounds.bottom);
            if (!scrubBounds.contains(event.getRawX(), event.getRawY())) return false;
            MediaController mc = currentPipMedia(controller);
            PlaybackState playback = mc == null ? null : mc.getPlaybackState();
            MediaMetadata meta = mc == null ? null : mc.getMetadata();
            long duration = meta == null ? 0 : meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (playback == null || playback.getPosition() < 0 || duration <= 0 ||
                    (playback.getActions() & PlaybackState.ACTION_SEEK_TO) == 0) return false;
            scrub = new RailGesture(menu, rail, mc, bindPlayback(mc, playback, meta), duration, event);
            scrub.begin();
            return true;
        }
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP &&
                action != MotionEvent.ACTION_CANCEL && action != MotionEvent.ACTION_POINTER_UP &&
                action != MotionEvent.ACTION_POINTER_DOWN) return false;
        boolean consumed = scrub != null ? scrub.handle(handler, event) : drainTouch;
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) drainTouch = false;
        return consumed;
    }

    private static final class RailGesture implements Runnable {
        final ViewGroup menu;
        final View rail, fill;
        final PressMotion motion;
        final MediaController mc;
        final MotionEvent down;
        final long generation, duration;
        final float width, density;
        final int slop;
        final boolean proportional;
        boolean armed, moved;
        float latestX, anchorX;
        long anchor, target;

        RailGesture(ViewGroup menu, View rail, MediaController mc, long generation, long duration, MotionEvent event) {
            this.menu = menu; this.rail = rail; this.mc = mc;
            motion = pressMotion(rail);
            this.generation = generation; this.duration = duration;
            fill = findChildWithKeyTag((ViewGroup)rail, TAG_IOS_PROGRESS_FILL);
            down = MotionEvent.obtain(event);
            latestX = event.getRawX();
            width = Math.max(1f, scrubBounds.width() / rail.getScaleX() *
                    (rail.getWidth()-rail.getPaddingLeft()-rail.getPaddingRight()) / rail.getWidth());
            density = rail.getResources().getDisplayMetrics().density;
            slop = android.view.ViewConfiguration.get(rail.getContext()).getScaledTouchSlop();
            proportional = prefs.getInt(PipConstants.KEY_SCRUB_MODE, PipConstants.DEFAULT_SCRUB_MODE) == 1;
        }

        void begin() {
            callMethodZero(menu, "cancelDelayedHide");
            motion.railTarget(.92f, false);
            rail.postDelayed(this, Math.max(0, down.getDownTime() +
                    android.view.ViewConfiguration.getLongPressTimeout() - SystemClock.uptimeMillis()));
        }

        private boolean current() {
            MediaController active = currentPipMedia(activeMenuControllerRef.get());
            if (active == null || !active.getSessionToken().equals(mc.getSessionToken()) ||
                    !rail.isShown() || !Boolean.TRUE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE))) return false;
            PlaybackState state = active.getPlaybackState();
            return state != null && state.getPosition() >= 0 && (state.getActions() & PlaybackState.ACTION_SEEK_TO) != 0
                    && bindPlayback(active, state, active.getMetadata()) == generation;
        }

        @Override public void run() {
            if (scrub != this) return;
            if (!current()) { finish(false); return; }
            armed = true;
            anchorX = latestX;
            anchor = target = Math.min(duration, estimateBoundPosition(mc.getPlaybackState(), SystemClock.elapsedRealtime()));
            rail.setPressed(true);
            motion.railTarget(1.17f, false);
            rail.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        }

        boolean handle(Object handler, MotionEvent e) {
            int action = e.getActionMasked();
            latestX = e.getRawX();
            // No player IPC on horizontal move events. Revalidate the transport at commit.
            if (action == MotionEvent.ACTION_CANCEL || !rail.isShown() || !PLAYBACK.isCurrent(generation)
                    || (action == MotionEvent.ACTION_UP && !current())) {
                finish(false);
                return true;
            }
            if (!armed && (action == MotionEvent.ACTION_POINTER_DOWN ||
                    Math.hypot(latestX-down.getRawX(), e.getRawY()-down.getRawY()) > slop)) {
                MotionEvent start = MotionEvent.obtain(down);
                finish(false);
                drainTouch = false;
                replayingDown = true;
                try { XposedHelpers.callMethod(handler, "handleTouchEvent", start); }
                finally { replayingDown = false; start.recycle(); }
                return false;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) { finish(false); return true; }
            if (armed && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                float dx = latestX - anchorX;
                moved = Math.abs(dx) > slop;
                target = moved ? Math.max(0, Math.min(duration, anchor + Math.round(dx *
                        (proportional ? (double)duration/width : 300.0/density)))) : anchor;
                int inner = rail.getWidth()-rail.getPaddingLeft()-rail.getPaddingRight();
                ViewGroup.LayoutParams lp = fill.getLayoutParams();
                int px = (int)Math.round(inner * ((double)target/duration));
                if (lp.width != px) { lp.width = px; fill.setLayoutParams(lp); }
            }
            if (action == MotionEvent.ACTION_UP) {
                if (armed && moved && target != anchor) {
                    PlaybackState state = mc.getPlaybackState();
                    PLAYBACK.recordSeek(generation, target, SystemClock.elapsedRealtime(), state.getLastPositionUpdateTime());
                    mc.getTransportControls().seekTo(target);
                    rail.postDelayed(() -> {
                        if (rail.isShown() && rail.getParent() instanceof ViewGroup && PLAYBACK.isCurrent(generation))
                            updateIosProgressBarInContainer((ViewGroup)rail.getParent(), mc, true);
                    }, PipPlaybackTimeline.SEEK_FEEDBACK_MS);
                }
                finish(!armed);
            }
            return true;
        }

        void finish(boolean tap) {
            scrub = null;
            drainTouch = true;
            rail.removeCallbacks(this);
            down.recycle();
            rail.setPressed(false);
            motion.railTarget(1f, tap);
            if (rail.isAttachedToWindow() && Boolean.TRUE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE))
                    && !Boolean.FALSE.equals(getFieldValue(menu,"mAllowMenuTimeout"))) {
                XposedHelpers.callMethod(menu, "repostDelayedHide", getConfig().menuTimeoutMs);
                ViewGroup parent = (ViewGroup)rail.getParent();
                if (PLAYBACK.isCurrent(generation)) updateIosProgressBarInContainer(parent, mc, true);
            }
        }
    }

    private static void updateIosProgressBarInContainer(
            ViewGroup menuContainer, MediaController mc, boolean trackAllowed) {
        if (menuContainer == null) {
            return;
        }
        View trackObj = findChildWithKeyTag(menuContainer, TAG_IOS_PROGRESS_TRACK);
        if (!(trackObj instanceof ViewGroup)) {
            return;
        }
        final ViewGroup track = (ViewGroup) trackObj;
        final View fill = findChildWithKeyTag(track, TAG_IOS_PROGRESS_FILL);
        if (!trackAllowed || fill == null || mc == null) {
            track.setVisibility(View.GONE);
            return;
        }
        try {
            MediaMetadata meta = mc.getMetadata();
            long dur = (meta != null) ? meta.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
            if (dur <= 0L) {
                track.setVisibility(View.GONE);
                return;
            }
            PlaybackState state = mc.getPlaybackState();
            final long generation = bindPlayback(mc, state, meta);
            track.setVisibility(View.VISIBLE);
            track.post(new Runnable() {
                @Override
                public void run() {
                    MediaController current = currentPipMedia(activeMenuControllerRef.get());
                    PlaybackState latest = current == null ? null : current.getPlaybackState();
                    if (latest == null || bindPlayback(current, latest, current.getMetadata()) != generation
                            || track.isPressed() || !track.isShown() || fill.getParent() != track) {
                        return;
                    }
                    int w = track.getWidth() - track.getPaddingLeft() - track.getPaddingRight();
                    if (w > 0) {
                        ViewGroup.LayoutParams flp = fill.getLayoutParams();
                        long pos = estimateBoundPosition(latest, SystemClock.elapsedRealtime());
                        int targetW = (int)Math.round(w * (Math.max(0L, Math.min(pos, dur)) / (double)dur));
                        if (flp != null && flp.width != targetW) {
                            flp.width = targetW;
                            fill.setLayoutParams(flp);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
            track.setVisibility(View.GONE);
        }
    }

    private static ViewGroup.LayoutParams cloneLayoutParams(ViewGroup.LayoutParams src) {
        if (src == null) {
            return null;
        }
        if (src instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams((FrameLayout.LayoutParams) src);
            fl.gravity = ((FrameLayout.LayoutParams) src).gravity;
            return fl;
        }
        if (src instanceof LinearLayout.LayoutParams) {
            return new LinearLayout.LayoutParams((LinearLayout.LayoutParams) src);
        }
        if (src instanceof ViewGroup.MarginLayoutParams) {
            return new ViewGroup.MarginLayoutParams((ViewGroup.MarginLayoutParams) src);
        }
        return new ViewGroup.LayoutParams(src);
    }

    private static View findChildWithKeyTag(ViewGroup parent, int keyTag) {
        if (parent == null) {
            return null;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (Boolean.TRUE.equals(child.getTag(keyTag))) {
                return child;
            }
        }
        return null;
    }

    private static void stripRipple(View v, int depth) {
        if (v == null || depth > 2) {
            return;
        }
        try {
            Drawable bg = v.getBackground();
            if (bg instanceof RippleDrawable) {
                v.setBackground(null);
            }
            Drawable fg = v.getForeground();
            if (fg instanceof RippleDrawable) {
                v.setForeground(null);
            }
        } catch (Throwable ignored) {}
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
            for (int i = 0; i < vg.getChildCount(); i++) {
                stripRipple(vg.getChildAt(i), depth + 1);
            }
        }
    }

    private static void clearPressMotion(View view) {
        PressMotion motion = (PressMotion)view.getTag(TAG_GLASS_PRESS_ANIMATOR);
        if (motion != null) {
            if (motion.running != null) motion.running.cancel();
            motion.apply(1, 0);
            view.setTag(TAG_GLASS_PRESS_ANIMATOR, null);
        }
    }

    private static PressMotion pressMotion(View view) {
        PressMotion motion = (PressMotion)view.getTag(TAG_GLASS_PRESS_ANIMATOR);
        if (motion == null) {
            motion = new PressMotion(view);
            view.setTag(TAG_GLASS_PRESS_ANIMATOR, motion);
        }
        return motion;
    }

    private static final class PressMotion {
        final View view;
        ValueAnimator running;
        float velocity;

        boolean transport;
        int skipDirection;
        View arrow;

        final boolean rail;
        PressMotion(View view) {
            this.view = view;
            rail = Boolean.TRUE.equals(view.getTag(TAG_IOS_PROGRESS_TRACK));
        }

        void railTarget(float target, boolean tap) {
            // Even a tap shorter than a display frame gets a small squeeze impulse.
            // Keep position continuous and preserve velocity on all other retargets.
            if (tap && Math.abs(view.getScaleY() - 1f) < .012f && Math.abs(velocity) < 1f)
                velocity = -1.8f;
            boolean compress = target < 1f;
            springTo(target, compress ? 28f : 17f, compress ? 26f : 30f, compress ? 220 : 400);
        }

        void transportTarget(boolean down, boolean committed, int direction) {
            transport = true;
            if (arrow != null && skipDirection != direction) arrow.setRotation(0);
            skipDirection = direction;
            if (direction != 0 && arrow == null) {
                Object icon = getFieldValue(view, "mImageView");
                if (icon instanceof View) arrow = (View)icon;
            }
            if (committed && Math.abs(view.getScaleY() - 1f) < .035f)
                velocity = Math.min(velocity, -4.8f);
            springTo(down ? .90f : 1f, down ? 32f : 17f, down ? 21f : 30f, down ? 240 : 400);
        }

        void target(boolean down) {
            if (getConfig().springPreset == PipConstants.SPRING_PRESET_NATIVE) {
                if (running != null) running.cancel();
                apply(down ? .97f : 1f, 0);
                return;
            }
            springTo(down ? .97f : 1f, down ? 65f : 22f, down ? 0f : 46f, down ? 130 : 260);
        }

        void springTo(float target, float decay, float frequency, int durationMs) {
            if (running != null) running.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                apply(rail || transport ? 1f : target, 0);
                return;
            }
            float offset = view.getScaleY() - target;
            float component = velocity + decay * offset;
            running = ValueAnimator.ofFloat(0f, durationMs / 1000f);
            running.setDuration(durationMs);
            running.setInterpolator(new android.view.animation.LinearInterpolator());
            running.addUpdateListener(animation -> {
                float t = (float)animation.getAnimatedValue();
                if (animation.getAnimatedFraction() >= 1f) { apply(target, 0); return; }
                double wave = frequency * t;
                double shape = frequency == 0f ? offset + component*t
                        : offset*Math.cos(wave) + component*Math.sin(wave)/frequency;
                double derivative = frequency == 0f ? component
                        : -offset*frequency*Math.sin(wave) + component*Math.cos(wave);
                double envelope = Math.exp(-decay*t);
                apply(target + (float)(envelope*shape), (float)(envelope*(derivative-decay*shape)));
            });
            running.start();
        }

        void apply(float scale, float speed) {
            velocity = speed;
            view.setScaleY(scale);
            if (rail) {
                // Both ends move mildly in the opposite direction to the height.
                // Limit their travel on a wide PiP and keep the rail's centre fixed.
                float aspect = view.getHeight() / (float)Math.max(1, view.getWidth());
                view.setScaleX(1f - (scale - 1f) * Math.min(.16f, 1.8f * aspect));
                return;
            }
            float compression = 1f - scale;
            view.setScaleX(transport ? 1f + .42f * compression : scale);
            if (arrow != null) {
                float angle = Math.max(-5f, Math.min(24f, compression * 220f));
                arrow.setRotation(skipDirection * angle);
            }
            Drawable bg = view.getBackground();
            if (bg instanceof IosLiquidGlassDrawable) {
                float pressure = Math.max(0f, Math.min(1f, compression / (transport ? .10f : .03f)));
                ((IosLiquidGlassDrawable)bg).setPressFraction(pressure);
                view.setTranslationZ(-pressure * view.getResources().getDisplayMetrics().density);
            }
        }
    }

    private static void attachSpringTouch(
            final View v, final float pressScale, final float overshoot, final long upDurationMs) {
        if (v == null) {
            return;
        }
        if (Boolean.TRUE.equals(v.getTag(TAG_SPRING_BOUND))) {
            return;
        }
        v.setTag(TAG_SPRING_BOUND, Boolean.TRUE);
        v.setOnTouchListener(new View.OnTouchListener() {
            private boolean glassPressed;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                Object skipTag = view.getTag(TAG_SKIP_DIR);
                int skipDir = (skipTag instanceof Integer) ? (Integer) skipTag : 0;
                PipConfig cfg = getConfig();
                boolean iosMode = cfg.globalEnabled && cfg.menuStyle == PipConstants.MENU_STYLE_IOS;
                boolean perfMode = iosMode && cfg.iosRenderMode == PipConstants.IOS_RENDER_PERFORMANCE;
                boolean transport = iosMode && view.getTag(TAG_ORIGINAL_ACTION) != null;
                if (transport || (iosMode && !perfMode)) {
                    if (action == MotionEvent.ACTION_DOWN) {
                        glassPressed = true;
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        PressMotion motion = pressMotion(view);
                        if (transport) motion.transportTarget(true, false, skipDir);
                        else motion.target(true);
                    } else if (glassPressed && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                            || (action == MotionEvent.ACTION_MOVE && (event.getX() < 0 || event.getY() < 0
                            || event.getX() >= view.getWidth() || event.getY() >= view.getHeight())))) {
                        glassPressed = false;
                        PressMotion motion = pressMotion(view);
                        if (transport) motion.transportTarget(false, action == MotionEvent.ACTION_UP, skipDir);
                        else motion.target(false);
                    }
                    return false;
                }
                float effPressScale = iosMode ? (perfMode ? 0.93f : 0.88f) : pressScale;
                long effDownMs = iosMode ? (perfMode ? 60L : 80L) : 85L;
                long effUpMs = iosMode ? (perfMode ? 120L : 240L) : upDurationMs;
                float effOvershoot = iosMode ? (perfMode ? 0f : 1.85f) : overshoot;

                if (action == MotionEvent.ACTION_DOWN) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    view.animate().cancel();
                    Drawable bg = view.getBackground();
                    if (bg instanceof IosLiquidGlassDrawable) {
                        ((IosLiquidGlassDrawable) bg).setPressFraction(1f);
                    }
                    view.animate()
                            .scaleX(effPressScale)
                            .scaleY(effPressScale)
                            .alpha(0.84f)
                            .setDuration(effDownMs)
                            .setInterpolator(new DecelerateInterpolator(1.6f))
                            .start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    view.animate().cancel();
                    Drawable bg = view.getBackground();
                    if (bg instanceof IosLiquidGlassDrawable) {
                        ((IosLiquidGlassDrawable) bg).setPressFraction(0f);
                    }
                    android.view.animation.Interpolator upInterp = (effOvershoot > 0f)
                            ? new OvershootInterpolator(effOvershoot)
                            : new DecelerateInterpolator(1.4f);
                    view.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .rotation(0f)
                            .alpha(1f)
                            .setDuration(effUpMs)
                            .setInterpolator(upInterp)
                            .start();
                }
                return false;
            }
        });
    }

    private static MediaController completionMedia;
    private static Handler completionHandler;
    private static Runnable pendingClose;
    // Track the item that actually played, including evidence of a successor before
    // a transport briefly clears its actions/queue while fetching that successor.
    private static MediaMetadata lastPlayingMetadata;
    private static boolean nextExpected;

    private static boolean sameMediaItem(MediaMetadata first, MediaMetadata second) {
        return first != null && second != null
                && java.util.Objects.equals(first.getDescription().getMediaId(), second.getDescription().getMediaId())
                && android.text.TextUtils.equals(first.getDescription().getTitle(), second.getDescription().getTitle())
                && first.getLong(MediaMetadata.METADATA_KEY_DURATION) == second.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }

    private static void observePlayback(MediaController media, PlaybackState state) {
        if (state == null || state.getState() != PlaybackState.STATE_PLAYING) return;
        lastPlayingMetadata = media.getMetadata();
        nextExpected = (state.getActions() & PlaybackState.ACTION_SKIP_TO_NEXT) != 0
                || !atQueueEnd(media, state);
    }

    private static void cancelEndCheck() {
        if (pendingClose != null && completionHandler != null) completionHandler.removeCallbacks(pendingClose);
        pendingClose = null;
    }

    private static final MediaController.Callback completionCallback = new MediaController.Callback() {
        @Override public void onSessionDestroyed() { bindCompletion(null, false); }
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            cancelEndCheck();
            MediaController media = completionMedia;
            if (media == null || state == null) return;
            observePlayback(media, state);
            MediaMetadata meta = media.getMetadata();
            if (nextExpected || !sameMediaItem(lastPlayingMetadata, meta) || !terminalStop(media, state, meta)) return;
            Object touch = activeTouchHandlerRef.get();
            Object transition = getFieldValue(touch, "mPipTransitionState");
            Object token = callMethodZero(transition, "getPipTaskToken");
            if (token == null) return;
            pendingClose = () -> {
                pendingClose = null;
                PipConfig cfg = reloadConfig(true);
                MediaController current = extractMediaController(activeMenuControllerRef.get());
                MediaMetadata now = media.getMetadata();
                if (!cfg.globalEnabled || !cfg.closeOnCompletion || current == null
                        || completionMedia != media || !current.getSessionToken().equals(media.getSessionToken())
                        || !media.getPackageName().equals(activePipPkg)
                        || !token.equals(callMethodZero(transition, "getPipTaskToken"))
                        || !terminalStop(media, media.getPlaybackState(), now)
                        || !sameMediaItem(meta, now)) return;
                Object motion = callMethodZero(touch, "getMotionHelper");
                if (motion != null) {
                    try {
                        XposedHelpers.callMethod(motion, "dismissPip");
                        XposedBridge.log(TAG + "Dismissed completed native PiP: " + media.getPackageName());
                    } catch (RuntimeException error) { XposedBridge.log(TAG + "Native PiP dismissal unavailable: " + error); }
                }
            };
            completionHandler.postDelayed(pendingClose, 2500);
        }
    };

    private static boolean terminalStop(MediaController media, PlaybackState state, MediaMetadata meta) {
        if (meta == null || state == null || state.getState() != PlaybackState.STATE_STOPPED
                || state.getErrorMessage() != null || (state.getActions() & PlaybackState.ACTION_SKIP_TO_NEXT) != 0)
            return false;
        long duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (duration <= 0 || state.getPosition() != duration) return false;
        return atQueueEnd(media, state);
    }

    private static boolean atQueueEnd(MediaController media, PlaybackState state) {
        java.util.List<android.media.session.MediaSession.QueueItem> queue = media.getQueue();
        return queue == null || queue.isEmpty() || (state.getActiveQueueItemId() >= 0
                && queue.get(queue.size()-1).getQueueId() == state.getActiveQueueItemId());
    }

    private static void bindCompletion(Object menu, boolean enabled) {
        MediaController next = enabled && menu != null ? extractMediaController(menu) : null;
        // A definitive end reported by the native session applies to every player.
        // Bilibili additionally reports its explicit stop-after-item policy in its player process.
        if (next != null && !next.getPackageName().equals(activePipPkg)) next = null;
        if (next == completionMedia || (next != null && completionMedia != null
                && next.getSessionToken().equals(completionMedia.getSessionToken()))) return;
        cancelEndCheck();
        if (completionMedia != null) completionMedia.unregisterCallback(completionCallback);
        completionMedia = next;
        lastPlayingMetadata = null;
        nextExpected = false;
        if (next != null) {
            completionHandler = new Handler(Looper.myLooper());
            next.registerCallback(completionCallback, completionHandler);
            PlaybackState state = next.getPlaybackState();
            observePlayback(next, state);
        }
    }

    private static MediaController extractMediaController(Object menuController) {
        try {
            Object pipMediaCtrl = getFieldValue(menuController, "mMediaController");
            if (pipMediaCtrl == null) {
                return null;
            }
            Object mcObj = getFieldValue(pipMediaCtrl, "mMediaController");
            return (mcObj instanceof MediaController) ? (MediaController) mcObj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MediaController currentPipMedia(Object menuController) {
        MediaController controller = extractMediaController(menuController);
        String owner = activePipPkg;
        if (controller == null || (owner != null && !owner.equals(controller.getPackageName()))) {
            PLAYBACK.bind(null, null);
            return null;
        }
        return controller;
    }

    private static long bindPlayback(MediaController controller, PlaybackState state, MediaMetadata metadata) {
        long queueId = state == null ? -1L : state.getActiveQueueItemId();
        String mediaId = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        String mediaUri = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI);
        String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        long duration = metadata == null ? 0L : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        return PLAYBACK.bind(controller.getSessionToken(), java.util.Arrays.asList(
                queueId, mediaId, mediaUri, mediaId == null && mediaUri == null ? title : null, duration));
    }

    private static void ensureMenuReceiver(Context appCtx) {
        if (appCtx == null || !MENU_RECEIVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || intent.getAction() == null) {
                        return;
                    }
                    MediaController mc = currentPipMedia(activeMenuControllerRef.get());
                    if (mc == null || !mc.getSessionToken().equals(intent.getParcelableExtra(EXTRA_SESSION))) {
                        return;
                    }
                    PipConfig cfg = reloadConfig(true);
                    if (!cfg.globalEnabled || !cfg.customMenuSeek) {
                        return;
                    }
                    String action = intent.getAction();
                    if (PipConstants.ACTION_PIP_PLAY_PAUSE.equals(action)) {
                        PLAYBACK.clearSeek();
                        PlaybackState state = mc.getPlaybackState();
                        boolean playing = isPlaying(state);
                        if (playing) {
                            mc.getTransportControls().pause();
                        } else {
                            mc.getTransportControls().play();
                        }
                    } else if (PipConstants.ACTION_PIP_SEEK_BACK.equals(action)) {
                        seekBy(mc, -cfg.seekStepSec * 1000L);
                    } else if (PipConstants.ACTION_PIP_SEEK_FWD.equals(action)) {
                        seekBy(mc, cfg.seekStepSec * 1000L);
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(PipConstants.ACTION_PIP_SEEK_BACK);
            filter.addAction(PipConstants.ACTION_PIP_PLAY_PAUSE);
            filter.addAction(PipConstants.ACTION_PIP_SEEK_FWD);
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appCtx.registerReceiver(receiver, filter);
            }
            XposedBridge.log(TAG + "Registered custom PiP menu BroadcastReceiver");
        } catch (Throwable t) {
            MENU_RECEIVER_REGISTERED.set(false);
            XposedBridge.log(TAG + "ensureMenuReceiver error: " + t);
        }
    }

    private static long estimateBoundPosition(PlaybackState state, long now) {
        if (state == null) {
            PLAYBACK.clearSeek();
            return 0L;
        }
        return PLAYBACK.position(state.getPosition(), state.getLastPositionUpdateTime(), now,
                state.getPlaybackSpeed(), state.getState() == PlaybackState.STATE_PLAYING);
    }

    private static void seekBy(MediaController mc, long deltaMs) {
        try {
            PlaybackState state = mc.getPlaybackState();
            long nowElapsed = SystemClock.elapsedRealtime();
            long updateTime = (state != null) ? state.getLastPositionUpdateTime() : 0L;
            if (state == null || state.getPosition() < 0L) {
                return;
            }
            MediaMetadata meta = mc.getMetadata();
            long generation = bindPlayback(mc, state, meta);
            long basePos = estimateBoundPosition(state, nowElapsed);
            long dur = (meta != null) ? meta.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;

            long target = Math.max(0L, basePos + deltaMs);
            if (dur > 1000L && target > dur - 500L) {
                target = dur - 500L;
            }
            PLAYBACK.recordSeek(generation, target, nowElapsed, updateTime);
            mc.getTransportControls().seekTo(target);
            XposedBridge.log(TAG + "Seek calibrated: base=" + basePos + "ms delta=" + deltaMs
                    + "ms -> target=" + target + "ms (dur=" + dur + "ms)");

            Object menuCtrl = activeMenuControllerRef.get();
            if (menuCtrl != null) {
                Object menuViewObj = getFieldValue(menuCtrl, "mPipMenuView");
                Object containerObj = (menuViewObj != null) ? getFieldValue(menuViewObj, "mMenuContainer") : null;
                if (containerObj instanceof ViewGroup) {
                    boolean trackAllowed = true;
                    if (menuViewObj instanceof View) {
                        Object mObj = ((View) menuViewObj).getTag(TAG_LAST_METRICS);
                        if (mObj instanceof IosPipLayoutMetrics) {
                            trackAllowed = ((IosPipLayoutMetrics) mObj).showProgressTrack;
                        }
                    }
                    updateIosProgressBarInContainer((ViewGroup) containerObj, mc, trackAllowed);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "seekBy error: " + t);
        }
    }

    private static boolean isPlaying(PlaybackState state) {
        if (state == null) {
            return false;
        }
        int s = state.getState();
        return s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING;
    }

    private static Icon loadModuleIosIcon(Context sysUiCtx, String resName) {
        if (sysUiCtx == null || resName == null) {
            return null;
        }
        Integer cached;
        synchronized (MODULE_ICON_RES_CACHE) {
            cached = MODULE_ICON_RES_CACHE.get(resName);
        }
        int id = (cached != null) ? cached : 0;
        if (cached == null) {
            try {
                Context modCtx = sysUiCtx.createPackageContext(
                        PipConstants.MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
                id = modCtx.getResources().getIdentifier(
                        resName, "drawable", PipConstants.MODULE_PACKAGE);
                if (id != 0) synchronized (MODULE_ICON_RES_CACHE) {
                    MODULE_ICON_RES_CACHE.put(resName, id);
                }
            } catch (Throwable ignored) {
                id = 0;
            }
        }
        return (id != 0) ? Icon.createWithResource(PipConstants.MODULE_PACKAGE, id) : null;
    }

    private static String iosSkipIconName(boolean forward, int stepSec) {
        String dir = forward ? "fwd" : "back";
        if (stepSec == 5 || stepSec == 10 || stepSec == 15 || stepSec == 30) {
            return "ic_ios_" + dir + "_" + stepSec;
        }
        return "ic_ios_" + dir;
    }

    private static List<RemoteAction> buildCustomMenuActions(
            Context ctx, MediaController mc, int stepSec, boolean iosStyle) {
        List<RemoteAction> list = new ArrayList<>(3);
        boolean playing = isPlaying(mc.getPlaybackState());
        Icon backIcon = loadModuleIosIcon(ctx, iosSkipIconName(false, stepSec));
        Icon playPauseIcon = loadModuleIosIcon(ctx, playing ? "ic_ios_pause" : "ic_ios_play");
        Icon fwdIcon = loadModuleIosIcon(ctx, iosSkipIconName(true, stepSec));
        if (backIcon == null || playPauseIcon == null || fwdIcon == null) {
            return null;
        }
        list.add(makeAction(ctx, mc.getSessionToken(), 101, PipConstants.ACTION_PIP_SEEK_BACK, "-" + stepSec + "s", backIcon));
        list.add(makeAction(ctx, mc.getSessionToken(), 102, PipConstants.ACTION_PIP_PLAY_PAUSE, playing ? "Pause" : "Play", playPauseIcon));
        list.add(makeAction(ctx, mc.getSessionToken(), 103, PipConstants.ACTION_PIP_SEEK_FWD, "+" + stepSec + "s", fwdIcon));
        return list;
    }

    private static RemoteAction makeAction(Context ctx, android.media.session.MediaSession.Token session,
                                           int reqCode, String action, String title, Icon icon) {
        Intent intent = new Intent(action).setPackage(PipConstants.SYSTEMUI_PACKAGE)
                .setIdentifier(Integer.toString(session.hashCode())).putExtra(EXTRA_SESSION, session);
        PendingIntent pi = PendingIntent.getBroadcast(
                ctx,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new RemoteAction(icon, title, title, pi);
    }

    private static float safeAspectRatio(Object arg) {
        if (arg instanceof Float) {
            float f = (Float) arg;
            if (Float.isFinite(f) && f > 0.1f) {
                return f;
            }
        }
        return 16f / 9f;
    }

    private static int dpToPx(Context ctx, int dp) {
        float density = (ctx != null)
                ? ctx.getResources().getDisplayMetrics().density
                : Resources.getSystem().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    private static Context resolveContext(Object obj) {
        if (obj != null) {
            for (String fName : new String[]{"mContext", "context"}) {
                Object v = getFieldValue(obj, fName);
                if (v instanceof Context) {
                    return (Context) v;
                }
            }
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object getFieldValue(Object obj, String name) {
        if (obj == null) {
            return null;
        }
        Class<?> c = obj.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static final Overrides MOTION = new Overrides();
    private static final Overrides CORNERS = new Overrides();

    // Shell may rebuild its configs or edit individual fields. Track identity, not mutable hash codes.
    private static final class Overrides {
        private final List<Change> changes = new ArrayList<>();

        synchronized void set(Object target, String name, Number value) {
            if (target == null) return;
            try {
                for (int i = changes.size() - 1; i >= 0; i--) {
                    Change c = changes.get(i);
                    if (c.target.get() == null) changes.remove(i);
                    else if (c.target.get() == target && c.field.getName().equals(name)) {
                        Object current = c.field.get(target);
                        if (!c.applied.equals(current)) changes.remove(i);
                        else {
                            if (!value.equals(current)) c.field.set(target, value);
                            c.applied = value;
                            return;
                        }
                    }
                }
                Field field = target.getClass().getDeclaredField(name);
                field.setAccessible(true);
                Object original = field.get(target);
                if (value.equals(original)) return;
                field.set(target, value);
                changes.add(new Change(target, field, original, value));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // Optional Shell field on this firmware.
            }
        }

        synchronized void restore() {
            for (Change c : changes) {
                Object target = c.target.get();
                try {
                    if (target != null && c.applied.equals(c.field.get(target))) c.field.set(target, c.original);
                } catch (IllegalAccessException ignored) {}
            }
            changes.clear();
        }
    }

    private static final class Change {
        final WeakReference<Object> target;
        final Field field;
        final Object original;
        Number applied;

        Change(Object target, Field field, Object original, Number applied) {
            this.target = new WeakReference<>(target);
            this.field = field;
            this.original = original;
            this.applied = applied;
        }
    }

    private static Object callMethodZero(Object obj, String name) {
        if (obj == null) {
            return null;
        }
        Class<?> c = obj.getClass();
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m.invoke(obj);
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }
}
