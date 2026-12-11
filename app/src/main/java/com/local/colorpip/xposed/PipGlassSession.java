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
    private Object renderContext;
    private final Rect decoderBounds = new Rect();
    private SurfaceControlViewHost host;
    private SurfaceControlViewHost.SurfacePackage pack;
    private FrameLayout scene;
    private TextureView texture;
    private Surface pendingInput;
    private SdrGlassRenderer renderer;
    private boolean usesTaskFrame;
    private ResultReceiver frameSourceReply;
    private void reportFrameSource() {
        if (frameSourceReply != null) frameSourceReply.send(usesTaskFrame ? 1 : 0, null);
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
    private final long sessionStart = SystemClock.elapsedRealtimeNanos();
    private int renderWidth,renderHeight;
    private long lastMenuEvent;
    private boolean registered, shown;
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
        }
        applyMenu();
        return true;
    };
    private void fitTexture(int width,int height){
        if(renderWidth==0 || renderHeight==0)return;
        texture.setScaleX((float)width/renderWidth);
        texture.setScaleY((float)height/renderHeight);
    }
    private final BroadcastReceiver menu = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent event) {
            long sequence = event.getLongExtra("sequence", 0);
            if (active != PipGlassSession.this || !PipLensGeometry.accepts(sessionStart, lastMenuEvent, sequence)) return;
            lastMenuEvent = sequence;
            long start = event.getLongExtra("start_ms", SystemClock.uptimeMillis());
            if (event.hasExtra("exit_fade_ms")) {
                long duration = event.getLongExtra("exit_fade_ms", 0);
                menuBounds = null;
                frameSourceReply = null;
                fadeDim(false, start, duration);
                if (renderer != null) renderer.conceal(start, duration);
                return;
            }
            int[] bounds = event.getIntArrayExtra("bounds");
            int width = event.getIntExtra("width", 0), height = event.getIntExtra("height", 0);
            if (bounds == null || bounds.length > 24 || bounds.length % 4 != 0 || width <= 0 || height <= 0) return;
            boolean newMenu = revealStart != start;
            frameSourceReply = event.getParcelableExtra("frame_source_reply");
            boolean entering = menuBounds == null;
            menuBounds = bounds;
            menuRoundness = event.getFloatArrayExtra("roundness");
            glassProfile = PipGlassProfile.fromValues(event.getIntArrayExtra("glass_profile"), glassProfile);
            menuWidth = width;
            menuHeight = height;
            revealStart = start;
            if (entering && selectedQuality >= 0 && ijk != null && (selectedQuality != representation(ijk))) {
                restart();
                return;
            }
            if (source == null) {
                if (bounds.length > 0) open();
                return;
            }
            if (entering || newMenu) reportFrameSource();
            if (entering) fadeDim(true, start, 160);
            applyMenu();
        }
    };

    private void applyMenu() {
        if (menuBounds == null || source == null || usesTaskFrame || !shown || renderer == null) return;
        int w = source.getWidth(), h = source.getHeight();
        PipLensGeometry regions = PipLensGeometry.map(menuBounds, menuWidth, menuHeight, w, h, menuRoundness);
        renderer.reveal(regions, glassProfile, revealStart, 160);
        Log.d(TAG, "glass controls=" + regions.rects.length / 4 + " viewport=" + w + "x" + h);
    }

    private void fadeDim(boolean visible, long start, long duration) {
        if (dimLayer == null) return;
        if (dimAnimation != null) dimAnimation.cancel();
        float target = visible ? .12f : 0f;
        dimAnimation = ValueAnimator.ofFloat(dimAlpha, target);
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

    private static boolean plainSdr(int quality) {
        switch (quality) {
            case 6: case 16: case 32: case 64: case 74: case 80: case 112: case 116: case 120: return true;
            default: return false;
        }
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
        active = new PipGlassSession(act, config, player, current);
        PipGlassSession session = active;
        act.registerReceiver(session.menu, new IntentFilter(ACTION), "android.permission.DUMP", session.ui,
                Context.RECEIVER_EXPORTED);
        session.registered = true;
        // Keep the decoder on its current surface until there is a menu to render.
    }

    static void surfaceChanged(Object owner, Surface surface) {
        PipGlassSession session = active;
        if (session == null) return;
        session.ui.post(() -> {
            if (active != session || session.original == null || !session.act.isInPictureInPictureMode()
                    || owner != session.player.get() || surface != session.current.get()) return;
            Surface inUse = session.replacement != null ? session.replacement : session.original;
            if (owner == session.ijk && surface == inUse
                    && (session.selectedQuality < 0 || session.selectedQuality == representation(owner))) return;
            // A new player owns the video. Drop the old child layers before attaching the new source.
            session.restart();
        });
    }

    private void restart() {
        enter(act, config, player, current);
        active.frameSourceReply = frameSourceReply;
        active.menuBounds = menuBounds;
        active.menuRoundness = menuRoundness;
        active.glassProfile = glassProfile;
        active.menuWidth = menuWidth;
        active.menuHeight = menuHeight;
        active.revealStart = revealStart;
        if (menuBounds != null && menuBounds.length > 0) active.open();
    }

    private void open() {
        try {
            if (active != this || !act.isInPictureInPictureMode()) return;
            original = current.get(); ijk = player.get();
            source = find(act.getWindow().getDecorView(), original);
            if (source == null || ijk == null || !source.getSurfaceControl().isValid()
                    || source.getWidth() == 0 || source.getHeight() == 0) { source = null; return; }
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
            if (menuBounds != null) fadeDim(true, revealStart, 160);
            if ((act.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return;
            int surfaceFlags;
            try { surfaceFlags = de.robv.android.xposed.XposedHelpers.getIntField(source, "mSurfaceFlags"); }
            catch (LinkageError | RuntimeException unavailable) { return; }
            if ((surfaceFlags & (0x80 | 0x800)) != 0) return;
            int quality = representation(ijk);
            selectedQuality = quality;
            usesTaskFrame = !plainSdr(quality);
            reportFrameSource();
            if (usesTaskFrame) return;
            Rect buffer = NativePipBridgeHook.visibleDecoderBuffer(source);
            if (buffer.isEmpty()) return;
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
                renderWidth=Math.max(source.getWidth(),act.getResources().getDisplayMetrics().widthPixels);
                // The activity metrics may be PiP-sized. Use the screen width as the ceiling.
                if(android.os.Build.VERSION.SDK_INT>=30)
                    renderWidth=Math.max(renderWidth,act.getWindowManager().getMaximumWindowMetrics().getBounds().width());
                renderHeight=Math.max(1,Math.round((float)renderWidth*source.getHeight()/source.getWidth()));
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
            int vw = ((Number)ijk.getClass().getMethod("getVideoWidth").invoke(ijk)).intValue();
            int vh = ((Number)ijk.getClass().getMethod("getVideoHeight").invoke(ijk)).intValue();
            if (vw <= 0 || vh <= 0) { exit(); return; }
            renderContext = NativePipBridgeHook.getBiliRenderContext(source);
            if (renderContext == null) { stopOptics(); return; }
            NativePipBridgeHook.guardBiliDecoderViewport(renderContext);
            int width = source.getWidth(), height = source.getHeight();
            Rect sheetViewport = NativePipBridgeHook.sheetDecoderViewport(source);
            Rect buffer = sheetViewport == null ? new Rect(0, 0, width, height) : new Rect(source.getHolder().getSurfaceFrame());
            Rect region = sheetViewport == null ? buffer : NativePipBridgeHook.visibleDecoderBuffer(source);
            decoderBounds.set(sheetViewport == null ? buffer : sheetViewport);
            tex.setDefaultBufferSize(w, h);
            renderer = new SdrGlassRenderer(tex, width, height, vw, vh, buffer, region,
                    ui, this::primeDecoderSwitch, () -> { if (active == this) stopOptics(); });
        } catch (Exception e) { fail(e); }
    }
    private boolean canSwitch() {
        return active == this && !opticsClosed && current.get() == original && ijk == player.get()
                && plainSdr(representation(ijk)) && original.isValid();
    }

    private void primeDecoderSwitch(Surface input) {
        if (!canSwitch()) { input.release(); return; }
        pendingInput = input;
        // Detaching a producer can clear its last buffer. Present that picture on
        // the new host before asking the player to change its output.
        Rect region = NativePipBridgeHook.visibleDecoderBuffer(source);
        Bitmap frame = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(original, region, frame, status -> {
                if (pendingInput != input || !canSwitch() || status != PixelCopy.SUCCESS) {
                    if (pendingInput == input) stopOptics();
                    return;
                }
                android.graphics.drawable.BitmapDrawable heldFrame =
                        new android.graphics.drawable.BitmapDrawable(act.getResources(), frame);
                heldFrame.setGravity(Gravity.FILL);
                scene.setForeground(heldFrame);
                try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                    tx.setAlpha(videoLayer, 1f);
                    tx.addTransactionCommittedListener(ui::post, () -> connectDecoder(input));
                    AttachedSurfaceControl root = scene.getRootSurfaceControl();
                    if (root == null || !root.applyTransactionOnDraw(tx)) { stopOptics(); return; }
                    scene.invalidate();
                }
            }, ui);
        } catch (IllegalArgumentException | IllegalStateException e) { fail(e); }
    }

    private void connectDecoder(Surface input) {
        if (pendingInput != input) return;
        if (!canSwitch()) { stopOptics(); return; }
        replacement = pendingInput;
        pendingInput = null;
        try {
            ijk.getClass().getMethod("setSurface", Surface.class).invoke(ijk, input);
            XposedHelpers.callMethod(renderContext, "setDisplayViewPort", new Rect(decoderBounds));
        } catch (Exception e) { fail(e); }
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture tex) {
        try {
            if (active != this || opticsClosed || replacement == null) return;
            if (player.get() != ijk || replacement != current.get() || !original.isValid()) {
                surfaceChanged(player.get(), current.get());
                stopOptics();
                return;
            }
            frames++;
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
        // The EGL texture stays at a stable size; sourceLayout owns the displayed viewport.
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
        if (active == this && !opticsClosed) ui.post(() -> { if (active == this) stopOptics(); });
        return true;
    }

    private void stopOptics() {
        if (opticsClosed) return;
        opticsClosed = true;
        shown = false;
        Surface input = replacement;
        replacement = null;
        try {
            if (input != null && current.get() == input && player.get() == ijk && original.isValid()) {
                ijk.getClass().getMethod("setSurface", Surface.class).invoke(ijk, original);
                NativePipBridgeHook.restoreNativeDecoderViewport(source, renderContext);
            }
        } catch (Exception e) { Log.w(TAG, "restore video surface", e); }
        if (renderer != null) { renderer.close(); renderer = null; }
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            if (videoLayer != null && videoLayer.isValid()) tx.reparent(videoLayer, null);
            if (decoderLayer != null && decoderLayer.isValid()) tx.setVisibility(decoderLayer, true);
            tx.apply();
        }
        decoderLayer = null;
        if (ownsFixedBuffer) {
            source.getHolder().setSizeFromLayout();
            ownsFixedBuffer = false;
        }
        videoLayer = null; // SurfacePackage owns the handle.
        if (host != null) { host.release(); host = null; }
        if (pack != null) { pack.release(); pack = null; }
        if (input != null) input.release();
        if (pendingInput != null) { pendingInput.release(); pendingInput = null; }
    }

    static void exit() {
        PipGlassSession s = active;
        if (s == null) return;
        active = null;
        if (s.dimAnimation != null) s.dimAnimation.cancel();
        if (s.dimLayer != null) {
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.reparent(s.dimLayer, null).apply();
            } finally { s.dimLayer.release(); }
        }
        if (s.sourceObserver != null && s.sourceObserver.isAlive()) {
            s.sourceObserver.removeOnPreDrawListener(s.sourceLayout);
        }
        if (s.registered) s.act.unregisterReceiver(s.menu);
        s.stopOptics();
        Log.i(TAG,"closed frames=" + s.frames);
    }
}
