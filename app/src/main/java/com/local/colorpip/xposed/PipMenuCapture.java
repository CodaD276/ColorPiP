package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;

import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.ViewGroup;
import android.view.WindowManager;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Method;

/** Samples only the current PiP task at the request of its visible system menu. */
final class PipMenuCapture extends Drawable implements AutoCloseable {
    private static final String TAG = "ColorPiPMenuCapture";
    private static final long RETRY_MS = 41;
    private final ViewGroup menu;
    private final android.view.View fadingContent;
    boolean holding;
    private final SurfaceControl task;
    private final SurfaceControl controls;
    private final long ownerUid;
    private final Handler ui;
    private final HandlerThread thread;
    private final Handler worker;
    private final PipEdgeMaterial material;
    private final CaptureApi api;
    private Bitmap displayedFrame;
    private final Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect frameBounds = new Rect();
    private final Runnable tick = this::request;
    private PipLensGeometry geometry;
    private int width, height, generation, misses;
    private boolean closed, hasFrame, pending, scheduled, reported;
    private Drawable backing, originalBackground;
    private int originalColorMode = -1;

    private boolean useHdrMenu(boolean hdr) {
        if (!hdr && originalColorMode < 0) return false;
        if (!(menu.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams)) return false;
        Object root = XposedHelpers.callMethod(menu, "getViewRootImpl");
        if (root == null) return false;
        WindowManager.LayoutParams params = (WindowManager.LayoutParams)menu.getRootView().getLayoutParams();
        int mode = hdr ? ActivityInfo.COLOR_MODE_HDR : originalColorMode;
        if (hdr && originalColorMode < 0) originalColorMode = params.getColorMode();
        if (params.getColorMode() != mode) {
            params.setColorMode(mode);
            XposedHelpers.callMethod(root, "setLayoutParams", params, false);
        }
        if (!hdr) originalColorMode = -1;
        return hdr;
    }

    PipMenuCapture(ViewGroup menu, android.view.View fadingContent, SurfaceControl task, SurfaceControl controls, int ownerUid)
            throws ReflectiveOperationException {
        this.menu = menu;
        this.fadingContent = fadingContent;
        this.task = task;
        this.controls = controls;
        this.ownerUid = ownerUid;
        this.ui = menu.getHandler();
        this.material = new PipEdgeMaterial();
        this.api = new CaptureApi();
        thread = new HandlerThread("ColorPiP menu source", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    // Menu-space optics belong immediately above the video and below the scrim,
    // button material and glyphs. The menu may rebuild its background on resize.
    private void attachBehindMenu() {
        if (backing != null && menu.getBackground() == backing) return;
        originalBackground = menu.getBackground();
        if (originalBackground == null) {
            backing = this;
        } else {
            menu.setBackground(null);
            backing = new LayerDrawable(new Drawable[] { this, originalBackground });
        }
        menu.setBackground(backing);
    }

    void update(int[] bounds, float[] roundness, int width, int height, PipGlassProfile profile) {
        attachBehindMenu();
        material.setProfile(profile);
        if (this.width != width || this.height != height) {
            ++generation;
            hasFrame = false;
            this.width = width;
            this.height = height;
            setBounds(0, 0, width, height);
            frameBounds.set(0, 0, width, height);
        }
        geometry = PipLensGeometry.map(bounds, width, height, width, height, roundness);
        invalidateSelf();
        schedule();
    }

    boolean ownsBackground(ViewGroup view) {
        return menu == view && backing != null && menu.getBackground() == backing;
    }

    void hold() {
        holding = true;
    }

    void resume() {
        if (!holding) return;
        holding = false;
        misses = 0;
        schedule();
    }

    private void schedule() {
        if (closed || pending || scheduled) return;
        scheduled = true;
        menu.postOnAnimation(tick);
    }

    private void request() {
        scheduled = false;
        if (closed || pending || !menu.isAttachedToWindow() || !task.isValid() || !controls.isValid()
                || geometry == null || geometry.rects.length == 0) return;
        int w = width, h = height, token = generation;
        pending = true;
        worker.post(() -> {
            Sample result = null;
            try { result = api.capture(task, controls, ownerUid, w, h); }
            catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.d(TAG, "PiP frame inaccessible");
            }
            Sample frame = result;
            ui.post(() -> publish(token, frame));
        });
    }

    private static final class Sample {
        final Bitmap pixels;
        final boolean sdr;
        Sample(Bitmap pixels, boolean sdr) { this.pixels = pixels; this.sdr = sdr; }
    }

    private void publish(int token, Sample frame) {
        pending = false;
        if (closed) return;
        if (token == generation) {
            // There is at most one request in flight. A late but valid result is
            // still the newest sample. Null may indicate newly protected content.
            boolean gainmap = frame != null && android.os.Build.VERSION.SDK_INT >= 34 && frame.pixels.hasGainmap();
            boolean hdrMenu = useHdrMenu(gainmap);
            hasFrame = frame != null && (frame.sdr || hdrMenu);
            if (hasFrame) {
                displayedFrame = frame.pixels;
                material.bind(displayedFrame, width, height, true);
                if (!reported) {
                    Log.i(TAG, "Live PiP pixels uid=" + ownerUid + " controls=" + geometry.radii.length + " sampledFace=" + (frame.sdr || hdrMenu) + " gainmappedMenu=" + hdrMenu);
                    reported = true;
                }
                misses = 0;
            } else {
                displayedFrame = null;
                ++misses;
            }
            invalidateSelf();
        }
        if (misses == 0) schedule();
        else {
            scheduled = true;
            ui.postDelayed(tick, Math.min(500, RETRY_MS << Math.min(4, misses)));
        }
    }

    @Override public void draw(Canvas canvas) {
        if (!hasFrame || !canvas.isHardwareAccelerated()) return;
        float alpha = fadingContent == null || fadingContent == menu ? 1f : fadingContent.getAlpha();
        if (alpha <= 0) return;
        // Present the frame that supplied all six lenses in the very same display
        // list. Sampling only the lens would mix two different video timestamps.
        canvas.drawBitmap(displayedFrame, null, frameBounds, framePaint);
        if (alpha >= 1) {
            material.draw(canvas, geometry);
        } else {
            int save = canvas.saveLayerAlpha(0, 0, width, height, Math.round(255*alpha));
            material.draw(canvas, geometry);
            canvas.restoreToCount(save);
        }
    }

    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        displayedFrame = null;
        menu.removeCallbacks(tick);
        useHdrMenu(false);
        ui.removeCallbacks(tick);
        if (menu.getBackground() == backing) menu.setBackground(originalBackground);
        backing = null;
        originalBackground = null;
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
                if (buffer == null || (boolean)containsSecure.invoke(shot)
                        || (buffer.getUsage() & HardwareBuffer.USAGE_PROTECTED_CONTENT) != 0) return null;
                ColorSpace color = (ColorSpace)getColorSpace.invoke(shot);

                // Color gamut and dynamic range are independent. The compositor can
                // return an SDR YouTube task in Display P3 or extended sRGB.
                Boolean hdr = containsHdr == null ? null : (Boolean)containsHdr.invoke(shot);
                // asBitmap retains the gain map paired with this buffer. Wrapping
                // only the base buffer drops its extended highlights.
                Bitmap pixels = Boolean.TRUE.equals(hdr) && android.os.Build.VERSION.SDK_INT >= 34
                        ? (Bitmap)asBitmap.invoke(shot)
                        : Bitmap.wrapHardwareBuffer(buffer, color);
                boolean sdr = Boolean.FALSE.equals(hdr) && color != null;
                if (!reportedFormat && pixels != null) {
                    Log.i(TAG, "Task sample hdr=" + hdr + " color=" + color);
                    reportedFormat = true;
                }
                return pixels == null ? null : new Sample(pixels, sdr);
            }
        }
    }
}
