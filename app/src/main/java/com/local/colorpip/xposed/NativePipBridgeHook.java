package com.local.colorpip.xposed;

import com.local.colorpip.core.PipDisplay;
import com.local.colorpip.core.ProcessProbe;
import static com.local.colorpip.xposed.PipBridgeLifecycle.clearGhostResumed;
import static com.local.colorpip.xposed.PipBridgeLifecycle.markGhostResumed;
import static com.local.colorpip.xposed.PipBridgeLifecycle.isGhostResumed;
import static com.local.colorpip.xposed.PipBridgeLifecycle.extractActivity;

import android.animation.RectEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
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
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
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

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Universal event-driven native-PiP takeover engine with thin JNI-bound adapters:
 *  - Pure Android SDK conflict guards: WindowManagerImpl.addView,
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
        Rect origClip;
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
    private static ChronosSubtitleLayout.Scripts lastSubtitleScripts;
    private static volatile ChronosVideoSizeDelivery deliveredChronosVideoSize;

    private static final class ChronosVideoSizeDelivery {
        final WeakReference<Object> engine;
        final long pointer;
        final String payload;
        final long generation = playbackGeneration;

        ChronosVideoSizeDelivery(Object engine, long pointer, String payload) {
            this.engine = new WeakReference<>(engine);
            this.pointer = pointer;
            this.payload = payload;
        }

        boolean current() {
            Object source = engine.get();
            return source != null && source == activeChronosRef.get() && pointer == activeChronosPtr
                    && generation == playbackGeneration;
        }
    }

    private static volatile ChronosOnlineInfo onlineInfo;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final long CHRONOS_RESIZE_SETTLE_MS = 64;
    private static final Runnable APPLY_CHRONOS_RESIZE = NativePipBridgeHook::syncChronosVideoSizeToPip;
    private static final ThreadLocal<Boolean> SENDING_MODIFIED_CHRONOS = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> ALLOW_PIP_PAUSE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_VIEWPORT_FIT = new ThreadLocal<>();

    private static String targetPkg = "";
    private static volatile PipConfig config = PipConfig.UNAVAILABLE;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean CONFIG_RECEIVER_REGISTERED = new AtomicBoolean(false);

    private static final PipBridgeSession<Activity> PIP = new PipBridgeSession<>();
    private static volatile long lastPipAttemptMs;
    private static volatile long lastPlayingUptimeMs;
    private static volatile long lastBackgroundTransitionMs;
    private static volatile long lastIntraAppLaunchMs;
    private static volatile long lastPipEnteredUptimeMs;
    private static volatile boolean wasPlayingBeforePip;
    private static volatile boolean userPausedInPip;
    private static volatile PipBridgeSession.Pause closedPlayback;
    private static volatile PipBridgeSession.Pause blockedResume;
    private static final PipBridgeMedia MEDIA = new PipBridgeMedia();
    private static volatile boolean playbackCompletedInPip;
    private static volatile long playbackGeneration;
    // Monotonic on both sides of the SystemUI/app boundary, also for reused sessions without IDs.
    private static volatile long playbackChangedNs;
    private static long lastCloseNs;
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
    private static final Set<Class<?>> GUARDED_MEDIA_CALLBACK_CLASSES =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final Set<String> GUARDED_MEDIA_CALLBACK_METHODS =
            Collections.synchronizedSet(new HashSet<String>());
    // IjkMediaPlayer & Framework guard state
    private static volatile WeakReference<Object> activeIjkRef = new WeakReference<>(null);
    private static volatile WeakReference<Surface> activeIjkSurfaceRef = new WeakReference<>(null);
    private static final WeakHashMap<Surface, WeakReference<Object>> outputPlayers = new WeakHashMap<>();
    private static volatile int lastIjkVideoWidth;
    private static volatile int lastIjkVideoHeight;
    private static volatile boolean ijkPlaying;
    private static boolean loggedAutoPauseGuard;
    private static boolean loggedAudioFocusAbandonSuppress;
    private static boolean loggedManualMediaPause;
    private static boolean loggedAutoPipError;
    private static boolean loggedMusicSvcSuppress;
    private static boolean loggedSurfaceDetachSuppress;

    // Chronos Danmaku & Subtitle state
    private static volatile WeakReference<Object> activeChronosRef = new WeakReference<>(null);
    private static volatile long activeChronosPtr;
    private static volatile ChronosFrame lastOriginalConfigFrame;
    private static volatile ChronosFrame lastOriginalFilterFrame;
    private static volatile ChronosFrame lastStoryRectFrame;
    private static volatile double prePipDanmakuBaseScale = -1.0;
    private static volatile ChronosFrame lastPrePipSubtitleConfigFrame;
    private static volatile ChronosFrame lastPrePipSafeAreaFrame;
    private static volatile ChronosFrame lastPrePipVideoSizeFrame;
    private static volatile ChronosFrame lastChronosPlaybackFrame;
    private static volatile float lastNonZeroPlaybackRate = 1.0f;
    private static boolean loggedChronosPauseSuppress;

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
    private static long submittedGeneration;

    // Player UI isolation state
    private static final List<SavedVisibility> SAVED_SIBLING_VIS = new ArrayList<>();
    private static final List<SavedLayoutState> SAVED_LAYOUT_STATES = new ArrayList<>();
    private static WeakHashMap<View, Boolean> ignoredKeepVisible = new WeakHashMap<>();

    // A decoder thread can cancel on source change while the main thread is
    // scheduling. Never share a mutable Runnable between the two.
    private static final Object RESUME_RETRIES = new Object();

    private static void cancelResumeCheck() {
        MAIN_HANDLER.removeCallbacksAndMessages(RESUME_RETRIES);
    }

    private static void resumeOnEntry() {
        cancelResumeCheck();
        Object entry = PIP.token();
        WeakReference<Object> player = activeIjkRef;
        long generation = playbackGeneration;
        if (player.get() == null) return;
        // A delayed retry belongs to one PiP entry and one decoded item. A later
        // player, even in the same process, must not inherit the old play request.
        Runnable resumeCheck = () -> {
            Object ijk = player.get();
            if (!PIP.current(entry) || !PIP.owns(currentPlayer()) || !bridgeEnabled()
                    || ijk == null || ijk != activeIjkRef.get() || generation != playbackGeneration
                    || !wasPlayingBeforePip || userPausedInPip || playbackCompletedInPip) return;
            if (!isIjkPlaying()) ijkStart(ijk);
            else syncMediaSessionState();
        };
        MAIN_HANDLER.postDelayed(resumeCheck, RESUME_RETRIES, 120L);
        MAIN_HANDLER.postDelayed(resumeCheck, RESUME_RETRIES, 380L);
        resumeCheck.run();
    }

    private static final Object AUTO_PIP_SYNC = new Object();

    private static final XC_MethodHook DANMAKU_VISIBILITY_GUARD_HOOK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!PIP.active() || !config.danmakuKeep || !userDanmakuVisibleBeforePip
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

    // The class hook also sees preloaded stories and full-screen players in other
    // activities. Only the selected renderer in the pinned window owns this viewport.
    private static View viewportContent(Object renderer) {
        if (!PIP.active() || !(renderer instanceof View) || awaitingEntryResize()) return null;
        View selected = cachedPipVideoViewRef.get();
        if (renderer != (selected != null ? selected : entryVideo)) return null;
        Activity owner = PIP.owner();
        View view = (View) renderer;
        if (!pinned(owner) || !view.isShown() || view.getRootView() != owner.getWindow().getDecorView()) return null;
        View content = owner.findViewById(android.R.id.content);
        return content != null && content.getWidth() > 0 && content.getHeight() > 0 ? content : null;
    }

    private static final XC_MethodHook VIDEO_VIEWPORT_GUARD_HOOK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Rect)) {
                return;
            }
            View content = viewportContent(param.thisObject);
            if (content != null) {
                Rect target = computeAspectFitRect(content.getWidth(), content.getHeight());
                param.args[0] = new Rect(0, 0, target.width(), target.height());
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            View content = viewportContent(param.thisObject);
            if (content == null || Boolean.TRUE.equals(IN_VIEWPORT_FIT.get())) return;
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
        PipBridgeLifecycle.install(cl);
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
        boolean wasEnabled = bridgeEnabled();
        config = HookPreferences.read(targetPkg);
        // Reads from the activity or decoder can fail before the next settings broadcast.
        if (wasEnabled && !bridgeEnabled()) {
            if (Looper.myLooper() == Looper.getMainLooper()) onConfigChanged(config);
            else MAIN_HANDLER.post(() -> {
                if (!bridgeEnabled()) onConfigChanged(config);
            });
        }
    }

    private static boolean bridgeInstalled;
    private static final WeakHashMap<Activity, Boolean> originalAutoEnter = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> appliedAutoEnter = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> submittingParams = new ThreadLocal<>();

    static boolean bridgeEnabled() {
        return bridgeInstalled && config.globalEnabled && config.fallbackNativePip;
    }

    // Called only for a trusted diagnostic request. A compatible output method
    // does not prove that the menu actually sampled the decoder.
    static int videoEvidence() {
        int flags = bridgeEnabled() ? ProcessProbe.BRIDGE : 0;
        if (PIP.active()) flags |= ProcessProbe.IN_PIP;
        if (config.menuOpticsEnabled()) flags |= ProcessProbe.OPTICS_REQUESTED;
        Object decoder = activeIjkRef.get();
        if (decoder != null) {
            flags |= ProcessProbe.DECODER;
            if (PipGlassSession.DecoderOutput.resolve(decoder.getClass()) != null)
                flags |= ProcessProbe.OUTPUT_COMPATIBLE;
        }
        if (lastOriginalConfigFrame != null || lastOriginalFilterFrame != null || lastStoryRectFrame != null)
            flags |= ProcessProbe.TRACK_CONFIG;
        if (lastPrePipSubtitleConfigFrame != null) flags |= ProcessProbe.SUBTITLE_CONFIG;
        ChronosSubtitleLayout.Scripts scripts = ChronosSubtitleLayout.scripts(activeChronosRef.get(), activeChronosPtr);
        Boolean pair = scripts == null ? null : scripts.matched;
        if (pair != null) flags |= pair ? ProcessProbe.SCRIPTS_READY : ProcessProbe.SCRIPTS_SKIPPED;
        return flags;
    }

    static void onConfigChanged(PipConfig updated) {
        if (!bridgeInstalled) return;
        Activity act = activePlayerActivityRef.get();
        PipConfig previous = config;
        boolean wasEnabled = bridgeEnabled();
        if (!updated.globalEnabled || !updated.fallbackNativePip) {
            MAIN_HANDLER.removeCallbacksAndMessages(AUTO_PIP_SYNC);
            closedPlayback = null;
            watchListenMode(null);
            if (PIP.active()) {
                exitBridgePipState(PIP.owner(), false, false);
            } else if (preparingEntry.get() != null) {
                restoreEntryChrome();
            }
            lastPipAttemptMs = 0;
            wasPlayingBeforePip = false;
            PipBridgeLifecycle.reset();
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
        // The player may be between activities when the user switches to static controls.
        boolean inPip = bridgeEnabled() && PIP.active() && act != null && !act.isDestroyed()
                && act.isInPictureInPictureMode();
        syncGlassSession(act, inPip);
        if (!bridgeEnabled() || act == null || act.isDestroyed()) return;
        if (inPip) {
            if (previous.danmakuKeep != updated.danmakuKeep || previous.danmakuArea != updated.danmakuArea
                    || previous.danmakuAvoidSubtitle != updated.danmakuAvoidSubtitle
                    || previous.danmakuScalePct != updated.danmakuScalePct
                    || previous.subtitleScalePct != updated.subtitleScalePct || previous.edgeGuard != updated.edgeGuard) {
                Object engine = activeChronosRef.get();
                long ptr = activeChronosPtr;
                if (liveLayout == null && engine != null && ptr != 0L) sendChronosOverlays(engine, ptr, true, previous);
            }
            if (config.frameRateSynergy) AppPipHook.applyExternalVideoSurfaceVote(
                    activeIjkSurfaceRef.get(), getIjkFps(), true, "IjkMediaPlayer");
        } else if (!wasEnabled) {
            watchListenMode(act);
            syncAutoPipParams(act, isPlaybackActive(act));
        }
    }

    private static void syncGlassSession(Activity act, boolean entered) {
        if (entered && act != null && config.menuOpticsEnabled()
                && PipConstants.BILI_PACKAGE.equals(act.getPackageName()) && PipDisplay.isVisible(act)) {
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
                    syncGlassSession(act, PIP.active() && act != null && act.isInPictureInPictureMode());
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && PIP.active() && entryVideo != null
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
            if (PipConstants.isBiliFamilyPackage(targetPkg)) {
                IntentFilter pipEvents = new IntentFilter(PipConstants.ACTION_PIP_ENTRY_COMMITTED);
                pipEvents.addAction(PipConstants.ACTION_PIP_CLOSED);
                appCtx.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent event) {
                        Activity act = activePlayerActivityRef.get();
                        long sent = event.getLongExtra("time", 0L);
                        long age = SystemClock.uptimeMillis() - sent;
                        if (!bridgeEnabled() || act == null || age < 0 || age > 800
                                || !act.getComponentName().getClassName().equals(event.getStringExtra("activity"))) return;
                        if (PipConstants.ACTION_PIP_CLOSED.equals(event.getAction())) {
                            Object player = activeIjkRef.get();
                            long generation = playbackGeneration;
                            long issued = event.getLongExtra("sent_ns", 0);
                            long elapsedNs = SystemClock.elapsedRealtimeNanos() - issued;
                            if (player == null || !PIP.owns(act) || !act.isInPictureInPictureMode()
                                    || issued <= lastCloseNs || issued <= playbackChangedNs
                                    || elapsedNs < 0 || elapsedNs > 800_000_000L || sent < lastPipEnteredUptimeMs) return;
                            MediaSession session = MEDIA.match(event.getParcelableExtra("media_token"));
                            if (session == null) return;
                            String item = PipWindow.itemToken(session.getController());
                            if (!item.equals(event.getStringExtra("item")) || generation != playbackGeneration
                                    || player != activeIjkRef.get()) return;
                            lastCloseNs = issued;
                            closedPlayback = new PipBridgeSession.Pause(act, player, session, generation, item);
                            android.util.Log.i("ColorPiPClose", "Bilibili pause held for this player");
                            if (!userPausedInPip && isIjkPlaying()) ijkPause();
                        } else if (!PIP.active() && !act.isInPictureInPictureMode()) {
                            prepareVideoEntry(act);
                        }
                    }
                }, pipEvents, "android.permission.STATUS_BAR", MAIN_HANDLER,
                        Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0);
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
        View video = findLargestVideoView(act.findViewById(android.R.id.content));
        if (video == null || !video.isShown() || video.getWidth() <= 1 || video.getHeight() <= 1
                || !video.getGlobalVisibleRect(new Rect())) return false;
        // A recommended video may have bound and started before its page was visible.
        // Resolve ownership before asking the previous, possibly paused, decoder.
        if (selectVisiblePlayer(act, video)) return ijkPlaying;
        if (activeIjkRef.get() != null) {
            Surface output = activeIjkSurfaceRef.get();
            if (output == null || !(video instanceof SurfaceView)
                    || output == ((SurfaceView) video).getHolder().getSurface()
                    || PipGlassSession.ownsSource((SurfaceView) video)) return isIjkPlaying();
            // A different visible output cannot inherit the old player's playing state.
        }
        return video instanceof SurfaceView
                ? AppPipHook.hasRecentFrameOn(((SurfaceView)video).getHolder().getSurface(), 1500L)
                : AppPipHook.hasRecentVideoCodecFrame(1500L);
    }

    private static boolean isPlayerActivity(Activity act) {
        if (act == null) {
            return false;
        }
        if (act == activePlayerActivityRef.get()) {
            return true;
        }
        String name = act.getClass().getSimpleName();
        // Single-activity players can host real playback on Main. A tab, overlay or
        // mere KEEP_SCREEN_ON flag is insufficient evidence to claim that Activity.
        if (PipConstants.isUtilityActivity(name)) {
            if (!config.fallbackNativePip || !name.contains("Main") || name.contains("Web")
                    || PipConstants.isBiliFamilyPackage(targetPkg)) return false;
            View output = findLargestVideoView(act.findViewById(android.R.id.content));
            return output instanceof SurfaceView && output.isShown()
                    && AppPipHook.hasRecentFrameOn(((SurfaceView)output).getHolder().getSurface(), 1500L);
        }
        if (PipConstants.isBiliFamilyPackage(targetPkg) && PipConstants.isPlayerActivity(targetPkg, act.getClass().getName())) return true;
        if (!config.fallbackNativePip) return false;
        View content = act.findViewById(android.R.id.content);
        return findLargestVideoView(content) != null && isPlaybackActive(act);
    }

    private static boolean isActCurrentlyInPip() {
        Activity act = activePlayerActivityRef.get();
        return act != null && act.isInPictureInPictureMode();
    }

    private static boolean pinned(Activity act) {
        return PIP.owns(act) && act.isInPictureInPictureMode() && !act.isFinishing() && !act.isDestroyed();
    }

    // A task switch may deliver focus/resume ahead of (or without) the old
    // mode callback. A different foreground page is not proof that PiP ended.
    private static void reconcilePipExit() {
        Activity owner = PIP.owner();
        if (owner != null && !owner.isInPictureInPictureMode()) {
            exitBridgePipState(owner, false, false);
        }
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
        return PIP.active() && isActCurrentlyInPip() && PipConstants.isBiliFamilyPackage(targetPkg)
                && extractActivity(ctx) == PIP.owner() && !hasMultipleAppSessions();
    }

    static boolean hasMultipleAppSessions() {
        return MEDIA.hasApp() && MEDIA.soleApp() == null;
    }

    static boolean isBridgeActiveFor(Activity act) {
        return PIP.active() && act != null && act == activePlayerActivityRef.get();
    }

    private static boolean isPlaybackNearEnd() {
        long dur = getIjkDuration();
        if (dur <= 1500L) {
            return false;
        }
        long pos = getIjkPosition();
        return pos >= (dur - 450L);
    }

    static boolean isPipActiveOrEntering(Activity pipAct) {
        if (!bridgeEnabled()) return false;
        if (PIP.active() || (pipAct != null && pipAct.isInPictureInPictureMode())) {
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
        return player != null && activeIjkRef.get() == player;
    }

    private static void newPlayback() {
        playbackChangedNs = SystemClock.elapsedRealtimeNanos();
        playbackGeneration++;
        // The same decoder and Chronos engine can be reused for a different item.
        // Preserve initial settings published before a decoder first acquires its surface.
        if (activeIjkRef.get() != null) clearChronosItem();
        blockedResume = closedPlayback = null;
        cancelResumeCheck();
        userPausedInPip = false;
        playbackCompletedInPip = false;
        lastIjkVideoWidth = lastIjkVideoHeight = 0;
    }

    // Surface callbacks can precede the first start and can arrive on a decoder thread.
    // Only the owner page can promote another player. Never walk the view tree on a decoder thread.
    private static void selectVisiblePlayer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN_HANDLER.post(NativePipBridgeHook::selectVisiblePlayer);
            return;
        }
        Activity act = activePlayerActivityRef.get();
        if (act == null || act.isDestroyed()) return;
        View video = findLargestVideoView(act.findViewById(android.R.id.content));
        if (video != null && video.isShown() && video.getGlobalVisibleRect(new Rect())
                && selectVisiblePlayer(act, video) && !PIP.active() && !act.isInPictureInPictureMode()) {
            // A decoder-thread start returns before this main-thread promotion.
            syncAutoPipParamsDeferred(ijkPlaying);
        }
    }

    private static boolean selectVisiblePlayer(Activity act, View video) {
        if (!(video instanceof SurfaceView) || video.getWidth() <= 1 || video.getHeight() <= 1
                || act != activePlayerActivityRef.get()
                || (PIP.active() && !PIP.owns(act))) return false;
        Surface visible = ((SurfaceView)video).getHolder().getSurface();
        if (visible == null || !visible.isValid()) return false;
        Object player;
        synchronized (outputPlayers) {
            WeakReference<Object> ref = outputPlayers.get(visible);
            player = ref == null ? null : ref.get();
        }
        if (player == null || isActiveIjk(player)) return false;
        useOutput(player, visible);
        if (isIjkPlaying()) lastPlayingUptimeMs = SystemClock.uptimeMillis();
        return true;
    }

    private static void useOutput(Object player, Surface surface) {
        boolean changed = !isActiveIjk(player);
        if (changed) {
            newPlayback();
            activeIjkRef = new WeakReference<>(player);
            ijkPlaying = false;
        }
        activeIjkSurfaceRef = new WeakReference<>(surface);
        PipGlassSession.surfaceChanged(player, surface);
        if (PIP.active()) {
            if (changed) syncMediaSessionState();
            AppPipHook.applyExternalVideoSurfaceVote(surface, getIjkFps(), true, "IjkMediaPlayer");
        }
    }

    private static void bindOutput(Object player, Surface surface) {
        synchronized (outputPlayers) {
            outputPlayers.values().removeIf(ref -> ref.get() == player);
            if (surface != null) outputPlayers.put(surface, new WeakReference<>(player));
        }
        if (surface == null) {
            if (isActiveIjk(player) && !PIP.active()) activeIjkSurfaceRef = new WeakReference<>(null);
        } else if (isActiveIjk(player) || (!PIP.active() && activeIjkSurfaceRef.get() == null)) {
            useOutput(player, surface);
        } else {
            selectVisiblePlayer();
        }
    }

    // -------------------------------------------------------------------------
    // A. Thin IjkMediaPlayer JNI Adapter & Surface/HDR Safety Guards
    // -------------------------------------------------------------------------

    // Ijk wrappers return void on one backend and a numeric status on another.
    private static boolean suppressPlayerCall(XC_MethodHook.MethodHookParam param) {
        Class<?> result = ((Method) param.method).getReturnType();
        if (result == void.class) param.setResult(null);
        else if (result == long.class) param.setResult(0L);
        else if (result == int.class) param.setResult(0);
        else return false;
        return true;
    }

    private static boolean samePausedItem(PipBridgeSession.Pause pause, MediaSession session) {
        return session != null && samePausedItem(pause, session, session.getController().getPlaybackState());
    }

    private static boolean samePausedItem(PipBridgeSession.Pause pause, MediaSession session, PlaybackState state) {
        return pause.session(session) && bridgeEnabled()
                && pause.owns(activePlayerActivityRef.get(), activeIjkRef.get(), playbackGeneration)
                && pause.item.equals(PipWindow.itemToken(state, session.getController().getMetadata()));
    }

    private static XC_MethodHook playerStartHook(boolean updateFrameRate) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Activity act = activePlayerActivityRef.get();
                PipBridgeSession.Pause closed = closedPlayback;
                if (closed != null && closed.owns(act, param.thisObject, playbackGeneration) && bridgeEnabled()) {
                    MediaSession session = MEDIA.soleApp();
                    if (hasMultipleAppSessions() || (session != null && (!closed.session(session)
                            || !closed.item.equals(PipWindow.itemToken(session.getController()))))) {
                        closedPlayback = null;
                        return;
                    }
                    if (!suppressPlayerCall(param)) return;
                    param.setObjectExtra("skipStart", Boolean.TRUE);
                    android.util.Log.i("ColorPiPClose", "Skipped automatic player restart");
                    MAIN_HANDLER.post(() -> {
                        if (closedPlayback != closed) return;
                        MediaSession current = MEDIA.soleApp();
                        if (samePausedItem(closed, current)) current.getController().getTransportControls().pause();
                    });
                    return;
                }
                if ((!userPausedInPip && !playbackCompletedInPip) || !PIP.owns(act)
                        || !isActiveIjk(param.thisObject) || !act.isInPictureInPictureMode()
                        || !PipConstants.BILI_PACKAGE.equals(targetPkg) || !bridgeEnabled()
                        || (!userPausedInPip && !biliStopsAfterItem(act))) return;
                // On unlock Bilibili can restart the paused or completed item from its lifecycle
                // observer. Explicit play and a new source both clear the pause independently.
                for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                    if ("android.app.Activity".equals(frame.getClassName()) && "performResume".equals(frame.getMethodName())) {
                        if (!suppressPlayerCall(param)) return;
                        param.setObjectExtra("skipStart", Boolean.TRUE);
                        MediaSession session = userPausedInPip ? MEDIA.soleApp() : null;
                        blockedResume = session == null ? null : new PipBridgeSession.Pause(
                                act, param.thisObject, session, playbackGeneration, PipWindow.itemToken(session.getController()));
                        // Some clients publish PLAYING before start(), others after it.
                        if (session != null) {
                            PlaybackState state = session.getController().getPlaybackState();
                            PlaybackState fixed = pausedOnResume(session, state);
                            if (fixed != state) session.setPlaybackState(fixed);
                        }
                        return;
                    }
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(param.getObjectExtra("skipStart")) || param.getThrowable() != null) return;
                if (!isActiveIjk(param.thisObject)) {
                    if (PIP.active() || activeIjkSurfaceRef.get() != null) {
                        selectVisiblePlayer();
                        if (!isActiveIjk(param.thisObject)) return;
                    } else {
                        newPlayback();
                        activeIjkRef = new WeakReference<>(param.thisObject);
                    }
                }
                ijkPlaying = true;
                lastPlayingUptimeMs = SystemClock.uptimeMillis();
                blockedResume = null;
                userPausedInPip = false;
                playbackCompletedInPip = false;
                if (PIP.active()) {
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
        XC_MethodHook audioOnlyGuard = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args != null && param.args.length == 1 && Boolean.TRUE.equals(param.args[0])
                        && isActiveIjk(param.thisObject) && shouldSuppressAutoPause()) {
                    suppressPlayerCall(param);
                }
            }
        };
        XC_MethodHook pauseStop = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!isActiveIjk(param.thisObject) || !config.audioFocusGuard
                        || PipBridgeAudio.forwardingLoss() || hasMultipleAppSessions()) return;
                if (shouldSuppressAutoPause() && suppressPlayerCall(param)) {
                    param.setObjectExtra("blocked", true);
                    if (!loggedAutoPauseGuard) {
                        loggedAutoPauseGuard = true;
                        XposedBridge.log(TAG + "Suppressed auto-pause while in native PiP");
                    }
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!isActiveIjk(param.thisObject) || param.getThrowable() != null
                        || Boolean.TRUE.equals(param.getObjectExtra("blocked"))) return;
                ijkPlaying = false;
                if (PIP.active()) {
                    cancelResumeCheck();
                    syncMediaSessionState();
                } else {
                    syncAutoPipParamsDeferred(false);
                }
            }
        };
        XC_MethodHook output = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length == 1 && param.args[0] == null
                        && isActiveIjk(param.thisObject) && shouldSuppressAutoPause()
                        && suppressPlayerCall(param)) {
                    param.setObjectExtra("blocked", true);
                    if (!loggedSurfaceDetachSuppress) {
                        loggedSurfaceDetachSuppress = true;
                        XposedBridge.log(TAG + "Prevented null Surface detach during native PiP");
                    }
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.getThrowable() != null || Boolean.TRUE.equals(param.getObjectExtra("blocked"))
                        || param.args.length != 1) return;
                Object value = param.args[0];
                if (value instanceof SurfaceHolder) value = ((SurfaceHolder)value).getSurface();
                if (value == null || (value instanceof Surface && ((Surface)value).isValid()))
                    bindOutput(param.thisObject, (Surface)value);
            }
        };
        XC_MethodHook release = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                bindOutput(param.thisObject, null);
                if (!isActiveIjk(param.thisObject)) return;
                newPlayback();
                ijkPlaying = false;
                activeIjkRef = new WeakReference<>(null);
                activeIjkSurfaceRef = new WeakReference<>(null);
                if (PIP.active()) syncMediaSessionState();
                else syncAutoPipParamsDeferred(false);
            }
        };
        Class<?> ijkCls = XposedHelpers.findClassIfExists("tv.danmaku.ijk.media.player.IjkMediaPlayer", cl);
        if (ijkCls != null) {
            try {
                XposedHelpers.findAndHookMethod(ijkCls, "start", playerStartHook(true));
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
                        if (PIP.active() && isActiveIjk(param.thisObject)) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setAudioOnly", boolean.class, audioOnlyGuard);
            } catch (Throwable ignored) {}

            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setSurface", Surface.class, output);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod(ijkCls, "setDisplay", SurfaceHolder.class, output);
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
        }

        // A Binder proxy does not identify the decoder. Only guard the player we can prove owns PiP.
        Class<?> biliIjkCls = XposedHelpers.findClassIfExists("com.bilibili.ijk.player.IJKMediaPlayer", cl);
        if (biliIjkCls != null) {
            XC_MethodHook biliStartHook = playerStartHook(false);
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "start", biliStartHook);
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_start", biliStartHook);
            } catch (Throwable ignored) {}
            XposedBridge.hookAllMethods(biliIjkCls, "native_pause", pauseStop);
            XposedBridge.hookAllMethods(biliIjkCls, "native_stop", pauseStop);
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "setAudioOnly", audioOnlyGuard);
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(biliIjkCls, "native_set_audio_only", audioOnlyGuard);
            } catch (Throwable ignored) {}
            XposedBridge.hookAllMethods(biliIjkCls, "native_set_native_window", output);
            XC_MethodHook clear = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (PIP.active() && isActiveIjk(param.thisObject)) suppressPlayerCall(param);
                }
            };
            XposedBridge.hookAllMethods(biliIjkCls, "native_clear_video_frame", clear);
            XposedBridge.hookAllMethods(biliIjkCls, "clearVideoFrame", clear);
        }

        XC_MethodHook source = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (isActiveIjk(param.thisObject)) onSourceChange();
            }
        };
        if (biliIjkCls != null) hookBiliSource(biliIjkCls);
        for (Class<?> playerClass : new Class<?>[]{ijkCls, biliIjkCls}) {
            if (playerClass == null) continue;
            XposedBridge.hookAllMethods(playerClass, "pause", pauseStop);
            XposedBridge.hookAllMethods(playerClass, "stop", pauseStop);
            XposedBridge.hookAllMethods(playerClass, "release", release);
            for (String name : new String[]{"setDataSource", "prepareAsync", "reset"})
                XposedBridge.hookAllMethods(playerClass, name, source);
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
                            if (w > 0 && h > 0 && isActiveIjk(param.thisObject)) {
                                lastIjkVideoWidth = w;
                                lastIjkVideoHeight = h;
                                final Activity act = activePlayerActivityRef.get();
                                if (PIP.active()) {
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
                    if (PIP.active() && param.thisObject == activeIjkRef.get()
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
                                if (PIP.active()) {
                                    if (act == null) return;
                                    final Object player = activeIjkRef.get();
                                    final long generation = playbackGeneration;
                                    final long entry = lastPipEnteredUptimeMs;
                                    act.runOnUiThread(() -> {
                                        if (!PIP.active() || act != activePlayerActivityRef.get()
                                                || player != activeIjkRef.get() || generation != playbackGeneration
                                                || entry != lastPipEnteredUptimeMs) return;
                                        // Intrinsic dimensions of the active player are authoritative.
                                        if (getIjkWidth() != w || getIjkHeight() != h) return;
                                        BiliLiveLayout room = liveLayout;
                                        if (room != null) room.sourceAspectChanged(new Rational(w, h));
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

    // switchItem has several signatures across the clients. They converge on
    // this call. A rejected handle must not invalidate the current video's pause.
    private static void hookBiliSource(Class<?> player) {
        try {
            XposedHelpers.findAndHookMethod(player, "native_switch_item", long.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.getThrowable() == null && Long.valueOf(0L).equals(param.getResult())
                            && isActiveIjk(param.thisObject)) onSourceChange();
                }
            });
        } catch (NoSuchMethodError ignored) {}
    }

    private static void onSourceChange() {
        newPlayback();
        if (PIP.active()) {
            long generation = playbackGeneration;
            Object entry = PIP.token();
            MAIN_HANDLER.post(() -> {
                if (PIP.current(entry) && generation == playbackGeneration) syncMediaSessionState();
            });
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
        ijkStart(activeIjkRef.get());
    }

    private static void ijkStart(Object ijk) {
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
            if (PIP.active()) {
                sendChronosPlaybackSync(lastNonZeroPlaybackRate, getIjkPosition());
            }
            return;
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.callMethod(ijk, "native_start");
            ijkPlaying = true;
            syncMediaSessionState();
            if (PIP.active()) {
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
            if (PIP.active()) {
                sendChronosPlaybackSync(0.0f, getIjkPosition());
            }
            return;
        } catch (Throwable ignored) {
            try {
                XposedHelpers.callMethod(ijk, "native_pause");
                ijkPlaying = false;
                syncMediaSessionState();
                if (PIP.active()) {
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
        MediaSession session = MEDIA.soleApp();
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
        MediaSession session = MEDIA.soleApp();
        if (hasMultipleAppSessions()) return;
        String item = session == null ? null : PipWindow.itemToken(session.getController());
        // Give the player's own completion listener an opportunity to start the next item.
        MAIN_HANDLER.postDelayed(() -> {
            reloadConfig();
            if (PIP.active() && config.globalEnabled && config.closeOnCompletion && playbackCompletedInPip
                    && player == activeIjkRef.get() && activePlayerActivityRef.get() == activity
                    && entry == lastPipEnteredUptimeMs && generation == playbackGeneration
                    && session == MEDIA.soleApp() && !hasMultipleAppSessions()
                    && (session == null || item.equals(PipWindow.itemToken(session.getController())))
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
            if (PIP.active()) {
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
        // Boundary 2: ContextWrapper.startService / startForegroundService (preserves screen-off audio)
        XC_MethodHook serviceGuard = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Intent)) {
                    return;
                }
                Intent intent = (Intent) param.args[0];
                ComponentName cn = intent.getComponent();
                if (cn == null || !targetPkg.equals(cn.getPackageName())) {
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

        XC_MethodHook trackSession = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.getThrowable() != null || MEDIA.isFallback(param.thisObject)) return;
                MediaSession session = (MediaSession) param.thisObject;
                String operation = param.method.getName();
                if ("setCallback".equals(operation)) {
                    Object callback = param.args[0];
                    MEDIA.callback(session, callback);
                    if (callback != null) guardMediaSessionCallbackClass(callback.getClass());
                } else if ("release".equals(operation)) {
                    MEDIA.callback(session, null);
                }
                if (PIP.active()) {
                    Object entry = PIP.token();
                    MAIN_HANDLER.post(() -> {
                        if (PIP.current(entry)) syncMediaSessionState();
                    });
                }
            }
        };
        for (String method : new String[]{"setCallback", "setActive", "release"}) {
            XposedBridge.hookAllMethods(MediaSession.class, method, trackSession);
        }

        if (PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            try {
                XposedHelpers.findAndHookMethod(MediaSession.class, "setPlaybackState",
                        PlaybackState.class, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                if (param.thisObject == MEDIA.soleApp()
                                        && param.args[0] instanceof PlaybackState) {
                                    param.args[0] = correctBiliPlaybackState((PlaybackState) param.args[0]);
                                }
                            }
                        });
            } catch (Throwable ignored) {}
        }

        // Boundary 4: AudioManager.abandonAudioFocus guard during active PiP playback
        XC_MethodHook abandonFocusGuard = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (PIP.active() && AppPipHook.protectsVideoAudio() && !userPausedInPip
                        && PipBridgeAudio.owns(param.args[0]) && shouldSuppressAutoPause()) {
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
                    if (PIP.active() && MEDIA.ownsCallback(param.thisObject)) {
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
                    if (PIP.active() && MEDIA.ownsCallback(param.thisObject)) {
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
                    if (!MEDIA.ownsCallback(param.thisObject)) return;
                    PipBridgeSession.Pause held = closedPlayback;
                    if (held != null && held.session(MEDIA.soleApp())) closedPlayback = null;
                    if (PIP.active()) {
                        // The app can finish resuming after an asynchronously posted pause.
                        // Reconcile once on its own callback thread, immediately before play.
                        PipBridgeSession.Pause blocked = blockedResume;
                        blockedResume = null;
                        if (blocked != null && userPausedInPip && blocked.page(PIP.owner())
                                && samePausedItem(blocked, MEDIA.soleApp())) {
                            ((MediaSession.Callback) param.thisObject).onPause();
                        }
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
                    if (PIP.active() && MEDIA.ownsCallback(param.thisObject)
                            && param.args != null && param.args.length > 0
                            && param.args[0] instanceof Long) {
                        param.setObjectExtra("seekGeneration", playbackGeneration);
                        param.setObjectExtra("seekEntry", PIP.token());
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.getThrowable() == null && PIP.current(param.getObjectExtra("seekEntry"))
                            && Long.valueOf(playbackGeneration).equals(param.getObjectExtra("seekGeneration"))
                            && MEDIA.ownsCallback(param.thisObject)) {
                        long pos = (Long) param.args[0];
                        sendChronosPlaybackSync(isIjkPlaying() ? lastNonZeroPlaybackRate : 0.0f, pos);
                    }
                }
            }, long.class);
            hookCallbackMethodIfDeclared(cbCls, "onMediaButtonEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!MEDIA.ownsCallback(param.thisObject)) {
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
                    if (!PIP.active()) {
                        PipBridgeSession.Pause held = closedPlayback;
                        if (held != null && held.session(MEDIA.soleApp()) && ke.getAction() == KeyEvent.ACTION_DOWN
                                && (code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                            closedPlayback = null;
                        return;
                    }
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
                            // Keep the app's own window when takeover fails, including permission denial.
                            Activity act = PIP.owner();
                            View overlay = (View) param.args[0];
                            if (act == null || !act.isInPictureInPictureMode() || listening
                                    || !isMiniPlayerOverlayView(overlay)) return;
                            if (extractActivity(overlay.getContext()) == act
                                    || (activeIjkSurfaceRef.get() != null
                                    && PipGlassSession.find(overlay, activeIjkSurfaceRef.get()) != null)) {
                                param.setResult(null);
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
        return cls.contains("miniplayer") || cls.contains("floatvideo") || cls.contains("mini_player");
    }

    private static void exitBridgePipState(Activity act, boolean pauseIfPlaying, boolean resyncAutoPip) {
        if (!PIP.exit(act)) return;
        blockedResume = null;
        // The underlay can receive STOP after the owner is already fullscreen.
        // Let its own stop/focus callbacks finish the suppressed lifecycle pair.
        cancelResumeCheck();
        MAIN_HANDLER.removeCallbacksAndMessages(AUTO_PIP_SYNC);
        lastPipAttemptMs = 0;
        MEDIA.release();
        if (PipGlassSession.activeFor(act)) PipGlassSession.exit();
        wasPlayingBeforePip = false;
        userPausedInPip = false;
        playbackCompletedInPip = false;
        lastBackgroundTransitionMs = 0L;
        restoreEntryChrome();
        if (liveLayout != null) {
            liveLayout.close();
            liveLayout = null;
        } else {
            restorePlayerContainerFromPip();
            applyChronosPipConfig(false);
        }
        if (!act.isInPictureInPictureMode()) AppPipHook.leavePip(act);
        synchronized (VIEWS_VISIBLE_BEFORE_PIP) {
            VIEWS_VISIBLE_BEFORE_PIP.clear();
        }
        synchronized (ignoredKeepVisible) {
            ignoredKeepVisible.clear();
        }
        userDanmakuVisibleBeforePip = true;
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
        if (!bridgeEnabled() || PIP.active() || !isIntraAppIntent(intent)) {
            return;
        }
        Activity playerAct = (caller instanceof Activity && isPlayerActivity((Activity) caller))
                ? (Activity) caller
                : activePlayerActivityRef.get();
        if (playerAct == null || playerAct.isFinishing() || playerAct.isDestroyed()
                || playerAct.isInPictureInPictureMode()) {
            return;
        }
        if (preparingEntry.get() == playerAct) cancelPipEntry();
        lastIntraAppLaunchMs = SystemClock.uptimeMillis();
        intraAppLaunchingActRef = new WeakReference<>(playerAct);
        lastPipAttemptMs = 0L;
        wasPlayingBeforePip = false;
        lastBackgroundTransitionMs = 0L;
        syncAutoPipParams(playerAct, false);
    }

    static Activity currentPlayer() { return activePlayerActivityRef.get(); }
    static boolean guardLifecyclePause(Activity act) {
        return act != null && !userPausedInPip && !act.isFinishing() && !act.isDestroyed()
                && isScreenInteractive(act);
    }

    static boolean isGhostBackgroundResume(Activity act) {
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
        if (!PipConstants.BILI_PACKAGE.equals(targetPkg) || !isPipActiveOrEntering(pipAct)) return false;
        // Both entering PiP and returning through the launcher briefly resume
        // the same unfocused page underneath. A return can occur minutes later.
        if (PipBridgeLifecycle.previousPlayer(pipAct, act))
            return !PIP.active() || PIP.owns(pipAct);
        Intent launch = act.getIntent();
        return !PIP.active() && act.getTaskId() == pipAct.getTaskId()
                && launch != null && Intent.ACTION_MAIN.equals(launch.getAction())
                && launch.hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    private static volatile BiliLiveLayout liveLayout;
    private static WeakReference<Activity> preparingEntry = new WeakReference<>(null);
    private static WeakReference<View> entryChrome = new WeakReference<>(null);
    private static float entryChromeAlpha;

    private static final Runnable RESTORE_CANCELED_ENTRY = () -> {
        if (!PIP.active()) restoreEntryChrome();
    };

    private static void restoreEntryChrome() {
        preparingEntry.clear();
        liveEntryVideo.clear();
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
        if (view != entryVideo || entryRenderFrame == null || !PIP.active()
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
        if (entryVideo != null || !PipConstants.BILI_PACKAGE.equals(targetPkg)) return;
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
            startEntryReframe(act, view, context);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
    }
    private static void startEntryReframe(Activity act, SurfaceView view, Object context) {
        if (PIP.active() || (view.getAnimationMatrix() != null && !view.getAnimationMatrix().isIdentity())) return;
        if (act.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // The held fullscreen buffer includes the player's letterbox. Map only the
            // picture after rotation, without changing the decoder during the swipe.
            Rational aspect = submittedFor(act);
            if (aspect != null) {
                Rect picture = computeAspectFitRect(entryBuffer.width(), entryBuffer.height(), aspect);
                if (!picture.equals(entryBuffer)) trackEntryFrame(view, picture);
            }
            return;
        }
        if (hintOwner.get() != act || videoHint.isEmpty()) return;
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
        trackEntryFrame(view, start);
        originalRenderFrame = start;
        if (storySheet.get() != null) {
            // The player owns its reduced picture inside the original buffer.
            // Map that region once and leave its decoder viewport untouched.
            sheetViewport = new Rect(start);
            entryRenderFrame = new Rect(end);
            return;
        }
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
            if (PIP.active() || act.isInPictureInPictureMode()) { a.cancel(); return; }
            entryRenderFrame = evaluator.evaluate((float)a.getAnimatedValue(), start, end);
            XposedHelpers.callMethod(context, "setDisplayViewPort", entryRenderFrame);
        });
        anim.start();
    }

    private static void trackEntryFrame(SurfaceView view, Rect picture) {
        entryRenderFrame = picture;
        sourceRootWidth = view.getRootView().getWidth();
        sourceRootHeight = view.getRootView().getHeight();
        view.addOnLayoutChangeListener(APERTURE_LAYOUT);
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
            if (!PIP.active() && original != null && previous != null && held.isAttachedToWindow()) {
                try {
                    XposedHelpers.callMethod(previous, "setDisplayViewPort", original);
                } catch (RuntimeException | LinkageError released) {
                    // The renderer can already be gone. Still restore the controller and page.
                }
            }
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
                if (!PIP.active()) return;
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
        if (PIP.active() && entryVideo != source && source.isAttachedToWindow()) {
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
        if (PIP.active() || !bridgeEnabled() || !PipConstants.isBiliFamilyPackage(targetPkg)
                || listening || act == null || act != currentPlayer()) return;
        Activity pending = preparingEntry.get();
        if (pending != act) {
            if (pending != null) restoreEntryChrome();
            preparingEntry = new WeakReference<>(act);
            MAIN_HANDLER.postDelayed(RESTORE_CANCELED_ENTRY, 1500);
        }
        if (PipConstants.isBiliLiveRoom(targetPkg, act.getClass().getName())) {
            // Capture the visible output before the room shrinks. Afterwards the
            // normal top margin can put the entire player below the new window.
            View visible = findLargestVideoView(act.findViewById(android.R.id.content));
            if (visible != null) liveEntryVideo = new WeakReference<>(visible);
            return;
        }
        holdVideoBuffer(act);
        android.app.Dialog sheet = storySheet.get();
        if (sheet != null && sheet.isShowing()) concealStorySheet(sheet);
        if (entryChrome.get() != null) return;
        int rootId = act.getResources().getIdentifier("story_activity_root", "id", act.getPackageName());
        View story = rootId == 0 ? null : act.findViewById(rootId);
        if (story == null) return;
        int id = act.getResources().getIdentifier("video_controller", "id", act.getPackageName());
        View chrome = id == 0 ? null : story.findViewById(id);
        if (chrome == null || !chrome.isShown()) return;
        entryChromeAlpha = chrome.getAlpha();
        entryChrome = new WeakReference<>(chrome);
        chrome.setAlpha(0f);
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
                    if (PIP.active() || storySheet.get() != dialog || activePlayerActivityRef.get() != act) return;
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
                        if (!PIP.active() && entryVideo == null && activePlayerActivityRef.get() == act) syncAutoPipParamsDeferred(isPlaybackActive(act));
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
                        if (p.thisObject == currentPlayer() && bridgeEnabled()
                                && PipConstants.BILI_PACKAGE.equals(targetPkg) && !listening)
                            lastPipAttemptMs = SystemClock.uptimeMillis();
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
                    if (PIP.owns(act) && act.isInPictureInPictureMode()) {
                        Object entry = PIP.token();
                        View content = act.findViewById(android.R.id.content);
                        if (content != null) content.post(() -> {
                            if (PIP.current(entry) && act.isInPictureInPictureMode()) {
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
                    if ((PIP.active() && !PIP.owns(act)) || isGhostResumed(act)) {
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
                    reconcilePipExit();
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
                        return;
                    }
                    if (PIP.active() && !PIP.owns(act)) return;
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
                                if (PipConstants.BILI_PACKAGE.equals(targetPkg))
                                    PipBridgeLifecycle.rememberPrevious(act, prevAct);
                                if (!prevAct.isFinishing() && !prevAct.isDestroyed()
                                        && !prevAct.isInPictureInPictureMode()) {
                                    syncAutoPipParams(prevAct, false);
                                }
                                lastIjkVideoWidth = 0;
                                lastIjkVideoHeight = 0;
                                lastLoggedPipRatio = null;
                            }
                            lastIntraAppLaunchMs = 0L;
                            intraAppLaunchingActRef = new WeakReference<>(null);
                            cancelResumeCheck();
                            wasPlayingBeforePip = false;
                            userPausedInPip = false;
                            lastBackgroundTransitionMs = 0L;
                        }
                        activePlayerActivityRef = new WeakReference<>(act);
                        // Check the visible output after layout, not the old decoder at resume.
                        syncAutoPipParamsDeferred(true);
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
                    if (hasFocus) reconcilePipExit();
                    if (hasFocus && !PIP.active()) clearGhostResumed(act);
                    if (PIP.owns(act) && act.isInPictureInPictureMode()) {
                        Object entry = PIP.token();
                        invalidatePipLayoutCache();
                        if (liveLayout != null) return;
                        reassertPipIsolation(act);
                        final View content = act.findViewById(android.R.id.content);
                        if (content != null) {
                            syncVideoViewViewportAndCenter(content, findLargestVideoView(content), false);
                            content.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (PIP.current(entry) && act.isInPictureInPictureMode()) {
                                        reassertPipIsolation(act);
                                        syncVideoViewViewportAndCenter(
                                                content, findLargestVideoView(content), false);
                                    }
                                }
                            });
                        }
                        return;
                    }
                    if (hasFocus && preparingEntry.get() == act && !act.isInPictureInPictureMode()) cancelPipEntry();
                    if (bridgeEnabled() && !PIP.active() && hasFocus && !isGhostResumed(act) && isPlayerActivity(act) && !act.isInPictureInPictureMode()) {
                        watchListenMode(act);
                        updateListenMode();
                        activePlayerActivityRef = new WeakReference<>(act);
                        syncAutoPipParamsDeferred(true);
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    PipBridgeSession.Pause closed = closedPlayback;
                    if (closed != null && closed.page(param.thisObject)
                            && ((MotionEvent)param.args[0]).getActionMasked() == MotionEvent.ACTION_DOWN)
                        closedPlayback = null;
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
                    if (PIP.active() || !isPlayerActivity(act)) return;
                    if (isIntraAppLaunchInFlight(act)) {
                        return;
                    }
                    activePlayerActivityRef = new WeakReference<>(act);
                    reloadConfig();
                    PipConfig cfg = config;
                    if (!cfg.globalEnabled || !cfg.fallbackNativePip) {
                        return;
                    }
                    if (!act.isInPictureInPictureMode()) {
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
                boolean entered = (Boolean) param.args[0];
                if (!entered) {
                    if (preparingEntry.get() == act) cancelPipEntry();
                    else exitBridgePipState(act, false, true);
                    return;
                }
                if (PIP.owns(act) || !isPlayerActivity(act)) return;
                reloadConfig();
                if (!bridgeEnabled()) return;
                Activity previous = PIP.owner();
                if (previous != null) exitBridgePipState(previous, false, false);
                if (preparingEntry.get() == act) {
                    preparingEntry.clear();
                    MAIN_HANDLER.removeCallbacks(RESTORE_CANCELED_ENTRY);
                } else if (preparingEntry.get() != null) restoreEntryChrome();
                activePlayerActivityRef = new WeakReference<>(act);
                selectVisiblePlayer();
                lastPipEnteredUptimeMs = SystemClock.uptimeMillis();
                queryUserDanmakuVisible(act);
                PIP.enter(act);
                android.app.Dialog sheet = storySheet.get();
                if (sheet != null && sheet.isShowing()) concealStorySheet(sheet);
                syncGlassSession(act, true);
                loggedAutoPauseGuard = false;
                loggedAudioFocusAbandonSuppress = false;
                loggedChronosPauseSuppress = false;
                // Keep a suppressed START paired with its PAUSE/STOP across reparenting.
                loggedManualMediaPause = false;
                userPausedInPip = false;
                playbackCompletedInPip = false;
                boolean shouldKeepPlaying = wasPlayingBeforePip
                        || isPlaybackActive(act)
                        || (SystemClock.uptimeMillis() - lastPlayingUptimeMs) < 3000L;
                wasPlayingBeforePip = shouldKeepPlaying;
                isolatePlayerContainerForPip(act);
                syncPipAspectRatioWhileInPip(act);
                syncMediaSessionState();
                if (!userDanmakuVisibleBeforePip) {
                    XposedBridge.log(TAG + "Danmaku was OFF before PiP; preserving hidden state");
                }
                if (liveLayout == null) applyChronosPipConfig(true);
                AppPipHook.applyExternalVideoSurfaceVote(
                        activeIjkSurfaceRef.get(), getIjkFps(), true, "IjkMediaPlayer");
                if (shouldKeepPlaying) resumeOnEntry();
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
                        cancelResumeCheck();
                        if (PIP.active()) {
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
                    if (!PipBridgeLifecycle.hasGhost() || !(param.thisObject instanceof Activity)) {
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
                            if (liveLayout == null && param.thisObject instanceof Activity && pinned((Activity) param.thisObject)) {
                                final Activity act = (Activity) param.thisObject;
                                Object entry = PIP.token();
                                invalidatePipLayoutCache();
                                reassertPipIsolation(act);
                                final View content = act.findViewById(android.R.id.content);
                                if (content != null) {
                                    View videoView = findLargestVideoView(content);
                                    syncVideoViewViewportAndCenter(content, videoView, false);
                                    content.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (PIP.current(entry) && pinned(act)) {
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
                        PipBridgeSession.Pause closed = closedPlayback;
                        if (closed != null && closed.page(param.thisObject)) closedPlayback = null;
                        if (param.thisObject == listenHost.get()) watchListenMode(null);
                        if (param.thisObject == preparingEntry.get()) cancelPipEntry();
                        clearGhostResumed((Activity) param.thisObject);
                    }
                    if (param.thisObject == activePlayerActivityRef.get()) {
                        Activity act = (Activity)param.thisObject;
                        exitBridgePipState(act, false, false);
                        activePlayerActivityRef = new WeakReference<>(null);
                    }
                }
            });
        } catch (Throwable ignored) {}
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
            Rational video = AppPipHook.lastVideoRatio();
            if (video != null) {
                vw = video.getNumerator();
                vh = video.getDenominator();
            }
        }
        boolean measured = vw > 0 && vh > 0;
        if (!measured) {
            // During rotation the SurfaceView can still span the whole old display.
            // The last accepted aspect belongs to one activity and playback only.
            Activity act = activePlayerActivityRef.get();
            if (entryVideo != null || PIP.owns(act)) {
                Rational previous = submittedFor(act);
                if (previous != null) return PipAspect.measured(previous.getNumerator(),
                        previous.getDenominator(), config.globalEnabled && config.unlockAspectRatio);
            }
            if (cachedVideoView != null) {
                vw = cachedVideoView.getWidth();
                vh = cachedVideoView.getHeight();
            }
        }
        if (vw <= 0 || vh <= 0) {
            vw = 16;
            vh = 9;
        }
        // A transient layout alone does not justify an extended aspect.
        return PipAspect.measured(vw, vh, measured && config.globalEnabled && config.unlockAspectRatio);
    }

    private static void syncPipAspectRatioWhileInPip(Activity act) {
        if (!bridgeEnabled() || act == null || act.isFinishing()
                || act.isDestroyed() || !act.isInPictureInPictureMode()) {
            return;
        }
        try {
            Rational rational = buildAspectRational();
            if (rational.equals(submittedFor(act))) return;
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setSeamlessResizeEnabled(true);
            }
            rational = submitPipParams(act, builder, rational, false);
            rememberSubmittedAspect(act, rational);
            invalidatePipLayoutCache();
            if (lastLoggedPipRatio == null || !lastLoggedPipRatio.equals(rational)) {
                lastLoggedPipRatio = rational;
                XposedBridge.log(TAG + "Updated PiP aspect ratio: " + rational);
            }
        } catch (Throwable ignored) {}
    }

    private static Rational submittedFor(Activity act) {
        return act != null && aspectOwner.get() == act && submittedGeneration == playbackGeneration
                ? submittedAspect : null;
    }

    private static void rememberSubmittedAspect(Activity act, Rational ratio) {
        aspectOwner = new WeakReference<>(act);
        submittedGeneration = playbackGeneration;
        submittedAspect = ratio;
    }

    // Only retry our own extended request, once. Never modify a host app's Builder.
    private static Rational submitPipParams(Activity act, PictureInPictureParams.Builder builder,
                                            Rational ratio, boolean enter) {
        // Keep the exact submitted value. Params.getAspectRatio() returned a float on API 31/32.
        try {
            return submitOnce(act, builder.setAspectRatio(ratio).build(), enter) ? ratio : null;
        } catch (IllegalArgumentException rejected) {
            Rational safe = PipAspect.rejected(ratio);
            if (safe == null) throw rejected;
            return submitOnce(act, builder.setAspectRatio(safe).build(), enter) ? safe : null;
        }
    }

    private static boolean submitOnce(Activity act, PictureInPictureParams params, boolean enter) {
        if (enter) return act.enterPictureInPictureMode(params);
        submittingParams.set(true);
        try {
            act.setPictureInPictureParams(params);
            return true;
        } finally {
            submittingParams.remove();
        }
    }

    private static void syncAutoPipParamsDeferred(final boolean playing) {
        if (!bridgeEnabled()) return;
        MAIN_HANDLER.removeCallbacksAndMessages(AUTO_PIP_SYNC);
        WeakReference<Activity> owner = activePlayerActivityRef;
        long generation = playbackGeneration;
        Runnable sync = () -> {
            Activity act = owner.get();
            if (act != null && act == activePlayerActivityRef.get() && generation == playbackGeneration)
                syncAutoPipParams(act, playing);
        };
        MAIN_HANDLER.postDelayed(sync, AUTO_PIP_SYNC, 0L);
        if (playing) MAIN_HANDLER.postDelayed(sync, AUTO_PIP_SYNC, 350L);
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
                    .setAutoEnterEnabled(autoEnter)
                    .setSeamlessResizeEnabled(true);
            if (autoEnter) {
                setVisibleVideoHint(act, builder, rational);
            }
            rational = submitPipParams(act, builder, rational, false);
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
                if (act != null && act.hasWindowFocus() && !PIP.active() && !act.isInPictureInPictureMode())
                    view.post(() -> {
                        if (view == watchedVideoViewport.get() && act == activePlayerActivityRef.get()
                                && act.hasWindowFocus() && !PIP.active()) syncAutoPipParams(act, isPlaybackActive(act));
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

        try {
            Rational rational = buildAspectRational();
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setSeamlessResizeEnabled(true);
            }
            setVisibleVideoHint(act, builder, rational);
            rational = submitPipParams(act, builder, rational, true);
            boolean ok = rational != null;
            if (ok) {
                rememberSubmittedAspect(act, rational);
            } else {
                cancelPipEntry();
            }
            XposedBridge.log(TAG + "enterPictureInPictureMode(" + act.getClass().getSimpleName()
                    + ") -> " + ok + " ratio=" + rational);
        } catch (Throwable t) {
            cancelPipEntry();
            XposedBridge.log(TAG + "enterPictureInPictureMode failed: " + t);
        }
    }

    private static void cancelPipEntry() {
        if (PIP.active()) return;
        lastPipAttemptMs = 0L;
        wasPlayingBeforePip = false;
        lastBackgroundTransitionMs = 0L;
        PipBridgeLifecycle.endTransition();
        restoreEntryChrome();
    }

    private static void syncMediaSessionState() {
        syncMediaSessionStateWithPos(getIjkPosition());
    }

    // Preserve the original actions, queue item and position. The player did not
    // actually start, so the menu must still offer Play until the user requests it.
    private static PlaybackState pausedOnResume(MediaSession session, PlaybackState state) {
        PipBridgeSession.Pause blocked = blockedResume;
        if (blocked == null || !userPausedInPip || state == null || state.getState() != PlaybackState.STATE_PLAYING
                || !blocked.page(PIP.owner()) || !samePausedItem(blocked, session, state)) return state;
        return new PlaybackState.Builder(state)
                .setState(PlaybackState.STATE_PAUSED, state.getPosition(), 0f, SystemClock.elapsedRealtime()).build();
    }

    private static PlaybackState correctBiliPlaybackState(PlaybackState reported) {
        if (blockedResume != null) return pausedOnResume(MEDIA.soleApp(), reported);
        if (reported == null || reported.getState() != PlaybackState.STATE_PAUSED
                || !PIP.active() || !config.globalEnabled || !config.fallbackNativePip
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
        Object entry = PIP.token();
        if (entry == null) return;
        long generation = playbackGeneration;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN_HANDLER.post(() -> {
                if (PIP.current(entry) && playbackGeneration == generation) syncMediaSessionStateWithPos(posMs);
            });
            return;
        }
        Activity owner = PIP.owner();
        if (!bridgeEnabled() || owner == null || !owner.isInPictureInPictureMode()) {
            MEDIA.release();
            return;
        }
        if (MEDIA.hasApp()) {
            MEDIA.release();
            MediaSession app = MEDIA.soleApp();
            if (app != null && PipConstants.BILI_PACKAGE.equals(targetPkg)) {
                PlaybackState old = app.getController().getPlaybackState();
                PlaybackState current = correctBiliPlaybackState(old);
                if (current != old) app.setPlaybackState(current);
            }
            return;
        }
        Object player = activeIjkRef.get();
        MEDIA.publish(owner, player, generation, MAIN_HANDLER, new MediaSession.Callback() {
            private boolean current() {
                return PIP.current(entry) && bridgeEnabled() && !MEDIA.hasApp()
                        && generation == playbackGeneration && player == activeIjkRef.get();
            }
            @Override public void onPlay() {
                if (!current()) return;
                if (playbackCompletedInPip && isPlaybackNearEnd()) ijkSeekTo(0L);
                ijkStart();
            }
            @Override public void onPause() { if (current()) ijkPause(); }
            @Override public void onSeekTo(long pos) { if (current() && getIjkDuration() > 0) ijkSeekTo(pos); }
        }, isIjkPlaying(), posMs, getIjkDuration());
    }

    // -------------------------------------------------------------------------
    // Player Container Isolation (hides feed/comments/menus; keeps video/danmaku/subtitles)
    // -------------------------------------------------------------------------

    private static WeakReference<View> liveEntryVideo = new WeakReference<>(null);

    private static void isolatePlayerContainerForPip(final Activity act) {
        if (!pinned(act)) {
            return;
        }
        final View content = act.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) {
            return;
        }
        if (PipConstants.isBiliLiveRoom(targetPkg, act.getClass().getName())) {
            View output = liveEntryVideo.get();
            if (output == null) output = watchedVideoViewport.get();
            if (output == null || !output.isShown() || output.getRootView() != content.getRootView())
                output = findLargestVideoView(content);
            int id = act.getResources().getIdentifier("player_view_container", "id", act.getPackageName());
            liveLayout = BiliLiveLayout.create((ViewGroup)content, output, id, buildAspectRational());
            if (liveLayout != null) {
                liveLayout.attach();
                return;
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runIsolatePlayerContainer(content, true);
            attachPipContentLayoutListener(act, content);
        }
        final Object entry = PIP.token();
        content.post(new Runnable() {
            @Override
            public void run() {
                if (!PIP.current(entry) || !pinned(act)) {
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
                if (!PIP.current(entry) || !pinned(act)) {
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
                if (!pinned(act)) {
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
                    if (!pinned(act)) {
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
        st.origClip = v.getClipBounds();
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
        if (!PIP.active() || content == null || videoView == null) {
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
                if (!PIP.active()) return;
                SurfaceView view = (SurfaceView) param.thisObject;
                if (!CHECKED_VIEWPORT_RENDER_CLASSES.contains(view.getClass())) return;
                View content = viewportContent(view);
                if (content == null || !view.getHolder().getSurface().isValid()) return;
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

    static Rect computeAspectFitRect(int contentW, int contentH, Rational r) {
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
            getOrSnapshotLayoutState(videoView);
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
        if (!PIP.active() || awaitingEntryResize() || content == null || videoView == null) {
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
        boolean newView = cachedPipVideoViewRef.get() != videoView;
        boolean firstViewport = newView || lastAppliedViewportW <= 0 || lastAppliedViewportH <= 0;
        boolean sizeChanged = firstViewport || lastAppliedViewportW != targetW || lastAppliedViewportH != targetH;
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
            if (newView) {
                invalidatePipLayoutCache();
                cachedPipVideoViewRef = new WeakReference<>(videoView);
            }
            lastAppliedViewportW = targetW;
            lastAppliedViewportH = targetH;
            try {
                videoView.getClass().getMethod("updateViewPort", Rect.class);
                XposedHelpers.callMethod(videoView, "updateViewPort", new Rect(0, 0, targetW, targetH));
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {}
            if (sizeChanged) {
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
        if (!PIP.active() || awaitingEntryResize() || !(content instanceof ViewGroup)) {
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
        if (liveLayout != null || !pinned(act) || awaitingEntryResize()) {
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
                    if (st.origClip != null && st.view.getClipBounds() == null) st.view.setClipBounds(st.origClip);
                } catch (Throwable ignored) {}
            }
        }
        SAVED_LAYOUT_STATES.clear();

        if (!PIP.active()) {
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

    static View findLargestVideoView(View root) {
        return selectVideo(root, true);
    }

    static View findSlotVideo(ViewGroup slot) {
        return selectVideo(slot, false);
    }

    private static View selectVideo(View root, boolean visibleOnly) {
        final View[] best = {null};
        final int[] bestTier = {0};
        final long[] bestArea = {0L};
        scanVideoViews(root, best, bestTier, bestArea, visibleOnly);
        return best[0];
    }

    private static void scanVideoViews(View v, View[] best, int[] bestTier, long[] bestArea, boolean visibleOnly) {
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
            // A scrolling feed can retain a larger, VISIBLE neighbour outside the
            // viewport. Rank by the displayed portion, not the recycled view bounds.
            long area = (long) Math.max(1, v.getWidth()) * Math.max(1, v.getHeight());
            if (visibleOnly && v.isAttachedToWindow()) {
                Rect visible = new Rect();
                if (!v.getGlobalVisibleRect(visible)) return;
                area = (long) visible.width() * visible.height();
            }
            if (tier > bestTier[0] || (tier == bestTier[0] && area > bestArea[0])) {
                bestTier[0] = tier;
                bestArea[0] = area;
                best[0] = v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanVideoViews(vg.getChildAt(i), best, bestTier, bestArea, visibleOnly);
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

    private static void clearChronosItem() {
        MAIN_HANDLER.removeCallbacks(APPLY_CHRONOS_RESIZE);
        lastStoryRectFrame = lastOriginalFilterFrame = lastOriginalConfigFrame = lastPrePipSubtitleConfigFrame = null;
        lastPrePipSafeAreaFrame = null;
        lastPrePipVideoSizeFrame = lastChronosPlaybackFrame = null;
        prePipDanmakuBaseScale = -1;
        lastNonZeroPlaybackRate = 1f;
        lastSubtitlePixels = -1f;
        lastSubtitleScripts = null;
        onlineInfo = null;
        deliveredChronosVideoSize = null;
    }

    private static void hookChronosDanmaku(ClassLoader cl) {
        Class<?> chronosCls = XposedHelpers.findClassIfExists("com.bilibili.cron.ChronosEngine", cl);
        if (chronosCls == null) {
            return;
        }
        try {
            XC_MethodHook send = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!bridgeEnabled() || liveLayout != null || Boolean.TRUE.equals(SENDING_MODIFIED_CHRONOS.get())
                            || param.args.length < 2 || !(param.args[1] instanceof byte[])) return;
                    long ptr = param.args[0] instanceof Long ? (Long)param.args[0] : 0L;
                    if (param.thisObject == null || ptr == 0L) return;
                    if (param.thisObject != activeChronosRef.get() || activeChronosPtr != ptr) {
                        clearChronosItem();
                        activeChronosRef = new WeakReference<>(param.thisObject);
                        activeChronosPtr = ptr;
                    }
                    byte[] modified = processChronosMessage((byte[]) param.args[1], param);
                    if (modified != null) param.args[1] = modified;
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.getThrowable() != null || !PIP.active()) return;
                    ChronosVideoSizeDelivery sent = (ChronosVideoSizeDelivery) param.getObjectExtra("colorpip.size");
                    if (sent != null && sent.current()) deliveredChronosVideoSize = sent;
                }
            };
            XposedBridge.hookAllMethods(chronosCls, "nativeSendMessageAsync", send);
            XposedBridge.hookAllMethods(chronosCls, "nativeSendMessageSync", send);
            XposedBridge.log(TAG + "Hooked ChronosEngine JNI message pipeline");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookChronosDanmaku error: " + t);
        }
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
        return processChronosMessage(raw, null);
    }

    private static byte[] processChronosMessage(byte[] raw, XC_MethodHook.MethodHookParam call) {
        ChronosFrame frame = ChronosFrame.parse(raw);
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
                    return PIP.active() ? ChronosFrame.encode(frame, info.hiddenPayload) : null;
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
                        return ChronosFrame.encode(frame, root.toString());
                    }
                }
            } catch (Throwable ignored) {}
            return null;
        }

        boolean isVideoSizeMsg = text.contains("OnVideoSizeChanged");
        boolean hasSafeAreaKeys = text.contains("\"safeArea\"")
                || text.contains("\"safe_area\"")
                || text.contains("\"panelHeight\"")
                || text.contains("\"panel_height\"")
                || text.contains("ComponentsHeight");
        boolean settings = !isVideoSizeMsg && (text.contains("Danmaku") || text.contains("Subtitle")
                || text.contains("\"switchState\"") || text.contains("\"switch_state\"")
                || text.contains("\"screenOccupancy\"") || text.contains("\"screen_occupancy\"")
                || text.contains("\"blockBottom") || text.contains("\"block_bottom")
                || text.contains("\"subtitleConfig\"") || text.contains("\"subtitle_config\""));
        ChronosSettings changes = settings ? ChronosSettings.read(frame) : null;
        if (changes == null && !isVideoSizeMsg && !hasSafeAreaKeys) return null;
        boolean hasSubtitleKeys = changes != null && changes.subtitles != null;
        boolean trackChange = changes != null && (changes.tracks != null || changes.filters != null || changes.story != null);
        if (changes != null) {
            if (changes.enabled != null) {
                chronosDanmakuEnabled = changes.enabled;
                if (PIP.active() && !changes.enabled) userDanmakuVisibleBeforePip = false;
            }
            if (changes.story != null && PipConstants.BILI_PACKAGE.equals(targetPkg)
                    && (!PIP.active() || lastStoryRectFrame == null)) lastStoryRectFrame = changes.story;
            if (changes.tracks != null && (!PIP.active() || lastOriginalConfigFrame == null)) {
                lastOriginalConfigFrame = changes.tracks;
                if (changes.scale > .05 && changes.scale < 6) prePipDanmakuBaseScale = changes.scale;
            }
            if (changes.filters != null && (!PIP.active() || lastOriginalFilterFrame == null))
                lastOriginalFilterFrame = changes.filters;
            if (hasSubtitleKeys && (!PIP.active() || lastPrePipSubtitleConfigFrame == null))
                lastPrePipSubtitleConfigFrame = changes.subtitles;
        }
        if (!PIP.active()) {
            // Snapshot pre-PiP frames only when outside PiP so exit restore never uses PiP-mutated payloads
            if (isVideoSizeMsg) {
                lastPrePipVideoSizeFrame = frame;
            }
            if (hasSafeAreaKeys) {
                lastPrePipSafeAreaFrame = frame;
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
        if (hasSafeAreaKeys) {
            String layoutPatched = patchChronosPortraitLayoutJson(working);
            if (layoutPatched != null) {
                working = layoutPatched;
                modified = true;
            }
        }
        boolean allowDanmaku = trackChange
                && config.danmakuKeep && userDanmakuVisibleBeforePip;
        if (allowDanmaku || hasSubtitleKeys) {
            String cfgPatched = patchChronosConfigJson(working, true, allowDanmaku);
            if (cfgPatched != null) {
                working = allowDanmaku && PipConstants.BILI_PACKAGE.equals(targetPkg)
                        ? markChronosTrackMessage(cfgPatched, "colorpip_resize_config") : cfgPatched;
                modified = true;
            }
        }
        byte[] encoded = modified ? ChronosFrame.encode(frame, working) : null;
        if (isVideoSizeMsg && encoded != null && call != null && PipConstants.BILI_PACKAGE.equals(targetPkg)) {
            call.setObjectExtra("colorpip.size", new ChronosVideoSizeDelivery(
                    call.thisObject, (Long) call.args[0], working));
        }
        return encoded;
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
            if (posMs >= 0L && timeKey != null) {
                rateObj.put(timeKey, posMs);
            }
            if (rateObj.has("timestamp")) {
                rateObj.put("timestamp", System.currentTimeMillis());
            }
            byte[] encoded = ChronosFrame.encode(base, root.toString());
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

    // Success only means the JNI call returned. Never suppress a retry after a failed dispatch.
    private static boolean sendChronosFramePayload(Object engine, long ptr, ChronosFrame base, String json) {
        if (engine == null || ptr == 0L || base == null || json == null) return false;
        byte[] encoded = ChronosFrame.encode(base, json);
        if (encoded == null) return false;
        SENDING_MODIFIED_CHRONOS.set(Boolean.TRUE);
        try {
            XposedHelpers.callMethod(engine, "nativeSendMessageAsync", ptr, encoded, null);
            return true;
        } catch (Throwable ignored) {
            return false;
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
            if (payload != null) sendChronosVideoSize(engine, ptr, vsFrame, payload, enteringPip);
        }
        sendChronosOverlays(engine, ptr, enteringPip, enteringPip ? null : config);
        ChronosFrame saFrame = lastPrePipSafeAreaFrame;
        if (saFrame != null && saFrame.json != null) {
            String payload = enteringPip ? patchChronosPortraitLayoutJson(saFrame.json) : saFrame.json;
            if (payload != null) {
                sendChronosFramePayload(engine, ptr, saFrame, payload);
            }
        }
    }

    private static void sendChronosOverlays(Object engine, long ptr, boolean entering, PipConfig previous) {
        boolean apply = entering && userDanmakuVisibleBeforePip && config.danmakuKeep;
        boolean restore = previous != null && previous.danmakuKeep && userDanmakuVisibleBeforePip;
        ChronosFrame area = lastOriginalConfigFrame;
        ChronosFrame filter = lastOriginalFilterFrame;
        ChronosFrame subtitles = lastPrePipSubtitleConfigFrame;
        if (area != null && (apply || restore)) sendChronosSettings(engine, ptr, area, apply, apply);
        boolean avoid = apply && config.danmakuAvoidSubtitle;
        if (filter != null && (avoid || (restore && previous.danmakuAvoidSubtitle)))
            sendChronosSettings(engine, ptr, filter, avoid, avoid);
        sendChronosSubtitlePixels(engine, ptr, entering);
        if (subtitles != null) sendChronosSettings(engine, ptr, subtitles, entering, false);
        if (apply || restore) sendStoryRect(engine, ptr, apply);
    }

    private static void sendStoryRect(Object engine, long ptr, boolean apply) {
        ChronosFrame frame = lastStoryRectFrame;
        if (frame != null && storyPlayer(activePlayerActivityRef.get()))
            sendChronosSettings(engine, ptr, frame, apply, apply);
    }

    private static void sendChronosSettings(Object engine, long ptr, ChronosFrame frame,
                                            boolean inPip, boolean applyDanmaku) {
        String payload = inPip ? patchChronosConfigJson(frame.json, true, applyDanmaku) : frame.json;
        if (payload == null) return;
        if (inPip && applyDanmaku && PipConstants.BILI_PACKAGE.equals(targetPkg))
            payload = markChronosTrackMessage(payload, "colorpip_resize_config");
        sendChronosFramePayload(engine, ptr, frame, payload);
    }

    private static void sendChronosSubtitlePixels(Object engine, long ptr, boolean entering) {
        if (!PipConstants.BILI_PACKAGE.equals(targetPkg) || engine == null || ptr == 0L
                || engine != activeChronosRef.get() || ptr != activeChronosPtr) return;
        ChronosSubtitleLayout.Scripts scripts = ChronosSubtitleLayout.scripts(engine, ptr);
        if (scripts == null) return;
        boolean owner = engine == lastSubtitleEngine.get() && ptr == lastSubtitlePtr && scripts == lastSubtitleScripts;
        // A changed or missing package blocks new writes, but the engine we changed still needs its reset.
        if (!entering && (!owner || lastSubtitlePixels <= 0f)) return;
        ChronosFrame layout = lastPrePipSubtitleConfigFrame;
        View video = cachedPipVideoViewRef.get();
        if (layout == null || (entering && (video == null || lastAppliedViewportW <= 0))) return;
        float pixels = 0f;
        if (entering) {
            if (!Boolean.TRUE.equals(scripts.matched)) return;
            float desired = scaledOverlaySp(video, true) * video.getResources().getDisplayMetrics().density;
            // The native renderer can wrap cues. Bound font size by horizontal space so a
            // cue that needs two lines at maximum size fits similarly at the normal minimum.
            pixels = Math.round(Math.min(desired, lastAppliedViewportW * .046f) * chronosPixelScale() * 4) / 4f;
        }
        if (owner && pixels == lastSubtitlePixels) return;
        try {
            // Send only layout data. The native player's active language tracks remain untouched.
            JSONObject update = new JSONObject().put("method", "OnDanmakuConfigChanged")
                    .put("args", new JSONObject().put("subtitle_config",
                            new JSONObject().put("colorpip_subtitle_px", pixels)));
            long generation = playbackGeneration;
            if (!sendChronosFramePayload(engine, ptr, layout, update.toString())
                    || generation != playbackGeneration || engine != activeChronosRef.get() || ptr != activeChronosPtr
                    || scripts != ChronosSubtitleLayout.scripts(engine, ptr)) return;
            lastSubtitlePixels = pixels;
            lastSubtitleEngine = new WeakReference<>(engine);
            lastSubtitlePtr = ptr;
            lastSubtitleScripts = scripts;
            android.util.Log.d("ColorPiPCC", "Native subtitle viewport font=" + pixels + "px");
        } catch (org.json.JSONException ignored) {}
    }

    private static void sendChronosVideoSize(Object engine, long ptr, ChronosFrame frame, String payload, boolean entering) {
        long generation = playbackGeneration;
        if (sendChronosFramePayload(engine, ptr, frame, payload) && entering && PipConstants.BILI_PACKAGE.equals(targetPkg)
                && generation == playbackGeneration && engine == activeChronosRef.get() && ptr == activeChronosPtr) {
            deliveredChronosVideoSize = new ChronosVideoSizeDelivery(engine, ptr, payload);
        }
    }

    private static void syncChronosVideoSizeToPip() {
        if (!PIP.active() || cachedPipVideoViewRef.get() == null) {
            return;
        }
        Object engine = activeChronosRef.get();
        long ptr = activeChronosPtr;
        if (engine == null || ptr == 0L) return;
        sendChronosSubtitlePixels(engine, ptr, true);
        // Some players send layout and track settings without a separate size event.
        ChronosFrame vsFrame = lastPrePipVideoSizeFrame;
        String payload = vsFrame == null ? null : patchChronosVideoSizeJson(vsFrame.json);
        ChronosVideoSizeDelivery delivered = deliveredChronosVideoSize;
        if (payload != null && (delivered == null || !delivered.current() || !payload.equals(delivered.payload))) {
            sendChronosVideoSize(engine, ptr, vsFrame, payload, true);
        }
        ChronosFrame origFrame = lastOriginalConfigFrame;
        if (config.danmakuKeep && userDanmakuVisibleBeforePip) {
            if (origFrame != null) sendChronosSettings(engine, ptr, origFrame, true, true);
            sendStoryRect(engine, ptr, true);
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
            if (chronosCanvas != null && PIP.active()) {
                contentW = canvasWidth;
                contentH = canvasHeight;
            }
            boolean changed = screenW > 0 && density > 0f && patchVideoSizeRecursive(root, 0, contentW, contentH, screenW, density);
            JSONObject args = root.optJSONObject("args");
            if (PIP.active() && PipConstants.BILI_PACKAGE.equals(targetPkg) && args != null) {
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
        if (!config.danmakuAvoidSubtitle || !PipConstants.BILI_PACKAGE.equals(targetPkg)) return area;
        // Chronos can request tracks one frame before the player's first layout.
        // Use the font's upper bound until we know the actual line height.
        float lineFraction = PipSizing.MAX_SUBTITLE_LINE_FRACTION;
        View video = cachedPipVideoViewRef.get();
        if (video != null && lastAppliedViewportW > 0 && lastAppliedViewportH > 0) {
            float height = lastAppliedViewportH / video.getResources().getDisplayMetrics().density;
            lineFraction = scaledOverlaySp(video, true) / height;
        }
        return Math.min(area, 1f - 3.1f * lineFraction);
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
            // PiP changes the viewport, never the host player's fullscreen state.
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

    private static boolean storyPlayer(Activity activity) {
        return activity != null && PipConstants.BILI_PACKAGE.equals(targetPkg)
                && activity.getClass().getSimpleName().startsWith("Story");
    }

    // Chronos stores the Story toolbar offset independently of video geometry. Its
    // visible_rect is in logical units, multiplied by contentScale by the formatter.
    private static boolean fitStoryRect(JSONObject root) throws org.json.JSONException {
        if (!"OnDanmakuConfigChanged".equals(root.optString("method"))) return false;
        JSONObject args = root.optJSONObject("args");
        JSONObject rect = args == null ? null : args.optJSONObject("visible_rect");
        if (rect == null) return false;
        Activity owner = PIP.owner();
        if (!storyPlayer(owner)) return false;
        int width = chronosCanvas == null ? lastAppliedViewportW : canvasWidth;
        int height = chronosCanvas == null ? lastAppliedViewportH : canvasHeight;
        if (width <= 0 || height <= width) return false;
        JSONArray origin = rect.optJSONArray("origin"), size = rect.optJSONArray("size");
        if (origin == null || origin.length() != 2 || size == null || size.length() != 2
                || !(size.optDouble(0) > 0 && size.optDouble(1) > 0)) return false;
        float density = owner.getResources().getDisplayMetrics().density;
        float top = config.edgeGuard ? Math.min(6f, height / density / 16f) : 0f;
        origin.put(0, 0).put(1, (double) top);
        size.put(0, (double) width / density).put(1, (double) height / density - top);
        android.util.Log.d("ColorPiPTracks", "Story viewport=" + width + "x" + height + " topDp=" + top);
        return true;
    }

    private static String patchChronosConfigJson(String jsonStr, boolean forPip, boolean allowDanmaku) {
        try {
            JSONObject root = new JSONObject(jsonStr);
            boolean changed = patchJsonRecursive(root, 0, forPip, allowDanmaku);
            if (forPip && allowDanmaku) changed |= fitStoryRect(root);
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
                    // Do not invent missing flags or clear filters set by the player.
                    if (config.danmakuAvoidSubtitle) {
                        for (String key : ChronosSettings.BOTTOM_FILTERS) {
                            if (Boolean.FALSE.equals(obj.opt(key))) {
                                obj.put(key, true);
                                changed = true;
                            }
                        }
                    }
                    for (String occKey : ChronosSettings.OCCUPANCY) {
                        if (obj.has(occKey) && !obj.isNull(occKey)) {
                            float occupancy = pipDanmakuOccupancy();
                            obj.put(occKey, (double) occupancy);
                            android.util.Log.d("ColorPiPTracks", "area=" + config.danmakuArea
                                    + " occupancy=" + occupancy + " avoid=" + config.danmakuAvoidSubtitle
                                    + " viewport=" + lastAppliedViewportW + "x" + lastAppliedViewportH);
                            changed = true;
                        }
                    }
                }
                for (String bmKey : ChronosSettings.MARGINS) {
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
                for (String subKey : ChronosSettings.SUBTITLES) {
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
                    boolean dm = allowDanmaku && !"subtitle_config".equals(k) && !"subtitleConfig".equals(k);
                    if (patchJsonRecursive(child, depth + 1, forPip, dm)) {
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
