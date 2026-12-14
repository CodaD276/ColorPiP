package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;
import java.nio.*;
import static android.opengl.GLES20.*;
import android.opengl.GLES11Ext;

/** A single EGL context owns the programs and two reusable, full-resolution filter targets. */
final class SdrLensPass {
    private final float[] matrix;
    private final int[] textures;
    private int width,height;
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(new float[]{-1,-1,1,-1,-1,1,1,1});
    private final PipBackdropBlur.Kernel[] blurKernels = new PipBackdropBlur.Kernel[PipLensGeometry.CONTROL_COUNT];
    private final int[] blurTexture = new int[2], blurBuffer = new int[2];
    private int blurWidth,blurHeight;
    private final Program horizontal,vertical,base,glass;
    private PipGlassProfile profile;
    private float opacity;
    private int[] lenses;
    private static final int EXT=GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
    private static final String VERT="attribute vec2 p; varying vec2 uv; void main(){uv=p*.5+.5;gl_Position=vec4(p,0,1);}";
    private static final String EXTERNAL="#extension GL_OES_EGL_image_external : require\nprecision highp float;uniform samplerExternalOES src; uniform mat4 transform; varying vec2 uv; vec4 video(vec2 st){return texture2D(src,(transform*vec4(st.x,1.-st.y,0.,1.)).xy);}";
    // uv is bottom-up. SurfaceTexture's transform expects GL bottom-up image coordinates.
    private static final String COPY=EXTERNAL+"void main(){gl_FragColor=video(vec2(uv.x,1.-uv.y));}";


    SdrLensPass(int[] video, float[] transform) {
        textures = video;
        matrix = transform;
        vertices.position(0);
        base=new Program(COPY);
        String textureInput="uniform vec2 bounds,tileOrigin,tileSize;uniform sampler2D blurImage;"
                +"vec3 prior(vec2 p){return texture2D(blurImage,(vec2(p.x,bounds.y-p.y)-tileOrigin)/tileSize).rgb;}";
        String lensUniforms="uniform vec2 origin,shape,viewport,passOrigin;uniform float corner,opacity;";
        String lensCoords="vec2 st=(gl_FragCoord.xy+passOrigin)/viewport;vec2 xy=vec2(st.x,1.-st.y)*bounds;"
                +"vec2 p=xy-origin-shape*.5,a=max(shape*.5-corner,vec2(0.));"
                +"vec2 radial=p-clamp(p,-a,a);float len=length(radial),depth=corner-len;";
        horizontal=new Program("precision highp float;"+textureInput + PipBackdropBlur.axisShader("blurX","prior",true)
                +"void main(){gl_FragColor=vec4(blurX(vec2(gl_FragCoord.x,bounds.y-gl_FragCoord.y)),1.);}");
        String sampleVideo="vec3 sampleBackdrop(vec2 p){return video(p/bounds).rgb;}";
        vertical=new Program(EXTERNAL+textureInput+lensUniforms+sampleVideo+PipLensGeometry.colorShader(false)+PipBackdropBlur.axisShader("blurY","prior",false)
                +"void main(){"+lensCoords+"if(depth<=0.)discard;"
                +"gl_FragColor=vec4(edgeColor(blurY(xy),xy,shape,radial/max(.001,len),corner,depth),opacity*smoothstep(0.,1.5,depth));}");
        glass=new Program(EXTERNAL+lensUniforms+"uniform vec2 bounds;uniform float imagePass;"
                +"uniform float softnessGain;"+sampleVideo
                +PipLensGeometry.materialShader(false)
                +"void main(){"+lensCoords+"vec3 srcColor=sampleBackdrop(xy);"
                +"if(depth<=0.){if(imagePass<.5)discard;gl_FragColor=vec4(srcColor,1.);return;}"
                +"vec3 color=glassColor(xy,p,shape,radial/max(.001,len),corner,depth,srcColor);"
                +"if(imagePass<.5)color=edgeColor(color,xy,shape,radial/max(.001,len),corner,depth);"
                +"gl_FragColor=vec4(clamp(color,0.,1.),imagePass>.5?1.:opacity*smoothstep(0.,1.5,depth));}");
        glUseProgram(vertical.id); glUniform1i(vertical.blurImage,1);
    }

    void draw(int width,int height,int outW,int outH,int[] lenses,float[] radii,
              PipGlassProfile profile,float opacity) {
        this.width=width;
        this.height=height;
        this.profile=profile;
        this.opacity=opacity;
        this.lenses=lenses;
        glDisable(GL_BLEND);
        glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,outW,outH);paint(base,EXT,textures[0]);
        if(lenses.length>0 && opacity>0f && profile.samplesVideo()){
            glEnable(GL_SCISSOR_TEST);glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
            glUseProgram(glass.id);glUniform2f(glass.bounds,width,height);
            glUniform2f(glass.viewport,outW,outH);
            glUniform1f(glass.softnessGain,profile.softnessGain());
            glUniform1f(glass.opacity,opacity);
            setLensProfile(glass);
            float blurGain=profile.backdropBlurGain();
            glUniform1f(glass.haloGain,profile.factor(PipGlassProfile.Control.CONTOUR_HALO));
            if (blurGain > 0f) {
                ensureBlurBuffer(blurGain);
                glUseProgram(vertical.id);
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
                    // Anchor a full-resolution working rectangle in bottom-left GL coordinates.
                    int ox = Math.max(0, Math.min(x-pad, width-blurWidth));
                    int oy = Math.max(0, Math.min(height-y-h-pad, height-blurHeight));
                    glBindFramebuffer(GL_FRAMEBUFFER,blurBuffer[0]);
                    glViewport(0,0,blurWidth,blurHeight);
                    glDisable(GL_BLEND);clipLens(ox,oy,x,y,w,h,pad,pad);
                    lensUniforms(glass,x,y,w,h,radii[index],width,height);
                    glUniform2f(glass.passOrigin,ox,oy);
                    glUniform1f(glass.imagePass,1f);
                    paint(glass,EXT,textures[0]);

                    glBindFramebuffer(GL_FRAMEBUFFER,blurBuffer[1]);clipLens(ox,oy,x,y,w,h,2,pad);
                    glUseProgram(horizontal.id);glUniform2f(horizontal.bounds,blurWidth,blurHeight);
                    glUniform2f(horizontal.tileSize,blurWidth,blurHeight);
                    uploadKernel(horizontal,kernel);
                    paint(horizontal,GL_TEXTURE_2D,blurTexture[0]);

                    glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,outW,outH);glEnable(GL_BLEND);
                    glScissor(left,bottom,right-left,top-bottom);
                    lensUniforms(vertical,x,y,w,h,radii[index],outW,outH);
                    glUniform2f(vertical.tileOrigin,ox,oy);
                    glUniform2f(vertical.tileSize,blurWidth,blurHeight);
                    uploadKernel(vertical,kernel);
                    glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,blurTexture[1]);
                    glActiveTexture(GL_TEXTURE0);paint(vertical,EXT,textures[0]);
                } else {
                    glScissor(left,bottom,right-left,top-bottom);
                    lensUniforms(glass,x,y,w,h,radii[index],outW,outH);
                    glUniform2f(glass.passOrigin,0,0);
                    glUniform1f(glass.imagePass,0f);
                    paint(glass,EXT,textures[0]);
                }
            }
            glDisable(GL_SCISSOR_TEST);glDisable(GL_BLEND);
        }
    }
    private void setLensProfile(Program program) {
        glUniform1f(program.refractionWidth,
                profile.factor(PipGlassProfile.Control.REFRACTION_WIDTH));
        glUniform1f(program.dispersionWidth,
                profile.factor(PipGlassProfile.Control.DISPERSION_WIDTH));
        glUniform1f(program.refractionGain,profile.refractionGain());
        glUniform1f(program.refractionBody,profile.refractionBody());
        glUniform1f(program.dispersionGain,profile.dispersionGain());
        glUniform4f(program.opticalDetail,profile.factor(PipGlassProfile.Control.LENS_SHOULDER),
                profile.factor(PipGlassProfile.Control.LIGHT_BAND),profile.factor(PipGlassProfile.Control.CAPSULE_END),profile.extraDispersion());
    }

    private void lensUniforms(Program program,int x,int y,int w,int h,float r,int outW,int outH) {
        glUseProgram(program.id);
        glUniform2f(program.bounds,width,height);
        glUniform2f(program.viewport,outW,outH);
        glUniform2f(program.origin,x,y);
        glUniform2f(program.shape,w,h);
        glUniform1f(program.corner,r);
        glUniform1f(program.opacity,opacity);
    }

    private void clipLens(int ox,int oy,int x,int y,int w,int h,int padX,int padY) {
        int l=Math.max(0,x-padX), b=Math.max(0,height-y-h-padY);
        glScissor(l-ox,b-oy,Math.min(width,x+w+padX)-l,Math.min(height,height-y+padY)-b);
    }

    private static void uploadKernel(Program program,PipBackdropBlur.Kernel k) {
        glUniform1f(program.centerWeight,k.center);
        glUniform1i(program.pairs,k.pairs);
        if (k.pairs>0) glUniform2fv(program.taps,k.pairs,k.taps,0);
    }

    // Called on the owning GL thread before its private context is detached.
    void close() {
        glUseProgram(0);
        glDeleteFramebuffers(blurBuffer.length, blurBuffer, 0);
        glDeleteTextures(blurTexture.length, blurTexture, 0);
        glDeleteProgram(base.id);
        glDeleteProgram(horizontal.id);
        glDeleteProgram(vertical.id);
        glDeleteProgram(glass.id);
    }

    private void ensureBlurBuffer(float gain) {
        long extent = PipBlurArea.extent(width,height,lenses,gain);
        int width = (int)(extent >>> 32), height = (int)extent;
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

    private void paint(Program program,int target,int tex){
        glUseProgram(program.id);glBindTexture(target,tex);int m=program.transform;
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
        int p=glCreateProgram();int v=shader(GL_VERTEX_SHADER,VERT), f=shader(GL_FRAGMENT_SHADER,frag);
        glAttachShader(p,v);glAttachShader(p,f);glDeleteShader(v);glDeleteShader(f);glBindAttribLocation(p,0,"p");glLinkProgram(p);
        int[] ok=new int[1];glGetProgramiv(p,GL_LINK_STATUS,ok,0);if(ok[0]==0)throw new IllegalStateException(glGetProgramInfoLog(p));return p;
    }
    // Locations are immutable until relink. Inactive uniforms resolve to -1.
    private static final class Program {
        final int id;
        final int blurImage;
        final int bounds;
        final int centerWeight;
        final int corner;
        final int dispersionGain;
        final int dispersionWidth;
        final int haloGain;
        final int imagePass;
        final int opacity;
        final int opticalDetail;
        final int origin;
        final int pairs;
        final int passOrigin;
        final int refractionBody;
        final int refractionGain;
        final int refractionWidth;
        final int shape;
        final int softnessGain;
        final int taps;
        final int tileOrigin;
        final int tileSize;
        final int transform;
        final int viewport;
        Program(String fragment) {
            id = program(fragment);
            blurImage = glGetUniformLocation(id,"blurImage");
            bounds = glGetUniformLocation(id,"bounds");
            centerWeight = glGetUniformLocation(id,"centerWeight");
            corner = glGetUniformLocation(id,"corner");
            dispersionGain = glGetUniformLocation(id,"dispersionGain");
            dispersionWidth = glGetUniformLocation(id,"dispersionWidth");
            haloGain = glGetUniformLocation(id,"haloGain");
            imagePass = glGetUniformLocation(id,"imagePass");
            opacity = glGetUniformLocation(id,"opacity");
            opticalDetail = glGetUniformLocation(id,"opticalDetail");
            origin = glGetUniformLocation(id,"origin");
            pairs = glGetUniformLocation(id,"pairs");
            passOrigin = glGetUniformLocation(id,"passOrigin");
            refractionBody = glGetUniformLocation(id,"refractionBody");
            refractionGain = glGetUniformLocation(id,"refractionGain");
            refractionWidth = glGetUniformLocation(id,"refractionWidth");
            shape = glGetUniformLocation(id,"shape");
            softnessGain = glGetUniformLocation(id,"softnessGain");
            taps = glGetUniformLocation(id,"taps[0]");
            tileOrigin = glGetUniformLocation(id,"tileOrigin");
            tileSize = glGetUniformLocation(id,"tileSize");
            transform = glGetUniformLocation(id,"transform");
            viewport = glGetUniformLocation(id,"viewport");
        }
    }
}
