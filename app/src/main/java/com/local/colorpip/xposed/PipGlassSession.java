package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.animation.ValueAnimator;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipGlassProfile;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import de.robv.android.xposed.XposedHelpers;

/** Owns video child layers for the current PiP entry. Shell owns control shapes and icons. */
final class PipGlassSession implements TextureView.SurfaceTextureListener {
    static final String ACTION = "com.local.colorpip.PIP_GLASS_MENU";
    private static final String TAG = "ColorPiPSdrLens";
    private static volatile PipGlassSession active;
    private final Activity act;
    private final Supplier<Object> player;
    private final Supplier<Surface> current;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SurfaceView source;
    private Surface original, replacement;
    private Object ijk;
    private DecoderOutput output;
    private Object renderContext;
    private final Rect decoderBounds = new Rect();
    private SurfaceControlViewHost host;
    private SurfaceControlViewHost.SurfacePackage pack;
    private FrameLayout scene;
    private TextureView texture;
    private Surface pendingInput;
    private SdrGlassRenderer renderer;
    private boolean usesTaskFrame, returning, idleAfterFrame;
    private String staticReason;
    private final Runnable returnTimeout = this::rollbackReturn;
    private int returnGeneration;
    private final Runnable idle = this::returnToPlayer;
    private final Runnable settleSize = this::resizeOutput;
    private ResultReceiver frameSourceReply;
    private void reportFrameSource() {
        if (frameSourceReply == null || (staticReason == null && !usesTaskFrame && !shown)) return;
        Bundle info = new Bundle();
        String transfer = AppPipHook.surfaceTransfer(original);
        if (staticReason != null) info.putString("reason", staticReason);
        if (transfer != null) info.putString("format", transfer);
        info.putBoolean("allow_task_video", !opticsClosed && PipOptics.useDecoder(transfer, selectedQuality));
        frameSourceReply.send(staticReason != null ? PipOptics.STATIC
                : usesTaskFrame ? PipOptics.TASK : PipOptics.PLAYER, info);
    }
    private SurfaceControl dimLayer, videoLayer, decoderLayer;
    private boolean ownsFixedBuffer;
    private ValueAnimator dimAnimation;
    private float dimAlpha;
    private final PipConfig config;
    private PipGlassProfile glassProfile;
    private boolean opticsClosed;
    private int[] menuBounds;
    private float[] menuRoundness;
    private int menuWidth, menuHeight;
    private long revealStart;
    private int renderWidth,renderHeight;
    private boolean shown;
    private int frames;
    private int selectedQuality = -1;
    private ViewTreeObserver sourceObserver;
    private int layoutWidth, layoutHeight;
    private final ViewTreeObserver.OnPreDrawListener sourceLayout = () -> {
        int width = source.getWidth(), height = source.getHeight();
        if (active != this || width <= 0 || height <= 0
                || (width == layoutWidth && height == layoutHeight)) return true;
        layoutWidth = width;
        layoutHeight = height;
        if (dimLayer != null) try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            tx.setCrop(dimLayer, source.getHolder().getSurfaceFrame()).apply();
        }
        // The scene and the native video share a fixed SurfaceView buffer. Android
        // scales their parent in the same transaction as the PiP bounds change.
        if (renderer != null) {
            renderer.resize(width, height);
            ui.removeCallbacks(settleSize);
            ui.postDelayed(settleSize, 180);
        }
        applyMenu();
        return true;
    };
    private void fitTexture(int width,int height){
        if(renderWidth==0 || renderHeight==0)return;
        texture.setScaleX((float)width/renderWidth);
        texture.setScaleY((float)height/renderHeight);
    }
    // Resize the host texture only after the gesture settles. Decoder coordinates stay fixed.
    private void resizeOutput() {
        if (active != this || opticsClosed || renderer == null || layoutWidth < 1 || layoutHeight < 1) return;
        if (layoutWidth == renderWidth && layoutHeight == renderHeight) return;
        renderWidth = layoutWidth;
        renderHeight = layoutHeight;
        fitTexture(scene.getWidth(), scene.getHeight());
        texture.setLayoutParams(new FrameLayout.LayoutParams(renderWidth, renderHeight));
    }

    // The receiver and event order belong to a PiP entry, not its replaceable
    // renderer. Keep the receiver registered across a local surface restart.
    private MenuEvents menu;
    private static final class MenuEvents extends BroadcastReceiver {
        private final long sessionStart = SystemClock.elapsedRealtimeNanos();
        private long lastMenuEvent;

        @Override public void onReceive(Context ctx, Intent event) {
            PipGlassSession session = active;
            long sequence = event.getLongExtra("sequence", 0);
            if (session == null || session.menu != this
                    || !PipLensGeometry.accepts(sessionStart, lastMenuEvent, sequence)) return;
            lastMenuEvent = sequence;
            session.onMenu(event);
        }
    }

    private void onMenu(Intent event) {
        ui.removeCallbacks(idle);
        long start = event.getLongExtra("start_ms", SystemClock.uptimeMillis());
        if (event.hasExtra("exit_fade_ms")) {
            long duration = event.getLongExtra("exit_fade_ms", 0);
            menuBounds = null;
            idleAfterFrame = false;
            frameSourceReply = null;
            fadeDim(false, start, duration);
            if (renderer != null) renderer.conceal(start, duration);
            if (!usesTaskFrame && staticReason == null && source != null)
                ui.postDelayed(idle, duration + PipOptics.IDLE_MS);
            return;
        }
        int[] bounds = event.getIntArrayExtra("bounds");
        int width = event.getIntExtra("width", 0), height = event.getIntExtra("height", 0);
        if (bounds == null || bounds.length > 24 || bounds.length % 4 != 0 || width <= 0 || height <= 0) return;
        idleAfterFrame = false;
        boolean newMenu = revealStart != start;
        frameSourceReply = event.getParcelableExtra("frame_source_reply");
        boolean entering = menuBounds == null;
        menuBounds = bounds;
        menuRoundness = event.getFloatArrayExtra("roundness");
        boolean sampled = glassProfile.samplesVideo();
        glassProfile = PipGlassProfile.fromValues(event.getIntArrayExtra("glass_profile"), glassProfile);
        menuWidth = width;
        menuHeight = height;
        revealStart = start;
        if (returning) return; // finishReturn will reopen if still requested.
        if (source != null && ijk != null && (sampled != glassProfile.samplesVideo()
                || (entering && needsNewOutput()))) {
            restart();
            return;
        }
        if (source == null) {
            if (bounds.length > 0) open();
            return;
        }
        if (entering || newMenu) reportFrameSource();
        if (entering) fadeDim(true, start, PipOptics.REVEAL_MS);
        applyMenu();
    }

    private boolean needsNewOutput() {
        return staticReason != null || selectedQuality != representation(ijk) || protection() != null
                || (usesTaskFrame && !opticsClosed && output != null && plainSdr(selectedQuality) && playing());
    }

    private void applyMenu() {
        if (menuBounds == null || source == null || usesTaskFrame || !shown || renderer == null) return;
        int w = source.getWidth(), h = source.getHeight();
        PipLensGeometry regions = PipLensGeometry.map(menuBounds, menuWidth, menuHeight, w, h, menuRoundness);
        renderer.reveal(regions, glassProfile, revealStart, PipOptics.REVEAL_MS);
        Log.d(TAG, "glass controls=" + regions.rects.length / 4 + " viewport=" + w + "x" + h);
    }

    private void fadeDim(boolean visible, long start, long duration) {
        if (dimLayer == null) return;
        if (dimAnimation != null) dimAnimation.cancel();
        float target = visible ? PipOptics.DIM : 0f;
        dimAnimation = ValueAnimator.ofFloat(dimAlpha, target);
        dimAnimation.setInterpolator(PipOptics::fade);
        dimAnimation.setDuration(Math.max(0, duration - Math.max(0, SystemClock.uptimeMillis()-start)));
        dimAnimation.addUpdateListener(a -> {
            if (active != this || dimLayer == null) return;
            dimAlpha = (float) a.getAnimatedValue();
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.setAlpha(dimLayer, dimAlpha).setVisibility(dimLayer, dimAlpha > 0f).apply();
            }
        });
        dimAnimation.start();
    }

    // Bilibili's selected DASH representation is scoped to this player, including paused playback.
    // Unknown or extended-range representations keep their original decoder output.
    private static int representation(Object player) {
        try {
            Bundle info = (Bundle) player.getClass().getMethod("getDashStreamInfo").invoke(player);
            if (info == null) return 0;
            Object selected = info.get("cur_video_id");
            if (selected == null) selected = info.get("cur_video_qn");
            Log.i(TAG, "selected representation=" + selected);
            return selected == null ? 0 : Integer.parseInt(selected.toString());
        } catch (ReflectiveOperationException | RuntimeException ignored) { return 0; }
    }

    /** Resolve the exact output contract before resizing the video or allocating a renderer. */
    static final class DecoderOutput {
        final Method surface, width, height;

        private DecoderOutput(Class<?> decoder) throws NoSuchMethodException {
            surface = decoder.getMethod("setSurface", Surface.class);
            width = decoder.getMethod("getVideoWidth");
            height = decoder.getMethod("getVideoHeight");
        }

        static DecoderOutput resolve(Class<?> decoder) {
            try {
                DecoderOutput out = new DecoderOutput(decoder);
                return out.surface.getReturnType() == void.class && out.width.getReturnType() == int.class
                        && out.height.getReturnType() == int.class ? out : null;
            } catch (NoSuchMethodException | SecurityException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private boolean plainSdr(int quality) {
        return Build.VERSION.SDK_INT >= 33 && PipOptics.useDecoder(AppPipHook.surfaceTransfer(original), quality);
    }

    private PipGlassSession(Activity act, PipConfig config, Supplier<Object> player, Supplier<Surface> current) {
        this.config = config; this.glassProfile = config.glassProfile; this.act = act; this.player = player; this.current = current;
    }

    static boolean activeFor(Activity act) { return active != null && active.act == act; }

    static boolean ownsSource(SurfaceView view) {
        return active != null && active.source == view;
    }

    static Rect decoderViewport(Object context, Surface output) {
        PipGlassSession session = active;
        if (session == null || session.replacement == null || session.replacement != output
                || session.renderContext != context) return null;
        return new Rect(session.decoderBounds);
    }

    static void enter(Activity act, PipConfig config, Supplier<Object> player, Supplier<Surface> current) {
        exit();
        PipGlassSession session = new PipGlassSession(act, config, player, current);
        session.menu = new MenuEvents();
        act.registerReceiver(session.menu, new IntentFilter(ACTION), "android.permission.DUMP", session.ui,
                Context.RECEIVER_EXPORTED);
        active = session;
        // Keep the decoder on its current surface until there is a menu to render.
    }

    static void surfaceChanged(Object owner, Surface surface) {
        PipGlassSession session = active;
        if (session == null) return;
        session.ui.post(() -> {
            if (active != session || (session.returning && owner == session.ijk && surface == session.original) || session.original == null || !session.act.isInPictureInPictureMode()
                    || owner != session.player.get() || surface != session.current.get()) return;
            Surface inUse = session.replacement != null ? session.replacement : session.original;
            if (owner == session.ijk && surface == inUse
                    && (session.selectedQuality < 0 || session.selectedQuality == representation(owner))) return;
            // A new player owns the video. Drop the old child layers before attaching the new source.
            session.restart();
        });
    }

    private void restart() {
        active = null;
        releaseLayers();
        PipGlassSession next = new PipGlassSession(act, config, player, current);
        next.menu = menu;
        next.frameSourceReply = frameSourceReply;
        next.menuBounds = menuBounds;
        next.menuRoundness = menuRoundness;
        next.glassProfile = glassProfile;
        next.menuWidth = menuWidth;
        next.menuHeight = menuHeight;
        next.revealStart = revealStart;
        active = next;
        if (menuBounds != null && menuBounds.length > 0) next.open();
    }

    private void open() {
        try {
            if (active != this || !act.isInPictureInPictureMode()) return;
            original = current.get(); ijk = player.get();
            source = find(act.getWindow().getDecorView(), original);
            if (ijk == null || !sourceReady() || !source.getSurfaceControl().isValid()) { source = null; return; }
            layoutWidth = source.getWidth();
            layoutHeight = source.getHeight();
            sourceObserver = source.getViewTreeObserver();
            sourceObserver.addOnPreDrawListener(sourceLayout);
            // A child of the video layer sits below the app's independent subtitle and danmaku layers.
            SurfaceControl.Builder builder = new SurfaceControl.Builder().setName("ColorPiP menu dim");
            builder.getClass().getMethod("setColorLayer").invoke(builder);
            dimLayer = builder.setParent(source.getSurfaceControl()).build();
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.getClass().getMethod("setColor", SurfaceControl.class, float[].class)
                        .invoke(tx, dimLayer, new float[]{0f,0f,0f});
                tx.setLayer(dimLayer, 2)
                        .setCrop(dimLayer, source.getHolder().getSurfaceFrame()).setAlpha(dimLayer,0f).apply();
            }
            if (menuBounds != null) fadeDim(true, revealStart, PipOptics.REVEAL_MS);
            if (!glassProfile.samplesVideo()) { staticGlass("视频取样已关闭"); return; }
            String blocked = protection();
            if (blocked != null) { staticGlass(blocked); return; }
            int quality = representation(ijk);
            selectedQuality = quality;
            output = plainSdr(quality) ? DecoderOutput.resolve(ijk.getClass()) : null;
            usesTaskFrame = output == null || !playing();
            reportFrameSource();
            if (usesTaskFrame) return;
            Rect buffer = NativePipBridgeHook.visibleDecoderBuffer(source);
            if (buffer.isEmpty()) { staticGlass("无可用视频区域"); return; }
            boolean fixed = Boolean.TRUE.equals(XposedHelpers.callMethod(source, "isFixedSize"));
            if (!fixed) {
                source.getHolder().setFixedSize(buffer.width(), buffer.height());
                ownsFixedBuffer = true;
            }
            scene = new FrameLayout(act);
            texture = new TextureView(act);
            texture.setOpaque(false);
            texture.setSurfaceTextureListener(this);
            {
                renderWidth = source.getWidth();
                renderHeight = source.getHeight();
                texture.setPivotX(0);texture.setPivotY(0);
                scene.addView(texture,new FrameLayout.LayoutParams(renderWidth,renderHeight));
                fitTexture(buffer.width(), buffer.height());
            }
            host = new SurfaceControlViewHost(act, source.getDisplay(), source.getWindowToken());
            host.setView(scene, buffer.width(), buffer.height());
            pack = host.getSurfacePackage();
            videoLayer = (SurfaceControl) pack.getClass().getMethod("getSurfaceControl").invoke(pack);
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                t.reparent(videoLayer, source.getSurfaceControl()).setPosition(videoLayer, buffer.left, buffer.top).setLayer(videoLayer, 1).setAlpha(videoLayer, 0f).setVisibility(videoLayer,true).apply();
            }
            ui.postDelayed(() -> { if (active == this && !shown) stopOptics(); }, 2200);
            Log.i(TAG,"prepared " + source.getWidth() + "x" + source.getHeight());
        } catch (Exception e) { fail(e); }
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture tex, int w, int h) {
        try {
            if (active != this || opticsClosed || ijk != player.get() || original != current.get()) return;
            int vw = ((Number)output.width.invoke(ijk)).intValue();
            int vh = ((Number)output.height.invoke(ijk)).intValue();
            if (vw <= 0 || vh <= 0) { stopOptics(); return; }
            renderContext = NativePipBridgeHook.getBiliRenderContext(source);
            if (renderContext == null) { stopOptics(); return; }
            NativePipBridgeHook.guardBiliDecoderViewport(renderContext);
            int width = source.getWidth(), height = source.getHeight();
            Rect sheetViewport = NativePipBridgeHook.sheetDecoderViewport(source);
            Rect buffer = sheetViewport == null ? new Rect(0, 0, width, height) : new Rect(source.getHolder().getSurfaceFrame());
            Rect region = sheetViewport == null ? buffer : NativePipBridgeHook.visibleDecoderBuffer(source);
            if (!sourceReady() || buffer.isEmpty() || region.isEmpty()) { stopOptics(); return; }
            decoderBounds.set(sheetViewport == null ? buffer : sheetViewport);
            tex.setDefaultBufferSize(w, h);
            renderer = new SdrGlassRenderer(tex, width, height, vw, vh, buffer, region,
                    ui, this::primeDecoderSwitch, () -> { if (active == this) stopOptics(); });
        } catch (Exception e) { fail(e); }
    }
    private String protection() {
        if ((act.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0)
            return "受保护窗口";
        try {
            int flags = XposedHelpers.getIntField(source, "mSurfaceFlags");
            return (flags & (0x80 | 0x800)) == 0 ? null : "受保护画面";
        } catch (LinkageError | RuntimeException unavailable) { return "无法确认输出属性"; }
    }

    private boolean playing() {
        try { return Boolean.TRUE.equals(XposedHelpers.callMethod(ijk, "isPlaying")); }
        catch (RuntimeException | LinkageError unknown) { return false; }
    }

    private boolean sourceReady() {
        return source != null && source.isAttachedToWindow() && source.getWidth() > 0 && source.getHeight() > 0;
    }

    private boolean canSwitch() {
        return active == this && !opticsClosed && sourceReady() && current.get() == original && ijk == player.get()
                && original.isValid() && protection() == null && playing() && plainSdr(representation(ijk));
    }

    private void primeDecoderSwitch(Surface input) {
        if (!canSwitch()) { input.release(); if (active == this) stopOptics(); return; }
        pendingInput = input;
        // The view can be relaid out while the GL worker prepares its surface.
        try {
            Rect region = NativePipBridgeHook.visibleDecoderBuffer(source);
            if (region.isEmpty()) { stopOptics(); return; }
            Bitmap frame = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
            PixelCopy.request(original, region, frame, status -> {
                if (pendingInput != input) return;
                if (status != PixelCopy.SUCCESS || !canSwitch()
                        || source.getWidth() != frame.getWidth() || source.getHeight() != frame.getHeight()) {
                    stopOptics();
                    return;
                }
                presentHandoff(input, frame);
            }, ui);
        } catch (IllegalArgumentException | IllegalStateException e) { stopOptics(); }
    }

    // This runs on a later UI callback, outside the PixelCopy request's try block.
    private void presentHandoff(Surface input, Bitmap frame) {
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            android.graphics.drawable.BitmapDrawable heldFrame =
                    new android.graphics.drawable.BitmapDrawable(act.getResources(), frame);
            heldFrame.setGravity(Gravity.FILL);
            scene.setForeground(heldFrame);
            tx.setAlpha(videoLayer, 1f);
            tx.addTransactionCommittedListener(ui::post, () -> connectDecoder(input));
            AttachedSurfaceControl root = scene.getRootSurfaceControl();
            if (root == null || !root.applyTransactionOnDraw(tx)) { stopOptics(); return; }
            scene.invalidate();
        } catch (IllegalArgumentException | IllegalStateException e) { stopOptics(); }
    }

    private void connectDecoder(Surface input) {
        if (pendingInput != input) return;
        if (!canSwitch()) { stopOptics(); return; }
        replacement = pendingInput;
        pendingInput = null;
        try {
            output.surface.invoke(ijk, input);
            XposedHelpers.callMethod(renderContext, "setDisplayViewPort", new Rect(decoderBounds));
        } catch (Exception e) { fail(e); }
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture tex) {
        try {
            if (active != this || opticsClosed || replacement == null || returning) return;
            if (player.get() != ijk || replacement != current.get() || !original.isValid()) {
                surfaceChanged(player.get(), current.get());
                stopOptics();
                return;
            }
            frames++;
            if (idleAfterFrame && menuBounds == null) {
                idleAfterFrame = false;
                ui.removeCallbacks(idle);
                ui.postDelayed(idle, PipOptics.IDLE_MS);
            }
            if (shown || renderer == null || !renderer.submittedFrame) return;
            scene.setForeground(null);
            try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                // Hide only the stale decoder buffer, keeping its parent and the
                // independent subtitle/danmaku surfaces visible.
                Object layer;
                try { layer = XposedHelpers.getObjectField(source, "mBlastSurfaceControl"); }
                catch (NoSuchFieldError missing) { layer = null; }
                if (layer instanceof SurfaceControl && ((SurfaceControl) layer).isValid()) {
                    decoderLayer = (SurfaceControl) layer;
                    t.setVisibility(decoderLayer, false);
                }
                t.setAlpha(videoLayer, 1f);
                // Commit visibility with the host frame containing the updated TextureView.
                AttachedSurfaceControl root = scene.getRootSurfaceControl();
                if (root == null || !root.applyTransactionOnDraw(t)) throw new IllegalStateException("glass host detached");
                scene.invalidate();
            }
            shown = true;
            reportFrameSource();
            applyMenu();
            Log.i(TAG,"first video frame");
        } catch (Exception e) { fail(e); }
    }
    static SurfaceView find(View v, Surface surface) {
        if (surface == null || !surface.isValid()) return null;
        if (v instanceof SurfaceView && v.isShown() && ((SurfaceView)v).getHolder().getSurface() == surface) {
            return (SurfaceView)v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i = 0; i < group.getChildCount(); i++) {
                SurfaceView match = find(group.getChildAt(i), surface);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void fail(Exception e) { Log.w(TAG,"session ended",e); if (active == this) exit(); }
    public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {
        if (renderer != null && !opticsClosed) renderer.refresh();
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
        if (active == this && !opticsClosed) ui.post(() -> { if (active == this) stopOptics(); });
        return true;
    }

    private void staticGlass(String reason) {
        staticReason = reason;
        reportFrameSource();
    }

    private static long nextFrame(Surface surface) {
        try { return ((Number) XposedHelpers.callMethod(surface, "getNextFrameNumber")).longValue(); }
        catch (RuntimeException | LinkageError unsupported) { return -1; }
    }

    // Leave the last composited image in place until a NEW native buffer is readable.
    // Unsupported firmware and paused players retain a stable, event-driven output.
    private void returnToPlayer() {
        if (active != this || menuBounds != null || returning || opticsClosed) return;
        if (!shown || !playing()) { idleAfterFrame = true; return; }
        if (replacement == null
                || current.get() != replacement || player.get() != ijk || !original.isValid()
                || decoderLayer == null || !decoderLayer.isValid() || !act.isInPictureInPictureMode()) return;
        long frame = nextFrame(original);
        if (frame <= 0) { PipOptics.report("播放器 · 无法核实原生首帧，保持输出"); return; }
        try {
            returning = true;
            ++returnGeneration;
            output.surface.invoke(ijk, original);
            NativePipBridgeHook.restoreNativeDecoderViewport(source, renderContext);
            ui.postDelayed(returnTimeout, 320);
            verifyNativeFrame(frame, SystemClock.uptimeMillis() + 320);
        } catch (Exception | LinkageError failed) {
            rollbackReturn();
        }
    }

    private boolean ownsReturn() {
        return active == this && returning && !opticsClosed && current.get() == original
                && original.isValid() && player.get() == ijk;
    }

    private void verifyNativeFrame(long before, long deadline) {
        if (!ownsReturn()) { rollbackReturn(); return; }
        if (nextFrame(original) <= before) {
            if (SystemClock.uptimeMillis() >= deadline) rollbackReturn();
            else {
                int attempt = returnGeneration;
                ui.postDelayed(() -> {
                    if (attempt == returnGeneration && returning) verifyNativeFrame(before, deadline);
                }, 16);
            }
            return;
        }
        int attempt = returnGeneration;
        Bitmap probe = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(original, probe, status -> {
                if (!returning || attempt != returnGeneration) return;
                ui.removeCallbacks(returnTimeout);
                if (!ownsReturn() || !PipOptics.acceptsFrame(before, nextFrame(original),
                        status == PixelCopy.SUCCESS, SystemClock.uptimeMillis(), deadline)) {
                    rollbackReturn();
                    return;
                }
                // This session has no new output. Its exit transaction reveals the
                // native buffer and removes the child in the same compositor frame.
                returning = false;
                restart();
            }, ui);
        } catch (RuntimeException unavailable) { rollbackReturn(); }
    }

    private void rollbackReturn() {
        if (!returning || active != this) return;
        returning = false;
        ui.removeCallbacks(returnTimeout);
        PipOptics.report("播放器 · 原生接续未确认，保持输出");
        if (opticsClosed || player.get() != ijk || current.get() != original) {
            if (current.get() != replacement) restart();
            else if (menuBounds != null) applyMenu();
            return;
        }
        try {
            output.surface.invoke(ijk, replacement);
            XposedHelpers.callMethod(renderContext, "setDisplayViewPort", new Rect(decoderBounds));
            if (menuBounds != null) {
                reportFrameSource();
                fadeDim(true, revealStart, PipOptics.REVEAL_MS);
                applyMenu();
            }
        } catch (Exception e) { fail(e); }
    }

    private void stopOptics() {
        if (opticsClosed) return;
        opticsClosed = true;
        returning = false;
        idleAfterFrame = false;
        ui.removeCallbacks(idle);
        ui.removeCallbacks(settleSize);
        ui.removeCallbacks(returnTimeout);
        shown = false;
        if (pendingInput != null) { pendingInput.release(); pendingInput = null; }
        Surface input = replacement;
        replacement = null;
        try {
            if (input != null && current.get() == input && player.get() == ijk && original.isValid()) {
                output.surface.invoke(ijk, original);
                NativePipBridgeHook.restoreNativeDecoderViewport(source, renderContext);
            }
        } catch (Exception e) { Log.w(TAG, "restore video surface", e); }
        if (renderer != null) { renderer.close(); renderer = null; }
        if (active == this && staticReason == null) {
            // Decoder rejected a transfer change or its surface. Preserve native playback.
            usesTaskFrame = true;
            reportFrameSource();
        }
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            if (videoLayer != null && videoLayer.isValid()) tx.reparent(videoLayer, null);
            if (decoderLayer != null && decoderLayer.isValid()) tx.setVisibility(decoderLayer, true);
            tx.apply();
        } catch (RuntimeException detached) { Log.d(TAG,"Video layer already detached", detached); }
        decoderLayer = null;
        if (ownsFixedBuffer) {
            source.getHolder().setSizeFromLayout();
            ownsFixedBuffer = false;
        }
        videoLayer = null; // SurfacePackage owns the handle.
        if (host != null) { host.release(); host = null; }
        if (pack != null) { pack.release(); pack = null; }
        if (input != null) input.release();
    }

    static void exit() {
        PipGlassSession s = active;
        if (s == null) return;
        active = null;
        try { if (s.menu != null) s.act.unregisterReceiver(s.menu); }
        finally { s.releaseLayers(); }
    }

    private void releaseLayers() {
        if (dimAnimation != null) dimAnimation.cancel();
        if (dimLayer != null) {
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.reparent(dimLayer, null).apply();
            } catch (RuntimeException detached) { Log.d(TAG,"Dim layer already detached", detached); }
            finally { dimLayer.release(); }
        }
        if (sourceObserver != null && sourceObserver.isAlive()) {
            sourceObserver.removeOnPreDrawListener(sourceLayout);
        }
        stopOptics();
        Log.i(TAG,"closed frames=" + frames);
    }
}
