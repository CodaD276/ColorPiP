package com.local.colorpip.xposed;

import android.graphics.Point;
import android.graphics.Rect;
import android.util.Size;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipLayout;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import static com.local.colorpip.xposed.SystemUiPipHook.callMethodZero;
import static com.local.colorpip.xposed.SystemUiPipHook.getConfig;
import static com.local.colorpip.xposed.SystemUiPipHook.getFieldValue;

/** Common phone Shell geometry. Only a double-tap or a completed pinch can remember a size. */
final class PipResize {
    private PipResize() {}

    // The portrait display keeps its original area unit. A tall film on a
    // landscape display has its own height unit and cannot share that history.
    private static final PipWindow.Sizes PORTRAIT = new PipWindow.Sizes();
    private static final PipWindow.Sizes LANDSCAPE = new PipWindow.Sizes();
    private static final PipWindow.Sizes LANDSCAPE_TALL = new PipWindow.Sizes();

    static PipWindow.Sizes history(boolean landscape, boolean tall) {
        return landscape ? (tall ? LANDSCAPE_TALL : LANDSCAPE) : PORTRAIT;
    }

    static void changed(PipConfig before, PipConfig after, String pkg) {
        if (before.rememberPipSize != after.rememberPipSize) {
            PORTRAIT.clear();
            LANDSCAPE.clear();
            LANDSCAPE_TALL.clear();
        } else {
            if (before.usesOwnSize(false) == after.usesOwnSize(false)
                    && before.defaultWidthPct != after.defaultWidthPct)
                PORTRAIT.forget(after.usesOwnSize(false) ? pkg : null);
            if (before.usesOwnSize(true) == after.usesOwnSize(true)
                    && before.widthPct(PipLayout.SIZE, true) != after.widthPct(PipLayout.SIZE, true)) {
                String scope = after.usesOwnSize(true) ? pkg : null;
                LANDSCAPE.forget(scope);
                LANDSCAPE_TALL.forget(scope);
            }
        }
    }

    static Rect display(Object layout) {
        Object db = callMethodZero(layout, "getDisplayBounds");
        return db instanceof Rect && !((Rect) db).isEmpty() ? (Rect) db : null;
    }

    static boolean wide(Rect db) {
        return db != null && db.width() > db.height();
    }

    static Size reentry(Object source, Size incoming, float aspect) {
        Object override = getFieldValue(source, "mOverrideMinSize");
        if (incoming == null || incoming.equals(override)) return null;
        Size size = SystemUiPipHook.computeConfiguredSize(source, aspect, SystemUiPipHook.SizeKind.DEFAULT);
        if (size != null && override instanceof Size
                && (size.getWidth() < ((Size)override).getWidth() || size.getHeight() < ((Size)override).getHeight()))
            return null;
        return size;
    }

    // getInsetBounds already includes getScreenEdgeInsets, the cutout and
    // navigation bars. Only synthesize the user margin on older layout hosts.
    static Rect usable(Object layout, Rect db, PipConfig cfg, float density) {
        Object insets = callMethodZero(layout, "getInsetBounds");
        if (insets != null) {
            if (!(insets instanceof Rect) || ((Rect)insets).isEmpty() || !db.contains((Rect)insets)) return null;
            return (Rect)insets;
        }
        int edge = cfg.edgePx(db.width(), db.height(), density);
        Rect fallback = new Rect(db);
        fallback.inset(edge, edge);
        return fallback;
    }

    static boolean atMaximum(Rect target, Point max) {
        return max != null && max.x > 0 && max.y > 0 && Math.abs(target.width() - max.x) <= 1
                && Math.abs(target.height() - max.y) <= 1;
    }

    static boolean place(Rect target, Rect travel, boolean center, boolean free) {
        if (travel.width() < 0 || travel.height() < 0) return false;
        int x;
        if (center) x = travel.left + (travel.width() + 1) / 2;
        else if (free) x = Math.max(travel.left, Math.min(travel.right, target.left));
        else x = target.left <= travel.centerX() ? travel.left : travel.right;
        target.offsetTo(x, Math.max(travel.top, Math.min(travel.bottom, target.top)));
        return true;
    }

    // A margin-only change still needs a position transaction. Compute travel
    // for the new size using Shell's own insets and current keyboard constraint.
    static void update(Object touch, Object state, Object motion, PipConfig prev, PipConfig cfg) {
        Rect db = display(state);
        if (db == null) return;
        boolean wide = wide(db);
        boolean newDefault = prev.usesOwnSize(wide) != cfg.usesOwnSize(wide)
                || prev.widthPct(PipLayout.SIZE, wide) != cfg.widthPct(PipLayout.SIZE, wide);
        if (!newDefault && prev.widthPct(PipLayout.MIN, wide) == cfg.widthPct(PipLayout.MIN, wide)
                && prev.widthPct(PipLayout.MAX, wide) == cfg.widthPct(PipLayout.MAX, wide)
                && prev.allowTinyPip == cfg.allowTinyPip && prev.sameEdge(cfg)
                && prev.globalEnabled == cfg.globalEnabled && prev.freeFloat == cfg.freeFloat) return;

        Object aspect = callMethodZero(state, "getAspectRatio");
        Object bounds = callMethodZero(state, "getBounds");
        if (!(aspect instanceof Float) || !SystemUiPipHook.validAspect((Float)aspect) || !(bounds instanceof Rect)
                || ((Rect)bounds).isEmpty()) return;
        Rect current = (Rect)bounds;
        float ar = (Float)aspect;
        Object savedInsets = getFieldValue(touch, "mInsetBounds");
        if (savedInsets instanceof Rect) {
            // Legacy PipTouchHandler caches the insets and its pinch limits.
            XposedHelpers.callMethod(getFieldValue(touch, "mPipBoundsAlgorithm"), "getInsetBounds", savedInsets);
            XposedHelpers.callMethod(touch, "updateMinMaxSize", ar);
        } else {
            XposedHelpers.callMethod(state, "updateMinMaxSize", ar);
        }
        callMethodZero(touch, "updateMovementBounds");
        if (Boolean.TRUE.equals(callMethodZero(state, "isStashed"))) return;
        Object minObj = callMethodZero(state, "getMinSize"), maxObj = callMethodZero(state, "getMaxSize");
        if (!(minObj instanceof Point) || !(maxObj instanceof Point)) return;
        Point min = (Point)minObj, max = (Point)maxObj;
        if (min.x <= 0 || min.y <= 0 || min.x > max.x || min.y > max.y) return;
        Size preferred = newDefault ? SystemUiPipHook.computeConfiguredSize(
                getFieldValue(state, "mSizeSpecSource"), ar, SystemUiPipHook.SizeKind.DEFAULT) : null;
        int w = preferred == null ? current.width() : preferred.getWidth();
        int h = preferred == null ? current.height() : preferred.getHeight();
        if (w < min.x || h < min.y) { w = min.x; h = min.y; }
        if (w > max.x || h > max.y) { w = max.x; h = max.y; }
        Rect target = new Rect(current.left, current.top, current.left + w, current.top + h);
        Object travel = XposedHelpers.callMethod(touch, "getMovementBounds", target);
        if (!(travel instanceof Rect)) return;
        boolean center = (!cfg.freeFloat && w >= db.width() * .74f)
                || (w > current.width() && atMaximum(target, max));
        if (!cfg.freeFloat) target.offsetTo(current.centerX() - w / 2, current.top);
        if (place(target, (Rect)travel, center, cfg.freeFloat) && !current.equals(target))
            XposedHelpers.callMethod(motion, "resizeAndAnimatePipUnchecked", target, 180);
    }

    // Both Shell families project pinch and double-tap through the same
    // three-argument snap. The original fraction remains intact for shrink.
    static final class Gesture {
        final Object state;
        final Rect pinch;
        final int startWidth, startHeight;
        Rect accepted;

        Gesture(Object state, Rect start, Rect pinch) {
            this.state = state;
            startWidth = start.width();
            startHeight = start.height();
            this.pinch = pinch;
        }

        void snapped(Rect target, Rect travel) {
            if (accepted != null || target.isEmpty() || (pinch != null && target != pinch)
                    || travel.width() < 0 || travel.height() < 0
                    || (target.width() == startWidth && target.height() == startHeight)) return;
            Object max = callMethodZero(state, "getMaxSize");
            if (!(max instanceof Point)) return;
            if ((target.width() > startWidth || target.height() > startHeight)
                    && atMaximum(target, (Point)max)) {
                place(target, travel, true, false);
            }
            // finishResize clears mLastResizeBounds before it returns.
            accepted = new Rect(target);
        }
    }

    private static final ThreadLocal<Gesture> resizing = new ThreadLocal<>();

    static void begin(Object owner, boolean pinch) {
        Object state = getFieldValue(owner, "mPipBoundsState");
        if (state == null || Boolean.TRUE.equals(callMethodZero(state, "isStashed"))) return;
        Object last = pinch ? getFieldValue(owner, "mLastResizeBounds") : null;
        if (pinch && (!(last instanceof Rect) || ((Rect) last).isEmpty())) return;
        Object start = pinch ? getFieldValue(owner, "mDownBounds") : callMethodZero(state, "getBounds");
        if (start instanceof Rect && !((Rect)start).isEmpty())
            resizing.set(new Gesture(state, (Rect)start, (Rect)last));
    }

    static void end(boolean success) {
        Gesture event = resizing.get();
        if (event == null) return;
        resizing.remove();
        if (success && event.accepted != null) SystemUiPipHook.recordRememberedSize(event.state, event.accepted);
    }

    static void hookSnap(Class<?> snap) throws NoSuchMethodException {
        Method apply = PhonePipMenu.instanceVoid(snap, "applySnapFraction", Rect.class, Rect.class, float.class);
        XposedBridge.hookMethod(apply, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Gesture event = resizing.get();
                if (event != null && param.getThrowable() == null)
                    event.snapped((Rect)param.args[0], (Rect)param.args[1]);
            }
        });
    }

    static void hookPinch(ClassLoader cl, String namespace) {
        try {
            Class<?> type = cl.loadClass(namespace + ".phone.PipResizeGestureHandler");
            XposedBridge.hookMethod(PhonePipMenu.instanceVoid(type, "finishResize"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (getConfig().globalEnabled
                            && Boolean.TRUE.equals(getFieldValue(param.thisObject, "mOngoingPinchToResize")))
                        begin(param.thisObject, true);
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    end(param.getThrowable() == null);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
            XposedBridge.log(ColorPiPHook.TAG + "[SysUI] Native pinch placement for " + namespace);
        }
    }
}
