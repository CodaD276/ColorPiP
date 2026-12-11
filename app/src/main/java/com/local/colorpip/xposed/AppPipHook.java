package com.local.colorpip.xposed;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Looper;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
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
        int width;
        int height;
        String mime;
        String hdrType = "SDR";
        float fps;
        long[] ptsSamples = new long[11];
        int sampleCount;
        boolean loggedSpec;
        boolean appliedSurfaceRate;
    }

    private static final class SubtitleBaseline {
        int textSizeType = TypedValue.COMPLEX_UNIT_FRACTION;
        float textSize = 0.0533f;
        float bottomPaddingFraction = 0.08f;
    }

    private static XSharedPreferences prefs;
    private static String targetPkg;
    private static volatile PipConfig config = PipConfig.defaults();
    private static volatile boolean inPip;
    private static volatile WeakReference<Activity> pipActivityRef = new WeakReference<>(null);
    private static volatile WeakReference<Surface> activeVideoSurfaceRef = new WeakReference<>(null);
    private static volatile long lastVideoFrameMs;
    private static volatile int lastVideoWidth;
    private static volatile int lastVideoHeight;
    private static volatile String lastVideoHdrType = "SDR";
    private static final WeakHashMap<MediaCodec, CodecSession> CODEC_SESSIONS = new WeakHashMap<>();
    private static volatile WeakReference<MediaCodec> lastCodecRef = new WeakReference<>(null);
    private static volatile CodecSession lastCodecSession;
    private static final WeakHashMap<View, SubtitleBaseline> SUBTITLE_VIEWS = new WeakHashMap<>();
    private static final WeakHashMap<View, float[]> SAVED_NATIVE_SUB_TRANS = new WeakHashMap<>();
    private static final WeakHashMap<Object, Float> DFM_CONTEXTS = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> APPLYING_SUBTITLE_SCALE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> APPLYING_DFM_SCALE = new ThreadLocal<>();
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static WeakReference<View> pipEdgeGuardContentRef = new WeakReference<>(null);
    private static View.OnLayoutChangeListener pipEdgeGuardListener;
    private static boolean loggedSubtitleScale;
    private static boolean loggedDfmScale;

    private AppPipHook() {}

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
        if (!config.globalEnabled) {
            return;
        }

        hookActivityPipLifecycle();
        hookPipParamsGeneralization();
        hookMediaCodec();
        hookSurfaceFrameRate();
        hookSubtitleViews(lpparam.classLoader);
        hookDanmakuFlameMaster(lpparam.classLoader);
        hookAudioFocusGuard();
        XposedBridge.log(TAG + "Installed hooks for " + targetPkg);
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

    private static void hookActivityPipLifecycle() {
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
                if (entered == inPip && act == pipActivityRef.get()) {
                    return;
                }
                inPip = entered;
                reloadConfig();
                if (entered) {
                    pipActivityRef = new WeakReference<>(act);
                    applyHdrHeadroom(act, true);
                    refreshActiveSurfaceFrameRate();
                    applySubtitleScaling(act, true);
                    applyDanmakuFlameScale(true);
                    attachGenericNativeSubtitleEdgeGuard(act);
                } else {
                    detachGenericNativeSubtitleEdgeGuard();
                    applyHdrHeadroom(act, false);
                    clearSurfaceFrameRate(activeVideoSurfaceRef.get());
                    applySubtitleScaling(act, false);
                    applyDanmakuFlameScale(false);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, pipHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class, "onPictureInPictureModeChanged", boolean.class, Configuration.class, pipHook);
        } catch (Throwable ignored) {}
    }

    private static void hookPipParamsGeneralization() {
        if (Build.VERSION.SDK_INT < 31) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(
                    PictureInPictureParams.Builder.class,
                    "setAspectRatio",
                    Rational.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!config.globalEnabled || !config.unlockAspectRatio
                                    || param.args == null || param.args.length == 0
                                    || !(param.args[0] instanceof Rational)) {
                                return;
                            }
                            Rational r = (Rational) param.args[0];
                            if (r.isNaN() || r.isInfinite()
                                    || r.getDenominator() <= 0 || r.getNumerator() <= 0
                                    || lastVideoWidth <= 0 || lastVideoHeight <= 0) {
                                return;
                            }
                            float appRatio = r.floatValue();
                            float realRatio = (float) lastVideoWidth / (float) lastVideoHeight;
                            if ((appRatio >= 2.34f && realRatio > appRatio + 0.05f)
                                    || (appRatio <= 0.43f && realRatio < appRatio - 0.05f)) {
                                float clamped = Math.max(0.25f, Math.min(4.0f, realRatio));
                                param.args[0] = new Rational(Math.round(clamped * 1000f), 1000);
                            }
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private static void applyHdrHeadroom(Activity act, boolean enteringPip) {
        if (Build.VERSION.SDK_INT < 35 || act == null) {
            return;
        }
        try {
            Window w = act.getWindow();
            if (w == null) {
                return;
            }
            if (enteringPip && config.suppressHdrHeadroom) {
                w.setDesiredHdrHeadroom(1.0f);
                XposedBridge.log(TAG + targetPkg + ": suppressed PiP HDR headroom -> 1.0f");
            } else if (!enteringPip) {
                w.setDesiredHdrHeadroom(0.0f);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyHdrHeadroom error: " + t);
        }
    }

    private static void hookMediaCodec() {
        try {
            XposedHelpers.findAndHookMethod(
                    MediaCodec.class,
                    "configure",
                    MediaFormat.class,
                    Surface.class,
                    MediaCrypto.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof MediaCodec) || param.args == null || param.args.length < 2) {
                                return;
                            }
                            if (!(param.args[0] instanceof MediaFormat)) {
                                return;
                            }
                            MediaFormat fmt = (MediaFormat) param.args[0];
                            String mime = safeGetString(fmt, MediaFormat.KEY_MIME);
                            if (mime == null || !mime.startsWith("video/")) {
                                return;
                            }
                            Surface surface = (param.args[1] instanceof Surface) ? (Surface) param.args[1] : null;
                            if (surface == null || !surface.isValid()) {
                                return;
                            }
                            CodecSession session = getOrCreateSession((MediaCodec) param.thisObject);
                            session.surfaceRef = new WeakReference<>(surface);
                            activeVideoSurfaceRef = new WeakReference<>(surface);
                            updateSessionFromFormat(session, fmt);
                            if (session.fps > 0f) {
                                maybeApplySessionSurfaceRate(session);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "MediaCodec.configure hook error: " + t);
        }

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
                                if (session != null) {
                                    session.surfaceRef = new WeakReference<>(surface);
                                    session.appliedSurfaceRate = false;
                                    activeVideoSurfaceRef = new WeakReference<>(surface);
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
                            lastVideoFrameMs = SystemClock.uptimeMillis();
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
                                                        + " @ " + session.fps + "fps (" + session.hdrType + ")");
                                            }
                                            maybeApplySessionSurfaceRate(session);
                                        }
                                    }
                                }
                            } else if (inPip && config.frameRateSynergy && session.fps > 0f && !session.appliedSurfaceRate) {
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
                            lastVideoFrameMs = SystemClock.uptimeMillis();
                            if (inPip && config.frameRateSynergy && session.fps > 0f && !session.appliedSurfaceRate) {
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
        CodecSession cached = lastCodecSession;
        if (cached != null && codec == lastCodecRef.get()) {
            return cached;
        }
        synchronized (CODEC_SESSIONS) {
            CodecSession s = CODEC_SESSIONS.get(codec);
            if (s != null) {
                lastCodecRef = new WeakReference<>(codec);
                lastCodecSession = s;
            }
            return s;
        }
    }

    private static CodecSession getOrCreateSession(MediaCodec codec) {
        synchronized (CODEC_SESSIONS) {
            CodecSession s = CODEC_SESSIONS.get(codec);
            if (s == null) {
                s = new CodecSession();
                CODEC_SESSIONS.put(codec, s);
            }
            lastCodecRef = new WeakReference<>(codec);
            lastCodecSession = s;
            return s;
        }
    }

    private static void updateSessionFromFormat(CodecSession s, MediaFormat fmt) {
        String mime = safeGetString(fmt, MediaFormat.KEY_MIME);
        if (mime != null && !mime.isEmpty()) {
            s.mime = mime;
        }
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
        if (s.mime != null && s.mime.toLowerCase(Locale.ROOT).contains("dolby-vision")) {
            s.hdrType = "Dolby Vision";
        } else {
            boolean hasHdr10Plus = false;
            try {
                hasHdr10Plus = fmt.containsKey("hdr10-plus-info");
            } catch (Throwable ignored) {}
            if (hasHdr10Plus) {
                s.hdrType = "HDR10+/Vivid";
            } else {
                int ct = safeGetInt(fmt, MediaFormat.KEY_COLOR_TRANSFER, -1);
                if (ct == MediaFormat.COLOR_TRANSFER_ST2084) {
                    s.hdrType = "HDR10/PQ";
                } else if (ct == MediaFormat.COLOR_TRANSFER_HLG) {
                    s.hdrType = "HLG";
                }
            }
        }
        if (s.width > 0 && s.height > 0) {
            lastVideoWidth = s.width;
            lastVideoHeight = s.height;
        }
        lastVideoHdrType = s.hdrType;
        float fmtFps = safeGetFrameRate(fmt);
        if (fmtFps >= 10f && fmtFps <= 125f) {
            s.fps = snapStandardFps(fmtFps);
            if (!s.loggedSpec && s.width > 0) {
                s.loggedSpec = true;
                XposedBridge.log(TAG + targetPkg + " Video spec: "
                        + s.width + "x" + s.height + " @ " + s.fps + "fps (" + s.hdrType + ")");
            }
        }
    }

    private static void refreshActiveSurfaceFrameRate() {
        synchronized (CODEC_SESSIONS) {
            for (CodecSession s : CODEC_SESSIONS.values()) {
                if (s != null) {
                    s.appliedSurfaceRate = false;
                    maybeApplySessionSurfaceRate(s);
                }
            }
        }
    }

    private static void maybeApplySessionSurfaceRate(CodecSession s) {
        if (!inPip || !config.frameRateSynergy || s.fps < 15f || s.fps > 65f) {
            return;
        }
        Surface surface = s.surfaceRef.get();
        if (surface == null || !surface.isValid()) {
            return;
        }
        try {
            surface.setFrameRate(
                    s.fps,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            s.appliedSurfaceRate = true;
            XposedBridge.log(TAG + targetPkg + " Applied PiP Surface vote: " + s.fps + "Hz (per-layer soft)");
        } catch (Throwable ignored) {}
    }

    static boolean hasRecentVideoCodecFrame(long maxAgeMs) {
        long t = lastVideoFrameMs;
        return t > 0L && (SystemClock.uptimeMillis() - t) <= maxAgeMs;
    }

    static int getLastVideoWidth() {
        return lastVideoWidth;
    }

    static int getLastVideoHeight() {
        return lastVideoHeight;
    }

    static String getLastVideoHdrType() {
        return lastVideoHdrType;
    }

    static void applyExternalVideoSurfaceVote(Surface surface, float fps, boolean activePip, String source) {
        reloadConfig();
        if (!activePip || !config.globalEnabled || !config.frameRateSynergy || surface == null || !surface.isValid()) {
            return;
        }
        float snapped = (fps >= 15f && fps <= 65f) ? snapStandardFps(fps) : 0f;
        if (snapped <= 0f) {
            return;
        }
        activeVideoSurfaceRef = new WeakReference<>(surface);
        try {
            surface.setFrameRate(
                    snapped,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            XposedBridge.log(TAG + targetPkg + " Applied PiP Surface vote (" + source + "): " + snapped + "Hz");
        } catch (Throwable ignored) {}
    }

    private static void hookSurfaceFrameRate() {
        if (Build.VERSION.SDK_INT < 31) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(
                    Surface.class,
                    "setFrameRate",
                    float.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!inPip || !config.frameRateSynergy || param.args == null || param.args.length < 3) {
                                return;
                            }
                            if (param.args[2] instanceof Integer
                                    && ((Integer) param.args[2]) == Surface.CHANGE_FRAME_RATE_ALWAYS) {
                                param.args[2] = Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS;
                            }
                        }
                    });
        } catch (Throwable ignored) {}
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
                XposedHelpers.findAndHookMethod(
                        svCls,
                        "setTextSize",
                        int.class,
                        float.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (Boolean.TRUE.equals(APPLYING_SUBTITLE_SCALE.get())) {
                                    return;
                                }
                                if (!(param.thisObject instanceof View) || param.args == null || param.args.length < 2) {
                                    return;
                                }
                                int unit = (Integer) param.args[0];
                                float size = (Float) param.args[1];
                                updateSubtitleBaseline((View) param.thisObject, unit, size);
                            }
                        });
                XposedBridge.log(TAG + targetPkg + " Hooked SubtitleView: " + clsName);
            } catch (NoSuchMethodError ignored) {
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hookSubtitleViews error (" + clsName + "): " + t);
            }
        }
    }

    private static void registerSubtitleView(View view) {
        SubtitleBaseline b = new SubtitleBaseline();
        try {
            b.textSizeType = XposedHelpers.getIntField(view, "defaultTextSizeType");
            b.textSize = XposedHelpers.getFloatField(view, "defaultTextSize");
        } catch (Throwable ignored) {}
        try {
            b.bottomPaddingFraction = XposedHelpers.getFloatField(view, "bottomPaddingFraction");
        } catch (Throwable ignored) {}
        synchronized (SUBTITLE_VIEWS) {
            SUBTITLE_VIEWS.put(view, b);
        }
    }

    private static void updateSubtitleBaseline(View view, int unit, float size) {
        synchronized (SUBTITLE_VIEWS) {
            SubtitleBaseline b = SUBTITLE_VIEWS.get(view);
            if (b == null) {
                b = new SubtitleBaseline();
                SUBTITLE_VIEWS.put(view, b);
            }
            b.textSizeType = unit;
            b.textSize = size;
        }
    }

    private static void applySubtitleScaling(Activity act, final boolean enteringPip) {
        final int scalePct = config.subtitleScalePct;
        final boolean edgeGuard = config.edgeGuard;
        if (enteringPip && scalePct == 100 && !edgeGuard) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                synchronized (SUBTITLE_VIEWS) {
                    if (SUBTITLE_VIEWS.isEmpty()) {
                        return;
                    }
                    APPLYING_SUBTITLE_SCALE.set(Boolean.TRUE);
                    try {
                        for (Map.Entry<View, SubtitleBaseline> e : SUBTITLE_VIEWS.entrySet()) {
                            View v = e.getKey();
                            SubtitleBaseline b = e.getValue();
                            if (v == null || b == null || !v.isAttachedToWindow()) {
                                continue;
                            }
                            if (!enteringPip || scalePct != 100) {
                                float targetSize = enteringPip ? (b.textSize * (scalePct / 100f)) : b.textSize;
                                try {
                                    XposedHelpers.callMethod(v, "setTextSize", b.textSizeType, targetSize);
                                } catch (Throwable ignored) {}
                            }
                            if (!enteringPip || edgeGuard) {
                                float targetPad = enteringPip
                                        ? Math.max(0.08f, Math.min(b.bottomPaddingFraction, 0.14f))
                                        : b.bottomPaddingFraction;
                                try {
                                    XposedHelpers.callMethod(v, "setBottomPaddingFraction", targetPad);
                                } catch (Throwable ignored) {}
                            }
                        }
                        if (enteringPip && scalePct != 100 && !loggedSubtitleScale) {
                            loggedSubtitleScale = true;
                            XposedBridge.log(TAG + targetPkg + " Scaled Media3 SubtitleView -> " + scalePct + "%");
                        }
                    } finally {
                        APPLYING_SUBTITLE_SCALE.remove();
                    }
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else if (act != null) {
            act.runOnUiThread(task);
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
                if (inPip && config.edgeGuard && !NativePipBridgeHook.isBridgeActiveFor(act)) {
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
                if (inPip && config.edgeGuard && !NativePipBridgeHook.isBridgeActiveFor(act)) {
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
                if (v != null && orig != null && orig.length >= 2) {
                    try {
                        v.setTranslationX(orig[0]);
                        v.setTranslationY(orig[1]);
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
                    if (!SAVED_NATIVE_SUB_TRANS.containsKey(node)) {
                        SAVED_NATIVE_SUB_TRANS.put(
                                node, new float[]{node.getTranslationX(), node.getTranslationY()});
                    }
                }
                if (Math.abs(dx) > 1f) {
                    node.setTranslationX(node.getTranslationX() + dx);
                }
                if (Math.abs(dy) > 1f) {
                    node.setTranslationY(node.getTranslationY() + dy);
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
                        float base = 1.0f;
                        try {
                            Object val = XposedHelpers.getObjectField(param.thisObject, "scaleTextSize");
                            if (val instanceof Float && (Float) val > 0.1f) {
                                base = (Float) val;
                            }
                        } catch (Throwable ignored) {}
                        synchronized (DFM_CONTEXTS) {
                            DFM_CONTEXTS.put(param.thisObject, base);
                        }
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
                            }
                            if (inPip && config.danmakuKeep && config.danmakuScalePct != 100) {
                                param.args[0] = base * (config.danmakuScalePct / 100f);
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
        if (enteringPip && (!config.danmakuKeep || config.danmakuScalePct == 100)) {
            return;
        }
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
                    float target = enteringPip ? (base * (config.danmakuScalePct / 100f)) : base;
                    try {
                        XposedHelpers.callMethod(ctxObj, "setScaleTextSize", target);
                    } catch (Throwable ignored) {}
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

    private static void clearSurfaceFrameRate(Surface surface) {
        if (surface == null || !surface.isValid()) {
            return;
        }
        try {
            surface.setFrameRate(
                    0f,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
        } catch (Throwable ignored) {}
    }

    private static void hookAudioFocusGuard() {
        // Legacy AudioManager.requestAudioFocus(OnAudioFocusChangeListener, int, int)
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class,
                    "requestAudioFocus",
                    AudioManager.OnAudioFocusChangeListener.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 0
                                    && param.args[0] instanceof AudioManager.OnAudioFocusChangeListener) {
                                param.args[0] = wrapFocusListener(
                                        (AudioManager.OnAudioFocusChangeListener) param.args[0]);
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        // Modern AudioFocusRequest.Builder.setOnAudioFocusChangeListener
        try {
            XposedHelpers.findAndHookMethod(
                    AudioFocusRequest.Builder.class,
                    "setOnAudioFocusChangeListener",
                    AudioManager.OnAudioFocusChangeListener.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 0
                                    && param.args[0] instanceof AudioManager.OnAudioFocusChangeListener) {
                                param.args[0] = wrapFocusListener(
                                        (AudioManager.OnAudioFocusChangeListener) param.args[0]);
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    AudioFocusRequest.Builder.class,
                    "setOnAudioFocusChangeListener",
                    AudioManager.OnAudioFocusChangeListener.class,
                    Handler.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 0
                                    && param.args[0] instanceof AudioManager.OnAudioFocusChangeListener) {
                                param.args[0] = wrapFocusListener(
                                        (AudioManager.OnAudioFocusChangeListener) param.args[0]);
                            }
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private static AudioManager.OnAudioFocusChangeListener wrapFocusListener(
            final AudioManager.OnAudioFocusChangeListener orig) {
        if (orig == null || orig instanceof GuardedFocusListener) {
            return orig;
        }
        return new GuardedFocusListener(orig);
    }

    private static final class GuardedFocusListener implements AudioManager.OnAudioFocusChangeListener {
        private final AudioManager.OnAudioFocusChangeListener delegate;

        GuardedFocusListener(AudioManager.OnAudioFocusChangeListener delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onAudioFocusChange(int focusChange) {
            if (inPip && config.audioFocusGuard
                    && (focusChange == AudioManager.AUDIOFOCUS_LOSS
                    || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)) {
                XposedBridge.log(TAG + targetPkg + " Suppressed PiP AudioFocus loss: " + focusChange);
                return;
            }
            delegate.onAudioFocusChange(focusChange);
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
        for (float std : STANDARD_FPS) {
            if (Math.abs(raw - std) <= 0.6f) {
                return std;
            }
        }
        return Math.round(raw * 10f) / 10f;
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
