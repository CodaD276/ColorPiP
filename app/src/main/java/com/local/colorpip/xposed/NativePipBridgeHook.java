package com.local.colorpip.xposed;

import com.local.colorpip.core.PipDisplay;

import android.animation.RectEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextSwitcher;
import android.widget.TextView;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipSizing;
import com.local.colorpip.core.PipConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Universal event-driven native-PiP takeover engine with thin JNI-bound adapters:
 *  - Pure Android SDK conflict guards: Settings.canDrawOverlays, WindowManagerImpl.addView,
 *    ContextWrapper.startService/startForegroundService (preserves screen-off audio),
 *    competing MediaSession.setActive, Activity PiP lifecycle, and container isolation.
 *  - Zero 1s polling timer (PlaybackState extrapolates elapsed position natively).
 *  - Zero global View.setVisibility hook (guards only discovered danmaku view subclasses on PiP).
 *  - Thin capability-detected JNI adapters for IjkMediaPlayer and ChronosEngine.
 */
public final class NativePipBridgeHook {

    private static final String TAG = ColorPiPHook.TAG + "[Bridge] ";

    private static final class SavedLayoutState {
        View view;
        boolean hasLp;
        int origWidth;
        int origHeight;
        boolean hasMargins;
        int origLeftMargin;
        int origTopMargin;
        int origRightMargin;
        int origBottomMargin;
        boolean hasGravity;
        int origGravity;
        int origPadL;
        int origPadT;
        int origPadR;
        int origPadB;
        float origTransX;
        float origTransY;
        boolean hadBehavior;
        Object origBehavior;
        boolean hadGoneMargins;
        int origGoneTopMargin;
        int origGoneBottomMargin;
    }

    private static final class SavedVisibility {
        View view;
        int visibility;
    }

    private static final class ChronosFrame {
        final boolean framed;
        final byte headerByte;
        final String jsonPrefix;
        final String json;
        final String jsonTrailer;
        final byte[] suffix;

        ChronosFrame(boolean framed, byte headerByte, String jsonPrefix,
                     String json, String jsonTrailer, byte[] suffix) {
            this.framed = framed;
            this.headerByte = headerByte;
            this.jsonPrefix = (jsonPrefix != null) ? jsonPrefix : "";
            this.json = json;
            this.jsonTrailer = (jsonTrailer != null) ? jsonTrailer : "";
            this.suffix = suffix;
        }
    }

    private static final class ChronosOnlineInfo {
        final WeakReference<Object> engine;
        final long pointer;
        final ChronosFrame frame;
        final String hiddenPayload;

        ChronosOnlineInfo(Object engine, long pointer, ChronosFrame frame, String hiddenPayload) {
            this.engine = new WeakReference<>(engine);
            this.pointer = pointer;
            this.frame = frame;
            this.hiddenPayload = hiddenPayload;
        }
    }

    private static float lastSubtitlePixels = -1;
    private static WeakReference<Object> lastSubtitleEngine = new WeakReference<>(null);
    private static long lastSubtitlePtr;
    private static volatile ChronosVideoSizeDelivery deliveredChronosVideoSize;

    private static final class ChronosVideoSizeDelivery {
        final WeakReference<Object> engine;
        final long pointer;
        final String payload;

        ChronosVideoSizeDelivery(Object engine, long pointer, String payload) {
            this.engine = new WeakReference<>(engine);
            this.pointer = pointer;
            this.payload = payload;
        }

        boolean matches(Object engine, long pointer, String payload) {
            return this.pointer == pointer && this.engine.get() == engine && this.payload.equals(payload);
        }
    }

    private static volatile ChronosOnlineInfo onlineInfo;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final long CHRONOS_RESIZE_SETTLE_MS = 64;
    private static final Runnable APPLY_CHRONOS_RESIZE = NativePipBridgeHook::syncChronosVideoSizeToPip;
    private static final ThreadLocal<Boolean> SENDING_MODIFIED_CHRONOS = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> ALLOW_PIP_PAUSE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_VIEWPORT_FIT = new ThreadLocal<>();

    private static XSharedPreferences prefs;
    private static String targetPkg = "";
    private static volatile PipConfig config = PipConfig.defaults();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean CONFIG_RECEIVER_REGISTERED = new AtomicBoolean(false);

    private static volatile boolean inBridgePip;
    private static volatile long lastPipAttemptMs;
    private static volatile long lastAutoExpandMs;
    private static volatile long lastPlayingUptimeMs;
    private static volatile long lastBackgroundTransitionMs;
    private static volatile long lastIntraAppLaunchMs;
    private static volatile long lastPipEnteredUptimeMs;
    private static volatile boolean wasPlayingBeforePip;
    private static volatile boolean userPausedInPip;
    private static volatile boolean playbackCompletedInPip;
    private static volatile long playbackGeneration;
    private static volatile long lastPlaybackError = -1;
    private static final class SubtitleStyle {
        float size, appliedSize = -1;
        int width, ems, appliedWidth = -1;
    }
    private static final WeakHashMap<TextView, SubtitleStyle> PIP_SUBTITLE_TEXT = new WeakHashMap<>();
    private static volatile WeakReference<Activity> activePlayerActivityRef = new WeakReference<>(null);
    private static volatile WeakReference<Activity> intraAppLaunchingActRef = new WeakReference<>(null);
    private static volatile boolean userDanmakuVisibleBeforePip = true;
    private static volatile boolean chronosDanmakuEnabled = true;
    private static final WeakHashMap<View, Boolean> VIEWS_VISIBLE_BEFORE_PIP = new WeakHashMap<>();
    private static final Set<Class<?>> GUARDED_DANMAKU_VIEW_CLASSES =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final Set<Class<?>> GUARDED_VIEWPORT_RENDER_CLASSES =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final Set<Class<?>> CHECKED_VIEWPORT_RENDER_CLASSES =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final WeakHashMap<Object, WeakReference<Object>> LIFECYCLE_OWNERS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Long> GHOST_RESUMED_ACTIVITIES = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<Activity>> FRAGMENT_HOST_ACTIVITIES = new WeakHashMap<>();
    private static volatile boolean hasGhostResumed;
    private static final Set<Class<?>> GUARDED_MEDIA_CALLBACK_CLASSES =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final Set<String> GUARDED_MEDIA_CALLBACK_METHODS =
            Collections.synchronizedSet(new HashSet<String>());
    private static final WeakHashMap<MediaSession, Boolean> APP_SESSIONS_WITH_CALLBACK = new WeakHashMap<>();
    private static volatile WeakReference<MediaSession> activeAppMediaSessionRef = new WeakReference<>(null);
    private static volatile boolean appMediaSessionActive;

    // IjkMediaPlayer & Framework guard state
    private static volatile WeakReference<Object> activeIjkRef = new WeakReference<>(null);
    private static volatile WeakReference<Surface> activeIjkSurfaceRef = new WeakReference<>(null);
    private static volatile int lastIjkVideoWidth;
    private static volatile int lastIjkVideoHeight;
    private static volatile boolean ijkPlaying;
    private static boolean loggedAutoPauseGuard;
    private static boolean loggedAudioFocusAbandonSuppress;
    private static boolean loggedLifecyclePauseDefer;
    private static volatile boolean loggedGhostResumeSuppress;
    private static boolean loggedManualMediaPause;
    private static boolean loggedAutoPipError;
    private static boolean loggedOverlaySuppress;
    private static boolean loggedMusicSvcSuppress;
    private static boolean loggedMediaSessionSuppress;
    private static boolean loggedSurfaceDetachSuppress;

    // Event-driven MediaSession bridge (zero polling)
    private static MediaSession mediaSession;

    // Chronos Danmaku & Subtitle state
    private static volatile WeakReference<Object> activeChronosRef = new WeakReference<>(null);
    private static volatile long activeChronosPtr;
    private static volatile ChronosFrame lastOriginalConfigFrame;
    private static volatile double prePipDanmakuBaseScale = -1.0;
    private static volatile ChronosFrame lastPrePipSubtitleConfigFrame;
    private static volatile ChronosFrame lastPrePipSafeAreaFrame;
    private static volatile ChronosFrame lastPrePipFullScreenFrame;
    private static volatile ChronosFrame lastPrePipVideoSizeFrame;
    private static volatile ChronosFrame lastChronosPlaybackFrame;
    private static volatile float lastNonZeroPlaybackRate = 1.0f;
    private static boolean loggedChronosPayload;
    private static boolean loggedChronosSubtitlePayload;
    private static boolean loggedChronosVideoSizePayload;
    private static boolean loggedChronosPlaybackPayload;
    private static boolean loggedChronosPauseSuppress;
    private static boolean loggedChronosRawSample;

    private static WeakReference<View> pipContentLayoutListenerViewRef = new WeakReference<>(null);
    private static View.OnLayoutChangeListener pipContentLayoutListener;
    private static WeakReference<View> pipPreDrawViewRef = new WeakReference<>(null);
    private static ViewTreeObserver.OnPreDrawListener pipPreDrawListener;
    private static int preDrawRetryCount;
    private static WeakReference<View> cachedPipVideoViewRef = new WeakReference<>(null);
    private static final List<WeakReference<View>> CACHED_PIP_ANCESTORS = new ArrayList<>();
    private static boolean pipLayoutSettled;
    private static int lastStableContentW;
    private static int lastStableContentH;
    private static int lastStableVideoW;
    private static int lastStableVideoH;
    private static int lastStableVideoL;
    private static int lastStableVideoT;
    private static float lastStableVideoTransX;
    private static float lastStableVideoTransY;
    private static int lastAppliedViewportW;
    private static int lastAppliedViewportH;
    private static boolean loggedViewportDiagInSession;
    private static volatile Rational lastLoggedPipRatio;
    private static WeakReference<Activity> aspectOwner = new WeakReference<>(null);
    private static Rational submittedAspect;

    // Player UI isolation state
    private static final List<SavedVisibility> SAVED_SIBLING_VIS = new ArrayList<>();
    private static final List<SavedLayoutState> SAVED_LAYOUT_STATES = new ArrayList<>();
    private static WeakHashMap<View, Boolean> ignoredKeepVisible = new WeakHashMap<>();

    private static final Runnable POST_PIP_RESUME_CHECK = new Runnable() {
        @Override
        public void run() {
            if (inBridgePip && wasPlayingBeforePip && !userPausedInPip && !playbackCompletedInPip) {
                if (!isIjkPlaying()) {
                    ijkStart();
                    sendChronosPlaybackSync(lastNonZeroPlaybackRate, getIjkPosition());
                    XposedBridge.log(TAG + "Auto-resumed playback after PiP entry");
                }
                syncMediaSessionState();
            }
        }
    };

    private static final Runnable DELAYED_AUTO_PIP_SYNC = new Runnable() {
        @Override
        public void run() {
            Activity act = activePlayerActivityRef.get();
            if (act != null && !act.isInPictureInPictureMode() && isPlaybackActive(act)) {
                syncAutoPipParams(act, true);
            }
        }
    };

    private static final XC_MethodHook DANMAKU_VISIBILITY_GUARD_HOOK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!inBridgePip || !config.danmakuKeep || !userDanmakuVisibleBeforePip
                    || param.args == null || param.args.length == 0) {
                return;
            }
            if (!(param.args[0] instanceof Integer) || !(param.thisObject instanceof View)) {
                return;
            }
            int vis = (Integer) param.args[0];
            if (vis == View.VISIBLE) {
                return;
            }
            View v = (View) param.thisObject;
            synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
                if (!Boolean.TRUE.equals(VIEWS_VISIBLE_BEFORE_PIP.get(v))) {
                    return;
                }
            }
            synchronized (ignoredKeepVisible) {
                if (ignoredKeepVisible.containsKey(v)) {
                    return;
                }
                ignoredKeepVisible.put(v, Boolean.TRUE);
            }
            param.args[0] = View.VISIBLE;
        }
    };

    private static final XC_MethodHook VIDEO_VIEWPORT_GUARD_HOOK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!inBridgePip || awaitingEntryResize() || param.args == null || param.args.length == 0
                    || !(param.args[0] instanceof Rect)) {
                return;
            }
            Activity act = activePlayerActivityRef.get();
            View content = (act != null && !act.isFinishing() && !act.isDestroyed())
                    ? act.findViewById(android.R.id.content) : null;
            if (content != null && content.getWidth() > 0 && content.getHeight() > 0) {
                Rect target = computeAspectFitRect(content.getWidth(), content.getHeight());
                param.args[0] = new Rect(0, 0, target.width(), target.height());
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (!inBridgePip || awaitingEntryResize() || Boolean.TRUE.equals(IN_VIEWPORT_FIT.get())
                    || !(param.thisObject instanceof View)) {
                return;
            }
            Activity act = activePlayerActivityRef.get();
            View content = (act != null && !act.isFinishing() && !act.isDestroyed())
                    ? act.findViewById(android.R.id.content) : null;
            if (content == null || content.getWidth() <= 0 || content.getHeight() <= 0) {
                return;
            }
            View vv = (View) param.thisObject;
            Rect target = computeAspectFitRect(content.getWidth(), content.getHeight());
            if (vv.getWidth() != target.width() || vv.getHeight() != target.height()) {
                IN_VIEWPORT_FIT.set(Boolean.TRUE);
                try {
                    fitVideoViewToTargetRect(vv, target);
                } finally {
                    IN_VIEWPORT_FIT.remove();
                }
            }
        }
    };

    private NativePipBridgeHook() {}

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }
        targetPkg = lpparam.packageName;
        prefs = new XSharedPreferences(PipConstants.MODULE_PACKAGE, PipConstants.PREFS_NAME);
        File pf = prefs.getFile();
        if (pf == null || !pf.canRead()) {
            INSTALLED.set(false);
            return;
        }
        reloadConfig();
        boolean bili = PipConstants.isBiliFamilyPackage(targetPkg);
        if (!bili && !config.fallbackNativePip) return;

        ClassLoader cl = lpparam.classLoader;
        boolean hasIjk = XposedHelpers.findClassIfExists(
                "tv.danmaku.ijk.media.player.IjkMediaPlayer", cl) != null
                || XposedHelpers.findClassIfExists(
                "com.bilibili.ijk.player.IJKMediaPlayer", cl) != null;
        boolean hasChronos = XposedHelpers.findClassIfExists(
                "com.bilibili.cron.ChronosEngine", cl) != null;

        if (!config.fallbackNativePip && !hasIjk && !hasChronos) return;
        bridgeInstalled = true;

        hookFrameworkConflictGuards();
        hookOverlayMiniPlayer();
        hookPlayerActivityLifecycle();
        hookJetpackLifecycleForPip(cl);
        if (hasIjk) {
            hookIjkMediaPlayer(cl);
            if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                try { guardBiliSurfaceResize(); }
                catch (NoSuchMethodError ignored) {}
            }
        }
        if (hasChronos && bili) {
            if (PipConstants.BILI_PACKAGE.equals(targetPkg)) ChronosSubtitleLayout.install(cl);
            hookChronosDanmaku(cl);
        }
        XposedBridge.log(TAG + "Installed native PiP bridge v" + PipConstants.MODULE_VERSION_NAME + " for " + targetPkg
                + " (fallbackNativePip=" + config.fallbackNativePip
                + ", ijk=" + hasIjk + ", chronos=" + hasChronos + ")");
    }

    private static void reloadConfig() {
        try {
            if (prefs != null) {
                File f = prefs.getFile();
                if (f != null && f.canRead()) {
                    prefs.reload();
                    config = PipConfig.resolve(prefs, targetPkg);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean bridgeInstalled;
    private static final WeakHashMap<Activity, Boolean> originalAutoEnter = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> appliedAutoEnter = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> submittingParams = new ThreadLocal<>();

    static boolean bridgeEnabled() {
        return bridgeInstalled && config.globalEnabled && config.fallbackNativePip;
    }

    static void onConfigChanged(PipConfig updated) {
        if (!bridgeInstalled) return;
        Activity act = activePlayerActivityRef.get();
        boolean wasEnabled = bridgeEnabled();
        if (!updated.globalEnabled || !updated.fallbackNativePip) {
            MAIN_HANDLER.removeCallbacks(DELAYED_AUTO_PIP_SYNC);
            watchListenMode(null);
            if (inBridgePip) {
                syncGlassSession(act, false);
                exitBridgePipState(act, false, false);
            } else if (entryVideo != null || entryChrome.get() != null) {
                restoreEntryChrome();
            }
            lastPipAttemptMs = 0;
            wasPlayingBeforePip = false;
            synchronized (GHOST_RESUMED_ACTIVITIES) {
                GHOST_RESUMED_ACTIVITIES.clear();
                hasGhostResumed = false;
            }
            for (Activity owner : new ArrayList<>(appliedAutoEnter.keySet())) {
                if (owner == null || owner.isDestroyed()) continue;
                try {
                    owner.setPictureInPictureParams(new PictureInPictureParams.Builder()
                            .setAutoEnterEnabled(Boolean.TRUE.equals(originalAutoEnter.get(owner))).build());
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    XposedBridge.log(TAG + "Auto-enter restore unavailable: " + unavailable);
                }
            }
            appliedAutoEnter.clear();
        }
        config = updated;
        if (!bridgeEnabled() || act == null || act.isDestroyed()) return;
        if (inBridgePip && act.isInPictureInPictureMode()) {
            syncGlassSession(act, true);
            if (config.frameRateSynergy) AppPipHook.applyExternalVideoSurfaceVote(
                    activeIjkSurfaceRef.get(), getIjkFps(), true, "IjkMediaPlayer");
        } else if (!wasEnabled) {
            watchListenMode(act);
            syncAutoPipParams(act, isPlaybackActive(act));
        }
    }

    private static void syncGlassSession(Activity act, boolean entered) {
        if (entered && act != null && PipDisplay.isVisible(act) && PipConstants.BILI_PACKAGE.equals(act.getPackageName())
                && config.menuOpticsEnabled()) {
            if (!PipGlassSession.activeFor(act)) {
                PipGlassSession.enter(act, config, () -> activeIjkRef.get(), () -> activeIjkSurfaceRef.get());
            }
        } else {
            PipGlassSession.exit();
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
                    // Reconnect the optics listener only for a PiP the system still owns.
                    // Releasing the renderer restores the decoder surface and leaves audio alone.
                    Activity act = activePlayerActivityRef.get();
                    syncGlassSession(act, inBridgePip && act != null && act.isInPictureInPictureMode());
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && inBridgePip && entryVideo != null
                            && act != null && act.isInPictureInPictureMode() && !awaitingEntryResize()) {
                        // The entry buffer belongs to the previous full-screen layout. Retire it while
                        // hidden so the recreated Surface and the player's viewport use the PiP size.
                        SurfaceView view = entryVideo;
                        Object renderContext = entryRenderContext;
                        releaseVideoBuffer();
                        invalidatePipLayoutCache();
                        if (renderContext != null) restoreNativeDecoderViewport(view, renderContext);
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33 && PipConstants.isBiliFamilyPackage(targetPkg)) {
                appCtx.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent event) {
                        Activity act = activePlayerActivityRef.get();
                        if (!bridgeEnabled() || act == null || inBridgePip || act.isInPictureInPictureMode()
                                || SystemClock.uptimeMillis() - event.getLongExtra("time", 0L) > 800
                                || !act.getComponentName().getClassName().equals(event.getStringExtra("activity"))) return;
                        prepareVideoEntry(act);
                    }
                }, new IntentFilter(PipConstants.ACTION_PIP_ENTRY_COMMITTED),
                        "android.permission.STATUS_BAR", MAIN_HANDLER, Context.RECEIVER_EXPORTED);
            }
            PipDisplay.register(appCtx, receiver, false);
        } catch (Throwable t) {
            CONFIG_RECEIVER_REGISTERED.set(false);
        }
    }

    private static WeakReference<Activity> listenHost = new WeakReference<>(null);
    private static volatile boolean listening;
    private static int listenControlsId;
    private static final android.view.ViewTreeObserver.OnGlobalLayoutListener LISTEN_LAYOUT =
            NativePipBridgeHook::updateListenMode;

    private static void watchListenMode(Activity act) {
        if (!PipConstants.isBiliFamilyPackage(targetPkg) || listenHost.get() == act) return;
        Activity previous = listenHost.get();
        if (previous != null) previous.getWindow().getDecorView().getViewTreeObserver()
                .removeOnGlobalLayoutListener(LISTEN_LAYOUT);
        listenHost = new WeakReference<>(act);
        listening = false;
        if (act == null) return;
        if (listenControlsId == 0) listenControlsId = act.getResources().getIdentifier(
                "listen_mode_control_compose", "id", act.getPackageName());
        if (listenControlsId != 0) {
            act.getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(LISTEN_LAYOUT);
            updateListenMode();
        }
    }

    private static void updateListenMode() {
        Activity act = listenHost.get();
        if (act == null || !act.hasWindowFocus() || act.isInPictureInPictureMode()) return;
        View controls = act.findViewById(listenControlsId);
        boolean active = controls != null && controls.isShown() && controls.getWidth() > 0;
        if (active == listening) return;
        listening = active;
        if (active) {
            wasPlayingBeforePip = false;
            lastBackgroundTransitionMs = 0L;
        }
        syncAutoPipParams(act, !active && isPlaybackActive(act));
    }

    // MediaSession PLAYING includes podcasts and listen-only video. The bridge
    // needs both a playing video source and a visible video presentation.
    private static boolean hasPlayingVideo(Activity act) {
        if (act == null || listening || act.getWindow() == null) return false;
        boolean rendered = AppPipHook.hasRecentVideoCodecFrame(1500L);
        if (!(activeIjkRef.get() != null ? isIjkPlaying() : rendered)) return false;
        View video = findLargestVideoView(act.findViewById(android.R.id.content));
        return video != null && video.isShown() && video.getWidth() > 1 && video.getHeight() > 1
                && video.getGlobalVisibleRect(new Rect());
    }

    private static boolean isPlayerActivity(Activity act) {
        if (act == null) {
            return false;
        }
        if (act == activePlayerActivityRef.get()) {
            return true;
        }
        String name = act.getClass().getSimpleName();
        if (PipConstants.isUtilityActivity(name)) return false;
        if (PipConstants.isBiliFamilyPackage(targetPkg) && PipConstants.isPlayerActivityName(name)) return true;
        if (!config.fallbackNativePip) return false;
        View content = act.findViewById(android.R.id.content);
        return findLargestVideoView(content) != null && isPlaybackActive(act);
    }

    private static boolean isPlayerActivityAlive() {
        Activity act = activePlayerActivityRef.get();
        return act != null && !act.isFinishing() && !act.isDestroyed();
    }

    private static boolean isActCurrentlyInPip() {
        Activity act = activePlayerActivityRef.get();
        return act != null && act.isInPictureInPictureMode();
    }

    private static boolean isScreenInteractive(Context ctx) {
        Context eff = (ctx != null) ? ctx : activePlayerActivityRef.get();
        if (eff == null) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) eff.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean shouldSuppressBackgroundTakeover(Context ctx) {
        PipConfig cfg = config;
        if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
            return false;
        }
        if (listening || !isScreenInteractive(ctx)) {
            return false;
        }
        return inBridgePip
                || isActCurrentlyInPip()
                || (SystemClock.uptimeMillis() - lastPipAttemptMs) < 2500L
                || (Looper.myLooper() == Looper.getMainLooper() && hasPlayingVideo(activePlayerActivityRef.get()));
    }

    static boolean isBridgeActiveFor(Activity act) {
        return inBridgePip && act != null && act == activePlayerActivityRef.get();
    }

    private static boolean isPlaybackNearEnd() {
        long dur = getIjkDuration();
        if (dur <= 1500L) {
            return false;
        }
        long pos = getIjkPosition();
        return pos >= (dur - 450L);
    }

    private static boolean isPipActiveOrEntering(Activity pipAct) {
        if (!bridgeEnabled()) return false;
        if (inBridgePip || (pipAct != null && pipAct.isInPictureInPictureMode())) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        return (now - lastPipAttemptMs) < 1500L
                || (wasPlayingBeforePip && (now - lastBackgroundTransitionMs) < 1500L);
    }

    private static boolean shouldSuppressAutoPause() {
        if (listening || Boolean.TRUE.equals(ALLOW_PIP_PAUSE.get()) || userPausedInPip || playbackCompletedInPip) {
            return false;
        }
        Activity act = activePlayerActivityRef.get();
        if (act != null && (act.isFinishing() || act.isDestroyed())) {
            return false;
        }
        PipConfig cfg = config;
        if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
            return false;
        }
        if (!isScreenInteractive(act)) {
            return false;
        }
        if (isPlaybackNearEnd()) {
            return false;
        }
        return isActCurrentlyInPip() || isPipActiveOrEntering(act);
    }

    private static boolean isActiveIjk(Object player) {
        Object active = activeIjkRef.get();
        return active == null || player == null || active == player;
    }

    // -------------------------------------------------------------------------
    // A. Thin IjkMediaPlayer JNI Adapter & Surface/HDR Safety Guards
    // -------------------------------------------------------------------------

    private static XC_MethodHook playerStartHook(boolean updateFrameRate) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = activePlayerActivityRef.get();
                if (!inBridgePip || !playbackCompletedInPip || param.thisObject != activeIjkRef.get()
                        || act == null || !act.isInPictureInPictureMode()
                        || !PipConstants.BILI_PACKAGE.equals(targetPkg) || !biliStopsAfterItem(act)) return;
                // Bilibili's Activity lifecycle observer starts the completed item again on unlock.
                // Inspect the call origin only for a completed item. Manual replay uses a separate call path.
                for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                    if ("android.app.Activity".equals(frame.getClassName()) && "performResume".equals(frame.getMethodName())) {
                        param.setObjectExtra("finishedOnResume", Boolean.TRUE);
                        param.setResult(null);
                        return;
                    }
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(param.getObjectExtra("finishedOnResume")) || param.getThrowable() != null) return;
                activeIjkRef = new WeakReference<>(param.thisObject);
                ijkPlaying = true;
                lastPlayingUptimeMs = SystemClock.uptimeMillis();
                userPausedInPip = false;
                playbackCompletedInPip = false;
                if (inBridgePip) {
                    syncMediaSessionState();
                    if (updateFrameRate) AppPipHook.applyExternalVideoSurfaceVote(
                            activeIjkSurfaceRef.get(), getIjkFps(), true, "IjkMediaPlayer");
                } else {
                    syncAutoPipParamsDeferred(true);
                }
            }
        };
    }

    private static void hookIjkMediaPlayer(ClassLoader cl) {
        Class<?> ijkCls = XposedHelpers.findClassIfExists("tv.danmaku.ijk.media.player.IjkMediaPlayer", cl);
        if (ijkCls != null) {
            try {
                XposedHelpers.findAndHookMethod(ijkCls, "start", playerStartHook(true));
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "pause", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(null);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed auto-pause while in native PiP");
                            }
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            return;
                        }
                        if (param.thisObject == activeIjkRef.get()) {
                            ijkPlaying = false;
                            if (inBridgePip) {
                                syncMediaSessionState();
                            } else {
                                syncAutoPipParamsDeferred(false);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "stop", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(null);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed IjkMediaPlayer.stop while in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "pauseExternalRender", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "renderBlackVideoFrame", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (inBridgePip && isActiveIjk(param.thisObject)) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setAudioOnly", boolean.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0
                                && Boolean.TRUE.equals(param.args[0])) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setSurface", Surface.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0 && param.args[0] == null) {
                            param.setResult(null);
                            if (!loggedSurfaceDetachSuppress) {
                                loggedSurfaceDetachSuppress = true;
                                XposedBridge.log(TAG + "Prevented null Surface detach during HDR/native PiP");
                            }
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Surface s = (param.args != null && param.args.length > 0 && param.args[0] instanceof Surface)
                                ? (Surface) param.args[0] : null;
                        if (s != null && s.isValid()) {
                            activeIjkRef = new WeakReference<>(param.thisObject);
                            activeIjkSurfaceRef = new WeakReference<>(s);
                            PipGlassSession.surfaceChanged(param.thisObject, s);
                            if (inBridgePip) {
                                AppPipHook.applyExternalVideoSurfaceVote(s, getIjkFps(), true, "IjkMediaPlayer");
                            }
                        } else if (s == null && param.thisObject == activeIjkRef.get() && !inBridgePip) {
                            activeIjkSurfaceRef = new WeakReference<>(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setDisplay", SurfaceHolder.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0 && param.args[0] == null) {
                            param.setResult(null);
                            if (!loggedSurfaceDetachSuppress) {
                                loggedSurfaceDetachSuppress = true;
                                XposedBridge.log(TAG + "Prevented null SurfaceHolder detach during HDR/native PiP");
                            }
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        SurfaceHolder h = (param.args != null && param.args.length > 0 && param.args[0] instanceof SurfaceHolder)
                                ? (SurfaceHolder) param.args[0] : null;
                        Surface s = (h != null) ? h.getSurface() : null;
                        if (s != null && s.isValid()) {
                            activeIjkRef = new WeakReference<>(param.thisObject);
                            activeIjkSurfaceRef = new WeakReference<>(s);
                            PipGlassSession.surfaceChanged(param.thisObject, s);
                            if (inBridgePip) {
                                AppPipHook.applyExternalVideoSurfaceVote(s, getIjkFps(), true, "IjkMediaPlayer");
                            }
                        } else if (s == null && param.thisObject == activeIjkRef.get() && !inBridgePip) {
                            activeIjkSurfaceRef = new WeakReference<>(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(
                        ijkCls, "setOption", int.class, String.class, long.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!isActiveIjk(param.thisObject) || !shouldSuppressAutoPause()
                                        || param.args == null || param.args.length < 3) {
                                    return;
                                }
                                if (param.args[1] instanceof String && param.args[2] instanceof Long) {
                                    String opt = (String) param.args[1];
                                    long val = (Long) param.args[2];
                                    if (("vn".equals(opt) || "nodisp".equals(opt) || "disable-video".equals(opt))
                                            && val != 0L) {
                                        param.setResult(null);
                                    }
                                }
                            }
                        });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "release", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.thisObject == activeIjkRef.get()) {
                            ijkPlaying = false;
                            activeIjkRef = new WeakReference<>(null);
                            activeIjkSurfaceRef = new WeakReference<>(null);
                            syncAutoPipParamsDeferred(false);
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }

        Class<?> ijkProxyCls = XposedHelpers.findClassIfExists(
                "tv.danmaku.ijk.media.player.IIjkMediaPlayer$Stub$Proxy", cl);
        if (ijkProxyCls != null) {
            XC_MethodHook proxyPauseStopGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (shouldSuppressAutoPause()) {
                        param.setResult(null);
                        if (!loggedAutoPauseGuard) {
                            loggedAutoPauseGuard = true;
                            XposedBridge.log(TAG + "Suppressed async IIjkMediaPlayer."
                                    + param.method.getName() + " while in native PiP");
                        }
                    }
                }
            };
            try {
                XposedHelpers.findAndHookMethod(ijkProxyCls, "pause", proxyPauseStopGuard);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod(ijkProxyCls, "stop", proxyPauseStopGuard);
            } catch (Throwable ignored) {}
        }

        Class<?> biliIjkCls = XposedHelpers.findClassIfExists("com.bilibili.ijk.player.IJKMediaPlayer", cl);
        if (biliIjkCls != null) {
            XC_MethodHook biliStartHook = playerStartHook(false);
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "start", biliStartHook);
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_start", biliStartHook);
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "pause", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(null);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed auto-pause while in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_pause", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(0L);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed IJKMediaPlayer.native_pause while in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "stop", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(null);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed IJKMediaPlayer.stop while in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_stop", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                            param.setResult(0L);
                            if (!loggedAutoPauseGuard) {
                                loggedAutoPauseGuard = true;
                                XposedBridge.log(TAG + "Suppressed IJKMediaPlayer.native_stop while in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "setAudioOnly", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0
                                && Boolean.TRUE.equals(param.args[0])) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_set_audio_only", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0
                                && Boolean.TRUE.equals(param.args[0])) {
                            param.setResult(0L);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_set_native_window", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                                && param.args != null && param.args.length > 0 && param.args[0] == null) {
                            param.setResult(0L);
                            if (!loggedSurfaceDetachSuppress) {
                                loggedSurfaceDetachSuppress = true;
                                XposedBridge.log(TAG + "Prevented null native window detach during HDR/native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_clear_video_frame", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (inBridgePip) {
                            param.setResult(0L);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "clearVideoFrame", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (inBridgePip) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }

        Class<?> absPlayerCls = XposedHelpers.findClassIfExists(
                "tv.danmaku.ijk.media.player.AbstractMediaPlayer", cl);
        if (absPlayerCls != null) {
            try {
                XposedBridge.hookAllMethods(absPlayerCls, "notifyOnVideoSizeChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length < 2) {
                            return;
                        }
                        if (param.args[0] instanceof Integer && param.args[1] instanceof Integer) {
                            int w = (Integer) param.args[0];
                            int h = (Integer) param.args[1];
                            if (w > 0 && h > 0) {
                                lastIjkVideoWidth = w;
                                lastIjkVideoHeight = h;
                                final Activity act = activePlayerActivityRef.get();
                                if (inBridgePip) {
                                    if (act != null) {
                                        act.runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                syncPipAspectRatioWhileInPip(act);
                                            }
                                        });
                                    }
                                } else if (isPlaybackActive(act)) {
                                    syncAutoPipParamsDeferred(true);
                                }
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
            XC_MethodHook newPlayback = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject == activeIjkRef.get()) {
                        playbackGeneration++;
                        playbackCompletedInPip = false;
                    }
                }
            };
            for (Class<?> playerClass : new Class<?>[]{ijkCls, biliIjkCls}) {
                if (playerClass == null) continue;
                for (String name : new String[]{"setDataSource", "prepareAsync", "reset"}) {
                    XposedBridge.hookAllMethods(playerClass, name, newPlayback);
                }
            }
            XposedBridge.hookAllMethods(absPlayerCls, "notifyOnError", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject == activeIjkRef.get()) lastPlaybackError = playbackGeneration;
                }
            });
            XposedBridge.hookAllMethods(absPlayerCls, "notifyOnCompletion", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    param.setObjectExtra("playbackGeneration", playbackGeneration);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (inBridgePip && param.thisObject == activeIjkRef.get()
                            && Long.valueOf(playbackGeneration).equals(param.getObjectExtra("playbackGeneration"))) {
                        playbackCompletedInPip = lastPlaybackError != playbackGeneration;
                        if (playbackCompletedInPip) {
                            ijkPlaying = false;
                            syncMediaSessionState();
                            reloadConfig();
                            if (config.closeOnCompletion) closeCompletedPip(param.thisObject);
                        }
                    }
                }
            });
        }

        Class<?> renderLayerCls = XposedHelpers.findClassIfExists(
                "tv.danmaku.render.core.SurfaceVideoRenderLayer", cl);
        if (renderLayerCls != null) {
            try {
                XposedBridge.hookAllMethods(renderLayerCls, "onVideoSizeChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length < 3) {
                            return;
                        }
                        if (param.args[1] instanceof Integer && param.args[2] instanceof Integer) {
                            int w = (Integer) param.args[1];
                            int h = (Integer) param.args[2];
                            if (w > 0 && h > 0) {
                                final Activity act = activePlayerActivityRef.get();
                                if (inBridgePip) {
                                    if (act == null) return;
                                    final Object player = activeIjkRef.get();
                                    final long generation = playbackGeneration;
                                    final long entry = lastPipEnteredUptimeMs;
                                    act.runOnUiThread(() -> {
                                        if (!inBridgePip || act != activePlayerActivityRef.get()
                                                || player != activeIjkRef.get() || generation != playbackGeneration
                                                || entry != lastPipEnteredUptimeMs) return;
                                        // Intrinsic dimensions of the active player are authoritative.
                                        if (getIjkWidth() != w || getIjkHeight() != h) return;
                                        syncPipAspectRatioWhileInPip(act);
                                    });
                                } else {
                                    lastIjkVideoWidth = w;
                                    lastIjkVideoHeight = h;
                                    if (isPlaybackActive(act)) syncAutoPipParamsDeferred(true);
                                }
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isIjkPlaying() {
        Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return false;
        }
        try {
            Object res = XposedHelpers.callMethod(ijk, "isPlaying");
            if (res instanceof Boolean) {
                ijkPlaying = (Boolean) res;
                return ijkPlaying;
            }
        } catch (Throwable ignored) {}
        try {
            Object res = XposedHelpers.callMethod(ijk, "native_is_playing");
            if (res instanceof Boolean) {
                ijkPlaying = (Boolean) res;
                return ijkPlaying;
            }
        } catch (Throwable ignored) {}
        return ijkPlaying;
    }

    private static long callIjkLong(Object ijk, String standardMethod, String nativeMethod) {
        if (ijk == null) {
            return 0L;
        }
        boolean isNewIjk = "com.bilibili.ijk.player.IJKMediaPlayer".equals(ijk.getClass().getName());
        if (isNewIjk) {
            try {
                Object res = XposedHelpers.callMethod(ijk, nativeMethod);
                if (res instanceof Long) {
                    return Math.max(0L, (Long) res);
                }
            } catch (Throwable ignored) {}
        }
        try {
            Object res = XposedHelpers.callMethod(ijk, standardMethod);
            if (res instanceof Long) {
                return Math.max(0L, (Long) res);
            }
        } catch (Throwable ignored) {}
        if (!isNewIjk) {
            try {
                Object res = XposedHelpers.callMethod(ijk, nativeMethod);
                if (res instanceof Long) {
                    return Math.max(0L, (Long) res);
                }
            } catch (Throwable ignored) {}
        }
        return 0L;
    }

    private static long getIjkPosition() {
        return callIjkLong(activeIjkRef.get(), "getCurrentPosition", "native_get_current_position");
    }

    private static long getIjkDuration() {
        return callIjkLong(activeIjkRef.get(), "getDuration", "native_get_duration");
    }

    private static int getIjkWidth() {
        Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return 0;
        }
        try {
            Object res = XposedHelpers.callMethod(ijk, "getVideoWidth");
            if (res instanceof Integer) {
                return (Integer) res;
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private static int getIjkHeight() {
        Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return 0;
        }
        try {
            Object res = XposedHelpers.callMethod(ijk, "getVideoHeight");
            if (res instanceof Integer) {
                return (Integer) res;
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private static float getIjkFps() {
        Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return 0f;
        }
        try {
            Object res = XposedHelpers.callMethod(ijk, "getVideoOutputFramesPerSecond");
            if (res instanceof Float) {
                return (Float) res;
            }
        } catch (Throwable ignored) {}
        return 0f;
    }

    private static void ijkStart() {
        final Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return;
        }
        userPausedInPip = false;
        playbackCompletedInPip = false;
        lastPlayingUptimeMs = SystemClock.uptimeMillis();
        try {
            XposedHelpers.callMethod(ijk, "start");
            ijkPlaying = true;
            syncMediaSessionState();
            if (inBridgePip) {
                sendChronosPlaybackSync(lastNonZeroPlaybackRate, getIjkPosition());
            }
            return;
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.callMethod(ijk, "native_start");
            ijkPlaying = true;
            syncMediaSessionState();
            if (inBridgePip) {
                sendChronosPlaybackSync(lastNonZeroPlaybackRate, getIjkPosition());
            }
        } catch (Throwable ignored) {}
    }

    private static void ijkPause() {
        final Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return;
        }
        userPausedInPip = true;
        ALLOW_PIP_PAUSE.set(Boolean.TRUE);
        try {
            XposedHelpers.callMethod(ijk, "pause");
            ijkPlaying = false;
            syncMediaSessionState();
            if (inBridgePip) {
                sendChronosPlaybackSync(0.0f, getIjkPosition());
            }
            return;
        } catch (Throwable ignored) {
            try {
                XposedHelpers.callMethod(ijk, "native_pause");
                ijkPlaying = false;
                syncMediaSessionState();
                if (inBridgePip) {
                    sendChronosPlaybackSync(0.0f, getIjkPosition());
                }
            } catch (Throwable ignored2) {}
        } finally {
            ALLOW_PIP_PAUSE.remove();
        }
    }

    private static boolean isNonLoopingPlayer(Object player) {
        try {
            return Boolean.FALSE.equals(XposedHelpers.callMethod(player, "isLooping"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean biliStopsAfterItem(Activity activity) {
        // The player's media description can retain the previous mode until the next
        // episode starts. Read its setting in the player process at completion.
        android.content.SharedPreferences settings = activity.getSharedPreferences(
                "bili_main_settings_preferences", Context.MODE_PRIVATE);
        final String key = "pref_player_completion_action_key3";
        try {
            if (settings.contains(key)) return settings.getInt(key, -1) == 1;
        } catch (ClassCastException changedPreferenceFormat) {
            // A different preference format leaves the session policy as the available signal.
        }
        // On versions without the known setting, only an explicit stop policy is evidence.
        MediaSession session = activeAppMediaSessionRef.get();
        if (session == null) return false;
        MediaMetadata metadata = session.getController().getMetadata();
        CharSequence policy = metadata == null ? null : metadata.getDescription().getSubtitle();
        return policy != null && policy.toString().startsWith("播完暂停");
    }

    private static void closeCompletedPip(Object player) {
        Activity activity = activePlayerActivityRef.get();
        long entry = lastPipEnteredUptimeMs;
        long generation = playbackGeneration;
        long duration = getIjkDuration();
        long end = getIjkPosition();
        if (!PipConstants.BILI_PACKAGE.equals(targetPkg) || activity == null
                || duration <= 0 || end < duration - 1200L || lastPlaybackError == generation
                || !isNonLoopingPlayer(player) || !biliStopsAfterItem(activity)) return;
        // Give the player's own completion listener an opportunity to start the next item.
        MAIN_HANDLER.postDelayed(() -> {
            reloadConfig();
            if (inBridgePip && config.globalEnabled && config.closeOnCompletion && playbackCompletedInPip
                    && player == activeIjkRef.get() && activePlayerActivityRef.get() == activity
                    && entry == lastPipEnteredUptimeMs && generation == playbackGeneration
                    && biliStopsAfterItem(activity) && lastPlaybackError != generation && !ijkPlaying && !isIjkPlaying()
                    && getIjkDuration() == duration && getIjkPosition() >= duration - 1200L
                    && activity.isInPictureInPictureMode() && !activity.isFinishing()) {
                XposedBridge.log(TAG + "Closing the active Bilibili PiP after playback completion");
                activity.finish();
            }
        }, 900L);
    }

    private static void ijkSeekTo(long targetMs) {
        final Object ijk = activeIjkRef.get();
        if (ijk == null) {
            return;
        }
        long clamped = Math.max(0L, targetMs);
        long dur = getIjkDuration();
        if (dur > 0L && clamped > dur) {
            clamped = dur;
        }
        playbackCompletedInPip = false;
        try {
            XposedHelpers.callMethod(ijk, "seekTo", clamped);
            syncMediaSessionStateWithPos(clamped);
            if (inBridgePip) {
                sendChronosPlaybackSync(isIjkPlaying() ? lastNonZeroPlaybackRate : 0.0f, clamped);
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // B. Pure Android Framework Conflict & Overlay Guards (Zero Hardcoded Internals)
    // -------------------------------------------------------------------------

    private static void hookFrameworkConflictGuards() {
        // A later player submission takes ownership back from the bridge.
        XposedBridge.hookAllMethods(Activity.class, "setPictureInPictureParams", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (Boolean.TRUE.equals(submittingParams.get()) || p.getThrowable() != null
                        || !(p.args[0] instanceof PictureInPictureParams)) return;
                Activity act = (Activity)p.thisObject;
                appliedAutoEnter.remove(act);
                if (Build.VERSION.SDK_INT >= 33) {
                    originalAutoEnter.put(act, ((PictureInPictureParams)p.args[0]).isAutoEnterEnabled());
                }
            }
        });
        // Boundary 1: Settings.canDrawOverlays(Context)
        try {
            XposedHelpers.findAndHookMethod(
                    Settings.class, "canDrawOverlays", Context.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            PipConfig cfg = config;
                            if (!listening && cfg.globalEnabled && cfg.fallbackNativePip
                                    && (inBridgePip || isActCurrentlyInPip() || isPlayerActivityAlive())) {
                                param.setResult(Boolean.FALSE);
                                if (!loggedOverlaySuppress) {
                                    loggedOverlaySuppress = true;
                                    XposedBridge.log(TAG + "Suppressed Settings.canDrawOverlays while native PiP active");
                                }
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        // Boundary 2: ContextWrapper.startService / startForegroundService (preserves screen-off audio)
        XC_MethodHook serviceGuard = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Intent)) {
                    return;
                }
                Intent intent = (Intent) param.args[0];
                ComponentName cn = intent.getComponent();
                if (cn == null) {
                    return;
                }
                String clsName = cn.getClassName();
                String lower = clsName.toLowerCase(Locale.ROOT);
                if (lower.contains("backgroundmusic")
                        || lower.contains("backgroundplay")
                        || lower.contains("audioplay")
                        || lower.contains("floatwindow")
                        || lower.contains("miniplayer")) {
                    Context ctx = (param.thisObject instanceof Context) ? (Context) param.thisObject : null;
                    if (shouldSuppressBackgroundTakeover(ctx)) {
                        param.setResult(null);
                        if (!loggedMusicSvcSuppress) {
                            loggedMusicSvcSuppress = true;
                            XposedBridge.log(TAG + "Suppressed conflicting service during native PiP: " + clsName);
                        }
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ContextWrapper.class, "startService", Intent.class, serviceGuard);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(ContextWrapper.class, "startForegroundService", Intent.class, serviceGuard);
        } catch (Throwable ignored) {}

        // Boundary 3: Track app-native MediaSession & honor explicit manual Pause/Play/Stop in PiP
        XC_MethodHook setCallbackHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof MediaSession) || param.thisObject == mediaSession) {
                    return;
                }
                MediaSession ms = (MediaSession) param.thisObject;
                Object cb = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                synchronized (APP_SESSIONS_WITH_CALLBACK) {
                    if (cb != null) {
                        APP_SESSIONS_WITH_CALLBACK.put(ms, Boolean.TRUE);
                    } else {
                        APP_SESSIONS_WITH_CALLBACK.remove(ms);
                    }
                }
                if (cb != null) {
                    guardMediaSessionCallbackClass(cb.getClass());
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    MediaSession.class, "setCallback", MediaSession.Callback.class, setCallbackHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(
                    MediaSession.class, "setCallback", MediaSession.Callback.class, Handler.class, setCallbackHook);
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    MediaSession.class, "setActive", boolean.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaSession) || param.thisObject == mediaSession) {
                                return;
                            }
                            MediaSession ms = (MediaSession) param.thisObject;
                            boolean hasCb;
                            synchronized (APP_SESSIONS_WITH_CALLBACK) {
                                hasCb = Boolean.TRUE.equals(APP_SESSIONS_WITH_CALLBACK.get(ms));
                            }
                            if (!hasCb) {
                                return;
                            }
                            boolean active = param.args != null && param.args.length > 0
                                    && Boolean.TRUE.equals(param.args[0]);
                            if (active) {
                                activeAppMediaSessionRef = new WeakReference<>(ms);
                                appMediaSessionActive = true;
                                deactivateMediaSession();
                                if (!loggedMediaSessionSuppress) {
                                    loggedMediaSessionSuppress = true;
                                    XposedBridge.log(TAG + "Handed MediaSession control to active app session");
                                }
                            } else if (ms == activeAppMediaSessionRef.get()) {
                                appMediaSessionActive = false;
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            try {
                XposedHelpers.findAndHookMethod(MediaSession.class, "setPlaybackState",
                        PlaybackState.class, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                if (param.thisObject == activeAppMediaSessionRef.get()
                                        && param.args[0] instanceof PlaybackState) {
                                    param.args[0] = correctStaleBiliPause((PlaybackState) param.args[0]);
                                }
                            }
                        });
            } catch (Throwable ignored) {}
        }

        // Boundary 4: AudioManager.abandonAudioFocus guard during active PiP playback
        XC_MethodHook abandonFocusGuard = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (config.audioFocusGuard && !userPausedInPip && shouldSuppressAutoPause()) {
                    param.setResult(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
                    if (!loggedAudioFocusAbandonSuppress) {
                        loggedAudioFocusAbandonSuppress = true;
                        XposedBridge.log(TAG + "Suppressed AudioManager.abandonAudioFocus while playing in native PiP");
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class, "abandonAudioFocus",
                    AudioManager.OnAudioFocusChangeListener.class, abandonFocusGuard);
        } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                XposedHelpers.findAndHookMethod(
                        AudioManager.class, "abandonAudioFocusRequest",
                        AudioFocusRequest.class, abandonFocusGuard);
            } catch (Throwable ignored) {}
        }
    }

    private static void guardMediaSessionCallbackClass(Class<?> cbCls) {
        if (cbCls == null || cbCls == MediaSession.Callback.class) {
            return;
        }
        if (!GUARDED_MEDIA_CALLBACK_CLASSES.add(cbCls)) {
            return;
        }
        try {
            hookCallbackMethodIfDeclared(cbCls, "onPause", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (inBridgePip || isActCurrentlyInPip()) {
                        userPausedInPip = true;
                        ALLOW_PIP_PAUSE.set(Boolean.TRUE);
                        if (!loggedManualMediaPause) {
                            loggedManualMediaPause = true;
                            XposedBridge.log(TAG + "Honoring explicit MediaSession.onPause in PiP");
                        }
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ALLOW_PIP_PAUSE.remove();
                }
            });
            hookCallbackMethodIfDeclared(cbCls, "onStop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (inBridgePip || isActCurrentlyInPip()) {
                        userPausedInPip = true;
                        ALLOW_PIP_PAUSE.set(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ALLOW_PIP_PAUSE.remove();
                }
            });
            hookCallbackMethodIfDeclared(cbCls, "onPlay", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (inBridgePip || isActCurrentlyInPip()) {
                        if (PipConstants.BILI_PACKAGE.equals(targetPkg) && playbackCompletedInPip && isPlaybackNearEnd()) {
                            // The native transport accepts a seek after completion but can ignore a plain play.
                            // Dispatch it through the same callback as a user seek so the app resets its timeline.
                            XposedHelpers.callMethod(param.thisObject, "onSeekTo", 0L);
                        }
                        userPausedInPip = false;
                        lastPlayingUptimeMs = SystemClock.uptimeMillis();
                    }
                }
            });
            hookCallbackMethodIfDeclared(cbCls, "onSeekTo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if ((inBridgePip || isActCurrentlyInPip())
                            && param.args != null && param.args.length > 0
                            && param.args[0] instanceof Long) {
                        long pos = (Long) param.args[0];
                        XposedBridge.log(TAG + "App MediaSession.onSeekTo(" + pos
                                + "ms) currentIjkPos=" + getIjkPosition() + "ms");
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if ((inBridgePip || isActCurrentlyInPip())
                            && param.args != null && param.args.length > 0
                            && param.args[0] instanceof Long) {
                        long pos = (Long) param.args[0];
                        sendChronosPlaybackSync(isIjkPlaying() ? lastNonZeroPlaybackRate : 0.0f, pos);
                    }
                }
            }, long.class);
            hookCallbackMethodIfDeclared(cbCls, "onMediaButtonEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(inBridgePip || isActCurrentlyInPip())) {
                        return;
                    }
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Intent)) {
                        return;
                    }
                    KeyEvent ke = ((Intent) param.args[0]).getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (ke == null) {
                        return;
                    }
                    int code = ke.getKeyCode();
                    if (code == KeyEvent.KEYCODE_MEDIA_PAUSE
                            || code == KeyEvent.KEYCODE_MEDIA_STOP
                            || (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && isIjkPlaying())) {
                        userPausedInPip = true;
                        ALLOW_PIP_PAUSE.set(Boolean.TRUE);
                    } else if (code == KeyEvent.KEYCODE_MEDIA_PLAY
                            || (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && !isIjkPlaying())) {
                        userPausedInPip = false;
                        lastPlayingUptimeMs = SystemClock.uptimeMillis();
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ALLOW_PIP_PAUSE.remove();
                }
            }, Intent.class);
        } catch (Throwable ignored) {}
    }

    private static void hookCallbackMethodIfDeclared(
            Class<?> startCls, String methodName, XC_MethodHook hook, Class<?>... paramTypes) {
        Class<?> cur = startCls;
        while (cur != null && cur != Object.class) {
            try {
                cur.getDeclaredMethod(methodName, paramTypes);
                if (!GUARDED_MEDIA_CALLBACK_METHODS.add(cur.getName() + "#" + methodName)) {
                    return;
                }
                if (paramTypes.length == 0) {
                    XposedHelpers.findAndHookMethod(cur, methodName, hook);
                } else {
                    XposedHelpers.findAndHookMethod(cur, methodName, paramTypes[0], hook);
                }
                return;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return;
            }
        }
    }

    private static void hookOverlayMiniPlayer() {
        try {
            Class<?> wmImpl = XposedHelpers.findClassIfExists("android.view.WindowManagerImpl", null);
            if (wmImpl == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    wmImpl,
                    "addView",
                    View.class,
                    android.view.ViewGroup.LayoutParams.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length < 2) {
                                return;
                            }
                            if (!(param.args[0] instanceof View)
                                    || !(param.args[1] instanceof WindowManager.LayoutParams)) {
                                return;
                            }
                            WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) param.args[1];
                            if (wlp.type != WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                                return;
                            }
                            PipConfig cfg = config;
                            if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
                                return;
                            }
                            View overlay = (View) param.args[0];
                            if (!isMiniPlayerOverlayView(overlay)) {
                                return;
                            }
                            param.setResult(null);
                            XposedBridge.log(TAG + "Suppressed MiniPlayer overlay: " + overlay.getClass().getName());
                            final Activity act = activePlayerActivityRef.get();
                            if (act != null && !act.isFinishing() && !act.isDestroyed() && !act.isInPictureInPictureMode()) {
                                act.runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        tryEnterNativePip(act);
                                    }
                                });
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookOverlayMiniPlayer error: " + t);
        }
    }

    private static boolean isMiniPlayerOverlayView(View root) {
        if (root == null) {
            return false;
        }
        String cls = root.getClass().getName().toLowerCase(Locale.ROOT);
        if (cls.contains("toast") || cls.contains("snackbar") || cls.contains("tooltip")) {
            return false;
        }
        if (cls.contains("miniplayer") || cls.contains("floatvideo") || cls.contains("mini_player")) {
            return true;
        }
        return containsVideoOrMiniView(root, 0, new int[]{0});
    }

    private static boolean containsVideoOrMiniView(View view, int depth, int[] visited) {
        if (view == null || depth > 5 || visited[0] > 48) {
            return false;
        }
        visited[0]++;
        if (view instanceof SurfaceView || view instanceof TextureView) {
            return true;
        }
        String cn = view.getClass().getName().toLowerCase(Locale.ROOT);
        if (cn.contains("miniplayer") || cn.contains("ijkvideo") || cn.contains("playerview")) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsVideoOrMiniView(vg.getChildAt(i), depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void exitBridgePipState(Activity act, boolean pauseIfPlaying, boolean resyncAutoPip) {
        MAIN_HANDLER.removeCallbacks(POST_PIP_RESUME_CHECK);
        inBridgePip = false;
        wasPlayingBeforePip = false;
        userPausedInPip = false;
        playbackCompletedInPip = false;
        lastBackgroundTransitionMs = 0L;
        restoreEntryChrome();
        restorePlayerContainerFromPip();
        applyChronosPipConfig(false);
        synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
            VIEWS_VISIBLE_BEFORE_PIP.clear();
        }
        synchronized (ignoredKeepVisible) {
            ignoredKeepVisible.clear();
        }
        userDanmakuVisibleBeforePip = true;
        deactivateMediaSession();
        if (pauseIfPlaying && isIjkPlaying()) {
            ijkPause();
        }
        if (resyncAutoPip && act != null) {
            syncAutoPipParamsDeferred(isPlaybackActive(act));
        }
    }

    private static boolean isIntraAppIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_HOME)) {
            return false;
        }
        ComponentName cn = intent.getComponent();
        if (cn != null) {
            return targetPkg.equals(cn.getPackageName());
        }
        if (intent.getPackage() != null) {
            return targetPkg.equals(intent.getPackage());
        }
        if (intent.getData() != null) {
            String scheme = intent.getData().getScheme();
            if (scheme != null && !scheme.isEmpty()) {
                String lower = scheme.toLowerCase(Locale.ROOT);
                return !"http".equals(lower)
                        && !"https".equals(lower)
                        && !"tel".equals(lower)
                        && !"mailto".equals(lower)
                        && !"sms".equals(lower)
                        && !"smsto".equals(lower)
                        && !"market".equals(lower)
                        && !"geo".equals(lower);
            }
        }
        return false;
    }

    private static boolean isIntraAppLaunchInFlight(Activity act) {
        if ((SystemClock.uptimeMillis() - lastIntraAppLaunchMs) >= 1500L) {
            return false;
        }
        Activity launching = intraAppLaunchingActRef.get();
        return act == null || launching == null || act == launching;
    }

    private static void markIntraAppLaunch(Object caller, Intent intent) {
        if (!bridgeEnabled() || inBridgePip || !isIntraAppIntent(intent)) {
            return;
        }
        Activity playerAct = (caller instanceof Activity && isPlayerActivity((Activity) caller))
                ? (Activity) caller
                : activePlayerActivityRef.get();
        if (playerAct == null || playerAct.isFinishing() || playerAct.isDestroyed()
                || playerAct.isInPictureInPictureMode()) {
            return;
        }
        lastIntraAppLaunchMs = SystemClock.uptimeMillis();
        intraAppLaunchingActRef = new WeakReference<>(playerAct);
        lastPipAttemptMs = 0L;
        wasPlayingBeforePip = false;
        lastBackgroundTransitionMs = 0L;
        syncAutoPipParams(playerAct, false);
    }

    private static boolean isGhostResumed(Activity act) {
        if (!bridgeEnabled() || !hasGhostResumed || act == null) {
            return false;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            Long ts = GHOST_RESUMED_ACTIVITIES.get(act);
            if (ts == null) {
                return false;
            }
            if ((SystemClock.uptimeMillis() - ts) < 5000L) {
                return true;
            }
            GHOST_RESUMED_ACTIVITIES.remove(act);
            hasGhostResumed = !GHOST_RESUMED_ACTIVITIES.isEmpty();
            return false;
        }
    }

    private static void markGhostResumed(Activity act) {
        if (act == null) {
            return;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            GHOST_RESUMED_ACTIVITIES.put(act, SystemClock.uptimeMillis());
            hasGhostResumed = true;
        }
    }

    private static void clearGhostResumed(Activity act) {
        if (!hasGhostResumed || act == null) {
            return;
        }
        synchronized (GHOST_RESUMED_ACTIVITIES) {
            GHOST_RESUMED_ACTIVITIES.remove(act);
            hasGhostResumed = !GHOST_RESUMED_ACTIVITIES.isEmpty();
        }
    }

    private static boolean isGhostBackgroundResume(Activity act) {
        if (act == null || act.isInPictureInPictureMode()) {
            return false;
        }
        PipConfig cfg = config;
        if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
            return false;
        }
        Activity pipAct = activePlayerActivityRef.get();
        if (pipAct == null || pipAct == act || pipAct.isFinishing() || pipAct.isDestroyed()
                || !isScreenInteractive(pipAct)) {
            return false;
        }
        if (isIntraAppLaunchInFlight(pipAct)) {
            return false;
        }
        return isPipActiveOrEntering(pipAct);
    }

    private static void tryAutoExpandActivePip(Activity resumedAct) {
        if (resumedAct == null || !inBridgePip
                || (SystemClock.uptimeMillis() - lastPipEnteredUptimeMs) <= 1500L) {
            return;
        }
        PipConfig cfg = config;
        if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
            return;
        }
        Activity pipAct = activePlayerActivityRef.get();
        if (pipAct != null && pipAct != resumedAct && !pipAct.isFinishing()
                && !pipAct.isDestroyed() && pipAct.isInPictureInPictureMode()
                && (SystemClock.uptimeMillis() - lastAutoExpandMs) > 1200L) {
            lastAutoExpandMs = SystemClock.uptimeMillis();
            try {
                ActivityManager am = (ActivityManager) resumedAct.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    am.moveTaskToFront(pipAct.getTaskId(), 0);
                    XposedBridge.log(TAG + "Expanded active PiP player back into app seamlessly");
                }
            } catch (Throwable ignored) {}
        }
    }

    private static WeakReference<View> entryChrome = new WeakReference<>(null);
    private static float entryChromeAlpha;

    private static final Runnable RESTORE_CANCELED_ENTRY = () -> {
        if (!inBridgePip) restoreEntryChrome();
    };

    private static void restoreEntryChrome() {
        MAIN_HANDLER.removeCallbacks(RESTORE_CANCELED_ENTRY);
        releaseVideoBuffer();
        View chrome = entryChrome.get();
        if (chrome != null) chrome.setAlpha(entryChromeAlpha);
        entryChrome.clear();
        restoreStorySheet();

    }

    // Keep decoder and display in one coordinate system while WindowManager resizes the task.
    // Subtitle and danmaku layout still use the visible PiP bounds.
    private static final View.OnAttachStateChangeListener HELD_VIDEO_ATTACHMENT = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            if (entryVideo == view) releaseVideoBuffer();
        }
    };
    private static SurfaceView entryVideo;
    private static WeakReference<Activity> hintOwner = new WeakReference<>(null);
    private static final Rect videoHint = new Rect();
    private static ValueAnimator entryReframe;
    private static final Matrix apertureTransform = new Matrix();
    private static boolean apertureApplied;
    private static int apertureWidth, apertureHeight;
    private static final View.OnLayoutChangeListener APERTURE_LAYOUT =
            (v,l,t,r,b,ol,ot,or,ob) -> updateApertureTransform(v);

    private static void updateApertureTransform(View view) {
        if (view != entryVideo || entryRenderFrame == null || !inBridgePip
                || awaitingEntryResize() || entryRenderFrame.isEmpty()) return;
        if (apertureApplied && view.getWidth() == apertureWidth && view.getHeight() == apertureHeight) return;
        apertureWidth = view.getWidth();
        apertureHeight = view.getHeight();
        // Map the same decoder pixels into the new view. This transform is committed
        // with SurfaceView layout, even if the decoder has not produced its next frame.
        float sx = (float)entryBuffer.width()/entryRenderFrame.width();
        float sy = (float)entryBuffer.height()/entryRenderFrame.height();
        apertureTransform.setScale(sx, sy);
        apertureTransform.postTranslate(-((float)entryRenderFrame.left/entryRenderFrame.width()) * view.getWidth(),
                -((float)entryRenderFrame.top/entryRenderFrame.height()) * view.getHeight());
        view.setAnimationMatrix(apertureTransform);
        apertureApplied = true;
    }

    private static Rect sheetViewport;
    private static Rect originalRenderFrame;
    private static Rect entryRenderFrame;
    private static int sourceRootWidth, sourceRootHeight;

    private static boolean awaitingEntryResize() {
        if (entryRenderFrame == null || entryVideo == null) return false;
        View root = entryVideo.getRootView();
        return root.getWidth() == sourceRootWidth && root.getHeight() == sourceRootHeight;
    }
    private static final Rect entryBuffer = new Rect();
    private static Object entryRenderContext;
    private static final Set<Method> mappedViewports = new HashSet<>();

    private static void holdVideoBuffer(Activity act) {
        if (entryVideo != null || !PipConstants.BILI_PACKAGE.equals(targetPkg)
                || !config.globalEnabled || !config.fallbackNativePip || listening || !isPlayerActivity(act)) return;
        SurfaceView view = PipGlassSession.find(act.getWindow().getDecorView(), activeIjkSurfaceRef.get());
        if (view == null) return;
        try {
            if (Boolean.TRUE.equals(XposedHelpers.callMethod(view, "isFixedSize"))) return;
            Object context = getBiliRenderContext(view);
            if (context == null) return;
            guardBiliDecoderViewport(context);
            Rect buffer = view.getHolder().getSurfaceFrame();
            if (buffer.isEmpty()) return;
            entryBuffer.set(0, 0, buffer.width(), buffer.height());
            view.getHolder().setFixedSize(buffer.width(), buffer.height());
            entryVideo = view;
            view.addOnAttachStateChangeListener(HELD_VIDEO_ATTACHMENT);
            entryRenderContext = context;
            MAIN_HANDLER.removeCallbacks(RESTORE_CANCELED_ENTRY);
            MAIN_HANDLER.postDelayed(RESTORE_CANCELED_ENTRY, 1500);
            startEntryReframe(act, view, context);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
    }
    private static void startEntryReframe(Activity act, SurfaceView view, Object context) {
        if (hintOwner.get() != act || videoHint.isEmpty()
                || act.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT
                || inBridgePip) return;
        Rect current = (Rect) XposedHelpers.callMethod(context, "getDisplayViewPort");
        if (current == null || current.isEmpty() || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        int[] origin = new int[2];
        view.getLocationInWindow(origin);
        float sx = (float)entryBuffer.width() / view.getWidth(), sy = (float)entryBuffer.height() / view.getHeight();
        Rect end = new Rect(Math.round((videoHint.left-origin[0])*sx), Math.round((videoHint.top-origin[1])*sy),
                Math.round((videoHint.right-origin[0])*sx), Math.round((videoHint.bottom-origin[1])*sy));
        // With comments open, Bilibili already scales the entire player above its sheet.
        // The launch hint is in window coordinates; fit the decoder in buffer coordinates.

        if (end.isEmpty() || !entryBuffer.contains(end)) return;
        Rect start = new Rect(current);
        // Only reframe an intact video aperture. A partially scrolled detail page
        // can give the launcher a clipped hint with a different aspect ratio.
        if ((start.equals(end) && end.equals(entryBuffer)) || Math.abs((double)start.width()*end.height()
                / ((double)end.width()*start.height()) - 1.0) > .02) return;
        sourceRootWidth = view.getRootView().getWidth();
        sourceRootHeight = view.getRootView().getHeight();
        if (view.getAnimationMatrix() != null && !view.getAnimationMatrix().isIdentity()) return;
        view.addOnLayoutChangeListener(APERTURE_LAYOUT);
        originalRenderFrame = start;
        if (storySheet.get() != null) {
            // The player owns its reduced picture inside the original buffer.
            // Map that region once and leave its decoder viewport untouched.
            sheetViewport = new Rect(start);
            entryRenderFrame = new Rect(end);
            return;
        }
        entryRenderFrame = new Rect(start);
        if (start.equals(end)) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            entryRenderFrame = end;
            XposedHelpers.callMethod(context, "setDisplayViewPort", end);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        entryReframe = anim;
        anim.setDuration(230L);
        anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        RectEvaluator evaluator = new RectEvaluator(new Rect());
        anim.addUpdateListener(a -> {
            if (entryReframe != a || entryRenderContext != context || entryVideo != view) return;
            if (inBridgePip || act.isInPictureInPictureMode()) { a.cancel(); return; }
            entryRenderFrame = evaluator.evaluate((float)a.getAnimatedValue(), start, end);
            XposedHelpers.callMethod(context, "setDisplayViewPort", entryRenderFrame);
        });
        anim.start();
    }

    private static void releaseVideoBuffer() {
        if (entryReframe != null) { entryReframe.cancel(); entryReframe = null; }
        Object previous = entryRenderContext;
        Rect original = originalRenderFrame;
        originalRenderFrame = null;
        sheetViewport = null;
        entryRenderFrame = null;
        SurfaceView held = entryVideo;
        entryVideo = null;
        entryRenderContext = null;
        if (held != null) {
            held.removeOnLayoutChangeListener(APERTURE_LAYOUT);
            if (apertureApplied) held.setAnimationMatrix(null);
            apertureApplied = false;
            held.removeOnAttachStateChangeListener(HELD_VIDEO_ATTACHMENT);
            held.getHolder().setSizeFromLayout();
            if (!inBridgePip && original != null && previous != null && held.isAttachedToWindow())
                XposedHelpers.callMethod(previous, "setDisplayViewPort", original);
        }
    }

    static Object getBiliRenderContext(SurfaceView view) throws ReflectiveOperationException {
        for (Field field : view.getClass().getDeclaredFields()) {
            if (field.getType().getName().endsWith(".IMediaPlayRenderContext")) {
                field.setAccessible(true);
                return field.get(view);
            }
        }
        return null;
    }

    static void guardBiliDecoderViewport(Object context) throws ReflectiveOperationException {
        Method method = context.getClass().getMethod("setDisplayViewPort", Rect.class);
        if (mappedViewports.contains(method)) return;
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam args) {
                if (!inBridgePip) return;
                Surface current = activeIjkSurfaceRef.get();
                Rect decoderViewport = PipGlassSession.decoderViewport(args.thisObject, current);
                if (decoderViewport != null) {
                    args.args[0] = decoderViewport;
                } else if (args.thisObject == entryRenderContext && entryVideo != null
                        && current == entryVideo.getHolder().getSurface()) {
                    args.args[0] = new Rect(sheetViewport != null ? sheetViewport : entryRenderFrame != null ? entryRenderFrame : entryBuffer);
                }
            }
        });
        mappedViewports.add(method);
    }

    static void restoreNativeDecoderViewport(SurfaceView source, Object context) {
        if (inBridgePip && entryVideo != source && source.isAttachedToWindow()) {
            XposedHelpers.callMethod(context, "setDisplayViewPort",
                    new Rect(0, 0, source.getWidth(), source.getHeight()));
        }
    }

    static Rect visibleDecoderBuffer(SurfaceView source) {
        if (source == entryVideo && apertureApplied && entryRenderFrame != null) return new Rect(entryRenderFrame);
        return new Rect(source.getHolder().getSurfaceFrame());
    }

    static Rect sheetDecoderViewport(SurfaceView source) {
        return source == entryVideo && sheetViewport != null ? new Rect(sheetViewport) : null;
    }

    private static void prepareVideoEntry(Activity act) {
        android.app.Dialog sheet = storySheet.get();
        if (act != null) holdVideoBuffer(act);
        if (sheet != null && act == activePlayerActivityRef.get()
                && config.globalEnabled && config.fallbackNativePip && !listening && sheet.isShowing()) {
            concealStorySheet(sheet);
        }
        if (!PipConstants.isBiliFamilyPackage(targetPkg) || !config.globalEnabled || !config.fallbackNativePip
                || act == null || !isPlayerActivity(act) || listening || entryChrome.get() != null) return;
        int rootId = act.getResources().getIdentifier("story_activity_root", "id", act.getPackageName());
        View story = rootId == 0 ? null : act.findViewById(rootId);
        if (story == null) return;
        int id = act.getResources().getIdentifier("video_controller", "id", act.getPackageName());
        View chrome = id == 0 ? null : story.findViewById(id);
        if (chrome == null || !chrome.isShown()) return;
        entryChromeAlpha = chrome.getAlpha();
        entryChrome = new WeakReference<>(chrome);
        chrome.setAlpha(0f);
        MAIN_HANDLER.postDelayed(RESTORE_CANCELED_ENTRY, 1500);
    }

    private static WeakReference<android.app.Dialog> storySheet = new WeakReference<>(null);

    private static WeakReference<android.view.Window> concealedSheet = new WeakReference<>(null);
    private static float savedSheetAlpha, savedSheetDim;
    private static final int SHEET_INPUT_FLAGS = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
    private static int savedSheetInputFlags;

    private static void concealStorySheet(android.app.Dialog sheet) {
        android.view.Window window = sheet.getWindow();
        if (window == null || concealedSheet.get() == window) return;
        WindowManager.LayoutParams lp = window.getAttributes();
        savedSheetInputFlags = lp.flags & SHEET_INPUT_FLAGS;
        lp.flags |= SHEET_INPUT_FLAGS;
        savedSheetAlpha = lp.alpha;
        savedSheetDim = lp.dimAmount;
        concealedSheet = new WeakReference<>(window);
        lp.alpha = lp.dimAmount = 0f;
        window.setAttributes(lp);
    }

    private static void restoreStorySheet() {
        android.view.Window window = concealedSheet.get();
        concealedSheet.clear();
        if (window == null || !window.getDecorView().isAttachedToWindow()) return;
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.flags = (lp.flags & ~SHEET_INPUT_FLAGS) | savedSheetInputFlags;
        lp.alpha = savedSheetAlpha;
        lp.dimAmount = savedSheetDim;
        window.setAttributes(lp);
    }

    private static void watchStorySheet(android.app.Dialog dialog) {
        Activity act = activePlayerActivityRef.get();
        if (!bridgeEnabled() || act == null || !isPlayerActivity(act)
                || dialog.getWindow() == null) return;
        View decor = dialog.getWindow().getDecorView();
        Context owner = dialog.getContext();
        while (owner instanceof ContextWrapper && owner != act) owner = ((ContextWrapper)owner).getBaseContext();
        if (owner != act && dialog.getOwnerActivity() != act) return;
        int id = act.getResources().getIdentifier("story_tab_drag_area", "id", act.getPackageName());
        decor.post(() -> {
            View header = id == 0 ? null : decor.findViewById(id);
            if (header == null || !dialog.isShowing() || storySheet.get() == dialog) return;
            storySheet = new WeakReference<>(dialog);
            ViewTreeObserver.OnGlobalLayoutListener layout = new ViewTreeObserver.OnGlobalLayoutListener() {
                int lastTop = -1;
                final int[] location = new int[2];
                @Override public void onGlobalLayout() {
                    if (inBridgePip || storySheet.get() != dialog || activePlayerActivityRef.get() != act) return;
                    header.getLocationOnScreen(location);
                    if (lastTop == location[1]) return;
                    lastTop = location[1];
                    syncAutoPipParams(act, isPlaybackActive(act));
                }
            };
            decor.getViewTreeObserver().addOnGlobalLayoutListener(layout);
            decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {}
                public void onViewDetachedFromWindow(View v) {
                    if (v.getViewTreeObserver().isAlive()) v.getViewTreeObserver().removeOnGlobalLayoutListener(layout);
                    v.removeOnAttachStateChangeListener(this);
                    if (storySheet.get() == dialog) {
                        storySheet.clear();
                        if (!inBridgePip && entryVideo == null && activePlayerActivityRef.get() == act) syncAutoPipParamsDeferred(isPlaybackActive(act));
                    }
                }
            });
            layout.onGlobalLayout();
        });
    }

    private static void hookPlayerActivityLifecycle() {
        if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            XposedBridge.hookAllMethods(android.app.Dialog.class, "show", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) { watchStorySheet((android.app.Dialog)p.thisObject); }
            });
        }
        if (Build.VERSION.SDK_INT >= 35) {
            XposedBridge.hookAllMethods(Activity.class, "onPictureInPictureUiStateChanged", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    android.app.PictureInPictureUiState state = (android.app.PictureInPictureUiState)p.args[0];
                    if (state.isTransitioningToPip()) {
                        prepareVideoEntry((Activity)p.thisObject);

                    }
                }
            });
        }
        XC_MethodHook startActivityHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args != null && param.args.length > 0 && param.args[0] instanceof Intent) {
                    markIntraAppLaunch(param.thisObject, (Intent) param.args[0]);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "startActivityForResult",
                    Intent.class, int.class, Bundle.class, startActivityHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(
                    ContextWrapper.class, "startActivity", Intent.class, startActivityHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(
                    ContextWrapper.class, "startActivity", Intent.class, Bundle.class, startActivityHook);
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onStart", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isPipActiveOrEntering(activePlayerActivityRef.get())
                            || !(param.thisObject instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (isGhostBackgroundResume(act)) {
                        markGhostResumed(act);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Activity act = (Activity) param.thisObject;
                    if (inBridgePip && activePlayerActivityRef.get() == act && act.isInPictureInPictureMode()) {
                        View content = act.findViewById(android.R.id.content);
                        if (content != null) content.post(() -> {
                            if (inBridgePip && activePlayerActivityRef.get() == act && act.isInPictureInPictureMode()) {
                                reassertPipIsolation(act);
                                syncPipAspectRatioWhileInPip(act);
                                syncGlassSession(act, true);
                            }
                        });
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onPause", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (isGhostResumed(act)) {
                        return;
                    }
                    if (!isPlayerActivity(act) && act != activePlayerActivityRef.get()) {
                        return;
                    }
                    if (isIntraAppLaunchInFlight(act)) {
                        wasPlayingBeforePip = false;
                        lastBackgroundTransitionMs = 0L;
                        return;
                    }
                    if (!act.isFinishing() && !act.isDestroyed()
                            && config.globalEnabled && config.fallbackNativePip
                            && isScreenInteractive(act)) {
                        boolean playingNow = hasPlayingVideo(act);
                        if (playingNow && !userPausedInPip) {
                            wasPlayingBeforePip = true;
                            lastBackgroundTransitionMs = SystemClock.uptimeMillis();
                            activePlayerActivityRef = new WeakReference<>(act);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isPipActiveOrEntering(activePlayerActivityRef.get())
                            || !(param.thisObject instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (isGhostBackgroundResume(act)) {
                        markGhostResumed(act);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (isGhostResumed(act) || isGhostBackgroundResume(act)) {
                        markGhostResumed(act);
                        tryAutoExpandActivePip(act);
                        return;
                    }
                    ensureConfigReceiver(act.getApplicationContext());
                    reloadConfig();
                    if (isPlayerActivity(act)) {
                        if (!bridgeEnabled()) {
                            activePlayerActivityRef = new WeakReference<>(act);
                            return;
                        }
                        watchListenMode(act);
                        if (!act.isInPictureInPictureMode()) {
                            Activity prevAct = activePlayerActivityRef.get();
                            if (prevAct != null && prevAct != act) {
                                if (!prevAct.isFinishing() && !prevAct.isDestroyed()
                                        && !prevAct.isInPictureInPictureMode()) {
                                    syncAutoPipParams(prevAct, false);
                                }
                                lastIjkVideoWidth = 0;
                                lastIjkVideoHeight = 0;
                                lastLoggedPipRatio = null;
                                if (inBridgePip) {
                                    exitBridgePipState(prevAct, false, false);
                                }
                            }
                            lastIntraAppLaunchMs = 0L;
                            intraAppLaunchingActRef = new WeakReference<>(null);
                            MAIN_HANDLER.removeCallbacks(POST_PIP_RESUME_CHECK);
                            wasPlayingBeforePip = false;
                            userPausedInPip = false;
                            lastBackgroundTransitionMs = 0L;
                        }
                        activePlayerActivityRef = new WeakReference<>(act);
                        if (inBridgePip && !act.isInPictureInPictureMode()) {
                            exitBridgePipState(act, false, false);
                        }
                        syncAutoPipParamsDeferred(isPlaybackActive(act));
                    } else {
                        tryAutoExpandActivePip(act);
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onWindowFocusChanged", boolean.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity) || param.args == null || param.args.length == 0
                            || !(param.args[0] instanceof Boolean)) {
                        return;
                    }
                    final Activity act = (Activity) param.thisObject;
                    boolean hasFocus = (Boolean) param.args[0];
                    if (inBridgePip && act == activePlayerActivityRef.get() && act.isInPictureInPictureMode()) {
                        invalidatePipLayoutCache();
                        reassertPipIsolation(act);
                        final View content = act.findViewById(android.R.id.content);
                        if (content != null) {
                            syncVideoViewViewportAndCenter(content, findLargestVideoView(content), false);
                            content.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (inBridgePip && activePlayerActivityRef.get() == act
                                            && act.isInPictureInPictureMode()) {
                                        reassertPipIsolation(act);
                                        syncVideoViewViewportAndCenter(
                                                content, findLargestVideoView(content), false);
                                    }
                                }
                            });
                        }
                        return;
                    }
                    if (hasFocus && entryVideo == null && !inBridgePip && !act.isInPictureInPictureMode()
                            && activePlayerActivityRef.get() == act) restoreEntryChrome();
                    if (bridgeEnabled() && hasFocus && !isGhostResumed(act) && isPlayerActivity(act) && !act.isInPictureInPictureMode()) {
                        watchListenMode(act);
                        updateListenMode();
                        activePlayerActivityRef = new WeakReference<>(act);
                        syncAutoPipParamsDeferred(isPlaybackActive(act));
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onUserLeaveHint", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (!isPlayerActivity(act)) {
                        return;
                    }
                    if (isIntraAppLaunchInFlight(act)) {
                        return;
                    }
                    activePlayerActivityRef = new WeakReference<>(act);
                    reloadConfig();
                    PipConfig cfg = config;
                    if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
                        return;
                    }
                    if (!act.isInPictureInPictureMode() && isPlaybackActive(act)) {
                        tryEnterNativePip(act);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "onUserLeaveHint hook error: " + t);
        }

        XC_MethodHook pipModeHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof Activity) || param.args == null || param.args.length == 0) {
                    return;
                }
                if (!(param.args[0] instanceof Boolean)) {
                    return;
                }
                final Activity act = (Activity) param.thisObject;
                if (!isPlayerActivity(act)) {
                    return;
                }
                boolean entered = (Boolean) param.args[0];
                reloadConfig();
                if ((entered && !bridgeEnabled()) || entered == inBridgePip) {
                    return;
                }
                if (entered) {
                    activePlayerActivityRef = new WeakReference<>(act);
                    lastPipEnteredUptimeMs = SystemClock.uptimeMillis();
                    queryUserDanmakuVisible(act);
                }
                inBridgePip = entered;
                if (entered) {
                    android.app.Dialog sheet = storySheet.get();
                    if (sheet != null && sheet.isShowing()) {
                        concealStorySheet(sheet);
                    }
                }
                syncGlassSession(act, entered);
                if (entered) {
                    loggedAutoPauseGuard = false;
                    loggedAudioFocusAbandonSuppress = false;
                    loggedChronosPauseSuppress = false;
                    loggedLifecyclePauseDefer = false;
                    loggedGhostResumeSuppress = false;
                    loggedManualMediaPause = false;
                    userPausedInPip = false;
                    playbackCompletedInPip = false;
                    boolean shouldKeepPlaying = wasPlayingBeforePip
                            || isPlaybackActive(act)
                            || (SystemClock.uptimeMillis() - lastPlayingUptimeMs) < 3000L;
                    wasPlayingBeforePip = shouldKeepPlaying;
                    isolatePlayerContainerForPip(act);
                    syncPipAspectRatioWhileInPip(act);
                    ensureMediaSession(act);
                    syncMediaSessionState();
                    if (!userDanmakuVisibleBeforePip) {
                        XposedBridge.log(TAG + "Danmaku was OFF before PiP; preserving hidden state");
                    }
                    applyChronosPipConfig(true);
                    AppPipHook.applyExternalVideoSurfaceVote(
                            activeIjkSurfaceRef.get(), getIjkFps(), true, "IjkMediaPlayer");
                    if (shouldKeepPlaying) {
                        if (!isIjkPlaying()) {
                            ijkStart();
                            sendChronosPlaybackSync(lastNonZeroPlaybackRate, getIjkPosition());
                        }
                        MAIN_HANDLER.removeCallbacks(POST_PIP_RESUME_CHECK);
                        MAIN_HANDLER.postDelayed(POST_PIP_RESUME_CHECK, 120L);
                        MAIN_HANDLER.postDelayed(POST_PIP_RESUME_CHECK, 380L);
                    }
                } else {
                    exitBridgePipState(act, false, true);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, pipModeHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, Configuration.class, pipModeHook);
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onStop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject == activePlayerActivityRef.get()) {
                        MAIN_HANDLER.removeCallbacks(POST_PIP_RESUME_CHECK);
                        if (inBridgePip) {
                            Activity act = (Activity) param.thisObject;
                            if (!act.isInPictureInPictureMode() || act.isFinishing()) {
                                exitBridgePipState(act, true, false);
                            }
                            // A pinned Activity stops on lock. Its player owns background audio.
                        } else if (!listening && wasPlayingBeforePip) {
                            wasPlayingBeforePip = false;
                            lastBackgroundTransitionMs = 0L;
                            if (isScreenInteractive((Activity) param.thisObject) && isIjkPlaying()) {
                                ijkPause();
                            }
                        }
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!hasGhostResumed || !(param.thisObject instanceof Activity)) {
                        return;
                    }
                    final Activity act = (Activity) param.thisObject;
                    if (isGhostResumed(act)) {
                        MAIN_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                clearGhostResumed(act);
                            }
                        });
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "onConfigurationChanged", Configuration.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (inBridgePip && param.thisObject instanceof Activity
                                    && param.thisObject == activePlayerActivityRef.get()) {
                                final Activity act = (Activity) param.thisObject;
                                invalidatePipLayoutCache();
                                reassertPipIsolation(act);
                                final View content = act.findViewById(android.R.id.content);
                                if (content != null) {
                                    View videoView = findLargestVideoView(content);
                                    syncVideoViewViewportAndCenter(content, videoView, false);
                                    content.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (inBridgePip && activePlayerActivityRef.get() == act) {
                                                reassertPipIsolation(act);
                                                syncVideoViewViewportAndCenter(
                                                        content, findLargestVideoView(content), false);
                                            }
                                        }
                                    });
                                }
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        if (param.thisObject == listenHost.get()) watchListenMode(null);
                        clearGhostResumed((Activity) param.thisObject);
                    }
                    if (param.thisObject == activePlayerActivityRef.get()) {
                        inBridgePip = false;
                        deactivateMediaSession();
                        detachPipContentLayoutListener();
                        invalidatePipLayoutCache();
                        cachedPipVideoViewRef = new WeakReference<>(null);
                        lastAppliedViewportW = 0;
                        lastAppliedViewportH = 0;
                        loggedViewportDiagInSession = false;
                        lastLoggedPipRatio = null;
                        SAVED_SIBLING_VIS.clear();
                        SAVED_LAYOUT_STATES.clear();
                        synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
                            VIEWS_VISIBLE_BEFORE_PIP.clear();
                        }
                        synchronized (ignoredKeepVisible) {
                            ignoredKeepVisible.clear();
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookJetpackLifecycleForPip(ClassLoader cl) {
        Class<?> regCls = XposedHelpers.findClassIfExists("androidx.lifecycle.LifecycleRegistry", cl);
        if (regCls != null) {
            try {
                XposedBridge.hookAllConstructors(regCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject != null && param.args != null
                                && param.args.length > 0 && param.args[0] != null) {
                            synchronized (LIFECYCLE_OWNERS) {
                                LIFECYCLE_OWNERS.put(param.thisObject, new WeakReference<>(param.args[0]));
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(regCls, "handleLifecycleEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                            return;
                        }
                        PipConfig cfg = config;
                        if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
                            return;
                        }
                        Activity playerAct = activePlayerActivityRef.get();
                        boolean pipWindow = isPipActiveOrEntering(playerAct);
                        if (!hasGhostResumed && !pipWindow) {
                            return;
                        }
                        String eventName = param.args[0].toString();
                        boolean isForward = "ON_START".equals(eventName) || "ON_RESUME".equals(eventName);
                        boolean isPause = "ON_PAUSE".equals(eventName);
                        boolean isStop = "ON_STOP".equals(eventName);
                        if (!isForward && !isPause && !isStop) {
                            return;
                        }
                        Object owner = resolveLifecycleOwner(param.thisObject);
                        Activity ownerAct = extractActivity(owner);
                        if (ownerAct != null) {
                            if (isForward && (isGhostResumed(ownerAct) || isGhostBackgroundResume(ownerAct))) {
                                markGhostResumed(ownerAct);
                                param.setResult(null);
                                if (!loggedGhostResumeSuppress) {
                                    loggedGhostResumeSuppress = true;
                                    XposedBridge.log(TAG + "Suppressed ghost background " + eventName
                                            + " during PiP transition");
                                }
                                return;
                            }
                            if ((isPause || isStop) && isGhostResumed(ownerAct)) {
                                param.setResult(null);
                                return;
                            }
                        }
                        if (!isPause || !pipWindow || userPausedInPip || playerAct == null
                                || playerAct.isFinishing() || playerAct.isDestroyed()
                                || !isScreenInteractive(playerAct)) {
                            return;
                        }
                        boolean ownedByPlayer = (ownerAct == playerAct)
                                || (owner != null
                                && owner.getClass().getSimpleName().contains("ProcessLifecycleOwner")
                                && (playerAct.isInPictureInPictureMode() || inBridgePip));
                        if (ownedByPlayer) {
                            param.setResult(null);
                            if (!loggedLifecyclePauseDefer) {
                                loggedLifecyclePauseDefer = true;
                                XposedBridge.log(TAG + "Deferred Jetpack Lifecycle ON_PAUSE while active in native PiP");
                            }
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hookJetpackLifecycleForPip error: " + t);
            }
        }
        hookFragmentControllerForPip(cl);
    }

    private static Activity extractActivity(Object obj) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof Activity) {
            return (Activity) obj;
        }
        if (obj instanceof ContextWrapper) {
            Context ctx = (Context) obj;
            int depth = 0;
            while (ctx instanceof ContextWrapper && depth++ < 8) {
                if (ctx instanceof Activity) {
                    return (Activity) ctx;
                }
                ctx = ((ContextWrapper) ctx).getBaseContext();
            }
            return null;
        }
        try {
            Activity act = extractActivity(XposedHelpers.callMethod(obj, "getActivity"));
            if (act != null) {
                return act;
            }
        } catch (Throwable ignored) {}
        try {
            Activity act = extractActivity(XposedHelpers.getObjectField(obj, "activity"));
            if (act != null) {
                return act;
            }
        } catch (Throwable ignored) {}
        try {
            return extractActivity(XposedHelpers.callMethod(obj, "getContext"));
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object resolveLifecycleOwner(Object reg) {
        if (reg == null) {
            return null;
        }
        Object owner = null;
        synchronized (LIFECYCLE_OWNERS) {
            WeakReference<Object> ref = LIFECYCLE_OWNERS.get(reg);
            if (ref != null) {
                owner = ref.get();
            }
        }
        if (owner == null) {
            try {
                for (Field f : reg.getClass().getDeclaredFields()) {
                    if (WeakReference.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object val = f.get(reg);
                        if (val instanceof WeakReference<?>) {
                            owner = ((WeakReference<?>) val).get();
                            if (owner != null) {
                                synchronized (LIFECYCLE_OWNERS) {
                                    LIFECYCLE_OWNERS.put(reg, new WeakReference<>(owner));
                                }
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return owner;
    }

    private static Activity resolveFragmentControllerActivity(Object fc) {
        if (fc == null) {
            return null;
        }
        synchronized (FRAGMENT_HOST_ACTIVITIES) {
            WeakReference<Activity> cached = FRAGMENT_HOST_ACTIVITIES.get(fc);
            if (cached != null) {
                Activity act = cached.get();
                if (act != null) {
                    return act;
                }
            }
        }
        try {
            Activity act = extractActivity(XposedHelpers.getObjectField(fc, "mHost"));
            if (act != null) {
                synchronized (FRAGMENT_HOST_ACTIVITIES) {
                    FRAGMENT_HOST_ACTIVITIES.put(fc, new WeakReference<>(act));
                }
                return act;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void hookFragmentControllerForPip(ClassLoader cl) {
        Class<?> fcCls = XposedHelpers.findClassIfExists("androidx.fragment.app.FragmentController", cl);
        if (fcCls == null) {
            return;
        }
        try {
            XC_MethodHook forwardGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!hasGhostResumed && !isPipActiveOrEntering(activePlayerActivityRef.get())) {
                        return;
                    }
                    Activity hostAct = resolveFragmentControllerActivity(param.thisObject);
                    if (hostAct != null && (isGhostResumed(hostAct) || isGhostBackgroundResume(hostAct))) {
                        markGhostResumed(hostAct);
                        param.setResult(null);
                    }
                }
            };
            XC_MethodHook backwardGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!hasGhostResumed) {
                        return;
                    }
                    Activity hostAct = resolveFragmentControllerActivity(param.thisObject);
                    if (hostAct != null && isGhostResumed(hostAct)) {
                        param.setResult(null);
                    }
                }
            };
            XposedBridge.hookAllMethods(fcCls, "dispatchStart", forwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchResume", forwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchPause", backwardGuard);
            XposedBridge.hookAllMethods(fcCls, "dispatchStop", backwardGuard);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookFragmentControllerForPip error: " + t);
        }
    }

    private static boolean isPlaybackActive(Activity act) {
        if (isIjkPlaying() || AppPipHook.hasRecentVideoCodecFrame(1500L)) {
            return true;
        }
        if (activeIjkRef.get() == null && act != null && act.getWindow() != null) {
            int flags = act.getWindow().getAttributes().flags;
            if ((flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0) {
                View content = act.findViewById(android.R.id.content);
                if (findLargestVideoView(content) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int[] queryVideoViewIntrinsicSize(View videoView) {
        if (videoView == null) {
            return null;
        }
        try {
            Object wObj = XposedHelpers.callMethod(videoView, "getVideoWidth");
            Object hObj = XposedHelpers.callMethod(videoView, "getVideoHeight");
            if (wObj instanceof Integer && hObj instanceof Integer) {
                int w = (Integer) wObj;
                int h = (Integer) hObj;
                if (w > 0 && h > 0) {
                    return new int[]{w, h};
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Rational buildAspectRational() {
        int vw = getIjkWidth();
        int vh = getIjkHeight();
        View cachedVideoView = null;
        if (vw <= 0 || vh <= 0) {
            Activity act = activePlayerActivityRef.get();
            if (act != null) {
                View content = act.findViewById(android.R.id.content);
                cachedVideoView = findLargestVideoView(content);
                int[] intrinsic = queryVideoViewIntrinsicSize(cachedVideoView);
                if (intrinsic != null) {
                    vw = intrinsic[0];
                    vh = intrinsic[1];
                }
            }
        }
        if (vw <= 0 || vh <= 0) {
            vw = lastIjkVideoWidth;
            vh = lastIjkVideoHeight;
        }
        if (vw <= 0 || vh <= 0) {
            vw = AppPipHook.getLastVideoWidth();
            vh = AppPipHook.getLastVideoHeight();
        }
        if (vw <= 0 || vh <= 0) {
            if (inBridgePip && lastLoggedPipRatio != null) return lastLoggedPipRatio;
            View vv = cachedVideoView;
            if (vv == null) {
                Activity act = activePlayerActivityRef.get();
                if (act != null) {
                    vv = findLargestVideoView(act.findViewById(android.R.id.content));
                }
            }
            if (vv != null && vv.getWidth() > 0 && vv.getHeight() > 0) {
                vw = vv.getWidth();
                vh = vv.getHeight();
            }
        }
        if (vw <= 0 || vh <= 0) {
            vw = 16;
            vh = 9;
        }
        float rawRatio = (float) vw / (float) vh;
        float minRatio = config.unlockAspectRatio ? 0.25f : 0.42f;
        float maxRatio = config.unlockAspectRatio ? 4.0f : 2.38f;
        if (rawRatio < minRatio) {
            return new Rational(Math.round(minRatio * 1000f), 1000);
        } else if (rawRatio > maxRatio) {
            return new Rational(Math.round(maxRatio * 1000f), 1000);
        }
        return new Rational(vw, vh);
    }

    private static void syncPipAspectRatioWhileInPip(Activity act) {
        if (!bridgeEnabled() || act == null || act.isFinishing()
                || act.isDestroyed() || !act.isInPictureInPictureMode()) {
            return;
        }
        try {
            Rational rational = buildAspectRational();
            if (aspectOwner.get() == act && rational.equals(submittedAspect)) return;
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(rational);
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setSeamlessResizeEnabled(true);
            }
            submitPipParams(act, builder.build());
            rememberSubmittedAspect(act, rational);
            invalidatePipLayoutCache();
            if (lastLoggedPipRatio == null || !lastLoggedPipRatio.equals(rational)) {
                lastLoggedPipRatio = rational;
                XposedBridge.log(TAG + "Updated PiP aspect ratio: " + rational);
            }
        } catch (Throwable ignored) {}
    }

    private static void rememberSubmittedAspect(Activity act, Rational ratio) {
        aspectOwner = new WeakReference<>(act);
        submittedAspect = ratio;
    }

    private static void submitPipParams(Activity act, PictureInPictureParams params) {
        submittingParams.set(true);
        try {
            act.setPictureInPictureParams(params);
        } finally {
            submittingParams.remove();
        }
    }

    private static void syncAutoPipParamsDeferred(final boolean playing) {
        if (!bridgeEnabled()) return;
        MAIN_HANDLER.removeCallbacks(DELAYED_AUTO_PIP_SYNC);
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                Activity act = activePlayerActivityRef.get();
                if (act != null) {
                    syncAutoPipParams(act, playing);
                }
            }
        });
        if (playing) {
            MAIN_HANDLER.postDelayed(DELAYED_AUTO_PIP_SYNC, 350L);
        }
    }

    private static void syncAutoPipParams(Activity act, boolean playing) {
        if (Build.VERSION.SDK_INT < 31 || act == null || act.isFinishing()
                || act.isDestroyed() || act.isInPictureInPictureMode()) {
            return;
        }
        if (!bridgeEnabled()) return;
        boolean autoEnter = playing && hasPlayingVideo(act);
        try {
            Rational rational = buildAspectRational();
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(rational)
                    .setAutoEnterEnabled(autoEnter)
                    .setSeamlessResizeEnabled(true);
            if (autoEnter) {
                setVisibleVideoHint(act, builder, rational);
            }
            submitPipParams(act, builder.build());
            if (autoEnter == Boolean.TRUE.equals(originalAutoEnter.get(act))) appliedAutoEnter.remove(act);
            else appliedAutoEnter.put(act, autoEnter);
            rememberSubmittedAspect(act, rational);
        } catch (Throwable t) {
            if (!loggedAutoPipError) {
                loggedAutoPipError = true;
                XposedBridge.log(TAG + "syncAutoPipParams error: " + t);
            }
        }
    }

    private static WeakReference<View> watchedVideoViewport = new WeakReference<>(null);
    private static final View.OnLayoutChangeListener VIDEO_VIEWPORT_LAYOUT =
            (view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (l == oldL && t == oldT && r == oldR && b == oldB) return;
                Activity act = activePlayerActivityRef.get();
                if (act != null && act.hasWindowFocus() && !inBridgePip && !act.isInPictureInPictureMode())
                    view.post(() -> {
                        if (view == watchedVideoViewport.get() && act == activePlayerActivityRef.get()
                                && act.hasWindowFocus() && !inBridgePip) syncAutoPipParams(act, isPlaybackActive(act));
                    });
            };

    private static void setVisibleVideoHint(Activity act, PictureInPictureParams.Builder builder, Rational aspect) {
        View video = findLargestVideoView(act.findViewById(android.R.id.content));
        // The detail page lays its decoder behind the scrolling sheet. The player
        // overlay follows the visible picture viewport, even for portrait footage.
        if (PipConstants.isBiliFamilyPackage(act.getPackageName())
                && act.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) {
            int id = act.getResources().getIdentifier("video_area_float_layer_container", "id", act.getPackageName());
            View viewport = id == 0 ? null : act.findViewById(id);
            if (viewport != null && viewport.isShown() && viewport.getWidth() > 0 && viewport.getHeight() > 0) {
                video = viewport;
            }
        }
        if (PipConstants.isBiliFamilyPackage(act.getPackageName())) {
            boolean landscape = act.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            View root = act.getWindow().getDecorView();
            if (landscape) {
                SurfaceView decoder = PipGlassSession.find(root, activeIjkSurfaceRef.get());
                if (decoder != null) video = decoder;
            }
            View previous = watchedVideoViewport.get();
            if (previous != video) {
                if (previous != null) previous.removeOnLayoutChangeListener(VIDEO_VIEWPORT_LAYOUT);
                if (video != null) video.addOnLayoutChangeListener(VIDEO_VIEWPORT_LAYOUT);
                watchedVideoViewport = new WeakReference<>(video);
            }
            if (landscape && root.getWidth() < root.getHeight()) return;
        }
        if (video == null || !video.isShown() || video.getWidth() <= 0 || video.getHeight() <= 0) return;
        Rect visible = new Rect();
        android.graphics.Point origin = new android.graphics.Point();
        if (!video.getGlobalVisibleRect(visible, origin)) return;
        // Fit the picture inside the whole video surface before clipping it to the activity.
        // A scrolled-off edge must not move the picture's center.
        Rect frame = computeAspectFitRect(video.getWidth(), video.getHeight(), aspect);
        frame.offset(origin.x, origin.y);
        android.app.Dialog sheet = storySheet.get();
        if (sheet != null && sheet.isShowing() && activePlayerActivityRef.get() == act) {
            View decor = sheet.getWindow().getDecorView();
            int id = act.getResources().getIdentifier("story_tab_drag_area", "id", act.getPackageName());
            View header = decor.findViewById(id);
            if (header != null && header.isShown()) {
                int[] root = new int[2], top = new int[2], bottom = new int[2];
                act.getWindow().getDecorView().getLocationOnScreen(root);
                decor.getLocationOnScreen(top);
                header.getLocationOnScreen(bottom);
                Rect available = new Rect(visible);
                if (available.intersect(visible.left, top[1]-root[1], visible.right, bottom[1]-root[1])) {
                    frame = computeAspectFitRect(available.width(), available.height(), aspect);
                    frame.offset(available.left, available.top);
                }
            }
        }
        if (frame.intersect(visible)) {
            builder.setSourceRectHint(frame);
            hintOwner = new WeakReference<>(act);
            videoHint.set(frame);
        }
    }

    private static void tryEnterNativePip(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed() || act.isInPictureInPictureMode()) {
            return;
        }
        if (isIntraAppLaunchInFlight(act) || !hasPlayingVideo(act)) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if ((now - lastPipAttemptMs) < 600L) {
            return;
        }
        lastPipAttemptMs = now;

        Rational rational = buildAspectRational();
        ensureMediaSession(act);
        syncMediaSessionState();
        queryUserDanmakuVisible(act);
        try {
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(rational);
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setSeamlessResizeEnabled(true);
            }
            setVisibleVideoHint(act, builder, rational);
            boolean ok = act.enterPictureInPictureMode(builder.build());
            if (ok) {
                rememberSubmittedAspect(act, rational);
            } else {
                lastPipAttemptMs = 0L;
                wasPlayingBeforePip = false;
                lastBackgroundTransitionMs = 0L;
            }
            XposedBridge.log(TAG + "enterPictureInPictureMode(" + act.getClass().getSimpleName()
                    + ") -> " + ok + " ratio=" + rational);
        } catch (Throwable t) {
            lastPipAttemptMs = 0L;
            wasPlayingBeforePip = false;
            lastBackgroundTransitionMs = 0L;
            XposedBridge.log(TAG + "enterPictureInPictureMode failed: " + t);
        }
    }

    private static void ensureMediaSession(Activity act) {
        if (mediaSession != null) {
            return;
        }
        try {
            Context appCtx = act.getApplicationContext();
            mediaSession = new MediaSession(appCtx, "ColorPiP_Bridge");
            mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    if (playbackCompletedInPip && isPlaybackNearEnd()) ijkSeekTo(0L);
                    ijkStart();
                }

                @Override
                public void onPause() {
                    ijkPause();
                }

                @Override
                public void onSeekTo(long pos) {
                    ijkSeekTo(pos);
                }
            }, MAIN_HANDLER);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureMediaSession error: " + t);
            mediaSession = null;
        }
    }

    private static void syncMediaSessionState() {
        syncMediaSessionStateWithPos(getIjkPosition());
    }

    private static PlaybackState correctStaleBiliPause(PlaybackState reported) {
        if (reported == null || reported.getState() != PlaybackState.STATE_PAUSED
                || !inBridgePip || !config.globalEnabled || !config.fallbackNativePip
                || userPausedInPip || Boolean.TRUE.equals(ALLOW_PIP_PAUSE.get())
                || playbackCompletedInPip || !isActCurrentlyInPip() || !isIjkPlaying()) {
            return reported;
        }
        return new PlaybackState.Builder(reported)
                .setState(PlaybackState.STATE_PLAYING, Math.max(0L, getIjkPosition()),
                        lastNonZeroPlaybackRate, SystemClock.elapsedRealtime())
                .build();
    }

    private static void syncMediaSessionStateWithPos(long posMs) {
        MediaSession appSession = activeAppMediaSessionRef.get();
        if (appMediaSessionActive && appSession != null) {
            if (PipConstants.BILI_PACKAGE.equals(targetPkg) && inBridgePip) {
                try {
                    PlaybackState old = appSession.getController().getPlaybackState();
                    PlaybackState current = correctStaleBiliPause(old);
                    if (current != old) {
                        appSession.setPlaybackState(current);
                        XposedBridge.log(TAG + "Corrected stale Bilibili pause state for active PiP");
                    }
                } catch (Throwable ignored) {}
            }
            deactivateMediaSession();
            return;
        }
        if (mediaSession == null) {
            return;
        }
        try {
            long dur = getIjkDuration();
            if (dur > 0L) {
                mediaSession.setMetadata(new MediaMetadata.Builder()
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                        .build());
            }
            boolean playing = isIjkPlaying();
            int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            long actions = PlaybackState.ACTION_PLAY
                    | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SEEK_TO;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, Math.max(0L, posMs), playing ? 1.0f : 0f, SystemClock.elapsedRealtime())
                    .build();
            mediaSession.setPlaybackState(ps);
            mediaSession.setActive(true);
        } catch (Throwable ignored) {}
    }

    private static void deactivateMediaSession() {
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
            } catch (Throwable ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Player Container Isolation (hides feed/comments/menus; keeps video/danmaku/subtitles)
    // -------------------------------------------------------------------------

    private static void isolatePlayerContainerForPip(final Activity act) {
        if (act == null) {
            return;
        }
        final View content = act.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runIsolatePlayerContainer(content, true);
            attachPipContentLayoutListener(act, content);
        }
        content.post(new Runnable() {
            @Override
            public void run() {
                if (!inBridgePip) {
                    return;
                }
                if (SAVED_LAYOUT_STATES.isEmpty() || SAVED_SIBLING_VIS.isEmpty()) {
                    runIsolatePlayerContainer(content, false);
                    attachPipContentLayoutListener(act, content);
                }
                syncVideoViewViewportAndCenter(content, findLargestVideoView(content), true);
            }
        });
        content.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!inBridgePip) {
                    return;
                }
                if (SAVED_SIBLING_VIS.isEmpty()) {
                    runIsolatePlayerContainer(content, false);
                    attachPipContentLayoutListener(act, content);
                }
                reassertPipIsolation(act);
                syncVideoViewViewportAndCenter(content, findLargestVideoView(content), true);
            }
        }, 160L);
    }

    private static List<View> buildAncestorChain(View videoView, View content) {
        List<View> chain = new ArrayList<>();
        View cur = videoView;
        while (cur != null && cur != content) {
            chain.add(cur);
            ViewParent vp = cur.getParent();
            if (!(vp instanceof View)) {
                break;
            }
            cur = (View) vp;
        }
        return chain;
    }

    private static void enforceHiddenSiblingsGone() {
        for (int i = 0; i < SAVED_SIBLING_VIS.size(); i++) {
            SavedVisibility sv = SAVED_SIBLING_VIS.get(i);
            if (sv.view != null && sv.view.getVisibility() != View.GONE) {
                sv.view.setVisibility(View.GONE);
            }
        }
    }

    private static void invalidatePipLayoutCache() {
        pipLayoutSettled = false;
        lastStableContentW = 0;
        lastStableContentH = 0;
        CACHED_PIP_ANCESTORS.clear();
    }

    private static void recordStablePipLayoutState(
            List<View> chain, int contentW, int contentH, View videoView) {
        CACHED_PIP_ANCESTORS.clear();
        for (int i = 1; i < chain.size(); i++) {
            CACHED_PIP_ANCESTORS.add(new WeakReference<>(chain.get(i)));
        }
        cachedPipVideoViewRef = new WeakReference<>(videoView);
        lastStableContentW = contentW;
        lastStableContentH = contentH;
        lastStableVideoW = videoView.getWidth();
        lastStableVideoH = videoView.getHeight();
        lastStableVideoL = videoView.getLeft();
        lastStableVideoT = videoView.getTop();
        lastStableVideoTransX = videoView.getTranslationX();
        lastStableVideoTransY = videoView.getTranslationY();
        pipLayoutSettled = true;
    }

    private static void attachPipContentLayoutListener(final Activity act, final View content) {
        detachPipContentLayoutListener();
        if (act == null || content == null) {
            return;
        }
        invalidatePipLayoutCache();
        View.OnLayoutChangeListener listener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (!inBridgePip || activePlayerActivityRef.get() != act) {
                    return;
                }
                if ((right - left) <= 0 || (bottom - top) <= 0) {
                    return;
                }
                if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                    invalidatePipLayoutCache();
                }
                reassertPipIsolation(act);
                syncVideoViewViewportAndCenter(v, findLargestVideoView(v), false);
            }
        };
        content.addOnLayoutChangeListener(listener);
        pipContentLayoutListener = listener;
        pipContentLayoutListenerViewRef = new WeakReference<>(content);

        ViewTreeObserver vto = content.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            ViewTreeObserver.OnPreDrawListener preDraw = new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (!inBridgePip || act == null || act.isFinishing() || act.isDestroyed()
                            || !act.isInPictureInPictureMode() || activePlayerActivityRef.get() != act) {
                        return true;
                    }
                    int contentW = content.getWidth();
                    int contentH = content.getHeight();
                    if (contentW <= 0 || contentH <= 0) {
                        return true;
                    }
                    if (awaitingEntryResize()) return true;
                    enforceHiddenSiblingsGone();

                    // Zero-allocation steady-state fast path for 60-120fps frames
                    if (pipLayoutSettled && contentW == lastStableContentW && contentH == lastStableContentH
                            && content.getPaddingTop() == 0 && content.getPaddingBottom() == 0) {
                        View cachedVv = cachedPipVideoViewRef.get();
                        boolean ancestorsIntact = !CACHED_PIP_ANCESTORS.isEmpty();
                        if (ancestorsIntact) {
                            for (int i = 0; i < CACHED_PIP_ANCESTORS.size(); i++) {
                                View anc = CACHED_PIP_ANCESTORS.get(i).get();
                                if (anc == null || !anc.isAttachedToWindow()
                                        || anc.getLeft() != 0 || anc.getTop() != 0
                                        || anc.getWidth() != contentW || anc.getHeight() != contentH
                                        || anc.getPaddingTop() != 0 || anc.getPaddingBottom() != 0
                                        || anc.getClipBounds() != null) {
                                    ancestorsIntact = false;
                                    break;
                                }
                            }
                        }
                        if (ancestorsIntact && cachedVv != null && cachedVv.isAttachedToWindow()
                                && cachedVv.getVisibility() == View.VISIBLE
                                && cachedVv.getWidth() == lastStableVideoW
                                && cachedVv.getHeight() == lastStableVideoH
                                && cachedVv.getLeft() == lastStableVideoL
                                && cachedVv.getTop() == lastStableVideoT
                                && Math.abs(cachedVv.getTranslationX() - lastStableVideoTransX) <= 0.5f
                                && Math.abs(cachedVv.getTranslationY() - lastStableVideoTransY) <= 0.5f
                                && cachedVv.getClipBounds() == null) {
                            return true;
                        }
                        pipLayoutSettled = false;
                    }

                    View videoView = findLargestVideoView(content);
                    if (videoView == null) {
                        return true;
                    }

                    List<View> chain = buildAncestorChain(videoView, content);
                    boolean mismatch = false;
                    for (int i = 1; i < chain.size(); i++) {
                        View anc = chain.get(i);
                        if (anc.getLeft() != 0 || anc.getTop() != 0
                                || anc.getWidth() != contentW || anc.getHeight() != contentH) {
                            mismatch = true;
                            break;
                        }
                    }
                    if (mismatch) {
                        pipLayoutSettled = false;
                        reassertPipIsolation(act);
                        if (preDrawRetryCount == 0) {
                            preDrawRetryCount = 1;
                            for (int i = 1; i < chain.size(); i++) {
                                chain.get(i).requestLayout();
                            }
                            content.requestLayout();
                            return false;
                        } else {
                            preDrawRetryCount = 0;
                            int mw = View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY);
                            int mh = View.MeasureSpec.makeMeasureSpec(contentH, View.MeasureSpec.EXACTLY);
                            for (int i = chain.size() - 1; i >= 1; i--) {
                                View anc = chain.get(i);
                                anc.measure(mw, mh);
                                anc.layout(0, 0, contentW, contentH);
                            }
                            lastAppliedViewportW = 0;
                            lastAppliedViewportH = 0;
                            syncVideoViewViewportAndCenter(content, videoView, true);
                            clampKeptOverlaysInsidePipBounds(content, videoView);
                            recordStablePipLayoutState(chain, contentW, contentH, videoView);
                            return true;
                        }
                    }
                    preDrawRetryCount = 0;
                    Rect fitTarget = computeAspectFitRect(contentW, contentH);
                    if (Math.abs(videoView.getWidth() - fitTarget.width()) > 4
                            || Math.abs(videoView.getHeight() - fitTarget.height()) > 4) {
                        fitVideoViewToTargetRect(videoView, fitTarget);
                    }
                    syncVideoViewViewportAndCenter(content, videoView, true);
                    clampKeptOverlaysInsidePipBounds(content, videoView);
                    recordStablePipLayoutState(chain, contentW, contentH, videoView);
                    return true;
                }
            };
            vto.addOnPreDrawListener(preDraw);
            pipPreDrawListener = preDraw;
            pipPreDrawViewRef = new WeakReference<>(content);
        }
    }

    private static void detachPipContentLayoutListener() {
        View prevView = pipContentLayoutListenerViewRef.get();
        View.OnLayoutChangeListener prevListener = pipContentLayoutListener;
        if (prevView != null && prevListener != null) {
            try {
                prevView.removeOnLayoutChangeListener(prevListener);
            } catch (Throwable ignored) {}
        }
        pipContentLayoutListenerViewRef = new WeakReference<>(null);
        pipContentLayoutListener = null;

        View prevPreDrawView = pipPreDrawViewRef.get();
        ViewTreeObserver.OnPreDrawListener prevPreDraw = pipPreDrawListener;
        if (prevPreDrawView != null && prevPreDraw != null) {
            try {
                ViewTreeObserver vto = prevPreDrawView.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnPreDrawListener(prevPreDraw);
                }
            } catch (Throwable ignored) {}
        }
        pipPreDrawViewRef = new WeakReference<>(null);
        pipPreDrawListener = null;
        preDrawRetryCount = 0;
    }

    private static Object getBehaviorReflective(Object lp) {
        if (lp == null) {
            return null;
        }
        try {
            Method m = lp.getClass().getMethod("getBehavior");
            return m.invoke(lp);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setBehaviorReflective(Object lp, Object behavior) {
        if (lp == null) {
            return;
        }
        try {
            for (Method m : lp.getClass().getMethods()) {
                if ("setBehavior".equals(m.getName()) && m.getParameterCount() == 1) {
                    m.invoke(lp, behavior);
                    return;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static SavedLayoutState getOrSnapshotLayoutState(View v) {
        for (int i = 0; i < SAVED_LAYOUT_STATES.size(); i++) {
            SavedLayoutState existing = SAVED_LAYOUT_STATES.get(i);
            if (existing.view == v) {
                return existing;
            }
        }
        SavedLayoutState st = new SavedLayoutState();
        st.view = v;
        st.origPadL = v.getPaddingLeft();
        st.origPadT = v.getPaddingTop();
        st.origPadR = v.getPaddingRight();
        st.origPadB = v.getPaddingBottom();
        st.origTransX = v.getTranslationX();
        st.origTransY = v.getTranslationY();
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) {
            st.hasLp = true;
            st.origWidth = lp.width;
            st.origHeight = lp.height;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                st.hasMargins = true;
                st.origLeftMargin = mlp.leftMargin;
                st.origTopMargin = mlp.topMargin;
                st.origRightMargin = mlp.rightMargin;
                st.origBottomMargin = mlp.bottomMargin;
            }
            if (lp instanceof FrameLayout.LayoutParams) {
                st.hasGravity = true;
                st.origGravity = ((FrameLayout.LayoutParams) lp).gravity;
            }
            Object beh = getBehaviorReflective(lp);
            if (beh != null) {
                st.hadBehavior = true;
                st.origBehavior = beh;
            }
            try {
                Field fTop = lp.getClass().getField("goneTopMargin");
                Field fBot = lp.getClass().getField("goneBottomMargin");
                st.origGoneTopMargin = fTop.getInt(lp);
                st.origGoneBottomMargin = fBot.getInt(lp);
                st.hadGoneMargins = true;
            } catch (Throwable ignored) {}
        }
        SAVED_LAYOUT_STATES.add(st);
        return st;
    }

    private static int dpToPx(View v, float dp) {
        if (v == null || v.getResources() == null) {
            return Math.round(dp * 3f);
        }
        return Math.round(dp * v.getResources().getDisplayMetrics().density);
    }

    private static void clampKeptOverlaysInsidePipBounds(View content, View videoView) {
        if (!inBridgePip || content == null || videoView == null) {
            return;
        }
        int contentW = content.getWidth();
        int contentH = content.getHeight();
        if (contentW <= 0 || contentH <= 0) {
            return;
        }
        int safeX = Math.min(dpToPx(content, 6), Math.max(2, contentW / 12));
        int safeTop = Math.min(dpToPx(content, 4), Math.max(2, contentH / 16));
        int safeBottom = Math.min(dpToPx(content, 10), Math.max(4, contentH / 10));
        int[] cLoc = new int[2];
        content.getLocationInWindow(cLoc);

        List<View> chain = buildAncestorChain(videoView, content);
        for (int i = 0; i < chain.size(); i++) {
            View node = chain.get(i);
            ViewParent vp = node.getParent();
            if (vp instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) vp;
                for (int c = 0; c < parent.getChildCount(); c++) {
                    View sib = parent.getChildAt(c);
                    if (sib == node || sib.getVisibility() != View.VISIBLE) {
                        continue;
                    }
                    if (shouldKeepSiblingInPip(sib, videoView)) {
                        clampOverlayNodeRecursive(
                                sib, 0, videoView, cLoc, contentW, contentH, safeX, safeTop, safeBottom);
                    }
                }
            }
        }
    }

    private static void clampOverlayNodeRecursive(
            View overlay, int depth, View videoView, int[] cLoc,
            int contentW, int contentH, int safeX, int safeTop, int safeBottom) {
        if (overlay == null || depth > 4 || overlay == videoView || overlay.getVisibility() != View.VISIBLE) {
            return;
        }
        if (PipConstants.BILI_PACKAGE.equals(targetPkg) && overlay instanceof TextView
                && isSubtitleRenderViewName(overlay) && lastAppliedViewportW > 0 && lastAppliedViewportH > 0) {
            TextView subtitle = (TextView) overlay;
            SubtitleStyle style = PIP_SUBTITLE_TEXT.computeIfAbsent(subtitle, key -> new SubtitleStyle());
            if (subtitle.getTextSize() != style.appliedSize) style.size = subtitle.getTextSize();
            if (style.appliedWidth < 0 || subtitle.getMaxWidth() != style.appliedWidth) {
                style.width = subtitle.getMaxWidth();
                style.ems = subtitle.getMaxEms();
            }
            float px = scaledOverlaySp(overlay, true) * overlay.getResources().getDisplayMetrics().density;
            int maxWidth = Math.max(1, lastAppliedViewportW - 2 * safeX);
            if (Math.abs(px - subtitle.getTextSize()) >= .35f) {
                subtitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
                style.appliedSize = subtitle.getTextSize();
            }
            if (subtitle.getMaxWidth() != maxWidth) subtitle.setMaxWidth(style.appliedWidth = maxWidth);
        }
        if (config.edgeGuard && isSubtitleRenderViewName(overlay)
                && overlay.getWidth() > 0 && overlay.getHeight() > 0) {
            int[] oLoc = new int[2];
            overlay.getLocationInWindow(oLoc);
            int ow = overlay.getWidth();
            int oh = overlay.getHeight();
            int relLeft = oLoc[0] - cLoc[0];
            int relTop = oLoc[1] - cLoc[1];
            int relRight = relLeft + ow;
            int relBottom = relTop + oh;
            if (oh <= contentH - safeTop - safeBottom) {
                float dy = 0f;
                if (relBottom > contentH - safeBottom) {
                    dy = (contentH - safeBottom) - relBottom;
                } else if (relTop < safeTop) {
                    dy = safeTop - relTop;
                }
                if (Math.abs(dy) > 1f) {
                    getOrSnapshotLayoutState(overlay);
                    overlay.setTranslationY(overlay.getTranslationY() + dy);
                }
            }
            if (ow <= contentW - safeX * 2) {
                float dx = 0f;
                if (relRight > contentW - safeX) {
                    dx = (contentW - safeX) - relRight;
                } else if (relLeft < safeX) {
                    dx = safeX - relLeft;
                }
                if (Math.abs(dx) > 1f) {
                    getOrSnapshotLayoutState(overlay);
                    overlay.setTranslationX(overlay.getTranslationX() + dx);
                }
            }
        }
        String fullCn = overlay.getClass().getName().toLowerCase(Locale.ROOT);
        String simpleCn = overlay.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        boolean isChronosOverlay = fullCn.contains("chronos")
                || fullCn.contains(".cron.")
                || simpleCn.contains("danmaku");
        if (isChronosOverlay && overlay instanceof SurfaceView && PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            keepChronosCanvas((SurfaceView) overlay, contentW, contentH);
        }
        if (isChronosOverlay
                && (overlay instanceof ViewGroup || overlay instanceof SurfaceView || overlay instanceof TextureView)
                && overlay.getWidth() > 0 && overlay.getHeight() > 0) {
            int[] oLoc = new int[2];
            overlay.getLocationInWindow(oLoc);
            int relLeft = oLoc[0] - cLoc[0];
            int relTop = oLoc[1] - cLoc[1];
            if (relLeft != 0 || relTop != 0
                    || overlay.getWidth() != contentW || overlay.getHeight() != contentH) {
                expandViewToMatchParent(overlay);
                int mw = View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY);
                int mh = View.MeasureSpec.makeMeasureSpec(contentH, View.MeasureSpec.EXACTLY);
                overlay.measure(mw, mh);
                overlay.layout(0, 0, contentW, contentH);
            }
        }
        if (overlay instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) overlay;
            for (int i = 0; i < vg.getChildCount(); i++) {
                clampOverlayNodeRecursive(
                        vg.getChildAt(i), depth + 1, videoView, cLoc,
                        contentW, contentH, safeX, safeTop, safeBottom);
            }
        }
    }

    private static void guardBiliSurfaceResize() {
        XposedHelpers.findAndHookMethod(SurfaceView.class, "updateSurface", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!inBridgePip || awaitingEntryResize()) return;
                SurfaceView view = (SurfaceView) param.thisObject;
                if (!view.isShown() || !view.getHolder().getSurface().isValid()
                        || !CHECKED_VIEWPORT_RENDER_CLASSES.contains(view.getClass())) return;
                if (view != entryVideo && view != cachedPipVideoViewRef.get()
                        && view.getHolder().getSurface() != activeIjkSurfaceRef.get()
                        && !PipGlassSession.ownsSource(view)) return;
                Activity act = activePlayerActivityRef.get();
                View content = act == null ? null : act.findViewById(android.R.id.content);
                if (content == null || content.getWidth() <= 0 || content.getHeight() <= 0) return;
                // Bilibili can lay out a short SurfaceView before fitting the video in
                // the same traversal. Keep the last committed surface until that fit.
                Rect target = computeAspectFitRect(content.getWidth(), content.getHeight());
                if (view.getWidth() != target.width() || view.getHeight() != target.height()) {
                    param.setResult(null);
                }
            }
        });
    }

    private static void guardVideoRenderViewportClass(Class<?> viewCls) {
        if (viewCls == null || !CHECKED_VIEWPORT_RENDER_CLASSES.add(viewCls)) {
            return;
        }
        Class<?> cur = viewCls;
        while (cur != null && cur != View.class && cur != Object.class) {
            try {
                cur.getDeclaredMethod("updateViewPort", Rect.class);
                if (GUARDED_VIEWPORT_RENDER_CLASSES.add(cur)) {
                    XposedHelpers.findAndHookMethod(cur, "updateViewPort", Rect.class, VIDEO_VIEWPORT_GUARD_HOOK);
                    XposedBridge.log(TAG + "Guarded PiP viewport on " + cur.getName());
                }
                return;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return;
            }
        }
    }

    private static Rect computeAspectFitRect(int contentW, int contentH) {
        return computeAspectFitRect(contentW, contentH, buildAspectRational());
    }

    private static Rect computeAspectFitRect(int contentW, int contentH, Rational r) {
        if (contentW <= 0 || contentH <= 0) {
            return new Rect(0, 0, Math.max(1, contentW), Math.max(1, contentH));
        }
        float videoRatio = (r != null && r.getDenominator() > 0 && r.getNumerator() > 0)
                ? r.floatValue() : ((float) contentW / (float) contentH);
        float contentRatio = (float) contentW / (float) contentH;
        if (Math.abs(contentRatio - videoRatio) <= 0.04f) {
            return new Rect(0, 0, contentW, contentH);
        }
        if (videoRatio > contentRatio) {
            int h = Math.max(1, Math.min(contentH, Math.round(contentW / videoRatio)));
            int top = (contentH - h) / 2;
            return new Rect(0, top, contentW, top + h);
        }
        int w = Math.max(1, Math.min(contentW, Math.round(contentH * videoRatio)));
        int left = (contentW - w) / 2;
        return new Rect(left, 0, left + w, contentH);
    }

    private static void fitVideoViewToTargetRect(View videoView, Rect target) {
        if (videoView == null || target == null || target.isEmpty()) {
            return;
        }
        int targetW = target.width();
        int targetH = target.height();
        ViewGroup.LayoutParams lp = videoView.getLayoutParams();
        boolean lpChanged = false;
        boolean marginsChanged = false;
        boolean gravityChanged = false;
        if (lp != null) {
            lpChanged = lp.width != targetW || lp.height != targetH;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                marginsChanged = mlp.leftMargin != 0 || mlp.topMargin != 0
                        || mlp.rightMargin != 0 || mlp.bottomMargin != 0;
            }
            if (lp instanceof FrameLayout.LayoutParams) {
                gravityChanged = ((FrameLayout.LayoutParams) lp).gravity != Gravity.CENTER;
            }
        }
        boolean padChanged = videoView.getPaddingLeft() != 0 || videoView.getPaddingTop() != 0
                || videoView.getPaddingRight() != 0 || videoView.getPaddingBottom() != 0;
        boolean transChanged = videoView.getTranslationX() != 0f || videoView.getTranslationY() != 0f;
        if (lpChanged || marginsChanged || gravityChanged || padChanged || transChanged) {
            getOrSnapshotLayoutState(videoView);
            if (lp != null) {
                lp.width = targetW;
                lp.height = targetH;
                if (lp instanceof ViewGroup.MarginLayoutParams && marginsChanged) {
                    ((ViewGroup.MarginLayoutParams) lp).setMargins(0, 0, 0, 0);
                }
                if (lp instanceof FrameLayout.LayoutParams && gravityChanged) {
                    ((FrameLayout.LayoutParams) lp).gravity = Gravity.CENTER;
                }
                videoView.setLayoutParams(lp);
            }
            if (padChanged) {
                videoView.setPadding(0, 0, 0, 0);
            }
            if (transChanged) {
                videoView.setTranslationX(0f);
                videoView.setTranslationY(0f);
            }
        }
        if (videoView.getClipBounds() != null) {
            videoView.setClipBounds(null);
        }
        if (videoView.getWidth() != targetW || videoView.getHeight() != targetH
                || videoView.getLeft() != target.left || videoView.getTop() != target.top) {
            int mw = View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY);
            int mh = View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY);
            videoView.measure(mw, mh);
            videoView.layout(target.left, target.top, target.right, target.bottom);
        }
    }

    private static void syncVideoViewViewportAndCenter(View content, View videoView, boolean logDiag) {
        if (!inBridgePip || awaitingEntryResize() || content == null || videoView == null) {
            return;
        }
        guardVideoRenderViewportClass(videoView.getClass());
        int contentW = content.getWidth();
        int contentH = content.getHeight();
        if (contentW <= 0 || contentH <= 0) {
            return;
        }
        Rect target = computeAspectFitRect(contentW, contentH);
        int targetW = target.width();
        int targetH = target.height();
        boolean firstViewport = lastAppliedViewportW <= 0 || lastAppliedViewportH <= 0;
        boolean sizeChanged = (lastAppliedViewportW != targetW || lastAppliedViewportH != targetH);
        boolean boundsDrift = false;
        try {
            Object bObj = XposedHelpers.callMethod(videoView, "getBounds");
            if (bObj instanceof Rect) {
                Rect b = (Rect) bObj;
                if (b.left < -2 || b.top < -2 || b.right > targetW + 2 || b.bottom > targetH + 2
                        || Math.abs(b.width() - targetW) > 4 || Math.abs(b.height() - targetH) > 4) {
                    boundsDrift = true;
                }
            }
        } catch (Throwable ignored) {}
        if (sizeChanged || boundsDrift) {
            lastAppliedViewportW = targetW;
            lastAppliedViewportH = targetH;
            try {
                videoView.getClass().getMethod("updateViewPort", Rect.class);
                XposedHelpers.callMethod(videoView, "updateViewPort", new Rect(0, 0, targetW, targetH));
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {}
            if (sizeChanged) {
                cachedPipVideoViewRef = new WeakReference<>(videoView);
                if (firstViewport || !PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                    syncChronosVideoSizeToPip();
                } else {
                    // WMShell already scales the complete PiP surface under the fingers.
                    // Apply Bilibili's native overlay layout once the new viewport settles.
                    MAIN_HANDLER.removeCallbacks(APPLY_CHRONOS_RESIZE);
                    MAIN_HANDLER.postDelayed(APPLY_CHRONOS_RESIZE, CHRONOS_RESIZE_SETTLE_MS);
                }
            }
        }
        fitVideoViewToTargetRect(videoView, target);
        if (entryRenderFrame != null && videoView == entryVideo) {
            updateApertureTransform(videoView);
            return;
        }
        int vw = videoView.getWidth();
        int vh = videoView.getHeight();
        if (vw > 0 && vh > 0) {
            int[] cLoc = new int[2];
            int[] vLoc = new int[2];
            content.getLocationInWindow(cLoc);
            videoView.getLocationInWindow(vLoc);
            int relLeft = vLoc[0] - cLoc[0];
            int relTop = vLoc[1] - cLoc[1];
            if (logDiag && !loggedViewportDiagInSession) {
                loggedViewportDiagInSession = true;
                XposedBridge.log(TAG + "PiP viewport: view=" + videoView.getClass().getSimpleName()
                        + " content=" + contentW + "x" + contentH
                        + " video=(" + relLeft + "," + relTop + "," + vw + "x" + vh + ")"
                        + " ratio=" + buildAspectRational());
            }
            int bottomGap = contentH - (relTop + vh);
            if (Math.abs(relTop - bottomGap) > 4) {
                float dy = ((contentH - vh) / 2f) - relTop;
                if (Math.abs(dy) > 1f) {
                    getOrSnapshotLayoutState(videoView);
                    videoView.setTranslationY(videoView.getTranslationY() + dy);
                }
            }
            int rightGap = contentW - (relLeft + vw);
            if (Math.abs(relLeft - rightGap) > 4) {
                float dx = ((contentW - vw) / 2f) - relLeft;
                if (Math.abs(dx) > 1f) {
                    getOrSnapshotLayoutState(videoView);
                    videoView.setTranslationX(videoView.getTranslationX() + dx);
                }
            }
        }
    }

    private static void hideSiblingGoneOnce(View sib) {
        if (sib == null) {
            return;
        }
        boolean recorded = false;
        for (int i = 0; i < SAVED_SIBLING_VIS.size(); i++) {
            if (SAVED_SIBLING_VIS.get(i).view == sib) {
                recorded = true;
                break;
            }
        }
        if (!recorded) {
            SavedVisibility sv = new SavedVisibility();
            sv.view = sib;
            sv.visibility = sib.getVisibility();
            SAVED_SIBLING_VIS.add(sv);
        }
        if (sib.getVisibility() != View.GONE) {
            sib.setVisibility(View.GONE);
        }
    }

    private static void normalizeKeptOverlayForPip(View overlay, int depth) {
        if (overlay == null || depth > 4) {
            return;
        }
        String cn = overlay.getClass().getName();
        if (cn.contains("SurfaceVideoRenderLayer")) {
            return;
        }
        String lower = cn.toLowerCase(Locale.ROOT);
        if ((overlay instanceof SurfaceView || overlay instanceof TextureView)
                && (lower.contains("chronos") || lower.contains(".cron.")
                        || overlay.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("danmaku"))) {
            expandViewToMatchParent(overlay);
        }
        if (overlay instanceof ViewGroup) {
            expandViewToMatchParent(overlay);
            ViewGroup vg = (ViewGroup) overlay;
            for (int i = 0; i < vg.getChildCount(); i++) {
                normalizeKeptOverlayForPip(vg.getChildAt(i), depth + 1);
            }
        }
    }

    private static int applyChainIsolationPass(List<View> chain, View videoView) {
        int keptOverlays = 0;
        for (int i = 0; i < chain.size(); i++) {
            View node = chain.get(i);
            ViewParent vp = node.getParent();
            if (vp instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) vp;
                for (int c = 0; c < parent.getChildCount(); c++) {
                    View sib = parent.getChildAt(c);
                    if (sib == node || sib.getVisibility() == View.GONE) {
                        continue;
                    }
                    if (shouldKeepSiblingInPip(sib, videoView)) {
                        keptOverlays++;
                        if (PipConstants.BILI_PACKAGE.equals(targetPkg)) pruneBiliOverlay(sib);
                        normalizeKeptOverlayForPip(sib, 0);
                    } else {
                        hideSiblingGoneOnce(sib);
                    }
                }
            }
            if (i == 0) {
                centerVideoViewWithoutDistorting(node);
            } else {
                expandViewToMatchParent(node);
            }
        }
        return keptOverlays;
    }

    private static void runIsolatePlayerContainer(View content, boolean logResult) {
        if (!inBridgePip || awaitingEntryResize() || !(content instanceof ViewGroup)) {
            return;
        }
        View videoView = findLargestVideoView(content);
        if (videoView == null) {
            return;
        }
        List<View> chain = buildAncestorChain(videoView, content);
        if (chain.isEmpty()) {
            return;
        }

        int keptOverlays = applyChainIsolationPass(chain, videoView);

        // Clear system-bar padding/margins above android.R.id.content
        clearContentInsetsPaddingForPip(content);
        if (logResult) {
            XposedBridge.log(TAG + "Isolated player container (chainDepth=" + chain.size()
                    + ", hiddenSiblings=" + SAVED_SIBLING_VIS.size()
                    + ", keptOverlays=" + keptOverlays + ", video="
                    + videoView.getClass().getSimpleName() + ")");
        }
    }

    private static void reassertPipIsolation(Activity act) {
        if (!inBridgePip || awaitingEntryResize() || act == null) {
            return;
        }
        View content = act.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) {
            return;
        }
        View videoView = findLargestVideoView(content);
        if (videoView == null) {
            return;
        }
        List<View> chain = buildAncestorChain(videoView, content);
        applyChainIsolationPass(chain, videoView);
        enforceHiddenSiblingsGone();
        clearContentInsetsPaddingForPip(content);
    }

    private static void clearContentInsetsPaddingForPip(View content) {
        if (content == null) {
            return;
        }
        View rootView = content.getRootView();
        View cur = content;
        for (int step = 0; step < 4 && cur != null && cur != rootView; step++) {
            String cn = cur.getClass().getName();
            if (cn.contains("DecorView")) {
                break;
            }
            expandViewToMatchParent(cur);
            ViewParent vp = cur.getParent();
            cur = (vp instanceof View) ? (View) vp : null;
        }
        if (rootView instanceof ViewGroup) {
            for (int id : new int[]{android.R.id.statusBarBackground, android.R.id.navigationBarBackground}) {
                View bar = rootView.findViewById(id);
                if (bar != null && bar.getVisibility() != View.GONE) {
                    hideSiblingGoneOnce(bar);
                }
            }
        }
    }

    private static void centerVideoViewWithoutDistorting(View v) {
        if (v == null) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        boolean padChanged = v.getPaddingLeft() != 0 || v.getPaddingTop() != 0
                || v.getPaddingRight() != 0 || v.getPaddingBottom() != 0;
        boolean marginsChanged = false;
        boolean gravityChanged = false;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            marginsChanged = mlp.leftMargin != 0 || mlp.topMargin != 0
                    || mlp.rightMargin != 0 || mlp.bottomMargin != 0;
        }
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            gravityChanged = flp.gravity != Gravity.CENTER;
        }
        if (!padChanged && !marginsChanged && !gravityChanged) {
            return;
        }
        getOrSnapshotLayoutState(v);
        if (lp instanceof ViewGroup.MarginLayoutParams && marginsChanged) {
            ((ViewGroup.MarginLayoutParams) lp).setMargins(0, 0, 0, 0);
        }
        if (lp instanceof FrameLayout.LayoutParams && gravityChanged) {
            ((FrameLayout.LayoutParams) lp).gravity = Gravity.CENTER;
        }
        if (lp != null && (marginsChanged || gravityChanged)) {
            v.setLayoutParams(lp);
        }
        if (padChanged) {
            v.setPadding(0, 0, 0, 0);
        }
        if (v.getClipBounds() != null) {
            v.setClipBounds(null);
        }
    }

    private static boolean shouldKeepSiblingInPip(View sib, View videoView) {
        if (sib == null || sib.getVisibility() != View.VISIBLE) {
            return false;
        }
        if (PipConstants.BILI_PACKAGE.equals(targetPkg)) return hasBiliMediaOverlay(sib);
        if (containsInteractiveOrFeedChrome(sib, 0, new int[]{0})) {
            return false;
        }
        if (containsVideoOrRenderSurface(sib, 0, new int[]{0})) {
            return true;
        }
        if (containsDedicatedDanmakuOrSubtitleRenderView(sib, 0, new int[]{0})) {
            return true;
        }
        // Pure non-clickable leaf overlay matching the video viewport (e.g. Chronos GL/Canvas overlay rv0.x)
        if (!(sib instanceof ViewGroup)
                && !sib.isClickable()
                && !(sib instanceof ImageView)
                && !(sib instanceof TextView)
                && !(sib instanceof ProgressBar)
                && videoView != null && videoView.getWidth() > 0 && videoView.getHeight() > 0) {
            if (sib.getWidth() >= (int) (videoView.getWidth() * 0.60f)
                    && sib.getHeight() >= (int) (videoView.getHeight() * 0.60f)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBiliMediaOverlay(View node) {
        if (node.getVisibility() == View.GONE) return false;
        if (isBiliMediaOverlay(node)) return true;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasBiliMediaOverlay(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static boolean isBiliMediaOverlay(View node) {
        if (node instanceof ViewGroup || node instanceof ImageView || node instanceof ProgressBar) return false;
        String name = node.getClass().getName().toLowerCase(Locale.ROOT);
        if (node instanceof SurfaceView || node instanceof TextureView) {
            return (name.contains(".cron.") || name.contains("chronos") || isDanmakuRenderViewName(node)
                    || isSubtitleRenderViewName(node));
        }
        return isSubtitleRenderViewName(node) || isDanmakuRenderViewName(node)
                && !(node instanceof TextView);
    }

    private static void pruneBiliOverlay(View node) {
        if (!(node instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) node;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (hasBiliMediaOverlay(child)) pruneBiliOverlay(child);
            else if (child.getVisibility() != View.GONE) hideSiblingGoneOnce(child);
        }
    }

    private static boolean containsInteractiveOrFeedChrome(View v, int depth, int[] visited) {
        if (v == null || depth > 5 || visited[0] > 64 || v.getVisibility() == View.GONE) {
            return false;
        }
        visited[0]++;
        String cls = v.getClass().getName().toLowerCase(Locale.ROOT);
        if (cls.contains("appbarlayout")
                || cls.contains("toolbar")
                || cls.contains("recyclerview")
                || cls.contains("viewpager")
                || cls.contains("tablayout")
                || cls.contains("scrollview")
                || cls.contains("composeview")
                || cls.contains("controlcontainer")
                || v instanceof EditText
                || v instanceof SeekBar) {
            return true;
        }
        if (v.getVisibility() == View.VISIBLE && v.isClickable() && !(v instanceof ViewGroup)) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsInteractiveOrFeedChrome(vg.getChildAt(i), depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsVideoOrRenderSurface(View v, int depth, int[] visited) {
        if (v == null || depth > 5 || visited[0] > 48 || v.getVisibility() == View.GONE) {
            return false;
        }
        visited[0]++;
        if (v instanceof SurfaceView || v instanceof TextureView) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsVideoOrRenderSurface(vg.getChildAt(i), depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsDedicatedDanmakuOrSubtitleRenderView(View v, int depth, int[] visited) {
        if (v == null || depth > 5 || visited[0] > 48 || v.getVisibility() != View.VISIBLE) {
            return false;
        }
        visited[0]++;
        if (isDanmakuRenderViewName(v) || isSubtitleRenderViewName(v)) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsDedicatedDanmakuOrSubtitleRenderView(vg.getChildAt(i), depth + 1, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void expandViewToMatchParent(View v) {
        if (v == null) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        boolean padChanged = v.getPaddingLeft() != 0 || v.getPaddingTop() != 0
                || v.getPaddingRight() != 0 || v.getPaddingBottom() != 0;
        boolean lpChanged = false;
        boolean marginsChanged = false;
        boolean transChanged = v.getTranslationX() != 0f || v.getTranslationY() != 0f;
        boolean behChanged = false;
        boolean goneChanged = false;
        Field fTop = null;
        Field fBot = null;
        if (lp != null) {
            lpChanged = lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                marginsChanged = mlp.leftMargin != 0 || mlp.topMargin != 0
                        || mlp.rightMargin != 0 || mlp.bottomMargin != 0;
            }
            if (getBehaviorReflective(lp) != null) {
                behChanged = true;
            }
            try {
                fTop = lp.getClass().getField("goneTopMargin");
                fBot = lp.getClass().getField("goneBottomMargin");
                if (fTop.getInt(lp) != 0 || fBot.getInt(lp) != 0) {
                    goneChanged = true;
                }
            } catch (Throwable ignored) {}
        }
        if (!padChanged && !lpChanged && !marginsChanged && !transChanged && !behChanged && !goneChanged) {
            return;
        }
        getOrSnapshotLayoutState(v);
        if (transChanged) {
            v.setTranslationX(0f);
            v.setTranslationY(0f);
        }
        if (lp != null) {
            if (lp instanceof ViewGroup.MarginLayoutParams && marginsChanged) {
                ((ViewGroup.MarginLayoutParams) lp).setMargins(0, 0, 0, 0);
            }
            if (behChanged) {
                setBehaviorReflective(lp, null);
            }
            if (goneChanged && fTop != null && fBot != null) {
                try {
                    fTop.setInt(lp, 0);
                    fBot.setInt(lp, 0);
                } catch (Throwable ignored) {}
            }
            if (lpChanged || marginsChanged || behChanged || goneChanged) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                v.setLayoutParams(lp);
            }
        }
        if (padChanged) {
            v.setPadding(0, 0, 0, 0);
        }
        if (v.getClipBounds() != null) {
            v.setClipBounds(null);
        }
    }

    private static SurfaceView chronosCanvas;
    private static int canvasWidth, canvasHeight;

    private static void releaseChronosCanvas() {
        if (chronosCanvas != null) chronosCanvas.getHolder().setSizeFromLayout();
        chronosCanvas = null;
        canvasWidth = canvasHeight = 0;
    }

    private static void keepChronosCanvas(SurfaceView view, int width, int height) {
        if (chronosCanvas == view && Math.abs((double) canvasWidth * height / (canvasHeight * (double) width) - 1) < .02) return;
        releaseChronosCanvas();
        if (!view.isAttachedToWindow() || Boolean.TRUE.equals(XposedHelpers.callMethod(view, "isFixedSize"))) return;
        chronosCanvas = view;
        canvasWidth = width;
        canvasHeight = height;
        view.getHolder().setFixedSize(width, height);
        android.util.Log.i("ColorPiPCanvas", view.getClass().getName()+" "+width+"x"+height);
    }

    private static float chronosPixelScale() {
        return chronosCanvas == null || lastAppliedViewportW <= 0 ? 1f : (float) canvasWidth / lastAppliedViewportW;
    }

    private static void restorePlayerContainerFromPip() {
        releaseChronosCanvas();
        MAIN_HANDLER.removeCallbacks(APPLY_CHRONOS_RESIZE);
        deliveredChronosVideoSize = null;
        PIP_SUBTITLE_TEXT.forEach((text, style) -> {
            if (text.getTextSize() == style.appliedSize && style.size != style.appliedSize)
                text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, style.size);
            if (style.appliedWidth >= 0 && style.appliedWidth == text.getMaxWidth()) {
                if (style.ems >= 0) text.setMaxEms(style.ems);
                else text.setMaxWidth(style.width);
            }
        });
        PIP_SUBTITLE_TEXT.clear();
        detachPipContentLayoutListener();
        invalidatePipLayoutCache();
        cachedPipVideoViewRef = new WeakReference<>(null);
        lastAppliedViewportW = 0;
        lastAppliedViewportH = 0;
        loggedViewportDiagInSession = false;
        lastLoggedPipRatio = null;
        for (int i = SAVED_SIBLING_VIS.size() - 1; i >= 0; i--) {
            SavedVisibility sv = SAVED_SIBLING_VIS.get(i);
            if (sv.view != null && sv.view.getVisibility() == View.GONE) {
                try {
                    sv.view.setVisibility(sv.visibility);
                } catch (Throwable ignored) {}
            }
        }
        SAVED_SIBLING_VIS.clear();

        for (int i = SAVED_LAYOUT_STATES.size() - 1; i >= 0; i--) {
            SavedLayoutState st = SAVED_LAYOUT_STATES.get(i);
            if (st.view != null) {
                try {
                    ViewGroup.LayoutParams lp = st.view.getLayoutParams();
                    if (lp != null) {
                        if (st.hasLp) {
                            lp.width = st.origWidth;
                            lp.height = st.origHeight;
                        }
                        if (st.hasGravity && lp instanceof FrameLayout.LayoutParams) {
                            ((FrameLayout.LayoutParams) lp).gravity = st.origGravity;
                        }
                        if (st.hasMargins && lp instanceof ViewGroup.MarginLayoutParams) {
                            ((ViewGroup.MarginLayoutParams) lp).setMargins(
                                    st.origLeftMargin, st.origTopMargin,
                                    st.origRightMargin, st.origBottomMargin);
                        }
                        if (st.hadBehavior) {
                            setBehaviorReflective(lp, st.origBehavior);
                        }
                        if (st.hadGoneMargins) {
                            try {
                                lp.getClass().getField("goneTopMargin").setInt(lp, st.origGoneTopMargin);
                                lp.getClass().getField("goneBottomMargin").setInt(lp, st.origGoneBottomMargin);
                            } catch (Throwable ignored) {}
                        }
                        st.view.setLayoutParams(lp);
                    }
                    st.view.setTranslationX(st.origTransX);
                    st.view.setTranslationY(st.origTransY);
                    st.view.setPadding(st.origPadL, st.origPadT, st.origPadR, st.origPadB);
                } catch (Throwable ignored) {}
            }
        }
        SAVED_LAYOUT_STATES.clear();

        if (!inBridgePip) {
            Activity act = activePlayerActivityRef.get();
            if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                View content = act.findViewById(android.R.id.content);
                if (content != null) {
                    content.requestApplyInsets();
                    content.requestLayout();
                }
            }
        }
    }

    private static View findLargestVideoView(View root) {
        final View[] best = {null};
        final int[] bestTier = {0};
        final long[] bestArea = {0L};
        scanVideoViews(root, best, bestTier, bestArea);
        return best[0];
    }

    private static void scanVideoViews(View v, View[] best, int[] bestTier, long[] bestArea) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0.02f) {
            return;
        }
        if (v instanceof SurfaceView || v instanceof TextureView) {
            String fullCn = v.getClass().getName().toLowerCase(Locale.ROOT);
            String simpleCn = v.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            if (fullCn.contains("chronos") || fullCn.contains(".cron.") || simpleCn.contains("danmaku")
                    || simpleCn.contains("subtitle") || simpleCn.contains("svga") || simpleCn.contains("lottie")) {
                return;
            }
            int tier = (queryVideoViewIntrinsicSize(v) != null
                    || simpleCn.contains("videorender")
                    || simpleCn.contains("videoview")
                    || simpleCn.contains("ijkvideo")) ? 2 : 1;
            long area = (long) Math.max(1, v.getWidth()) * Math.max(1, v.getHeight());
            if (tier > bestTier[0] || (tier == bestTier[0] && area > bestArea[0])) {
                bestTier[0] = tier;
                bestArea[0] = area;
                best[0] = v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanVideoViews(vg.getChildAt(i), best, bestTier, bestArea);
            }
        }
    }

    private static void queryUserDanmakuVisible(Activity act) {
        synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
            VIEWS_VISIBLE_BEFORE_PIP.clear();
        }
        if (act == null) {
            userDanmakuVisibleBeforePip = chronosDanmakuEnabled;
            return;
        }
        View content = act.findViewById(android.R.id.content);
        boolean[] anyDanmakuNode = {false};
        snapshotVisibleDanmakuViews(content, 0, anyDanmakuNode);
        if (anyDanmakuNode[0]) {
            synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
                userDanmakuVisibleBeforePip = !VIEWS_VISIBLE_BEFORE_PIP.isEmpty() && chronosDanmakuEnabled;
            }
        } else {
            userDanmakuVisibleBeforePip = chronosDanmakuEnabled;
        }
    }

    private static boolean isDanmakuRenderViewName(View v) {
        if (v == null
                || v instanceof TextSwitcher
                || v instanceof EditText
                || v instanceof ImageView
                || v instanceof ProgressBar
                || v.isClickable()) {
            return false;
        }
        String fullLower = v.getClass().getName().toLowerCase(Locale.ROOT);
        String simpleLower = v.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (simpleLower.contains("recommend")
                || simpleLower.contains("input")
                || simpleLower.contains("switch")
                || simpleLower.contains("toggle")
                || simpleLower.contains("button")
                || simpleLower.contains("edit")
                || simpleLower.contains("setting")
                || simpleLower.contains("icon")
                || simpleLower.contains("bar")
                || simpleLower.contains("hint")
                || simpleLower.contains("tip")) {
            return false;
        }
        return simpleLower.contains("danmaku")
                || fullLower.contains("master.flame.danmaku")
                || fullLower.contains("chronos");
    }

    private static void snapshotVisibleDanmakuViews(View v, int depth, boolean[] anyDanmakuNode) {
        if (v == null || depth > 14) {
            return;
        }
        boolean isDanmakuView = isDanmakuRenderViewName(v);
        if (isDanmakuView) {
            anyDanmakuNode[0] = true;
            if (v.getVisibility() == View.VISIBLE && v.isShown()
                    && v.getWidth() > 0 && v.getHeight() > 0) {
                synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
                    VIEWS_VISIBLE_BEFORE_PIP.put(v, Boolean.TRUE);
                }
                guardConcreteDanmakuViewClass(v.getClass());
            }
        }
        if (v instanceof ViewGroup && v.getVisibility() != View.GONE) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                snapshotVisibleDanmakuViews(vg.getChildAt(i), depth + 1, anyDanmakuNode);
            }
        }
    }

    private static boolean isSubtitleRenderViewName(View v) {
        if (v == null || v instanceof EditText || v.isClickable()) {
            return false;
        }
        String lower = v.getClass().getName().toLowerCase(Locale.ROOT);
        if (lower.contains("button") || lower.contains("switch") || lower.contains("setting")) {
            return false;
        }
        return lower.contains("subtitle") || lower.contains("caption");
    }

    private static void guardConcreteDanmakuViewClass(Class<?> viewCls) {
        Class<?> cur = viewCls;
        while (cur != null && cur != View.class && cur != Object.class) {
            try {
                cur.getDeclaredMethod("setVisibility", int.class);
                if (GUARDED_DANMAKU_VIEW_CLASSES.add(cur)) {
                    XposedBridge.hookAllMethods(cur, "setVisibility", DANMAKU_VISIBILITY_GUARD_HOOK);
                }
                return;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return;
            }
        }
    }

    // -------------------------------------------------------------------------
    // D. Thin ChronosEngine JNI Adapter
    // -------------------------------------------------------------------------

    private static void hookChronosDanmaku(ClassLoader cl) {
        Class<?> chronosCls = XposedHelpers.findClassIfExists("com.bilibili.cron.ChronosEngine", cl);
        if (chronosCls == null) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(chronosCls, "nativeSendMessageAsync", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(SENDING_MODIFIED_CHRONOS.get())) {
                        return;
                    }
                    if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof byte[])) {
                        return;
                    }
                    long ptr = (param.args[0] instanceof Long) ? (Long) param.args[0] : 0L;
                    activeChronosRef = new WeakReference<>(param.thisObject);
                    activeChronosPtr = ptr;
                    byte[] modified = processChronosMessage((byte[]) param.args[1]);
                    if (modified != null) {
                        param.args[1] = modified;
                    }
                }
            });
            XposedBridge.hookAllMethods(chronosCls, "nativeSendMessageSync", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(SENDING_MODIFIED_CHRONOS.get())) {
                        return;
                    }
                    if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof byte[])) {
                        return;
                    }
                    long ptr = (param.args[0] instanceof Long) ? (Long) param.args[0] : 0L;
                    if (param.thisObject != null) {
                        activeChronosRef = new WeakReference<>(param.thisObject);
                    }
                    if (ptr != 0L) {
                        activeChronosPtr = ptr;
                    }
                    byte[] modified = processChronosMessage((byte[]) param.args[1]);
                    if (modified != null) {
                        param.args[1] = modified;
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked ChronosEngine JNI message pipeline");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookChronosDanmaku error: " + t);
        }
    }

    private static ChronosFrame parseChronosFrame(byte[] raw) {
        if (raw == null || raw.length < 2 || raw.length > 65536) {
            return null;
        }
        if (raw[0] == '{') {
            return new ChronosFrame(
                    false, (byte) 0, "", new String(raw, StandardCharsets.UTF_8), "", null);
        }
        if (raw.length >= 7 && (raw[0] == 0 || raw[0] == 1)) {
            int len = ((raw[1] & 0xff) << 24)
                    | ((raw[2] & 0xff) << 16)
                    | ((raw[3] & 0xff) << 8)
                    | (raw[4] & 0xff);
            if (len >= 2 && 5 + len <= raw.length) {
                String payload = new String(raw, 5, len, StandardCharsets.UTF_8);
                int js = payload.indexOf('{');
                int je = payload.lastIndexOf('}');
                if (js >= 0 && je > js) {
                    String prefix = payload.substring(0, js);
                    String json = payload.substring(js, je + 1);
                    String trailer = payload.substring(je + 1);
                    byte[] suffix = (5 + len < raw.length)
                            ? Arrays.copyOfRange(raw, 5 + len, raw.length)
                            : null;
                    return new ChronosFrame(true, raw[0], prefix, json, trailer, suffix);
                }
            }
        }
        if (!loggedChronosRawSample && raw.length >= 4) {
            loggedChronosRawSample = true;
            StringBuilder sb = new StringBuilder();
            int n = Math.min(24, raw.length);
            for (int i = 0; i < n; i++) {
                sb.append(String.format(Locale.ROOT, "%02X ", raw[i] & 0xff));
            }
            XposedBridge.log(TAG + "Unparsed Chronos frame sample (len=" + raw.length + "): " + sb);
        }
        return null;
    }

    private static byte[] encodeChronosFrame(ChronosFrame frame, String newJson) {
        if (newJson == null) {
            return null;
        }
        String combined = (frame != null)
                ? (frame.jsonPrefix + newJson + frame.jsonTrailer)
                : newJson;
        byte[] jb = combined.getBytes(StandardCharsets.UTF_8);
        if (frame == null || !frame.framed) {
            return jb;
        }
        int suffixLen = (frame.suffix != null) ? frame.suffix.length : 0;
        byte[] out = new byte[5 + jb.length + suffixLen];
        out[0] = frame.headerByte;
        out[1] = (byte) ((jb.length >>> 24) & 0xff);
        out[2] = (byte) ((jb.length >>> 16) & 0xff);
        out[3] = (byte) ((jb.length >>> 8) & 0xff);
        out[4] = (byte) (jb.length & 0xff);
        System.arraycopy(jb, 0, out, 5, jb.length);
        if (suffixLen > 0) {
            System.arraycopy(frame.suffix, 0, out, 5 + jb.length, suffixLen);
        }
        return out;
    }

    private static JSONObject findObjectWithAnyKey(JSONObject obj, String key1, String key2, int depth) {
        if (obj == null || depth > 2) {
            return null;
        }
        if (obj.has(key1) || (key2 != null && obj.has(key2))) {
            return obj;
        }
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object child = obj.opt(k);
            if (child instanceof JSONObject) {
                JSONObject hit = findObjectWithAnyKey((JSONObject) child, key1, key2, depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static byte[] processChronosMessage(byte[] raw) {
        ChronosFrame frame = parseChronosFrame(raw);
        if (frame == null) {
            return null;
        }
        String text = frame.json;
        if (PipConstants.BILI_PACKAGE.equals(targetPkg) && text.contains("OnOnlineInfoChanged")) {
            try {
                JSONObject event = new JSONObject(text);
                JSONObject args = event.optJSONObject("args");
                if ("OnOnlineInfoChanged".equals(event.optString("method")) && args != null) {
                    args.put("enabled", false);
                    ChronosOnlineInfo info = new ChronosOnlineInfo(
                            activeChronosRef.get(), activeChronosPtr, frame, event.toString());
                    onlineInfo = info;
                    return inBridgePip ? encodeChronosFrame(frame, info.hiddenPayload) : null;
                }
            } catch (org.json.JSONException ignored) {}
        }
        if (text.contains("\"playbackRate\"") || text.contains("\"playback_rate\"")) {
            try {
                JSONObject root = new JSONObject(text);
                JSONObject rateObj = findObjectWithAnyKey(root, "playbackRate", "playback_rate", 0);
                if (rateObj != null) {
                    lastChronosPlaybackFrame = frame;
                    String rateKey = rateObj.has("playbackRate") ? "playbackRate" : "playback_rate";
                    String timeKey = rateObj.has("currentTime") ? "currentTime"
                            : (rateObj.has("current_time") ? "current_time" : null);
                    double rate = rateObj.optDouble(rateKey, -1.0);
                    if (!loggedChronosPlaybackPayload) {
                        loggedChronosPlaybackPayload = true;
                        String preview = text.length() > 220 ? text.substring(0, 220) + "..." : text;
                        XposedBridge.log(TAG + "Observed Chronos playback message: " + preview);
                    }
                    if (rate > 0.01) {
                        lastNonZeroPlaybackRate = (float) rate;
                    } else if (rate >= 0.0 && rate <= 0.001
                            && shouldSuppressAutoPause() && !userPausedInPip) {
                        rateObj.put(rateKey, (double) lastNonZeroPlaybackRate);
                        long pos = getIjkPosition();
                        if (pos > 0L && timeKey != null) {
                            rateObj.put(timeKey, pos);
                        }
                        if (rateObj.has("timestamp")) {
                            rateObj.put("timestamp", System.currentTimeMillis());
                        }
                        if (!loggedChronosPauseSuppress) {
                            loggedChronosPauseSuppress = true;
                            XposedBridge.log(TAG + "Prevented Chronos danmaku freeze (playbackRate 0 -> "
                                    + lastNonZeroPlaybackRate + ")");
                        }
                        return encodeChronosFrame(frame, root.toString());
                    }
                }
            } catch (Throwable ignored) {}
            return null;
        }

        if (text.contains("\"switchState\"") || text.contains("\"switch_state\"")
                || text.contains("DanmakuVisible")) {
            if (text.contains("\"enabled\":false") || text.contains("\"enable\":false")
                    || text.contains("\"visible\":false")) {
                chronosDanmakuEnabled = false;
            } else if (text.contains("\"enabled\":true") || text.contains("\"enable\":true")
                    || text.contains("\"visible\":true")) {
                chronosDanmakuEnabled = true;
            }
            return null;
        }

        boolean isVideoSizeMsg = text.contains("OnVideoSizeChanged");
        boolean hasSafeAreaKeys = text.contains("\"safeArea\"")
                || text.contains("\"safe_area\"")
                || text.contains("\"panelHeight\"")
                || text.contains("\"panel_height\"")
                || text.contains("ComponentsHeight");
        boolean hasFullScreenKeys = text.contains("\"fullScreen\"")
                || text.contains("\"fullscreen\"")
                || text.contains("PlayerFullScreen");
        boolean hasLayoutKeys = hasSafeAreaKeys || hasFullScreenKeys;

        boolean hasDanmakuConfigKeys = !isVideoSizeMsg
                && (text.contains("\"scale\"")
                || text.contains("\"screenOccupancy\"")
                || text.contains("\"screen_occupancy\""));
        boolean hasSubtitleKeys = text.contains("\"subtitleConfig\"")
                || text.contains("\"subtitle_config\"")
                || text.contains("\"bottom_margin\"")
                || text.contains("\"bottomMargin\"")
                || text.contains("\"fixed_bottom_margin\"")
                || text.contains("\"fixedBottomMargin\"");

        if (!isVideoSizeMsg && !hasLayoutKeys && !hasDanmakuConfigKeys && !hasSubtitleKeys) {
            return null;
        }

        if (hasDanmakuConfigKeys) {
            if (text.contains("\"enabled\":false") || text.contains("\"enable\":false")
                    || text.contains("\"visible\":false")) {
                chronosDanmakuEnabled = false;
            } else if (text.contains("\"enabled\":true") || text.contains("\"enable\":true")
                    || text.contains("\"visible\":true")) {
                chronosDanmakuEnabled = true;
            }
            if (!loggedChronosPayload) {
                loggedChronosPayload = true;
                String preview = text.length() > 220 ? text.substring(0, 220) + "..." : text;
                XposedBridge.log(TAG + "Observed Chronos config message: " + preview);
            }
        }
        if (hasSubtitleKeys && !loggedChronosSubtitlePayload) {
            loggedChronosSubtitlePayload = true;
            String preview = text.length() > 220 ? text.substring(0, 220) + "..." : text;
            XposedBridge.log(TAG + "Observed Chronos subtitle message: " + preview);
        }
        if (isVideoSizeMsg && !loggedChronosVideoSizePayload) {
            loggedChronosVideoSizePayload = true;
            String preview = text.length() > 220 ? text.substring(0, 220) + "..." : text;
            XposedBridge.log(TAG + "Observed Chronos video size message: " + preview);
        }

        if (!inBridgePip) {
            // Snapshot pre-PiP frames only when outside PiP so exit restore never uses PiP-mutated payloads
            if (isVideoSizeMsg) {
                lastPrePipVideoSizeFrame = frame;
            }
            if (hasSafeAreaKeys) {
                lastPrePipSafeAreaFrame = frame;
            }
            if (hasFullScreenKeys) {
                lastPrePipFullScreenFrame = frame;
            }
            if (hasDanmakuConfigKeys) {
                lastOriginalConfigFrame = frame;
                double s = extractScaleFromJson(frame.json);
                if (s > 0.05 && s < 6.0) {
                    prePipDanmakuBaseScale = s;
                }
            }
            if (hasSubtitleKeys) {
                lastPrePipSubtitleConfigFrame = frame;
            }
            return null;
        }

        String working = text;
        boolean modified = false;
        if (isVideoSizeMsg) {
            String vsPatched = patchChronosVideoSizeJson(working);
            if (vsPatched != null) {
                working = vsPatched;
                modified = true;
            }
        }
        if (hasLayoutKeys) {
            String layoutPatched = patchChronosPortraitLayoutJson(working);
            if (layoutPatched != null) {
                working = layoutPatched;
                modified = true;
            }
        }
        boolean allowDanmaku = hasDanmakuConfigKeys && config.danmakuKeep && userDanmakuVisibleBeforePip;
        if (allowDanmaku || hasSubtitleKeys) {
            String cfgPatched = patchChronosConfigJson(working, true, allowDanmaku);
            if (cfgPatched != null) {
                working = allowDanmaku && PipConstants.BILI_PACKAGE.equals(targetPkg)
                        ? markChronosTrackMessage(cfgPatched, "colorpip_resize_config") : cfgPatched;
                modified = true;
            }
        }
        if (isVideoSizeMsg && PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            rememberChronosVideoSize(activeChronosRef.get(), activeChronosPtr, working);
        }
        return modified ? encodeChronosFrame(frame, working) : null;
    }

    private static void sendChronosPlaybackSync(float rate, long posMs) {
        Object engine = activeChronosRef.get();
        long ptr = activeChronosPtr;
        ChronosFrame base = lastChronosPlaybackFrame;
        if (engine == null || ptr == 0L || base == null) {
            return;
        }
        try {
            JSONObject root = new JSONObject(base.json);
            JSONObject rateObj = findObjectWithAnyKey(root, "playbackRate", "playback_rate", 0);
            if (rateObj == null) {
                return;
            }
            String rateKey = rateObj.has("playbackRate") ? "playbackRate" : "playback_rate";
            String timeKey = rateObj.has("currentTime") ? "currentTime"
                    : (rateObj.has("current_time") ? "current_time" : null);
            rateObj.put(rateKey, (double) rate);
            if (posMs > 0L && timeKey != null) {
                rateObj.put(timeKey, posMs);
            }
            if (rateObj.has("timestamp")) {
                rateObj.put("timestamp", System.currentTimeMillis());
            }
            byte[] encoded = encodeChronosFrame(base, root.toString());
            if (encoded == null) {
                return;
            }
            SENDING_MODIFIED_CHRONOS.set(Boolean.TRUE);
            try {
                XposedHelpers.callMethod(engine, "nativeSendMessageAsync", ptr, encoded, null);
            } finally {
                SENDING_MODIFIED_CHRONOS.remove();
            }
        } catch (Throwable ignored) {}
    }

    private static void sendChronosFramePayload(Object engine, long ptr, ChronosFrame base, String json) {
        if (engine == null || ptr == 0L || base == null || json == null) {
            return;
        }
        byte[] encoded = encodeChronosFrame(base, json);
        if (encoded == null) {
            return;
        }
        SENDING_MODIFIED_CHRONOS.set(Boolean.TRUE);
        try {
            XposedHelpers.callMethod(engine, "nativeSendMessageAsync", ptr, encoded, null);
        } catch (Throwable ignored) {
        } finally {
            SENDING_MODIFIED_CHRONOS.remove();
        }
    }

    private static void applyChronosPipConfig(boolean enteringPip) {
        Object engine = activeChronosRef.get();
        long ptr = activeChronosPtr;
        if (engine == null || ptr == 0L) {
            return;
        }
        ChronosOnlineInfo info = onlineInfo;
        if (info != null && info.engine.get() == engine && info.pointer == ptr) {
            sendChronosFramePayload(engine, ptr, info.frame, enteringPip ? info.hiddenPayload : info.frame.json);
        }
        ChronosFrame vsFrame = lastPrePipVideoSizeFrame;
        if (vsFrame != null && vsFrame.json != null) {
            String payload = enteringPip ? patchChronosVideoSizeJson(vsFrame.json) : vsFrame.json;
            if (payload != null) {
                sendChronosFramePayload(engine, ptr, vsFrame, payload);
                if (enteringPip && PipConstants.BILI_PACKAGE.equals(targetPkg)) rememberChronosVideoSize(engine, ptr, payload);
            }
        }
        ChronosFrame origFrame = lastOriginalConfigFrame;
        boolean applyDanmaku = config.danmakuKeep && (!enteringPip || userDanmakuVisibleBeforePip);
        if (origFrame != null && origFrame.json != null && applyDanmaku) {
            String payload = enteringPip ? patchChronosConfigJson(origFrame.json, true, true) : origFrame.json;
            if (payload != null) {
                if (enteringPip && PipConstants.BILI_PACKAGE.equals(targetPkg))
                    payload = markChronosTrackMessage(payload, "colorpip_resize_config");
                sendChronosFramePayload(engine, ptr, origFrame, payload);
                XposedBridge.log(TAG + (enteringPip
                        ? "Applied Chronos PiP danmaku/subtitle override (scale=" + config.danmakuScalePct
                        + "%, area=" + config.danmakuArea + ")"
                        : "Restored Chronos fullscreen config"));
            }
        }
        sendChronosSubtitlePixels(engine, ptr, enteringPip);
        ChronosFrame subFrame = lastPrePipSubtitleConfigFrame;
        if (subFrame != null && subFrame != origFrame && subFrame.json != null) {
            String payload = enteringPip
                    ? patchChronosConfigJson(subFrame.json, true, applyDanmaku)
                    : subFrame.json;
            if (payload != null) {
                if (enteringPip && applyDanmaku && PipConstants.BILI_PACKAGE.equals(targetPkg))
                    payload = markChronosTrackMessage(payload, "colorpip_resize_config");
                sendChronosFramePayload(engine, ptr, subFrame, payload);
                XposedBridge.log(TAG + (enteringPip
                        ? "Normalized Chronos PiP subtitle bottom margin"
                        : "Restored Chronos subtitle config"));
            }
        }
        ChronosFrame saFrame = lastPrePipSafeAreaFrame;
        if (saFrame != null && saFrame.json != null) {
            String payload = enteringPip ? patchChronosPortraitLayoutJson(saFrame.json) : saFrame.json;
            if (payload != null) {
                sendChronosFramePayload(engine, ptr, saFrame, payload);
            }
        }
        ChronosFrame fsFrame = lastPrePipFullScreenFrame;
        if (fsFrame != null && fsFrame != saFrame && fsFrame.json != null) {
            String payload = enteringPip ? patchChronosPortraitLayoutJson(fsFrame.json) : fsFrame.json;
            if (payload != null) {
                sendChronosFramePayload(engine, ptr, fsFrame, payload);
            }
        }

    }

    private static void sendChronosSubtitlePixels(Object engine, long ptr, boolean entering) {
        if (!PipConstants.BILI_PACKAGE.equals(targetPkg)) return;
        ChronosFrame layout = lastPrePipSubtitleConfigFrame;
        View video = cachedPipVideoViewRef.get();
        if (layout == null || (entering && (video == null || lastAppliedViewportW <= 0))) return;
        float pixels = 0f;
        if (entering) {
            float desired = scaledOverlaySp(video, true) * video.getResources().getDisplayMetrics().density;
            // The native renderer can wrap cues. Bound font size by horizontal space so a
            // cue that needs two lines at maximum size fits similarly at the normal minimum.
            pixels = Math.round(Math.min(desired, lastAppliedViewportW * .046f) * chronosPixelScale() * 4) / 4f;
        }
        if (pixels == lastSubtitlePixels && engine == lastSubtitleEngine.get() && ptr == lastSubtitlePtr) return;
        try {
            // Send only layout data. The native player's active language tracks remain untouched.
            JSONObject update = new JSONObject().put("method", "OnDanmakuConfigChanged")
                    .put("args", new JSONObject().put("subtitle_config",
                            new JSONObject().put("colorpip_subtitle_px", pixels)));
            sendChronosFramePayload(engine, ptr, layout, update.toString());
            lastSubtitlePixels = pixels;
            lastSubtitleEngine = new WeakReference<>(engine);
            lastSubtitlePtr = ptr;
            android.util.Log.d("ColorPiPCC", "Native subtitle viewport font=" + pixels + "px");
        } catch (org.json.JSONException ignored) {}
    }

    private static void rememberChronosVideoSize(Object engine, long ptr, String payload) {
        ChronosVideoSizeDelivery delivered = deliveredChronosVideoSize;
        if (engine != null && ptr != 0L && (delivered == null || !delivered.matches(engine, ptr, payload))) {
            deliveredChronosVideoSize = new ChronosVideoSizeDelivery(engine, ptr, payload);
        }
    }

    private static void syncChronosVideoSizeToPip() {
        if (!inBridgePip || cachedPipVideoViewRef.get() == null) {
            return;
        }
        Object engine = activeChronosRef.get();
        long ptr = activeChronosPtr;
        if (engine != null && ptr != 0L) sendChronosSubtitlePixels(engine, ptr, true);
        ChronosFrame vsFrame = lastPrePipVideoSizeFrame;
        if (engine == null || ptr == 0L || vsFrame == null || vsFrame.json == null) {
            return;
        }
        String payload = patchChronosVideoSizeJson(vsFrame.json);
        ChronosVideoSizeDelivery delivered = deliveredChronosVideoSize;
        if (payload != null && (delivered == null || !delivered.matches(engine, ptr, payload))) {
            sendChronosFramePayload(engine, ptr, vsFrame, payload);
            if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                rememberChronosVideoSize(engine, ptr, payload);
            }
        }
        ChronosFrame origFrame = lastOriginalConfigFrame;
        if (config.danmakuKeep && userDanmakuVisibleBeforePip
                && origFrame != null && origFrame.json != null) {
            String cfgPayload = patchChronosConfigJson(origFrame.json, true, true);
            if (cfgPayload != null) {
                if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                    cfgPayload = markChronosTrackMessage(cfgPayload, "colorpip_resize_config");
                }
                sendChronosFramePayload(engine, ptr, origFrame, cfgPayload);
            }
        }
    }

    private static String markChronosTrackMessage(String payload, String key) {
        try {
            JSONObject root = new JSONObject(payload);
            JSONObject args = root.optJSONObject("args");
            if (args != null) {
                args.put(key, true);
                return root.toString();
            }
        } catch (org.json.JSONException ignored) {}
        return payload;
    }

    private static String patchChronosVideoSizeJson(String jsonStr) {
        try {
            int contentW = 0;
            int contentH = 0;
            Activity act = activePlayerActivityRef.get();
            Context context = act;
            int screenW = context == null ? 0 : context.getResources().getDisplayMetrics().widthPixels;
            float density = context == null ? 0f : context.getResources().getDisplayMetrics().density;
            if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                View content = act.findViewById(android.R.id.content);
                if (content != null && content.getWidth() > 0 && content.getHeight() > 0) {
                    contentW = content.getWidth();
                    contentH = content.getHeight();
                }

            }
            JSONObject root = new JSONObject(jsonStr);
            if (chronosCanvas != null && inBridgePip) {
                contentW = canvasWidth;
                contentH = canvasHeight;
            }
            boolean changed = screenW > 0 && density > 0f && patchVideoSizeRecursive(root, 0, contentW, contentH, screenW, density);
            JSONObject args = root.optJSONObject("args");
            if (inBridgePip && PipConstants.BILI_PACKAGE.equals(targetPkg) && args != null) {
                args.put("colorpip_track_viewport", true);
                changed = true;
            }
            return changed ? root.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean patchVideoSizeRecursive(
            Object node, int depth, int contentW, int contentH, int screenW, float density) throws Exception {
        if (node == null || depth > 4) {
            return false;
        }
        boolean changed = false;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String arrKey : new String[]{"origin", "translation"}) {
                JSONArray arr = obj.optJSONArray(arrKey);
                if (arr != null && arr.length() >= 2) {
                    if (Math.abs(arr.optDouble(0, 0.0)) > 0.001 || Math.abs(arr.optDouble(1, 0.0)) > 0.001) {
                        arr.put(0, 0);
                        arr.put(1, 0);
                        changed = true;
                    }
                }
            }
            JSONArray sizeArr = obj.optJSONArray("size");
            if (sizeArr != null && sizeArr.length() >= 2 && contentW > 0 && contentH > 0) {
                double origW = sizeArr.optDouble(0, 0.0);
                double origH = sizeArr.optDouble(1, 0.0);
                boolean isDp = (origW <= 1.0 || origH <= 1.0) || (origW <= (screenW / density) * 1.15);
                double targetW = isDp ? (contentW / density) : contentW;
                double targetH = isDp ? (contentH / density) : contentH;
                if (Math.abs(origW - targetW) > 1.0 || Math.abs(origH - targetH) > 1.0) {
                    sizeArr.put(0, isDp ? Math.round(targetW * 10.0) / 10.0 : contentW);
                    sizeArr.put(1, isDp ? Math.round(targetH * 10.0) / 10.0 : contentH);
                    changed = true;
                }
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object child = obj.opt(k);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchVideoSizeRecursive(child, depth + 1, contentW, contentH, screenW, density)) {
                        changed = true;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object child = arr.opt(i);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchVideoSizeRecursive(child, depth + 1, contentW, contentH, screenW, density)) {
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private static double extractScaleFromJson(String jsonStr) {
        if (jsonStr == null) {
            return -1.0;
        }
        try {
            return findScaleRecursive(new JSONObject(jsonStr), 0);
        } catch (Throwable ignored) {
            return -1.0;
        }
    }

    private static double findScaleRecursive(Object node, int depth) {
        if (node == null || depth > 4) {
            return -1.0;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            if (obj.has("scale") && !obj.isNull("scale")) {
                double s = obj.optDouble("scale", -1.0);
                if (s > 0.05 && s < 6.0) {
                    return s;
                }
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                Object child = obj.opt(keys.next());
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    double s = findScaleRecursive(child, depth + 1);
                    if (s > 0.0) {
                        return s;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object child = arr.opt(i);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    double s = findScaleRecursive(child, depth + 1);
                    if (s > 0.0) {
                        return s;
                    }
                }
            }
        }
        return -1.0;
    }

    private static float scaledOverlaySp(View reference, boolean subtitle) {
        android.util.DisplayMetrics metrics = reference.getResources().getDisplayMetrics();
        int width = Math.max(1, lastAppliedViewportW);
        int height = Math.max(1, lastAppliedViewportH);
        return PipSizing.overlaySp(width, height, metrics.density,
                reference.getResources().getConfiguration().fontScale,
                subtitle ? config.subtitleScalePct : config.danmakuScalePct, subtitle);
    }

    private static double computePipDanmakuSizeFactor() {
        View video = cachedPipVideoViewRef.get();
        if (video == null || lastAppliedViewportH <= 0 || lastAppliedViewportW <= 0) return 1.0;
        return scaledOverlaySp(video, false) * chronosPixelScale() / (13.0 * config.danmakuScalePct / 150.0);
    }

    private static float pipDanmakuOccupancy() {
        float area = mapDanmakuOccupancy(config.danmakuArea);
        if (!PipConstants.BILI_PACKAGE.equals(targetPkg)) return area;
        View video = cachedPipVideoViewRef.get();
        if (video == null) return area;
        float density = video.getResources().getDisplayMetrics().density;
        float height = lastAppliedViewportH / density;
        if (height <= 0) return area;
        float line = Math.max(1f, scaledOverlaySp(video, false) * 1.4f);
        float room = Math.max(line * 1.25f, height * .34f);
        float reserved = scaledOverlaySp(video, true) * 3.1f;
        return Math.min(area, Math.min(room, Math.max(0f, height - reserved)) / height);
    }

    private static double getActivePipContentHeight() {
        Activity act = activePlayerActivityRef.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            View content = act.findViewById(android.R.id.content);
            if (content != null && content.getHeight() > 0) {
                return content.getHeight();
            }
        }
        return 720.0;
    }

    private static String patchChronosPortraitLayoutJson(String jsonStr) {
        try {
            JSONObject root = new JSONObject(jsonStr);
            boolean changed = patchPortraitLayoutRecursive(root, 0);
            return changed ? root.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean patchPortraitLayoutRecursive(Object node, int depth) throws Exception {
        if (node == null || depth > 4) {
            return false;
        }
        boolean changed = false;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String saKey : new String[]{"safeArea", "safe_area"}) {
                JSONObject sa = obj.optJSONObject(saKey);
                if (sa != null) {
                    if (config.edgeGuard) {
                        double top = sa.optDouble("top", 0.0);
                        if (!sa.has("top") || top > 6.0 || top < 4.0) {
                            sa.put("top", 6);
                            changed = true;
                        }
                        double bottom = sa.optDouble("bottom", 0.0);
                        if (!sa.has("bottom") || bottom > 16.0 || bottom < 12.0) {
                            sa.put("bottom", 16);
                            changed = true;
                        }
                    } else {
                        if (sa.has("top") && sa.optDouble("top", 0.0) > 0.0) {
                            sa.put("top", 0);
                            changed = true;
                        }
                        if (sa.has("bottom") && sa.optDouble("bottom", 0.0) > 0.0) {
                            sa.put("bottom", 0);
                            changed = true;
                        }
                    }
                }
            }
            for (String phKey : new String[]{"panelHeight", "panel_height"}) {
                if (obj.has(phKey) && !obj.isNull(phKey) && obj.optDouble(phKey, 0.0) > 0.0) {
                    obj.put(phKey, 0);
                    changed = true;
                }
            }
            // Bilibili clears live comments on fullscreen mode changes. PiP is a viewport resize.
            if (!PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                for (String fsKey : new String[]{"fullScreen", "fullscreen"}) {
                    if (obj.has(fsKey) && obj.opt(fsKey) instanceof Boolean && !((Boolean) obj.opt(fsKey))) {
                        obj.put(fsKey, true);
                        changed = true;
                    }
                }
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object child = obj.opt(k);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchPortraitLayoutRecursive(child, depth + 1)) {
                        changed = true;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object child = arr.opt(i);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchPortraitLayoutRecursive(child, depth + 1)) {
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private static String patchChronosConfigJson(String jsonStr, boolean forPip, boolean allowDanmaku) {
        try {
            JSONObject root = new JSONObject(jsonStr);
            boolean changed = patchJsonRecursive(root, 0, forPip, allowDanmaku);
            return changed ? root.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean patchJsonRecursive(
            Object node, int depth, boolean forPip, boolean allowDanmaku) throws Exception {
        if (node == null || depth > 4) {
            return false;
        }
        boolean changed = false;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            if (forPip) {
                if (allowDanmaku && obj.has("scale") && !obj.isNull("scale")) {
                    double cur = obj.optDouble("scale", 1.0);
                    if (cur > 0.05 && cur < 6.0) {
                        double base = (prePipDanmakuBaseScale > 0.05 && prePipDanmakuBaseScale < 6.0)
                                ? prePipDanmakuBaseScale : cur;
                        double target = base * (config.danmakuScalePct / 100.0) * computePipDanmakuSizeFactor();
                        target = Math.max(0.25, Math.min(4.0, Math.round(target * 1000.0) / 1000.0));
                        obj.put("scale", target);
                        changed = true;
                    }
                }
                if (allowDanmaku) {
                    for (String occKey : new String[]{"screenOccupancy", "screen_occupancy"}) {
                        if (obj.has(occKey) && !obj.isNull(occKey)) {
                            obj.put(occKey, (double) pipDanmakuOccupancy());
                            changed = true;
                        }
                    }
                }
                for (String bmKey : new String[]{
                        "bottom_margin", "bottomMargin",
                        "fixed_bottom_margin", "fixedBottomMargin"}) {
                    if (obj.has(bmKey) && !obj.isNull(bmKey)) {
                        double cur = obj.optDouble(bmKey, -1.0);
                        if (cur > 0.0) {
                            double next;
                            if (config.edgeGuard) {
                                if (cur <= 1.0) {
                                    next = Math.max(0.06, Math.min(cur, 0.10));
                                } else if (cur <= 260.0) {
                                    next = Math.max(10.0, Math.min(cur * 0.18, 18.0));
                                } else {
                                    double pipH = getActivePipContentHeight();
                                    double lo = Math.max(24.0, pipH * 0.05);
                                    double hi = Math.max(42.0, pipH * 0.09);
                                    next = Math.max(lo, Math.min(cur * 0.12, hi));
                                }
                            } else {
                                if (cur <= 1.0) {
                                    next = Math.min(cur, 0.08);
                                } else if (cur <= 260.0) {
                                    next = Math.min(cur * 0.18, 16.0);
                                } else {
                                    double pipH = getActivePipContentHeight();
                                    next = Math.min(cur * 0.12, Math.max(24.0, pipH * 0.06));
                                }
                            }
                            if (Math.abs(next - cur) > 0.001) {
                                obj.put(bmKey, next);
                                changed = true;
                            }
                        }
                    }
                }
                for (String subKey : new String[]{"subtitleConfig", "subtitle_config"}) {
                    JSONObject sub = obj.optJSONObject(subKey);
                    if (sub != null) {
                        if (config.edgeGuard
                                && !sub.has("bottom_margin") && !sub.has("bottomMargin")
                                && !sub.has("fixed_bottom_margin") && !sub.has("fixedBottomMargin")) {
                            sub.put("subtitle_config".equals(subKey) ? "bottom_margin" : "bottomMargin", 16);
                            changed = true;
                        }
                    }
                }
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object child = obj.opt(k);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchJsonRecursive(child, depth + 1, forPip, allowDanmaku)) {
                        changed = true;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object child = arr.opt(i);
                if (child instanceof JSONObject || child instanceof JSONArray) {
                    if (patchJsonRecursive(child, depth + 1, forPip, allowDanmaku)) {
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private static float mapDanmakuOccupancy(int areaMode) {
        if (areaMode == 0) {
            return 1.0f;
        }
        if (areaMode == 2) {
            return 0.50f;
        }
        return 0.33f;
    }
}
