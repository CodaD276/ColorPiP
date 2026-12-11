package com.local.colorpip.xposed;

import com.local.colorpip.core.PipGlassProfile;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/** The same live edge shader for SurfaceView video and system PiP task textures. */
final class PipEdgeMaterial {
    // Composite only the change in the captured pixels so the underlying HDR surface
    // keeps the display's native brightness everywhere the material is neutral.
    private static final String OVERLAY =
            "uniform float sampledFace;"
            + "half4 overlay(float3 src,float3 target,float depth){"
            + "float coverage=smoothstep(0.,1.5,depth);"
            + "if(sampledFace>.5)return half4(target,1.)*coverage;"
            + "float3 delta=target-src;"
            + "float3 need=max(delta/max(1.-src,float3(.12)),-delta/max(src,float3(.12)));"
            + "float alpha=clamp(max(need.r,max(need.g,need.b)),0.,1.);"
            + "return half4(clamp(src*alpha+delta,float3(0.),float3(alpha)),alpha)*coverage;}";

    private static final String GLASS = "uniform shader video;uniform float imagePass;"
            + "uniform float2 origin,size;uniform float radius,softnessGain;"
            + "float3 sampleBackdrop(float2 p){return video.eval(p).rgb;}"
            + OVERLAY + PipLensGeometry.materialShader(true)
            + "half4 main(float2 point){float2 p=point-origin-size*.5,a=max(size*.5-radius,float2(0.));"
            + "float2 radial=p-clamp(p,-a,a);float len=length(radial),depth=radius-len;"
            + "float3 src=sampleBackdrop(point);if(depth<=0.)return imagePass>.5?half4(src,1.):half4(0.);"
            + "float3 target=glassColor(point,p,size,radial/max(len,.001),radius,depth,src);"
            + "return imagePass>.5?half4(target,1.):overlay(src,edgeColor(target,point,size,radial/max(.001,len),radius,depth),depth);}";

    private static final String COMPOSITE = "uniform shader original,filtered;"
            + "uniform float2 offset,origin,size;uniform float radius;"
            + "float3 sampleBackdrop(float2 p){return original.eval(p).rgb;}"
            + OVERLAY + PipLensGeometry.colorShader(true)
            + "half4 main(float2 point){float2 p=point-origin-size*.5,a=max(size*.5-radius,float2(0.));"
            + "float2 radial=p-clamp(p,-a,a);float len=length(radial),depth=radius-len;if(depth<=0.)return half4(0.);"
            + "float2 uv=point+offset;float3 color=edgeColor(filtered.eval(point).rgb,uv,size,radial/max(.001,len),radius,depth);"
            + "return overlay(sampleBackdrop(uv),color,depth);}";

    private final RuntimeShader shader = new RuntimeShader(GLASS);
    private final RuntimeShader composite = new RuntimeShader(COMPOSITE);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LensLayer[] layers = new LensLayer[PipLensGeometry.CONTROL_COUNT];
    private int generation;

    private static final class LensLayer {
        final RenderNode node = new RenderNode("ColorPiP lens");
        int generation = -1, x, y, width, height;
        float corner, sigma = -1f;
        RenderEffect blur;
    }

    private PipGlassProfile currentProfile;

    PipEdgeMaterial() {
        setProfile(PipGlassProfile.DEFAULT);
        paint.setShader(shader);
    }

    void setProfile(PipGlassProfile profile) {
        if (profile.equals(currentProfile)) return;
        currentProfile = profile;
        generation++;
        shader.setFloatUniform("haloGain", profile.factor(PipGlassProfile.Control.CONTOUR_HALO));
        shader.setFloatUniform("softnessGain", profile.softnessGain());
        setLensProfile(shader, profile);
        setLensProfile(composite, profile);
    }

    private static void setLensProfile(RuntimeShader shader, PipGlassProfile profile) {
        shader.setFloatUniform("refractionWidth", profile.factor(PipGlassProfile.Control.REFRACTION_WIDTH));
        shader.setFloatUniform("dispersionWidth", profile.factor(PipGlassProfile.Control.DISPERSION_WIDTH));
        shader.setFloatUniform("refractionGain", profile.refractionGain());
        shader.setFloatUniform("refractionBody", profile.refractionBody());
        shader.setFloatUniform("dispersionGain", profile.dispersionGain());
        shader.setFloatUniform("opticalDetail", profile.factor(PipGlassProfile.Control.LENS_SHOULDER),
                profile.factor(PipGlassProfile.Control.LIGHT_BAND), profile.factor(PipGlassProfile.Control.CAPSULE_END),profile.extraDispersion());
    }

    void bind(Bitmap frame, int width, int height) {
        bind(frame, width, height, false);
    }

    void bind(Bitmap frame, int width, int height, boolean sampledFace) {
        // A task capture and the displayed video may have different presentation times.
        // Within an SDR lens, present all optical terms from one sample.
        shader.setFloatUniform("sampledFace", sampledFace ? 1f : 0f);
        composite.setFloatUniform("sampledFace", sampledFace ? 1f : 0f);
        BitmapShader sample = new BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        sample.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        Matrix matrix = new Matrix();
        matrix.setScale(width / (float)frame.getWidth(), height / (float)frame.getHeight());
        sample.setLocalMatrix(matrix);
        shader.setInputShader("video", sample);
        composite.setInputShader("original", sample);
        generation++;
    }

    void draw(Canvas canvas, PipLensGeometry geometry) {
        int[] rects = geometry.rects;
        for (int i=0; i<rects.length; i+=4) {
            int x=rects[i], y=rects[i+1], w=rects[i+2], h=rects[i+3];
            float r=geometry.radii[i/4];
            float gain = currentProfile.backdropBlurGain();
            if (gain > 0f && r > 0f) {
                drawBlurredLens(canvas, i/4, x, y, w, h, r, PipBackdropBlur.sigma(Math.min(w,h),gain));
            } else {
                shader.setFloatUniform("imagePass", 0f);
                setShape(x, y, w, h, r);
                canvas.drawRoundRect(x, y, x+w, y+h, r, r, paint);
            }
        }
    }

    private void setShape(int x, int y, int w, int h, float corner) {
        shader.setFloatUniform("origin", (float)x, (float)y);
        shader.setFloatUniform("size", (float)w, (float)h);
        shader.setFloatUniform("radius", corner);
    }

    private void drawBlurredLens(Canvas canvas, int index, int x, int y, int w, int h, float r, float sigma) {
        LensLayer layer = layers[index];
        if (layer == null) layers[index] = layer = new LensLayer();
        if (layer.generation != generation || layer.x != x || layer.y != y || layer.width != w
                || layer.height != h || layer.corner != r || !layer.node.hasDisplayList()) {
            int pad = (int)Math.ceil(3f*sigma) + 2;
            int left = x-pad, top = y-pad;
            layer.node.setPosition(left, top, x+w+pad, y+h+pad);
            shader.setFloatUniform("imagePass", 1f);
            setShape(x, y, w, h, r);
            Canvas recording = layer.node.beginRecording();
            recording.translate(-left, -top);
            recording.drawRect(left, top, x+w+pad, y+h+pad, paint);
            layer.node.endRecording();

            if (layer.sigma != sigma) {
                // Android's public blur radius is converted to sigma by the image filter.
                float radius = Math.max(.01f,(sigma-.5f) / .57735f);
                layer.blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
                layer.sigma = sigma;
            }
            composite.setFloatUniform("offset", (float)left, (float)top);
            composite.setFloatUniform("origin", (float)pad, (float)pad);
            composite.setFloatUniform("size", (float)w, (float)h);
            composite.setFloatUniform("radius", r);
            RenderEffect clip = RenderEffect.createRuntimeShaderEffect(composite, "filtered");
            layer.node.setRenderEffect(RenderEffect.createChainEffect(clip, layer.blur));
            layer.x=x;layer.y=y;layer.width=w;layer.height=h;layer.corner=r;layer.generation=generation;
        }
        canvas.drawRenderNode(layer.node);
    }
}
