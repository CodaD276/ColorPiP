package com.local.colorpip.xposed;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.local.colorpip.core.ConfigSignals;
import com.local.colorpip.core.ProcessProbe;
import android.content.res.Configuration;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Looper;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * In-app hooks installed inside target video apps (and the ColorPiP sandbox):
 *  - Tracks active PiP window lifecycle via Activity.onPictureInPictureModeChanged
 *  - Probes real video fps / resolution / HDR transfer from MediaCodec
 *  - Applies per-layer soft frame-rate vote to video Surface in PiP when synergy is enabled
 *    (leaves background high-fps games and scrolling UI untouched)
 *  - Optionally lowers PiP HDR headroom (API 35+) while keeping full HDR in fullscreen
 *  - Optionally guards against AudioFocus loss pauses while watching in PiP
 */
public final class AppPipHook {

    private static final String TAG = ColorPiPHook.TAG + "[App] ";
    private static final float[] STANDARD_FPS = {23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f};

    private static final class CodecSession {
        WeakReference<Surface> surfaceRef = new WeakReference<>(null);
        volatile int width;
        volatile int height;
        String sourceTransfer;
        volatile String outputTransfer;

        String transfer() {
            // A video/raw report may describe a tone-mapped output. It cannot
            // erase HDR stream metadata or turn an unknown transfer into SDR.
            String output = outputTransfer;
            if (output == null || (sourceTransfer != null && !"SDR".equals(sourceTransfer)))
                return sourceTransfer;
            return output;
        }
        volatile float fps;
        long[] ptsSamples = new long[11];
        int sampleCount;
        boolean loggedSpec;
        volatile boolean appliedSurfaceRate;
        volatile boolean retired;
        volatile long lastFrameMs;
    }

    private static final class SubtitleBaseline {
        int textSizeType;
        float textSize;
        float bottomPaddingFraction;
        Float appliedSize, appliedPad;
        boolean observing;
    }

    private static String targetPkg;
    private static volatile PipConfig config = PipConfig.UNAVAILABLE;
    private static volatile boolean inPip;
    private static volatile WeakReference<Activity> pipActivityRef = new WeakReference<>(null);
    private static final class CodecBinding {
        final WeakReference<MediaCodec> codec;
        final CodecSession session;
        CodecBinding(MediaCodec codec, CodecSession session) {
            this.codec = new WeakReference<>(codec);
            this.session = session;
        }
    }
    private static volatile CodecBinding binding;
    private static volatile CodecSession activeVideo;
    private static volatile WeakReference<Surface> pipOutput = new WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<Window, Float> HDR_ORIGINAL = new WeakHashMap<>();
    private static final WeakHashMap<MediaCodec, CodecSession> CODEC_SESSIONS = new WeakHashMap<>();
    private static final WeakHashMap<View, SubtitleBaseline> SUBTITLE_VIEWS = new WeakHashMap<>();
    private static final WeakHashMap<View, float[]> SAVED_NATIVE_SUB_TRANS = new WeakHashMap<>();
    private static final WeakHashMap<Object, Float> DFM_CONTEXTS = new WeakHashMap<>();
    private static final WeakHashMap<Object, Float> DFM_APPLIED = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> APPLYING_DFM_SCALE = new ThreadLocal<>();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static volatile boolean lifecycleReady;
    private static WeakReference<View> pipEdgeGuardContentRef = new WeakReference<>(null);
    private static View.OnLayoutChangeListener pipEdgeGuardListener;
    private static boolean loggedDfmScale;

    private AppPipHook() {}

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }
        targetPkg = lpparam.packageName;
        reloadConfig();
        final boolean mainProcess = targetPkg.equals(lpparam.processName);
        XposedHelpers.findAndHookMethod(Instrumentation.class, "callApplicationOnCreate", Application.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        Application app = (Application)param.args[0];
                        boolean report = mainProcess && targetPkg.equals(app.getPackageName());
                        if (report) PipAspect.query(app);
                        ConfigSignals.register(app, new BroadcastReceiver() {
                            @Override public void onReceive(Context context, Intent intent) {
                                if (ProcessProbe.respond(this, intent, lifecycleReady,
                                        config != PipConfig.UNAVAILABLE, null, null,
                                        PipConstants.isBiliFamilyPackage(targetPkg)
                                                ? NativePipBridgeHook::videoEvidence : null)) return;
                                if (!ConfigSignals.trusted(this)) return;
                                String key = intent.getStringExtra(PipConstants.EXTRA_CHANGED_KEY);
                                if (key != null && key.startsWith(PipConstants.PREFIX_APP)
                                        && !key.startsWith(PipConstants.PREFIX_APP + targetPkg + ":")) return;
                                PipConfig previous = config;
                                reloadConfig();
                                Activity act = pipActivityRef.get();
                                if (inPip && act != null && (previous.globalEnabled != config.globalEnabled
                                        || previous.frameRateSynergy != config.frameRateSynergy
                                        || previous.suppressHdrHeadroom != config.suppressHdrHeadroom
                                        || previous.edgeGuard != config.edgeGuard
                                        || previous.hasPlaybackOverride != config.hasPlaybackOverride
                                        || previous.subtitleScalePct != config.subtitleScalePct
                                        || previous.danmakuKeep != config.danmakuKeep
                                        || previous.danmakuScalePct != config.danmakuScalePct)) {
                                    if (previous.globalEnabled && !config.globalEnabled) applyPipEffects(act, false);
                                    if (config.globalEnabled) applyPipEffects(act, true);
                                }
                                // Some YouTube activities consume the PiP callback before it reaches Activity.
                                if (!inPip && YouTubeCaptions.PACKAGE.equals(targetPkg)
                                        && (previous.globalEnabled != config.globalEnabled
                                        || previous.hasPlaybackOverride != config.hasPlaybackOverride)) {
                                    YouTubeCaptions.remeasure(null);
                                }
                                NativePipBridgeHook.onConfigChanged(config);
                            }
                        }, report ? ProcessProbe.ACTION : null);
                    }
                });
        boolean attached = hookActivityPipLifecycle();
        hookMediaCodec();
        hookSurfaceFrameRate();
        hookSubtitleViews(lpparam.classLoader);
        if (YouTubeCaptions.PACKAGE.equals(targetPkg)) YouTubeCaptions.install(lpparam.classLoader);
        hookDanmakuFlameMaster(lpparam.classLoader);
        PipBridgeAudio.install();
        lifecycleReady = attached;
        XposedBridge.log(TAG + "Installed hooks v" + PipConstants.MODULE_VERSION_NAME + " for " + targetPkg);
    }

    private static void reloadConfig() {
        config = HookPreferences.read(targetPkg);
    }

    static void leavePip(Activity act) {
        if (!inPip || act != pipActivityRef.get()) return;
        inPip = false;
        pipActivityRef = new WeakReference<>(null);
        applyPipEffects(act, false);
    }

    private static boolean hookActivityPipLifecycle() {
        XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                leavePip((Activity) param.thisObject);
            }
        });
        XC_MethodHook pipHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof Activity) || param.args == null || param.args.length == 0) {
                    return;
                }
                if (!(param.args[0] instanceof Boolean)) {
                    return;
                }
                boolean entered = (Boolean) param.args[0];
                Activity act = (Activity) param.thisObject;
                Activity previous = pipActivityRef.get();
                if (entered && inPip && act == previous) return;
                if (!entered) {
                    leavePip(act);
                    return;
                }
                if (previous != null) leavePip(previous);
                pipActivityRef = new WeakReference<>(act);
                inPip = true;
                reloadConfig();
                if (config.globalEnabled) applyPipEffects(act, true);
            }
        };
        boolean attached = false;
        try {
            attached = XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, pipHook) != null;
        } catch (Throwable ignored) {}
        try {
            attached |= XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, Configuration.class, pipHook) != null;
        } catch (Throwable ignored) {}
        return attached;
    }

    static boolean protectsVideoAudio() {
        return inPip && config.globalEnabled && config.audioFocusGuard && pipActivityRef.get() != null
                && (pipOutput.get() != null || NativePipBridgeHook.isBridgeActiveFor(pipActivityRef.get()))
                && !NativePipBridgeHook.hasMultipleAppSessions();
    }

    /** Match a decoder to the pinned view, not to the process's most recent frame. */
    private static void refreshOutput(Activity act) {
        View video = NativePipBridgeHook.findLargestVideoView(act.findViewById(android.R.id.content));
        Surface output = video instanceof SurfaceView ? ((SurfaceView)video).getHolder().getSurface() : null;
        Surface previous = pipOutput.get();
        if (previous == output) return;
        pipOutput = new WeakReference<>(output);
        if (output != null) {
            synchronized (CODEC_SESSIONS) {
                CodecSession best = null;
                for (CodecSession candidate : CODEC_SESSIONS.values()) {
                    if (!candidate.retired && candidate.surfaceRef.get() == output
                            && (best == null || candidate.lastFrameMs > best.lastFrameMs)) best = candidate;
                }
                activeVideo = best;
            }
        }
        if (previous != null) restoreSurfaceRate(previous, null);
        if (config.frameRateSynergy) refreshActiveSurfaceFrameRate();
    }

    private static void onDecoderChanged() {
        if (!inPip || !config.globalEnabled) return;
        WeakReference<Activity> current = pipActivityRef;
        MAIN.post(() -> {
            Activity act = current.get();
            if (act != null && current == pipActivityRef && config.globalEnabled && inPip) {
                refreshOutput(act);
                if (adaptiveCaptions()) applySubtitleScaling(act, true);
            }
        });
    }

    private static void applyPipEffects(Activity act, boolean enabled) {
        if (enabled) {
            refreshOutput(act);
            onDecoderChanged();
        } else {
            pipOutput = new WeakReference<>(null);
        }
        if (enabled) attachGenericNativeSubtitleEdgeGuard(act);
        else detachGenericNativeSubtitleEdgeGuard();
        applyHdrHeadroom(act, enabled && config.suppressHdrHeadroom);
        if (enabled && config.frameRateSynergy) refreshActiveSurfaceFrameRate();
        else restoreSurfaceRates();
        applySubtitleScaling(act, enabled);
        if (YouTubeCaptions.PACKAGE.equals(targetPkg)) YouTubeCaptions.remeasure(act);
        applyDanmakuFlameScale(enabled);
    }

    private static void applyHdrHeadroom(Activity act, boolean suppress) {
        if (Build.VERSION.SDK_INT < 35) return;
        Window window = act.getWindow();
        if (window == null) return;
        try {
            Float original = HDR_ORIGINAL.get(window);
            if (!suppress && original == null) return;
            float current = window.getDesiredHdrHeadroom();
            if (suppress && original == null && current != 1f) {
                window.setDesiredHdrHeadroom(1f);
                HDR_ORIGINAL.put(window, current);
            } else if (!suppress) {
                if (current == 1f) window.setDesiredHdrHeadroom(original);
                HDR_ORIGINAL.remove(window);
            }
        } catch (RuntimeException error) {
            XposedBridge.log(TAG + "HDR headroom: " + error);
        }
    }

    private static void hookMediaCodec() {
        XposedBridge.hookAllMethods(MediaCodec.class, "configure", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.getThrowable() != null || param.args.length < 2
                        || !(param.args[0] instanceof MediaFormat)) return;
                MediaCodec codec = (MediaCodec) param.thisObject;
                MediaFormat format = (MediaFormat) param.args[0];
                String mime = safeGetString(format, MediaFormat.KEY_MIME);
                Surface surface = (Surface) param.args[1];
                retireSession(codec);
                if (mime == null || !mime.startsWith("video/") || surface == null || !surface.isValid()) return;
                CodecSession session = configureSession(codec, surface, format);
                onDecoderChanged();
                maybeApplySessionSurfaceRate(session);
            }
        });
        XC_MethodHook release = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.getThrowable() == null) retireSession((MediaCodec) param.thisObject);
            }
        };
        XposedBridge.hookAllMethods(MediaCodec.class, "release", release);
        XposedBridge.hookAllMethods(MediaCodec.class, "reset", release);

        try {
            XposedHelpers.findAndHookMethod(
                    MediaCodec.class,
                    "setOutputSurface",
                    Surface.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaCodec) || param.args == null || param.args.length < 1) {
                                return;
                            }
                            Surface surface = (param.args[0] instanceof Surface) ? (Surface) param.args[0] : null;
                            if (surface != null && surface.isValid()) {
                                CodecSession session;
                                synchronized (CODEC_SESSIONS) {
                                    session = CODEC_SESSIONS.get((MediaCodec) param.thisObject);
                                }
                                if (session != null && param.getThrowable() == null && session.surfaceRef.get() != surface) {
                                    restoreSurfaceRate(session.surfaceRef.get(), session);
                                    session.surfaceRef = new WeakReference<>(surface);
                                    session.appliedSurfaceRate = false;
                                    onDecoderChanged();
                                    maybeApplySessionSurfaceRate(session);
                                }
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    MediaCodec.class,
                    "releaseOutputBuffer",
                    int.class,
                    long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaCodec) || param.args == null || param.args.length < 2) {
                                return;
                            }
                            CodecSession session = lookupSessionFast((MediaCodec) param.thisObject);
                            if (session == null) {
                                return;
                            }
                            if (param.getThrowable() != null || session.retired) return;
                            noteFrame(session);
                            if (session.fps <= 0f && param.args[1] instanceof Long) {
                                long ptsNs = (Long) param.args[1];
                                if (ptsNs > 0L && session.sampleCount < session.ptsSamples.length) {
                                    if (session.sampleCount == 0 || ptsNs > session.ptsSamples[session.sampleCount - 1]) {
                                        session.ptsSamples[session.sampleCount++] = ptsNs;
                                        if (session.sampleCount == session.ptsSamples.length) {
                                            session.fps = computeMedianFps(session.ptsSamples, session.sampleCount);
                                            if (session.fps > 0f && !session.loggedSpec) {
                                                session.loggedSpec = true;
                                                XposedBridge.log(TAG + targetPkg + " Video spec (PTS): "
                                                        + session.width + "x" + session.height
                                                        + " @ " + session.fps + "fps (" + session.transfer() + ")");
                                            }
                                            maybeApplySessionSurfaceRate(session);
                                        }
                                    }
                                }
                            } else if (inPip && config.globalEnabled && config.frameRateSynergy && session.fps > 0f && !session.appliedSurfaceRate) {
                                maybeApplySessionSurfaceRate(session);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "MediaCodec.releaseOutputBuffer hook error: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    MediaCodec.class,
                    "releaseOutputBuffer",
                    int.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaCodec) || param.args == null || param.args.length < 2) {
                                return;
                            }
                            if (!Boolean.TRUE.equals(param.args[1])) {
                                return;
                            }
                            CodecSession session = lookupSessionFast((MediaCodec) param.thisObject);
                            if (session == null) {
                                return;
                            }
                            if (param.getThrowable() != null || session.retired) return;
                            noteFrame(session);
                            if (inPip && config.globalEnabled && config.frameRateSynergy && session.fps > 0f && !session.appliedSurfaceRate) {
                                maybeApplySessionSurfaceRate(session);
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    MediaCodec.class,
                    "getOutputFormat",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaCodec) || !(param.getResult() instanceof MediaFormat)) {
                                return;
                            }
                            CodecSession session;
                            synchronized (CODEC_SESSIONS) {
                                session = CODEC_SESSIONS.get((MediaCodec) param.thisObject);
                            }
                            if (session != null) {
                                updateSessionFromFormat(session, (MediaFormat) param.getResult());
                                maybeApplySessionSurfaceRate(session);
                            }
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private static CodecSession lookupSessionFast(MediaCodec codec) {
        if (codec == null) {
            return null;
        }
        CodecBinding cached = binding;
        if (cached != null && cached.codec.get() == codec) return cached.session;
        synchronized (CODEC_SESSIONS) {
            CodecSession s = CODEC_SESSIONS.get(codec);
            if (s != null) binding = new CodecBinding(codec, s);
            return s;
        }
    }

    private static void retireSession(MediaCodec codec) {
        synchronized (CODEC_SESSIONS) {
            CodecSession old = CODEC_SESSIONS.remove(codec);
            if (old == null) return;
            old.retired = true;
            if (binding != null && binding.session == old) binding = null;
            if (activeVideo == old) {
                activeVideo = null;
            }
            restoreSurfaceRate(old.surfaceRef.get(), old);
        }
    }

    private static CodecSession configureSession(MediaCodec codec, Surface surface, MediaFormat fmt) {
        // configure starts a new stream. getOutputFormat may describe just a subset of it.
        CodecSession session = new CodecSession();
        session.surfaceRef = new WeakReference<>(surface);
        synchronized (CODEC_SESSIONS) {
            session.sourceTransfer = readTransfer(fmt);
            updateVideoSpec(session, fmt);
            // A feed can configure the next decoder while the visible player is paused.
            Surface output = pipOutput.get();
            if (activeVideo == null && (output == null || output == surface)) activeVideo = session;
            CODEC_SESSIONS.put(codec, session);
            binding = new CodecBinding(codec, session);
        }
        return session;
    }

    private static void noteFrame(CodecSession session) {
        session.lastFrameMs = SystemClock.uptimeMillis();
        Surface output = pipOutput.get();
        if (output == null || output == session.surfaceRef.get()) activeVideo = session;
    }

    private static String readTransfer(MediaFormat fmt) {
        String mime = safeGetString(fmt, MediaFormat.KEY_MIME);
        if (mime != null && mime.toLowerCase(Locale.ROOT).contains("dolby-vision")) return "Dolby Vision";
        if (fmt.containsKey("hdr10-plus-info")) return "HDR10+/Vivid";
        if (!fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER))
            return fmt.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) ? "HDR" : null;
        switch (safeGetInt(fmt, MediaFormat.KEY_COLOR_TRANSFER, -1)) {
            case MediaFormat.COLOR_TRANSFER_ST2084: return "HDR10/PQ";
            case MediaFormat.COLOR_TRANSFER_HLG: return "HLG";
            case MediaFormat.COLOR_TRANSFER_SDR_VIDEO: return "SDR";
            default: return "unknown";
        }
    }

    private static void updateSessionFromFormat(CodecSession s, MediaFormat fmt) {
        String transfer = readTransfer(fmt);
        if (transfer != null) s.outputTransfer = transfer;
        updateVideoSpec(s, fmt);
    }

    private static void updateVideoSpec(CodecSession s, MediaFormat fmt) {
        int w = safeGetInt(fmt, MediaFormat.KEY_WIDTH, 0);
        int h = safeGetInt(fmt, MediaFormat.KEY_HEIGHT, 0);
        int rot = safeGetInt(fmt, MediaFormat.KEY_ROTATION, 0);
        if (w > 0 && h > 0 && (rot == 90 || rot == 270)) {
            int tmp = w;
            w = h;
            h = tmp;
        }
        if (w > 0) {
            s.width = w;
        }
        if (h > 0) {
            s.height = h;
        }
        float fmtFps = safeGetFrameRate(fmt);
        if (fmtFps >= 10f && fmtFps <= 125f) {
            float fps = snapStandardFps(fmtFps);
            if (fps != s.fps) {
                restoreSurfaceRate(s.surfaceRef.get(), s);
                s.appliedSurfaceRate = false;
                s.fps = fps;
            }
            if (!s.loggedSpec && s.width > 0) {
                s.loggedSpec = true;
                XposedBridge.log(TAG + targetPkg + " Video spec: "
                        + s.width + "x" + s.height + " @ " + s.fps + "fps (" + s.transfer() + ")");
            }
        }
    }

    private static void refreshActiveSurfaceFrameRate() {
        synchronized (CODEC_SESSIONS) {
            for (CodecSession s : CODEC_SESSIONS.values()) {
                if (s != null && s.surfaceRef.get() == pipOutput.get()) {
                    s.appliedSurfaceRate = false;
                    maybeApplySessionSurfaceRate(s);
                }
            }
        }
    }

    private static void maybeApplySessionSurfaceRate(CodecSession s) {
        if (!inPip || !config.globalEnabled || !config.frameRateSynergy || s.retired
                || s.appliedSurfaceRate || s.fps < 15f || s.fps > 65f) return;
        Surface output = pipOutput.get();
        if (output != null && output == s.surfaceRef.get()) s.appliedSurfaceRate = vote(output, s.fps, s);
    }

    static boolean hasRecentFrameOn(Surface output, long maxAgeMs) {
        if (output == null || !output.isValid()) return false;
        synchronized (CODEC_SESSIONS) {
            for (CodecSession video : CODEC_SESSIONS.values()) {
                if (!video.retired && video.surfaceRef.get() == output && video.lastFrameMs > 0
                        && SystemClock.uptimeMillis() - video.lastFrameMs <= maxAgeMs) return true;
            }
        }
        return false;
    }

    static boolean hasRecentVideoCodecFrame(long maxAgeMs) {
        CodecSession video = activeVideo;
        long t = video != null && !video.retired ? video.lastFrameMs : 0L;
        return t > 0L && (SystemClock.uptimeMillis() - t) <= maxAgeMs;
    }

    static android.util.Rational lastVideoRatio() {
        CodecSession video = activeVideo;
        if (video == null || video.retired) return null;
        int width = video.width;
        int height = video.height;
        return width > 0 && height > 0 ? new android.util.Rational(width, height) : null;
    }

    // Surface identity matters: feed preload and the current player can render concurrently.
    static String surfaceTransfer(Surface surface) {
        if (surface == null || !surface.isValid()) return null;
        synchronized (CODEC_SESSIONS) {
            CodecSession match = null;
            for (CodecSession session : CODEC_SESSIONS.values()) {
                if (session.retired || session.surfaceRef.get() != surface) continue;
                if (match != null) return null;
                match = session;
            }
            return match == null ? null : match.transfer();
        }
    }

    static boolean isHdrSurface(Surface surface) {
        String transfer = surfaceTransfer(surface);
        return transfer != null && !"SDR".equals(transfer) && !"unknown".equals(transfer);
    }

    static void applyExternalVideoSurfaceVote(Surface surface, float fps, boolean activePip, String source) {
        if (!activePip || !inPip || !config.globalEnabled || !config.frameRateSynergy
                || surface == null || surface != pipOutput.get() || !surface.isValid()) {
            return;
        }
        float snapped = (fps >= 15f && fps <= 65f) ? snapStandardFps(fps) : 0f;
        if (snapped <= 0f) {
            return;
        }
        if (vote(surface, snapped, EXTERNAL_PLAYER)) {
            XposedBridge.log(TAG + targetPkg + " Applied PiP Surface vote (" + source + "): " + snapped + "Hz");
        }
    }

    private static final Object EXTERNAL_PLAYER = new Object();
    private static final WeakHashMap<Surface, Rate> RATES = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> OUR_RATE = new ThreadLocal<>();

    private static final class Rate {
        float fps;
        int compatibility = Surface.FRAME_RATE_COMPATIBILITY_DEFAULT;
        int strategy = Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS;
        Object owner;
    }

    private static boolean vote(Surface surface, float fps, Object owner) {
        if (surface == null || !surface.isValid()) return false;
        synchronized (RATES) {
            Rate rate = RATES.computeIfAbsent(surface, key -> new Rate());
            OUR_RATE.set(true);
            try {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                rate.owner = owner;
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            } finally {
                OUR_RATE.remove();
            }
        }
    }

    private static void restoreSurfaceRates() {
        synchronized (RATES) {
            for (Surface surface : RATES.keySet().toArray(new Surface[0])) restoreSurfaceRate(surface, null);
        }
    }

    private static void restoreSurfaceRate(Surface surface, Object owner) {
        synchronized (RATES) {
            Rate rate = RATES.get(surface);
            if (rate == null || rate.owner == null || (owner != null && rate.owner != owner)) return;
            rate.owner = null;
            if (!surface.isValid()) return;
            OUR_RATE.set(true);
            try {
                surface.setFrameRate(rate.fps, rate.compatibility, rate.strategy);
            } catch (RuntimeException unavailable) {
                XposedBridge.log(TAG + "Surface rate restore: " + unavailable);
            } finally {
                OUR_RATE.remove();
            }
        }
    }

    private static void hookSurfaceFrameRate() {
        XC_MethodHook observe = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(OUR_RATE.get()) || param.getThrowable() != null) return;
                Surface surface = (Surface) param.thisObject;
                synchronized (RATES) {
                    // An app vote supersedes ours, including clearFrameRate().
                    if (param.args.length == 0) {
                        RATES.remove(surface);
                    } else {
                        Rate rate = new Rate();
                        rate.fps = (Float) param.args[0];
                        rate.compatibility = (Integer) param.args[1];
                        if (param.args.length == 3) rate.strategy = (Integer) param.args[2];
                        RATES.put(surface, rate);
                    }
                }
            }
        };
        XposedBridge.hookAllMethods(Surface.class, "setFrameRate", observe);
        XposedBridge.hookAllMethods(Surface.class, "clearFrameRate", observe);
    }

    private static void hookSubtitleViews(ClassLoader cl) {
        for (String clsName : new String[]{
                "androidx.media3.ui.SubtitleView",
                "com.google.android.exoplayer2.ui.SubtitleView"}) {
            Class<?> svCls = XposedHelpers.findClassIfExists(clsName, cl);
            if (svCls == null) {
                continue;
            }
            try {
                XposedBridge.hookAllConstructors(svCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            registerSubtitleView((View) param.thisObject);
                        }
                    }
                });
                XposedBridge.log(TAG + targetPkg + " Hooked SubtitleView: " + clsName);
            } catch (NoSuchMethodError ignored) {
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hookSubtitleViews error (" + clsName + "): " + t);
            }
        }
    }

    // Registered once per standard SubtitleView, including views created after PiP entry.
    private static final View.OnAttachStateChangeListener SUBTITLE_ATTACH = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {
            Activity a = pipActivityRef.get();
            if (inPip && config.globalEnabled && a != null && a.getWindow() != null
                    && v.getRootView() == a.getWindow().getDecorView()) observeSubtitle(v, true);
        }

        @Override public void onViewDetachedFromWindow(View v) {
            observeSubtitle(v, false);
        }
    };

    private static final View.OnLayoutChangeListener SUBTITLE_LAYOUT = (v,l,t,r,b,ol,ot,or,ob) -> {
        if (inPip && config.globalEnabled && v.isAttachedToWindow()) observeSubtitle(v, true);
    };

    private static void registerSubtitleView(View view) {
        synchronized (SUBTITLE_VIEWS) {
            if (SUBTITLE_VIEWS.containsKey(view)) return;
            SUBTITLE_VIEWS.put(view, new SubtitleBaseline());
        }
        view.addOnAttachStateChangeListener(SUBTITLE_ATTACH);
    }

    private static void observeSubtitle(View view, boolean enabled) {
        SubtitleBaseline baseline;
        synchronized (SUBTITLE_VIEWS) { baseline = SUBTITLE_VIEWS.get(view); }
        if (baseline != null) updateSubtitle(view, baseline, enabled);
    }

    private static void applySubtitleScaling(Activity act, boolean enabled) {
        View root = enabled && act.getWindow() != null ? act.getWindow().getDecorView() : null;
        View[] views;
        synchronized (SUBTITLE_VIEWS) { views = SUBTITLE_VIEWS.keySet().toArray(new View[0]); }
        for (View view : views) {
            if (view != null && (!enabled || (view.isAttachedToWindow() && root == view.getRootView())))
                observeSubtitle(view, enabled);
        }
    }

    private static boolean adaptiveCaptions() {
        // A legacy playback override may represent an explicit 140% choice.
        return YouTubeCaptions.PACKAGE.equals(targetPkg) && !config.hasPlaybackOverride;
    }

    static boolean adaptiveCaptionWindow(View window) {
        if (!config.globalEnabled || !adaptiveCaptions()) return false;
        if (!inPip) return YouTubeCaptions.hasPinnedOwner(window);
        Activity owner = pipActivityRef.get();
        return owner != null && owner.getWindow() != null
                && window.getRootView() == owner.getWindow().getDecorView();
    }

    private static float subtitleTarget(View v, SubtitleBaseline b, int width, int height) {
        float requested = b.textSize * (config.subtitleScalePct / 100f);
        if (!adaptiveCaptions()) return requested;
        // Media3 fraction types use different reference heights, even with letterboxing.
        int unit = b.textSizeType == 0 ? height : b.textSizeType == 1 ? v.getHeight() : 1;
        float w = width, h = height;
        CodecSession video = activeVideo;
        Surface output = pipOutput.get();
        if (video != null && !video.retired && output != null && output == video.surfaceRef.get()) {
            int vw = video.width, vh = video.height;
            if (vw > 0 && vh > 0) {
                w = Math.min(w, height * ((float) vw / vh));
                h = Math.min(h, width * ((float) vh / vw));
            }
        }
        // Limit only our added magnification, never shrink the player's accessible font.
        // Fade out this limit over the transition from compact to expanded windows.
        float dp = Math.max(w, h) / v.getResources().getDisplayMetrics().density;
        float t = Math.max(0f, Math.min(1f, (dp - 240f) / 80f));
        float ceiling = Math.min(w / 16f, h / 10f) / unit;
        float compact = Math.min(requested, Math.max(b.textSize, ceiling));
        return compact + (requested - compact) * t * t * (3f - 2f * t);
    }

    private static void updateSubtitle(View view, SubtitleBaseline b, boolean enabled) {
        if (enabled != b.observing) {
            b.observing = enabled;
            if (enabled) view.addOnLayoutChangeListener(SUBTITLE_LAYOUT);
            else view.removeOnLayoutChangeListener(SUBTITLE_LAYOUT);
        }
        if (!enabled && b.appliedSize == null && b.appliedPad == null) return;
        int width = view.getWidth() - view.getPaddingLeft() - view.getPaddingRight();
        int height = view.getHeight() - view.getPaddingTop() - view.getPaddingBottom();
        if (enabled && (height <= 0 || width <= 0)) return;
        try {
            int type = XposedHelpers.getIntField(view, "defaultTextSizeType");
            float size = XposedHelpers.getFloatField(view, "defaultTextSize");
            if (b.appliedSize == null || size != b.appliedSize || type != b.textSizeType) {
                b.textSizeType = type;
                b.textSize = size;
                b.appliedSize = null;
            }
            if (type >= 0 && type <= 2 && Float.isFinite(size) && size > 0) {
                float target = enabled ? subtitleTarget(view, b, width, height) : b.textSize;
                if (target != size && Float.isFinite(target)) {
                    XposedHelpers.callMethod(view, "setTextSize", type, target);
                    b.appliedSize = target == b.textSize ? null : target;
                }
            }
            float pad = XposedHelpers.getFloatField(view, "bottomPaddingFraction");
            if (b.appliedPad == null || pad != b.appliedPad) {
                b.bottomPaddingFraction = pad;
                b.appliedPad = null;
            }
            if (!Float.isFinite(pad) || pad < 0f || pad > 1f) return;
            float targetPad = enabled && config.edgeGuard
                    ? Math.max(0.08f, Math.min(b.bottomPaddingFraction, 0.14f)) : b.bottomPaddingFraction;
            if (targetPad != pad) {
                XposedHelpers.callMethod(view, "setBottomPaddingFraction", targetPad);
                b.appliedPad = targetPad == b.bottomPaddingFraction ? null : targetPad;
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // No reliable original value on this player version.
        }
    }

    private static void attachGenericNativeSubtitleEdgeGuard(final Activity act) {
        detachGenericNativeSubtitleEdgeGuard();
        if (act == null || !config.edgeGuard || NativePipBridgeHook.isBridgeActiveFor(act)) {
            return;
        }
        final View content = act.findViewById(android.R.id.content);
        if (content == null) {
            return;
        }
        View.OnLayoutChangeListener listener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if ((right - left) == (oldRight - oldLeft) && (bottom - top) == (oldBottom - oldTop)) {
                    return;
                }
                if (inPip && act == pipActivityRef.get() && config.globalEnabled && config.edgeGuard && !NativePipBridgeHook.isBridgeActiveFor(act)) {
                    clampGenericNativeSubtitles(v);
                }
            }
        };
        content.addOnLayoutChangeListener(listener);
        pipEdgeGuardListener = listener;
        pipEdgeGuardContentRef = new WeakReference<>(content);
        content.post(new Runnable() {
            @Override
            public void run() {
                if (inPip && act == pipActivityRef.get() && config.globalEnabled && config.edgeGuard && !NativePipBridgeHook.isBridgeActiveFor(act)) {
                    clampGenericNativeSubtitles(content);
                }
            }
        });
    }

    private static void detachGenericNativeSubtitleEdgeGuard() {
        View prevContent = pipEdgeGuardContentRef.get();
        View.OnLayoutChangeListener prevListener = pipEdgeGuardListener;
        if (prevContent != null && prevListener != null) {
            try {
                prevContent.removeOnLayoutChangeListener(prevListener);
            } catch (Throwable ignored) {}
        }
        pipEdgeGuardContentRef = new WeakReference<>(null);
        pipEdgeGuardListener = null;
        synchronized (SAVED_NATIVE_SUB_TRANS) {
            for (Map.Entry<View, float[]> e : SAVED_NATIVE_SUB_TRANS.entrySet()) {
                View v = e.getKey();
                float[] orig = e.getValue();
                if (v != null) {
                    try {
                        if (v.getTranslationX() == orig[2]) v.setTranslationX(orig[0]);
                        if (v.getTranslationY() == orig[3]) v.setTranslationY(orig[1]);
                    } catch (Throwable ignored) {}
                }
            }
            SAVED_NATIVE_SUB_TRANS.clear();
        }
    }

    private static void clampGenericNativeSubtitles(View content) {
        if (content == null || content.getWidth() <= 0 || content.getHeight() <= 0) {
            return;
        }
        float density = (content.getResources() != null && content.getResources().getDisplayMetrics() != null)
                ? content.getResources().getDisplayMetrics().density : 3f;
        int contentW = content.getWidth();
        int contentH = content.getHeight();
        int safeX = Math.min(Math.round(6f * density), Math.max(2, contentW / 12));
        int safeTop = Math.min(Math.round(4f * density), Math.max(2, contentH / 16));
        int safeBottom = Math.min(Math.round(10f * density), Math.max(4, contentH / 10));
        int[] cLoc = new int[2];
        content.getLocationInWindow(cLoc);
        clampGenericNativeSubtitleTree(
                content, 0, new int[]{0}, cLoc, contentW, contentH, safeX, safeTop, safeBottom);
    }

    private static void clampGenericNativeSubtitleTree(
            View node, int depth, int[] visited, int[] cLoc,
            int contentW, int contentH, int safeX, int safeTop, int safeBottom) {
        if (node == null || depth > 10 || visited[0] >= 160 || node.getVisibility() != View.VISIBLE) {
            return;
        }
        visited[0]++;
        if (isGenericNativeSubtitleView(node) && node.getWidth() > 0 && node.getHeight() > 0) {
            int[] oLoc = new int[2];
            node.getLocationInWindow(oLoc);
            int ow = node.getWidth();
            int oh = node.getHeight();
            int relLeft = oLoc[0] - cLoc[0];
            int relTop = oLoc[1] - cLoc[1];
            int relRight = relLeft + ow;
            int relBottom = relTop + oh;
            float dx = 0f;
            float dy = 0f;
            if (oh <= contentH - safeTop - safeBottom) {
                if (relBottom > contentH - safeBottom) {
                    dy = (contentH - safeBottom) - relBottom;
                } else if (relTop < safeTop) {
                    dy = safeTop - relTop;
                }
            }
            if (ow <= contentW - safeX * 2) {
                if (relRight > contentW - safeX) {
                    dx = (contentW - safeX) - relRight;
                } else if (relLeft < safeX) {
                    dx = safeX - relLeft;
                }
            }
            if (Math.abs(dx) > 1f || Math.abs(dy) > 1f) {
                synchronized (SAVED_NATIVE_SUB_TRANS) {
                    float x = node.getTranslationX(), y = node.getTranslationY();
                    float[] pos = SAVED_NATIVE_SUB_TRANS.computeIfAbsent(node, key -> new float[]{x, y, x, y});
                    if (x != pos[2]) pos[0] = x;
                    if (y != pos[3]) pos[1] = y;
                    if (Math.abs(dx) > 1f) node.setTranslationX(pos[2] = x + dx);
                    if (Math.abs(dy) > 1f) node.setTranslationY(pos[3] = y + dy);
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                clampGenericNativeSubtitleTree(
                        vg.getChildAt(i), depth + 1, visited, cLoc,
                        contentW, contentH, safeX, safeTop, safeBottom);
            }
        }
    }

    private static boolean isGenericNativeSubtitleView(View v) {
        if (v == null || v instanceof EditText || v.isClickable()) {
            return false;
        }
        String cn = v.getClass().getName();
        if ("androidx.media3.ui.SubtitleView".equals(cn)
                || "com.google.android.exoplayer2.ui.SubtitleView".equals(cn)) {
            return false;
        }
        String lower = cn.toLowerCase(Locale.ROOT);
        if (lower.contains("button") || lower.contains("switch") || lower.contains("setting")) {
            return false;
        }
        return lower.contains("subtitle") || lower.contains("caption");
    }

    private static void hookDanmakuFlameMaster(ClassLoader cl) {
        Class<?> dfmCls = XposedHelpers.findClassIfExists(
                "master.flame.danmaku.danmaku.model.android.DanmakuContext", cl);
        if (dfmCls == null) {
            return;
        }
        try {
            XposedBridge.hookAllConstructors(dfmCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) {
                        try {
                            float base = XposedHelpers.getFloatField(param.thisObject, "scaleTextSize");
                            synchronized (DFM_CONTEXTS) { DFM_CONTEXTS.put(param.thisObject, base); }
                        } catch (RuntimeException | LinkageError ignored) {}
                    }
                }
            });
            XposedHelpers.findAndHookMethod(dfmCls, "setScaleTextSize", float.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(APPLYING_DFM_SCALE.get())
                            || param.thisObject == null || param.args == null || param.args.length == 0) {
                        return;
                    }
                    if (param.args[0] instanceof Float) {
                        float base = (Float) param.args[0];
                        if (base > 0.1f && base < 8f) {
                            synchronized (DFM_CONTEXTS) {
                                DFM_CONTEXTS.put(param.thisObject, base);
                                if (inPip && config.globalEnabled && config.danmakuKeep && config.danmakuScalePct != 100) {
                                    float scaled = base * (config.danmakuScalePct / 100f);
                                    param.args[0] = scaled;
                                    DFM_APPLIED.put(param.thisObject, scaled);
                                } else DFM_APPLIED.remove(param.thisObject);
                            }
                        }
                    }
                }
            });
            XposedBridge.log(TAG + targetPkg + " Hooked DanmakuFlameMaster DanmakuContext");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDanmakuFlameMaster error: " + t);
        }
    }

    private static void applyDanmakuFlameScale(boolean enteringPip) {
        enteringPip = enteringPip && config.danmakuKeep && config.danmakuScalePct != 100;
        synchronized (DFM_CONTEXTS) {
            if (DFM_CONTEXTS.isEmpty()) {
                return;
            }
            APPLYING_DFM_SCALE.set(Boolean.TRUE);
            try {
                for (Map.Entry<Object, Float> e : DFM_CONTEXTS.entrySet()) {
                    Object ctxObj = e.getKey();
                    Float base = e.getValue();
                    if (ctxObj == null || base == null) {
                        continue;
                    }
                    Float applied = DFM_APPLIED.get(ctxObj);
                    if (!enteringPip && applied == null) continue;
                    try {
                        float current = XposedHelpers.getFloatField(ctxObj, "scaleTextSize");
                        if (applied != null && current != applied) {
                            DFM_APPLIED.remove(ctxObj);
                            e.setValue(current);
                            continue;
                        }
                        float target = enteringPip ? (base * (config.danmakuScalePct / 100f)) : base;
                        if (target != current) XposedHelpers.callMethod(ctxObj, "setScaleTextSize", target);
                        if (enteringPip) DFM_APPLIED.put(ctxObj, target);
                        else DFM_APPLIED.remove(ctxObj);
                    } catch (RuntimeException | LinkageError ignored) {}
                }
                if (enteringPip && !loggedDfmScale) {
                    loggedDfmScale = true;
                    XposedBridge.log(TAG + targetPkg + " Scaled DanmakuFlameMaster -> " + config.danmakuScalePct + "%");
                }
            } finally {
                APPLYING_DFM_SCALE.remove();
            }
        }
    }

    private static float computeMedianFps(long[] pts, int count) {
        if (count < 4) {
            return 0f;
        }
        long[] diffs = new long[count - 1];
        int n = 0;
        for (int i = 1; i < count; i++) {
            long d = pts[i] - pts[i - 1];
            if (d > 4_000_000L && d < 200_000_000L) {
                diffs[n++] = d;
            }
        }
        if (n < 3) {
            return 0f;
        }
        Arrays.sort(diffs, 0, n);
        long medianNs = diffs[n / 2];
        float raw = 1_000_000_000f / medianNs;
        return snapStandardFps(raw);
    }

    private static float snapStandardFps(float raw) {
        float nearest = Math.round(raw * 10f) / 10f;
        float best = 0.6f;
        for (float std : STANDARD_FPS) {
            float error = Math.abs(raw - std);
            if (error <= best) {
                best = error;
                nearest = std;
            }
        }
        return nearest;
    }

    private static String safeGetString(MediaFormat fmt, String key) {
        try {
            return fmt.containsKey(key) ? fmt.getString(key) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int safeGetInt(MediaFormat fmt, String key, int def) {
        try {
            return fmt.containsKey(key) ? fmt.getInteger(key) : def;
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static float safeGetFrameRate(MediaFormat fmt) {
        try {
            if (!fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                return 0f;
            }
            try {
                return fmt.getFloat(MediaFormat.KEY_FRAME_RATE);
            } catch (ClassCastException ignored) {
                return (float) fmt.getInteger(MediaFormat.KEY_FRAME_RATE);
            }
        } catch (Throwable ignored) {
            return 0f;
        }
    }
}
