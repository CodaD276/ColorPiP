package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;

import android.graphics.Bitmap;
import android.graphics.Paint;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.ViewGroup;

import java.lang.reflect.Method;

/** Samples only the current PiP task at the request of its visible system menu. */
final class PipMenuCapture extends Drawable implements AutoCloseable {
    private static final String TAG = "ColorPiPMenuCapture";

    private final ViewGroup menu;
    private final PipMenuLayer layer;
    boolean holding;
    private final SurfaceControl task;
    private final SurfaceControl controls;
    private final long ownerUid;
    private final Handler ui;
    private final HandlerThread thread;
    private final Handler worker;
    private final PipEdgeMaterial material;
    private final CaptureApi api;
    private final Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect frameBounds = new Rect();
    private final Runnable tick = this::request;
    private PipLensGeometry geometry;
    private int width, height, misses;
    private boolean closed;
    private final PipSampling<Sample> sampling = new PipSampling<>();
    private MediaController media;
    private long pausePosition, queueId;
    private Object item;
    private MediaController.Callback changes;
    private boolean allowVideo = true;

    void allowVideo(boolean allow) {
        if (allowVideo == allow) return;
        allowVideo = allow;
        refresh(false);
    }

    // No session, buffering and a transient missing state are not proof of still video.
    private static boolean still(PlaybackState state) {
        if (state == null) return false;
        int value = state.getState();
        return value == PlaybackState.STATE_PAUSED || value == PlaybackState.STATE_STOPPED
                || value == PlaybackState.STATE_ERROR;
    }

    private void refresh(boolean newContent) {
        // Playback changes replace the sampling request, not the visible material.
        if (newContent) sampling.invalidate(true);
        else sampling.refresh();
        misses = 0;
        invalidateSelf();
        schedule();
    }

    private void unbind() {
        if (media != null && changes != null) try { media.unregisterCallback(changes); }
        catch (RuntimeException detached) { Log.d(TAG,"Session detached",detached); }
        media = null;
        changes = null;
        item = null;
    }

    void follow(MediaController next) {
        if (closed || next == media || (media != null && next != null
                && media.getSessionToken().equals(next.getSessionToken()))) return;
        unbind();
        // A menu without a controller can use live task frames. Once a known
        // session ends, drop its samples until a replacement is actually bound.
        if (next == null) {
            sampling.disable();
            invalidateSelf();
            return;
        }
        media = next;
        sampling.paused = false;
        try {
            changes = new MediaController.Callback() {
                @Override public void onPlaybackStateChanged(PlaybackState state) {
                    if (this != changes) return;
                    boolean wasPaused = sampling.paused;
                    sampling.paused = still(state);
                    long position = sampling.paused ? state.getPosition() : -1;
                    long nextId = state == null ? -1L : state.getActiveQueueItemId();
                    if (nextId != queueId) {
                        queueId = nextId;
                        item = null;
                        refresh(true);
                    } else if (wasPaused != sampling.paused || (sampling.paused && pausePosition != position)) {
                        refresh(false);
                    }
                    pausePosition = position;
                }
                @Override public void onMetadataChanged(android.media.MediaMetadata data) {
                    if (this != changes) return;
                    Object next = PipWindow.itemKey(queueId, data);
                    // Some players repeat the same metadata for every toggle.
                    if (!next.equals(item)) refresh(true);
                    item = next;
                }
                @Override public void onSessionDestroyed() {
                    if (this == changes) follow(null);
                }
            };
            media.registerCallback(changes, ui);
            PlaybackState state = media.getPlaybackState();
            queueId = state == null ? -1L : state.getActiveQueueItemId();
            item = PipWindow.itemKey(queueId, media.getMetadata());
            sampling.paused = still(state);
            pausePosition = sampling.paused ? state.getPosition() : -1;
        } catch (RuntimeException detached) { unbind(); }
        refresh(true);
    }
    // The system owns the native HDR video. This independent capture belongs only
    // to the menu. Keep its SDR base for refraction so glyphs and glass share white.
    static boolean prepareLensBitmap(Bitmap capture, boolean hdr) {
        if (!hdr) return true;
        if (android.os.Build.VERSION.SDK_INT < 34 || !capture.hasGainmap()) return false;
        capture.setGainmap(null);
        return true;
    }

    PipMenuCapture(ViewGroup menu, PipMenuLayer layer, SurfaceControl task, SurfaceControl controls, int ownerUid)
            throws ReflectiveOperationException {
        this.menu = menu;
        this.layer = layer;
        this.task = task;
        this.controls = controls;
        this.ownerUid = ownerUid;
        this.ui = menu.getHandler();
        this.material = PipEdgeMaterial.tryCreate();
        if (material == null) throw new UnsupportedOperationException("RuntimeShader");
        this.api = new CaptureApi();
        thread = new HandlerThread("ColorPiP menu source", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    void update(int[] bounds, float[] roundness, int width, int height, PipGlassProfile profile) {
        layer.bind(this);
        material.setProfile(profile);
        if (this.width != width || this.height != height) {
            sampling.invalidate(false);
            this.width = width;
            this.height = height;
            setBounds(0, 0, width, height);
            frameBounds.set(0, 0, width, height);
        }
        geometry = PipLensGeometry.map(bounds, width, height, width, height, roundness);
        invalidateSelf();
        schedule();
    }

    void hold() {
        holding = true;
        // Keep only the lens texture during Shell's fade. A frozen task frame
        // must not cover a video that is still advancing underneath the menu.
        sampling.refresh();
        invalidateSelf();
    }

    void resume() {
        if (!holding) return;
        holding = false;
        misses = 0;
        schedule();
    }

    private void schedule() {
        if (!holding && sampling.schedule()) menu.postOnAnimation(tick);
    }

    private void request() {
        int token = sampling.start(!holding && menu.isAttachedToWindow() && task.isValid() && controls.isValid()
                && geometry != null && geometry.rects.length > 0);
        if (token < 0) return;
        int w = width, h = height;
        worker.post(() -> {
            Sample result = null;
            try { result = api.capture(task, controls, ownerUid, w, h); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError inaccessible) {
                result = Sample.UNAVAILABLE;
            }
            Sample frame = result;
            ui.post(() -> publish(token, frame));
        });
    }

    private static final class Sample {
        static final Sample UNAVAILABLE = new Sample(null, false);
        final Bitmap pixels;
        final boolean sdr;
        Sample(Bitmap pixels, boolean sdr) { this.pixels = pixels; this.sdr = sdr; }
    }

    private void publish(int token, Sample frame) {
        if (!sampling.complete(token)) {
            // This buffer has never been handed to a shader or a display list.
            if (frame != null && frame.pixels != null) frame.pixels.recycle();
            schedule();
            return;
        }
        try {
            if (frame == Sample.UNAVAILABLE) { fallback("取样受限或格式未知"); return; }
            if (frame != null && !prepareLensBitmap(frame.pixels, !frame.sdr)) {
                fallback("HDR 增益图不可用");
                return;
            }
            sampling.publish(frame);
            if (frame != null) {
                material.bind(frame.pixels, width, height);
                PipOptics.report(frame.sdr ? "SDR · 系统画面" : "HDR · 原生视频 · 控件取基础画面");
                misses = 0;
            } else {
                ++misses;
            }
            invalidateSelf();
        } catch (RuntimeException | LinkageError failure) {
            fallback("当前系统不支持动态材质");
            return;
        }
        if (misses == 0) schedule();
        else {
            int delay = PipOptics.retryDelay(misses);
            if (delay < 0) { fallback("没有可用画面"); return; }
            if (sampling.schedule()) ui.postDelayed(tick, delay);
        }
    }

    private void fallback(String reason) {
        sampling.disable();
        PipOptics.report("静态玻璃 · " + reason);
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        Sample frame = sampling.lens();
        if (frame == null || !canvas.isHardwareAccelerated()) return;
        // The parent animates alpha even when paused and no new sample invalidates this display list.
        if (getBounds().width() != width || getBounds().height() != height) return;
        // SDR playback keeps the video and all six lenses on the same timestamp.
        // Never cover native highlights with a task snapshot. Freeze only the
        // lenses when paused, so independent subtitles keep updating normally.
        try {
            if (frame.sdr && allowVideo && sampling.coversVideo())
                canvas.drawBitmap(frame.pixels, null, frameBounds, framePaint);
            material.draw(canvas, geometry);
        }
        catch (RuntimeException | LinkageError unsupported) { fallback("材质绘制不可用"); }
    }

    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        menu.removeCallbacks(tick);
        sampling.close();
        unbind();
        ui.removeCallbacks(tick);
        layer.release(this);
        worker.removeCallbacksAndMessages(null);
        thread.quitSafely();
        Log.d(TAG, "Released menu capture uid=" + ownerUid);
    }

    private static final class CaptureApi {
        private final Class<?> builder;
        private final Method capture;
        private final boolean hasPolicies;
        private final Method containsHdr;
        private boolean reportedFormat;
        private Object captureArgs;
        private int captureWidth, captureHeight;
        private final Method getBuffer, containsSecure, getColorSpace, asBitmap;

        CaptureApi() throws ReflectiveOperationException {
            String name = "android.window.ScreenCaptureInternal";
            Class<?> api;
            boolean policies;
            try {
                api = Class.forName(name + "$LayerCaptureArgs$Builder");
                policies = true;
            } catch (ClassNotFoundException oldAndroid) {
                name = "android.window.ScreenCapture";
                api = Class.forName(name + "$LayerCaptureArgs$Builder");
                policies = false;
            }
            builder = api;
            hasPolicies = policies;
            Method hdr;
            try { hdr = Class.forName(name + "$ScreenshotHardwareBuffer").getMethod("containsHdrLayers"); }
            catch (NoSuchMethodException missing) { hdr = null; }
            if (hdr == null) throw new NoSuchMethodException("Unclassified task buffers");
            containsHdr = hdr;
            Class<?> shot = Class.forName(name + "$ScreenshotHardwareBuffer");
            getBuffer = shot.getMethod("getHardwareBuffer");
            containsSecure = shot.getMethod("containsSecureLayers");
            getColorSpace = shot.getMethod("getColorSpace");
            asBitmap = shot.getMethod("asBitmap");
            capture = Class.forName(name).getMethod("captureLayers", Class.forName(name + "$LayerCaptureArgs"));
        }

        private Object buildArgs(SurfaceControl task, SurfaceControl menu, long uid, int w, int h)
                throws ReflectiveOperationException {
            Object args = builder.getConstructor(SurfaceControl.class).newInstance(task);
            builder.getMethod("setSourceCrop", Rect.class).invoke(args, new Rect(0, 0, w, h));
            builder.getMethod("setFrameScale", float.class).invoke(args, 1f);
            builder.getMethod("setUid", long.class).invoke(args, uid);
            if (hasPolicies) {
                builder.getMethod("setSecureContentPolicy", int.class).invoke(args, 2);
                builder.getMethod("setProtectedContentPolicy", int.class).invoke(args, 2);
            } else {
                builder.getMethod("setCaptureSecureLayers", boolean.class).invoke(args, false);
                builder.getMethod("setAllowProtected", boolean.class).invoke(args, false);
            }
            builder.getMethod("setExcludeLayers", SurfaceControl[].class)
                    .invoke(args, (Object) new SurfaceControl[]{menu});
            return builder.getMethod("build").invoke(args);
        }

        Sample capture(SurfaceControl task, SurfaceControl menu, long uid, int w, int h)
                throws ReflectiveOperationException {
            // Task, excluded menu and owner are immutable for this capture session.
            if (captureArgs == null || w != captureWidth || h != captureHeight) {
                captureArgs = buildArgs(task, menu, uid, w, h);
                captureWidth = w;
                captureHeight = h;
            }
            Object shot = capture.invoke(null, captureArgs);
            if (shot == null) return null;
            try (HardwareBuffer buffer = (HardwareBuffer)getBuffer.invoke(shot)) {
                if (buffer == null) return null;
                ColorSpace color = (ColorSpace)getColorSpace.invoke(shot);
                if (!PipOptics.canSample((boolean)containsSecure.invoke(shot),
                        (buffer.getUsage() & HardwareBuffer.USAGE_PROTECTED_CONTENT) != 0, color != null))
                    return Sample.UNAVAILABLE;

                // Color gamut and dynamic range are independent. The compositor can
                // return an SDR YouTube task in Display P3 or extended sRGB.
                boolean hdr = (boolean)containsHdr.invoke(shot);
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    hdr |= color.equals(ColorSpace.get(ColorSpace.Named.BT2020_PQ))
                            || color.equals(ColorSpace.get(ColorSpace.Named.BT2020_HLG));
                }
                if (!hdr && (color.getId() < 0 || color.equals(ColorSpace.get(ColorSpace.Named.LINEAR_SRGB))
                        || color.equals(ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB))))
                    return Sample.UNAVAILABLE;
                // Verify that a separate SDR base actually exists before sampling HDR.
                Bitmap pixels = hdr && android.os.Build.VERSION.SDK_INT >= 34
                        ? (Bitmap)asBitmap.invoke(shot)
                        : Bitmap.wrapHardwareBuffer(buffer, color);
                boolean sdr = !hdr;
                if (!reportedFormat && pixels != null) {
                    Log.i(TAG, "Task sample hdr=" + hdr + " color=" + color);
                    reportedFormat = true;
                }
                return pixels == null ? null : new Sample(pixels, sdr);
            }
        }
    }
}
