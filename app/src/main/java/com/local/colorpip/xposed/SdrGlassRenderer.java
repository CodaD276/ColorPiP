package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;

import android.graphics.SurfaceTexture;
import android.graphics.Rect;
import android.hardware.DataSpace;
import android.opengl.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.util.function.Consumer;
import static android.opengl.GLES20.*;

/** One decoder latch per display submission. Only the optical input can be downsampled. */
final class SdrGlassRenderer {
    private final HandlerThread thread = new HandlerThread("ColorPiP SDR compositor");
    private final Handler worker;
    private final Handler ui;
    private final Surface output;
    private int width,height;
    private final int videoW,videoH;
    private final Rect producer, sampleRegion;
    volatile boolean submittedFrame;
    private final Consumer<Surface> ready;
    private final Runnable failure;
    private volatile boolean closed;
    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface window;
    private SurfaceTexture decoder;
    private final int[] textures=new int[1];
    private final int[] surfaceSize=new int[2];
    private final float[] matrix=new float[16];
    private SdrLensPass pass;
    private int[] lenses=new int[0];
    private PipGlassProfile profile = PipGlassProfile.DEFAULT;
    private float[] radii=new float[0];
    private boolean latched;
    private float opacity,fadeFrom,fadeTo;
    private long fadeStart,fadeDuration;
    private final Runnable fadeTick=this::redraw;
    SdrGlassRenderer(SurfaceTexture target,int w,int h,int vw,int vh,Rect producer,Rect sampleRegion,
                    Handler ui,Consumer<Surface> ready,Runnable failure) {
        this.producer = new Rect(producer);
        this.sampleRegion = new Rect(sampleRegion);
        output=new Surface(target); width=w; height=h; videoW=vw; videoH=vh;
        this.ui=ui;this.ready=ready;this.failure=failure;
        thread.start();worker=new Handler(thread.getLooper());
        worker.post(this::open);
    }
    static boolean sdrFrame(int dataSpace) {
        // Validate the actual texture on every latch, including after a change
        // of representation that reused the same decoder and Surface.
        switch (DataSpace.getTransfer(dataSpace)) {
            case DataSpace.TRANSFER_SRGB:
            case DataSpace.TRANSFER_SMPTE_170M:
            case DataSpace.TRANSFER_GAMMA2_2:
            case DataSpace.TRANSFER_GAMMA2_6:
            case DataSpace.TRANSFER_GAMMA2_8: return true;
            default: return false;
        }
    }
    private void open(){
        try {
            EGLDisplay candidate = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] n=new int[1]; EGLConfig[] configs=new EGLConfig[1];
            if (EGL14.EGL_NO_DISPLAY.equals(candidate) || !EGL14.eglInitialize(candidate,n,0,n,0))
                throw new IllegalStateException("EGL initialization");
            display = candidate; // Only a successful initialize owns a display reference.
            if (!EGL14.eglChooseConfig(display,new int[]{
                    EGL14.EGL_RENDERABLE_TYPE,4,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_NONE},0,configs,0,1,n,0) || n[0]==0)
                throw new IllegalStateException("EGL config");
            context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
            if (EGL14.EGL_NO_CONTEXT.equals(context)) throw new IllegalStateException("EGL context");
            window=EGL14.eglCreateWindowSurface(display,configs[0],output,new int[]{EGL14.EGL_NONE},0);
            if(EGL14.EGL_NO_SURFACE.equals(window) || !EGL14.eglMakeCurrent(display,window,window,context)) throw new IllegalStateException("EGL current");
            pass = new SdrLensPass(textures, matrix);
            glGenTextures(1,textures,0); configure(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textures[0]);
            // Ijk renders into this surface using the original SurfaceView viewport,
            // even when the coded picture is smaller than the PiP output.
            decoder=new SurfaceTexture(textures[0]); decoder.setDefaultBufferSize(producer.width(),producer.height());
            decoder.setOnFrameAvailableListener(st->{if(!closed)try{
                st.updateTexImage();
                latched=false;
                if (!sdrFrame(st.getDataSpace()))
                    throw new IllegalStateException("Non-SDR or unclassified frame uses native output");
                st.getTransformMatrix(matrix);
                if (!sampleRegion.equals(producer)) {
                    float w = producer.width(), h = producer.height();
                    android.opengl.Matrix.translateM(matrix,0,sampleRegion.left/w,1f-sampleRegion.bottom/h,0f);
                    android.opengl.Matrix.scaleM(matrix,0,sampleRegion.width()/w,sampleRegion.height()/h,1f);
                }
                latched=true;draw();
            }catch(RuntimeException e){failed(e);}},worker);
            Surface input=new Surface(decoder);ui.post(()->{if(closed)input.release();else ready.accept(input);});
            Log.i("ColorPiPSdrLens","GL coded="+videoW+"x"+videoH+" producer="+width+"x"+height+" glass="+width+"x"+height+" output="+width+"x"+height);
        }catch(RuntimeException e){failed(e);}
    }
    void reveal(PipLensGeometry geometry,PipGlassProfile glassProfile,long started,long duration){
        int[] bounds=geometry.rects;
        worker.post(()->{
            if(closed)return;
            boolean changed=!profile.equals(glassProfile) || !java.util.Arrays.equals(lenses,bounds) || !java.util.Arrays.equals(radii,geometry.radii);
            profile=glassProfile;
            radii=geometry.radii;
            lenses=bounds;
            if(fadeTo!=1f || opacity==0f && fadeDuration==0)beginFade(1f,started,duration);
            else if(changed)redraw();
        });
    }
    void conceal(long started,long duration){
        worker.post(()->{if(!closed && lenses.length>0)beginFade(0f,started,duration);});
    }
    private void beginFade(float target,long started,long duration){
        fadeFrom=opacity;fadeTo=target;fadeStart=started;fadeDuration=duration;
        if(duration==0)opacity=target;
        redraw();
    }
    private void redraw(){
        if(!closed && latched)try{draw();}catch(RuntimeException e){failed(e);}
    }
    private void updateFade(){
        worker.removeCallbacks(fadeTick);
        if(fadeDuration>0){
            float t=Math.max(0f,Math.min(1f,(float)(SystemClock.uptimeMillis()-fadeStart)/fadeDuration));
            opacity=fadeFrom+(fadeTo-fadeFrom)*PipOptics.fade(t);
            if(t>=1f)fadeDuration=0;
            else worker.postDelayed(fadeTick,17);
        }
        if(fadeDuration==0 && opacity==0f && lenses.length>0)lenses=new int[0];
    }
    void refresh() { worker.post(this::redraw); }
    void resize(int w,int h){
        worker.post(()->{
            if(closed || decoder==null || w<=0 || h<=0 || (w==width && h==height))return;
            // Keep decoder pixels and their crop stable. Only the display coordinates change.
            width=w;height=h;
            lenses = new int[0];
            try {
                if (latched) draw();
                Log.i("ColorPiPSdrLens","GL viewport "+w+"x"+h+" EGL="+surfaceSize[0]+"x"+surfaceSize[1]);
            }catch(RuntimeException e){failed(e);}
        });
    }
    private void draw(){
        updateFade();
        EGL14.eglQuerySurface(display,window,EGL14.EGL_WIDTH,surfaceSize,0);
        EGL14.eglQuerySurface(display,window,EGL14.EGL_HEIGHT,surfaceSize,1);
        int outW=surfaceSize[0],outH=surfaceSize[1];
        if(outW<=0 || outH<=0)return;
        pass.draw(width,height,outW,outH,lenses,radii,profile,opacity);
        if(!EGL14.eglSwapBuffers(display,window))throw new IllegalStateException("swap");
        submittedFrame = true;
    }
    private static void configure(int target,int tex){
        glBindTexture(target,tex);glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    }
    private void failed(Exception e){Log.w("ColorPiPSdrLens","GL rendering failed",e);ui.post(()->{if(!closed)failure.run();});}
    void close() {
        if (closed) return;
        closed = true;
        worker.post(() -> {
            try {
                if (decoder != null) decoder.release();
                if (pass != null) {
                    pass.close();
                    glDeleteTextures(1, textures, 0);
                }
            } finally {
                if (display != null) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (window != null && !EGL14.EGL_NO_SURFACE.equals(window)) EGL14.eglDestroySurface(display, window);
                    if (context != null && !EGL14.EGL_NO_CONTEXT.equals(context)) EGL14.eglDestroyContext(display, context);
                    EGL14.eglTerminate(display);
                    EGL14.eglReleaseThread();
                }
                output.release();
                thread.quitSafely();
            }
        });
    }
}
