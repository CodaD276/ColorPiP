package com.local.colorpip.xposed;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.media.session.MediaController;
import android.os.Build;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.ui.IosLiquidGlassDrawable;
import java.util.List;
import java.util.Objects;
import static com.local.colorpip.xposed.SystemUiPipHook.*;

/** Owns the one Shell menu observer, player handshake and capture lifetime for the pinned task. */
final class PipGlassMenu {
    private PipGlassMenu() {}
    private static Object taskToken;
    private static MediaController session;

    static boolean matches(ViewGroup view, String owner) {
        return view == glassMenu && owner.equals(glassMenuOwner) && Objects.equals(taskToken, glassTask(false));
    }

    private static PipMenuLayer glassLayer;

    static boolean holding() { return menuCapture != null && menuCapture.holding; }

    static void dismiss() {
        if (glassMenu != null) concealMenuGlass(glassMenu, 0);
    }

    static void follow(ViewGroup view, MediaController media, boolean active) {
        if (glassMenu != view) return;
        session = media;
        if (menuCapture == null) return;
        menuCapture.follow(media);
        if (active && menuCapture.holding) {
            // Geometry can be identical when the user reopens mid-fade. The
            // player already received a hide and needs a fresh show + receiver.
            if (biliFrameSource != null) {
                biliFrameSource = observeBiliFrameSource(view);
                sourceAcknowledged = false;
                sentGlassBounds = null;
                glassStart = android.os.SystemClock.uptimeMillis();
                pendingRetries = 3;
                view.invalidate();
            }
            menuCapture.resume();
        }
    }

    static void show(ViewGroup menuView, PipMenuLayer layer, String owner, MediaController media, boolean appProvidesFrame,
            List<View> controls, PipGlassProfile profile) {
        if (glassLayer != layer || !matches(menuView, owner) || appProvidesFrame != (biliFrameSource != null)) {
            if (glassMenu != null) concealMenuGlass(glassMenu, 0);
            taskToken = glassTask(false);
            glassMenu = menuView;
            glassLayer = layer;
            glassMenuOwner = owner;
            biliUsesTaskFrame = false;
            sourceAcknowledged = false;
            PipOptics.report("等待首帧");
            biliFrameSource = appProvidesFrame ? observeBiliFrameSource(menuView) : null;
            glassObserver=menuView.getViewTreeObserver();
            glassPreDraw=()->{
                if (glassMenu == menuView && glassLayer.ready(menuView)
                        && menuLayoutMatches(menuView, menuView.getWidth(), menuView.getHeight())) {
                    int retries = pendingRetries;
                    pendingRetries = -1;
                    publishMenuGlass(menuView, glassControls, retries);
                }
                return true;
            };
            glassObserver.addOnPreDrawListener(glassPreDraw);
            glassStart=android.os.SystemClock.uptimeMillis();
        }
        glassControls = controls;
        follow(menuView, media, true);
        glassProfile = profile;
        // Animation callbacks run before layout. Only a completed traversal can supply
        // the current menu size and button positions after a double-tap resize.
        ++generation;
        pendingRetries = 3;
        menuView.invalidate();
    }

    private static ViewGroup glassMenu;
    private static String glassMenuOwner;
    private static PipGlassProfile glassProfile = PipGlassProfile.DEFAULT;
    private static PipGlassProfile sentGlassProfile;
    private static PipMenuCapture menuCapture;
    private static boolean captureUnavailable;
    private static android.os.ResultReceiver biliFrameSource;
    private static boolean biliUsesTaskFrame, sourceAcknowledged, allowTaskVideo;

    private static android.os.ResultReceiver observeBiliFrameSource(ViewGroup menu) {
        return new android.os.ResultReceiver(menu.getHandler()) {
            @Override protected void onReceiveResult(int useTask, android.os.Bundle info) {
                if (this != biliFrameSource || glassMenu != menu || !visualScreenReady
                        || !Objects.equals(taskToken, glassTask(false))
                        || !isMenuActiveOrShowing(menu)) return;
                sourceAcknowledged = true;
                biliUsesTaskFrame = useTask == PipOptics.TASK;
                if (useTask == PipOptics.PLAYER) PipOptics.report("SDR · 播放器");
                else if (!biliUsesTaskFrame) PipOptics.report("静态玻璃 · " +
                        (info == null ? "无可用画面" : info.getString("reason", "无可用画面")));
                if (biliUsesTaskFrame) {
                    allowTaskVideo = info != null && info.getBoolean("allow_task_video");
                    if (menuCapture != null) menuCapture.allowVideo(allowTaskVideo);
                    // This reply can race a resize. Use the next traversal's geometry,
                    // and keep an existing capture alive across layout requests.
                    if (menuCapture == null && !captureUnavailable) {
                        pendingRetries = Math.max(0, pendingRetries);
                        menu.invalidate();
                    }
                } else if (menuCapture != null) {
                    menuCapture.close();
                    menuCapture = null;
                }
            }
        };
    }
    private static int generation, pendingRetries;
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

    static void concealMenuGlass(ViewGroup menu,long duration) {
        cancelInactiveScrub(menu);
        if(glassMenu!=menu)return;
        if (duration > 0 && menuCapture != null) {
            Object animation = getFieldValue(menu, "mMenuContainerAnimator");
            if (animation instanceof Animator && ((Animator)animation).isRunning()) {
                PipMenuCapture capture = menuCapture;
                if (!capture.holding) {
                    int closing = ++generation;
                    capture.hold();
                    if (biliFrameSource != null)
                        fadePlayerGlass(menu, glassMenuOwner, duration);
                    ((Animator)animation).addListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator ended) {
                            ended.removeListener(this);
                            if (generation == closing && menuCapture == capture && capture.holding
                                    && Boolean.FALSE.equals(menu.getTag(TAG_MENU_INTENDED_ACTIVE)))
                                concealMenuGlass(menu, 0);
                        }
                    });
                }
                return;
            }
        }
        ++generation;
        detachGlassObserver();
        String owner = glassMenuOwner;
        glassMenu=null;glassControls=null;glassMenuOwner=null;
        boolean notifyPlayer = biliFrameSource != null && !holding();
        if (menuCapture != null) {
            menuCapture.close();
            menuCapture = null;
        }
        captureUnavailable = false;
        glassLayer = null;
        taskToken = null;
        session = null;
        biliFrameSource = null;
        biliUsesTaskFrame = false;
        if (notifyPlayer) {
            fadePlayerGlass(menu, owner, duration);
        }
    }

    // View.drawBackground updates the Drawable bounds after pre-draw. At this point
    // the View already has its new dimensions, even when the previous frame was larger.
    static void mapControl(View control, View menu, android.graphics.RectF out) {
        controlToMenu.reset();
        control.transformMatrixToGlobal(controlToMenu);
        menu.transformMatrixToLocal(controlToMenu);
        out.set(0, 0, control.getWidth(), control.getHeight());
        controlToMenu.mapRect(out);
    }

    private static void publishMenuGlass(ViewGroup menu,List<View> controls,int retries) {
        if (!visualScreenReady || glassMenu != menu || holding() || !isMenuActiveOrShowing(menu)) return;
        int width = menu.getWidth(), height = menu.getHeight();
        int count = 0;
        for (int i=0; i<controls.size(); i++) {
            View control = controls.get(i);
            if (!control.isShown() || control.getWidth() <= 0 || control.getHeight() <= 0 || count >= 24) continue;
            if (!(control.getBackground() instanceof IosLiquidGlassDrawable)) continue;
            mapControl(control, menu, visibleGlass);
            pendingRoundness[count / 4] = IosLiquidGlassDrawable.GLASS_ROUNDNESS;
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
        boolean waitForPlayer = biliFrameSource != null && !sourceAcknowledged;
        boolean waiting = waitForPlayer || ((biliFrameSource == null || biliUsesTaskFrame)
                && !captureUnavailable && menuCapture == null && glassProfile.samplesVideo());
        if ((changed || (waiting && retries >= 0)) && width > 0 && height > 0) {
            sentGlassProfile = glassProfile;
            sentMenuWidth = width;
            sentMenuHeight = height;
            sentGlassBounds = java.util.Arrays.copyOf(pendingGlassBounds,count);
            sentRoundness = java.util.Arrays.copyOf(pendingRoundness,count/4);
            if (biliFrameSource != null && (changed || waitForPlayer)) {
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
        int expected = generation;
        if (waiting && retries > 0) menu.postDelayed(() -> {
            if (expected != generation || !isMenuActiveOrShowing(menu)) return;
            pendingRetries = retries - 1;
            menu.invalidate();
        }, retries == 3 ? 32 : 180);
        if (retries == 0 && waitForPlayer) PipOptics.report("静态玻璃 · 播放器未响应");
    }

    private static void publishCapturedGlass(ViewGroup menu, int width, int height) {
        if (!sentGlassProfile.samplesVideo() || sentGlassBounds.length == 0) {
            if (menuCapture != null) {
                menuCapture.close();
                menuCapture = null;
            }
            return;
        }
        if (captureUnavailable) return;
        if (Build.VERSION.SDK_INT < 33) {
            PipOptics.report("静态玻璃 · 系统不支持取样");
            return;
        }
        if (menuCapture == null) {
            Object task = glassTask(true);
            Object root = callMethodZero(menu, "getViewRootImpl");
            Object controls = root == null ? null : callMethodZero(root, "getSurfaceControl");
            if (!(task instanceof SurfaceControl) || !(controls instanceof SurfaceControl)
                    || !((SurfaceControl)task).isValid() || !((SurfaceControl)controls).isValid()
                    || task == controls) {
                PipOptics.report("静态玻璃 · 等待小窗图层");
                return;
            }
            try {
                int uid = menu.getContext().getPackageManager().getPackageUid(glassMenuOwner, 0);
                menuCapture = new PipMenuCapture(menu, glassLayer, (SurfaceControl)task, (SurfaceControl)controls, uid);
            } catch (Exception | LinkageError unavailable) {
                captureUnavailable = true;
                PipOptics.report("静态玻璃 · 系统取样接口不可用");
                android.util.Log.d("ColorPiPMenuCapture", "PiP task source unavailable", unavailable);
                return;
            }
        }
        menuCapture.follow(session);
        menuCapture.allowVideo(biliFrameSource == null || (sourceAcknowledged && allowTaskVideo));
        menuCapture.update(sentGlassBounds, sentRoundness, width, height, sentGlassProfile);
    }

}
