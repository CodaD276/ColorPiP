package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;

import android.graphics.SurfaceTexture;
import android.graphics.Rect;
import android.opengl.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.nio.*;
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
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(new float[]{-1,-1,1,-1,-1,1,1,1});
    private final PipBackdropBlur.Kernel[] blurKernels = new PipBackdropBlur.Kernel[PipLensGeometry.CONTROL_COUNT];
    private final int[] blurTexture = new int[2], blurBuffer = new int[2];
    private int blurWidth, blurHeight, horizontal, vertical;
    private int base,glass;
    private int[] lenses=new int[0];
    private PipGlassProfile profile = PipGlassProfile.DEFAULT;
    private float[] radii=new float[0];
    private boolean latched;
    private float opacity,fadeFrom,fadeTo;
    private long fadeStart,fadeDuration;
    private final Runnable fadeTick=this::redraw;
    private static final int EXT=GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
    private static final String VERT="attribute vec2 p; varying vec2 uv; void main(){uv=p*.5+.5;gl_Position=vec4(p,0,1);}";
    private static final String EXTERNAL="#extension GL_OES_EGL_image_external : require\nprecision highp float;uniform samplerExternalOES src; uniform mat4 transform; varying vec2 uv; vec4 video(vec2 st){return texture2D(src,(transform*vec4(st.x,1.-st.y,0.,1.)).xy);}";
    // uv is bottom-up. SurfaceTexture's transform expects GL bottom-up image coordinates.
    private static final String COPY=EXTERNAL+"void main(){gl_FragColor=video(vec2(uv.x,1.-uv.y));}";

    SdrGlassRenderer(SurfaceTexture target,int w,int h,int vw,int vh,Rect producer,Rect sampleRegion,
                    Handler ui,Consumer<Surface> ready,Runnable failure) {
        this.producer = new Rect(producer);
        this.sampleRegion = new Rect(sampleRegion);
        output=new Surface(target); width=w; height=h; videoW=vw; videoH=vh;
        this.ui=ui;this.ready=ready;this.failure=failure;
        vertices.position(0);
        thread.start();worker=new Handler(thread.getLooper());
        worker.post(this::open);
    }
    private void open(){
        try {
            display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] n=new int[1]; EGLConfig[] configs=new EGLConfig[1];
            if (!EGL14.eglInitialize(display,n,0,n,0) || !EGL14.eglChooseConfig(display,new int[]{
                    EGL14.EGL_RENDERABLE_TYPE,4,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_NONE},0,configs,0,1,n,0) || n[0]==0)
                throw new IllegalStateException("EGL config");
            context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
            window=EGL14.eglCreateWindowSurface(display,configs[0],output,new int[]{EGL14.EGL_NONE},0);
            if(!EGL14.eglMakeCurrent(display,window,window,context)) throw new IllegalStateException("EGL current");
            base=program(COPY);
            String textureInput="uniform vec2 bounds;uniform sampler2D blurImage;"
                    +"vec3 prior(vec2 p){return texture2D(blurImage,vec2(p.x/bounds.x,1.-p.y/bounds.y)).rgb;}";
            String lensUniforms="uniform vec2 origin,shape,viewport;uniform float corner,opacity;";
            String lensCoords="vec2 st=gl_FragCoord.xy/viewport;vec2 xy=vec2(st.x,1.-st.y)*bounds;"
                    +"vec2 p=xy-origin-shape*.5,a=max(shape*.5-corner,vec2(0.));"
                    +"vec2 radial=p-clamp(p,-a,a);float len=length(radial),depth=corner-len;";
            horizontal=program("precision highp float;"+textureInput + PipBackdropBlur.axisShader("blurX","prior",true)
                    +"void main(){gl_FragColor=vec4(blurX(vec2(gl_FragCoord.x,bounds.y-gl_FragCoord.y)),1.);}");
            String sampleVideo="vec3 sampleBackdrop(vec2 p){return video(p/bounds).rgb;}";
            vertical=program(EXTERNAL+textureInput+lensUniforms+sampleVideo+PipLensGeometry.colorShader(false)+PipBackdropBlur.axisShader("blurY","prior",false)
                    +"void main(){"+lensCoords+"if(depth<=0.)discard;"
                    +"gl_FragColor=vec4(edgeColor(blurY(xy),xy,shape,radial/max(.001,len),corner,depth),opacity*smoothstep(0.,1.5,depth));}");
            glass=program(EXTERNAL+lensUniforms+"uniform vec2 bounds;uniform float imagePass;"
                    +"uniform float softnessGain;"+sampleVideo
                    +PipLensGeometry.materialShader(false)
                    +"void main(){"+lensCoords+"vec3 srcColor=sampleBackdrop(xy);"
                    +"if(depth<=0.){if(imagePass<.5)discard;gl_FragColor=vec4(srcColor,1.);return;}"
                    +"vec3 color=glassColor(xy,p,shape,radial/max(.001,len),corner,depth,srcColor);"
                    +"if(imagePass<.5)color=edgeColor(color,xy,shape,radial/max(.001,len),corner,depth);"
                    +"gl_FragColor=vec4(clamp(color,0.,1.),imagePass>.5?1.:opacity*smoothstep(0.,1.5,depth));}");
            glUseProgram(vertical);glUniform1i(glGetUniformLocation(vertical,"blurImage"),1);
            glGenTextures(1,textures,0); configure(EXT,textures[0]);
            // Ijk renders into this surface using the original SurfaceView viewport,
            // even when the coded picture is smaller than the PiP output.
            decoder=new SurfaceTexture(textures[0]); decoder.setDefaultBufferSize(producer.width(),producer.height());
            decoder.setOnFrameAvailableListener(st->{if(!closed)try{
                st.updateTexImage();
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    int transfer=android.hardware.DataSpace.getTransfer(st.getDataSpace());
                    if (transfer==android.hardware.DataSpace.TRANSFER_ST2084 || transfer==android.hardware.DataSpace.TRANSFER_HLG)
                        throw new IllegalStateException("HDR uses original player output");
                }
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
            opacity=fadeFrom+(fadeTo-fadeFrom)*t*t*(3f-2f*t);
            if(t>=1f)fadeDuration=0;
            else worker.postDelayed(fadeTick,17);
        }
        if(fadeDuration==0 && opacity==0f && lenses.length>0)lenses=new int[0];
    }
    void resize(int w,int h){
        worker.post(()->{
            if(closed || decoder==null || w<=0 || h<=0 || (w==width && h==height))return;
            // Keep decoder pixels and their crop stable. Only the display coordinates change.
            width=w;height=h;
            lenses = new int[0];
            try {
                if(latched){draw();worker.postDelayed(()->{
                    if(!closed && latched)try{draw();}catch(RuntimeException e){failed(e);}
                },48);}
                Log.i("ColorPiPSdrLens","GL viewport "+w+"x"+h+" EGL="+surfaceSize[0]+"x"+surfaceSize[1]);
            }catch(RuntimeException e){failed(e);}
        });
    }
    private void draw(){
        updateFade();
        glDisable(GL_BLEND);
        EGL14.eglQuerySurface(display,window,EGL14.EGL_WIDTH,surfaceSize,0);
        EGL14.eglQuerySurface(display,window,EGL14.EGL_HEIGHT,surfaceSize,1);
        int outW=surfaceSize[0],outH=surfaceSize[1];
        if(outW<=0 || outH<=0)return;
        glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,outW,outH);paint(base,EXT,textures[0]);
        if(lenses.length>0 && opacity>0f && profile.samplesVideo()){
            glEnable(GL_SCISSOR_TEST);glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
            glUseProgram(glass);glUniform2f(glGetUniformLocation(glass,"bounds"),width,height);
            glUniform2f(glGetUniformLocation(glass,"viewport"),outW,outH);
            glUniform1f(glGetUniformLocation(glass,"softnessGain"),profile.softnessGain());
            glUniform1f(glGetUniformLocation(glass,"opacity"),opacity);
            setLensProfile(glass);
            float blurGain=profile.backdropBlurGain();
            glUniform1f(glGetUniformLocation(glass,"haloGain"),profile.factor(PipGlassProfile.Control.CONTOUR_HALO));
            if (blurGain > 0f) {
                ensureBlurBuffer();
                glUseProgram(vertical);
                setLensProfile(vertical);
            }
            for(int i=0;i<lenses.length;i+=4){
                int x=lenses[i],y=lenses[i+1],w=lenses[i+2],h=lenses[i+3];
                if(w<=0 || h<=0 || x+w>width || y+h>height)continue;
                int left=x*outW/width,bottom=(height-y-h)*outH/height;
                int right=((x+w)*outW+width-1)/width,top=((height-y)*outH+height-1)/height;
                int index=i/4;
                if (blurGain > 0f) {
                    if (blurKernels[index] == null) blurKernels[index] = new PipBackdropBlur.Kernel();
                    PipBackdropBlur.Kernel kernel = blurKernels[index];
                    float sigma = PipBackdropBlur.sigma(Math.min(w,h),blurGain);
                    kernel.update(sigma);
                    int pad = PipBackdropBlur.support(sigma) + 2;
                    // Render the curved image and its ordinary video neighbours before
                    // filtering. Only the final pass clips at the control's silhouette.
                    glBindFramebuffer(GL_FRAMEBUFFER,blurBuffer[0]);glViewport(0,0,width,height);
                    glDisable(GL_BLEND);clipLens(x,y,w,h,pad,pad);
                    lensUniforms(glass,x,y,w,h,radii[index],width,height);
                    glUniform1f(glGetUniformLocation(glass,"imagePass"),1f);
                    paint(glass,EXT,textures[0]);

                    glBindFramebuffer(GL_FRAMEBUFFER,blurBuffer[1]);clipLens(x,y,w,h,2,pad);
                    glUseProgram(horizontal);glUniform2f(glGetUniformLocation(horizontal,"bounds"),width,height);
                    uploadKernel(horizontal,kernel);
                    paint(horizontal,GL_TEXTURE_2D,blurTexture[0]);

                    glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,outW,outH);glEnable(GL_BLEND);
                    glScissor(left,bottom,right-left,top-bottom);
                    lensUniforms(vertical,x,y,w,h,radii[index],outW,outH);
                    uploadKernel(vertical,kernel);
                    glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,blurTexture[1]);
                    glActiveTexture(GL_TEXTURE0);paint(vertical,EXT,textures[0]);
                } else {
                    glScissor(left,bottom,right-left,top-bottom);
                    lensUniforms(glass,x,y,w,h,radii[index],outW,outH);
                    glUniform1f(glGetUniformLocation(glass,"imagePass"),0f);
                    paint(glass,EXT,textures[0]);
                }
            }
            glDisable(GL_SCISSOR_TEST);glDisable(GL_BLEND);
        }
        if(!EGL14.eglSwapBuffers(display,window))throw new IllegalStateException("swap");
        submittedFrame = true;
    }
    private void setLensProfile(int program) {
        glUniform1f(glGetUniformLocation(program,"refractionWidth"),
                profile.factor(PipGlassProfile.Control.REFRACTION_WIDTH));
        glUniform1f(glGetUniformLocation(program,"dispersionWidth"),
                profile.factor(PipGlassProfile.Control.DISPERSION_WIDTH));
        glUniform1f(glGetUniformLocation(program,"refractionGain"),profile.refractionGain());
        glUniform1f(glGetUniformLocation(program,"refractionBody"),profile.refractionBody());
        glUniform1f(glGetUniformLocation(program,"dispersionGain"),profile.dispersionGain());
        glUniform4f(glGetUniformLocation(program,"opticalDetail"),profile.factor(PipGlassProfile.Control.LENS_SHOULDER),
                profile.factor(PipGlassProfile.Control.LIGHT_BAND),profile.factor(PipGlassProfile.Control.CAPSULE_END),profile.extraDispersion());
    }

    private void lensUniforms(int program,int x,int y,int w,int h,float r,int outW,int outH) {
        glUseProgram(program);
        glUniform2f(glGetUniformLocation(program,"bounds"),width,height);
        glUniform2f(glGetUniformLocation(program,"viewport"),outW,outH);
        glUniform2f(glGetUniformLocation(program,"origin"),x,y);
        glUniform2f(glGetUniformLocation(program,"shape"),w,h);
        glUniform1f(glGetUniformLocation(program,"corner"),r);
        glUniform1f(glGetUniformLocation(program,"opacity"),opacity);
    }

    private void clipLens(int x,int y,int w,int h,int padX,int padY) {
        int l=Math.max(0,x-padX), b=Math.max(0,height-y-h-padY);
        glScissor(l,b,Math.min(width,x+w+padX)-l,Math.min(height,height-y+padY)-b);
    }

    private static void uploadKernel(int program,PipBackdropBlur.Kernel k) {
        glUniform1f(glGetUniformLocation(program,"centerWeight"),k.center);
        glUniform1i(glGetUniformLocation(program,"pairs"),k.pairs);
        if (k.pairs>0) glUniform2fv(glGetUniformLocation(program,"taps[0]"),k.pairs,k.taps,0);
    }

    private void ensureBlurBuffer() {
        if (blurWidth==width && blurHeight==height) return;
        if (blurTexture[0]==0) {
            glGenTextures(2,blurTexture,0);glGenFramebuffers(2,blurBuffer,0);
        }
        glActiveTexture(GL_TEXTURE1);
        for (int i=0;i<2;i++) {
            configure(GL_TEXTURE_2D,blurTexture[i]);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,width,height,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
            glBindFramebuffer(GL_FRAMEBUFFER,blurBuffer[i]);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,blurTexture[i],0);
            if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete PiP blur framebuffer");
        }
        glActiveTexture(GL_TEXTURE0);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        blurWidth=width;blurHeight=height;
    }

    private void paint(int program,int target,int tex){
        glUseProgram(program);glBindTexture(target,tex);int m=glGetUniformLocation(program,"transform");
        if(m>=0)glUniformMatrix4fv(m,1,false,matrix,0);
        glVertexAttribPointer(0,2,GL_FLOAT,false,0,vertices);glEnableVertexAttribArray(0);glDrawArrays(GL_TRIANGLE_STRIP,0,4);
    }
    private static void configure(int target,int tex){
        glBindTexture(target,tex);glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    }
    private static int shader(int type,String src){
        int s=glCreateShader(type);glShaderSource(s,src);glCompileShader(s);int[] ok=new int[1];glGetShaderiv(s,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException(glGetShaderInfoLog(s));return s;
    }
    private static int program(String frag){
        int p=glCreateProgram();glAttachShader(p,shader(GL_VERTEX_SHADER,VERT));glAttachShader(p,shader(GL_FRAGMENT_SHADER,frag));glBindAttribLocation(p,0,"p");glLinkProgram(p);
        int[] ok=new int[1];glGetProgramiv(p,GL_LINK_STATUS,ok,0);if(ok[0]==0)throw new IllegalStateException(glGetProgramInfoLog(p));return p;
    }
    private void failed(Exception e){Log.w("ColorPiPSdrLens","GPU trial failed",e);ui.post(()->{if(!closed)failure.run();});}
    void close(){
        closed=true;worker.post(()->{if(decoder!=null)decoder.release();
            if(display!=null && display!=EGL14.EGL_NO_DISPLAY){
                EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
                if(window!=null)EGL14.eglDestroySurface(display,window);if(context!=null)EGL14.eglDestroyContext(display,context);EGL14.eglTerminate(display);
            }
            output.release();thread.quitSafely();
        });
    }
}
