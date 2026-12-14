package com.local.colorpip.xposed;

import java.util.Arrays;

/** Menu coordinates are in Shell's window space. Decoder pixels live in a separate space. */
final class PipLensGeometry {
    static final int CONTROL_COUNT = 6;
    // The diffuse image and its wavelength offsets use the same mapping of the live outline.
    private static final String LENS_MAP =
            "uniform vec4 opticalDetail;uniform float refractionWidth,refractionGain,refractionBody;"
            + "float lensTravel(float d,vec3 profile){float t=d/max(.00001,profile.x);"
            + "return profile.z*smoothstep(0.,profile.y,t)*(1.-smoothstep(profile.y,1.,t));}"
            + "vec2 endShape(vec2 size,vec2 normal){float ends=size.x>=size.y?abs(normal.x):abs(normal.y);"
            + "float capsule=smoothstep(1.,2.,max(size.x,size.y)/max(.001,min(size.x,size.y)));"
            + "return vec2(capsule*smoothstep(0.,1.,ends),mix(1.,mix(.50,1.65,smoothstep(0.,1.,ends)),capsule));}"
            + "vec3 lensProfile(vec2 ends){float extent=refractionWidth*(.85+.35*refractionBody)*(1.+.28*opticalDetail.z*ends.x);"
            + "extent*=1.+.30*max(0.,opticalDetail.x-1.6);float reach=.98*extent/(.50+extent);"
            + "float f=min(1.,opticalDetail.x/1.6);float crest=mix(.20,.32,f*(2.-f));"
            + "float gain=refractionGain*ends.y;return vec3(reach,crest,reach*(1.-crest)*.60*gain/(1.60+gain));}";

    // Move only chromatic contrast from the current source frame into the filtered
    // image. Keeping its luminance avoids bringing sharp video detail back into the blur.
    private static final String EDGE_COLOR =
            "uniform float dispersionWidth,dispersionGain;"
            + "vec3 edgeColor(vec3 body,vec2 point,vec2 size,vec2 n,float radius,float depth){"
            + "float band=.31*dispersionWidth,d=depth/max(radius,.001);"
            + "if(dispersionGain<=0. || d<=0. || d>=band)return body;"
            + "vec2 ends=endShape(size,n);vec3 profile=lensProfile(ends);"
            + "float cap=band*(.085+.065*opticalDetail.w),demand=.0768*dispersionGain*ends.y;"
            + "float t=clamp(d/(.55*band),0.,1.),falloff=1.-d/band;"
            + "float shift=cap*demand/(cap+demand)*falloff*falloff*t*(2.-t);"
            + "vec3 mid=sampleBackdrop(point-n*(radius*lensTravel(d,profile)));"
            + "float red=sampleBackdrop(point-n*(radius*(shift+lensTravel(d+shift,profile)))).r;"
            + "float blue=sampleBackdrop(point-n*(radius*(-shift+lensTravel(d-shift,profile)))).b;"
            + "vec3 delta=vec3(red-mid.r,0.,blue-mid.b);delta-=vec3(dot(delta,vec3(.2126,.7152,.0722)));"
            // Bound strong contrasts smoothly and preserve channel ratios near black or white.
            + "vec3 mag=abs(delta);float peak=max(mag.r,max(mag.g,mag.b));delta/=(1.+2.*peak);"
            + "vec3 limit=mix(body,1.-body,step(vec3(0.),delta))/max(abs(delta),vec3(.00001));"
            + "return body+delta*clamp(min(limit.r,min(limit.g,limit.b)),0.,1.);}";

    // SDR identity. Scale channels together above reference white so the edge
    // formula never subtracts a negative headroom on an extended-range surface.
    static String workingColor(boolean androidShader) {
        String source = "vec3 lensRGB(vec3 c){c=max(c,vec3(0.));"
                + "return c/max(1.,max(c.r,max(c.g,c.b)));}";
        return androidShader ? source.replace("vec","float") : source;
    }

    static String colorShader(boolean androidShader) {
        String source = LENS_MAP + EDGE_COLOR;
        return androidShader ? source.replace("vec", "float") : source;
    }

    static String materialShader(boolean androidShader) {
        String source = LENS_MAP + EDGE_COLOR
                + "uniform float haloGain;"
                + "vec2 projectedStep(vec2 q,vec2 core,float shellRadius){"
                + "vec2 closest=clamp(q,-core,core);"
                + "vec2 delta=q-closest;"
                + "return closest+delta*(shellRadius/max(.001,length(delta)));"
                + "}"
                + "vec3 spreadSample(vec2 center,vec2 local,vec2 stepAt,vec2 core,float ring){"
                + "vec3 c=sampleBackdrop(center+projectedStep(local+stepAt,core,ring));return c*c;"
                + "}"
                + "vec3 glassColor(vec2 point,vec2 local,vec2 size,vec2 n,float radius,float depth,vec3 straight){"
                + " float d=depth/max(radius,.001);"
                + " vec2 ends=endShape(size,n);"
                + " float band=.42*refractionWidth*(1.+.28*opticalDetail.z*ends.x);"
                + " band*=1.+.30*max(0.,opticalDetail.x-1.6);float u=clamp(1.-d/max(band,.00001),0.,1.);"
                + " float fade=min(1.,opticalDetail.x/1.6); fade*=2.-fade;"
                + " float curve=mix(refractionBody,2.,fade);"
                + " float lens=u*u*(1.+curve*(1.-u))*step(.0001,refractionGain);"
                + " float bend=lensTravel(d,lensProfile(ends));vec2 uv=point-n*(radius*bend);"
                + " vec3 color=straight;if(bend>0.)color=sampleBackdrop(uv);"
                // Diffuse the already curved image. The short normal footprint only
                // redistributes video colors and has exactly zero effect on a flat field.
                + " if(opticalDetail.y>0. && lens>0. && u<1.){"
                + "  vec2 span=n*(.045*radius*opticalDetail.y*u);"
                + "  vec3 across=.5*(sampleBackdrop(uv+span)+sampleBackdrop(uv-span));"
                + "  float lit=smoothstep(.06,.68,dot(across,vec3(.2126,.7152,.0722)));"
                + "  color=mix(color,across,.30*opticalDetail.y*lit*4.*u*(1.-u)*min(1.,refractionGain));}"
                + " vec2 diffuseAt=mix(point,uv,fade);"
                + " float soft=softnessGain*smoothstep(.12,.49,d);"
                + " float light=smoothstep(.10,.80,dot(color,vec3(.2126,.7152,.0722)));"
                + " float interior=1.-smoothstep(0.,.30+.28*light*opticalDetail.y,lens);"
                + " if(soft>0. && interior>0.){vec2 dx=vec2(.039*radius*soft,0.),dy=dx.yx;"
                + "  vec3 scatter=.25*(sampleBackdrop(diffuseAt+dx)+sampleBackdrop(diffuseAt-dx)"
                + "                   +sampleBackdrop(diffuseAt+dy)+sampleBackdrop(diffuseAt-dy));"
                + "  float scatterMix=.42*soft*interior;"
                + "  color=mix(color,scatter,min(1.,scatterMix));}"
                + "float field=1.-smoothstep(0.,min(1.,1.80*band),d);"
                + "float bending=refractionGain/(.60+refractionGain);"
                + "if(haloGain>0. && field>.001 && bending>0. && radius>1.){"
                + "vec2 axis=vec2(-n.y,n.x);"
                + "vec2 inner=max(vec2(0.),.5*size-radius);"
                + "vec2 videoLocal=local+(uv-point);"
                + "float ring=length(videoLocal-clamp(videoLocal,-inner,inner));"
                + "float spread=radius*.64*bending*field*sqrt(haloGain);"
                + "vec3 centerColor=sampleBackdrop(uv);"
                + "vec3 along=centerColor*centerColor*0.1156976293;"
                + "{vec2 ds=axis*(spread*0.1250);along+=0.1110703537*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.2500);along+=0.0982696114*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.3750);along+=0.0801286289*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.5000);along+=0.0602148452*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.6250);along+=0.0417029546*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.7500);along+=0.0266181254*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*0.8750);along+=0.0156579714*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + "{vec2 ds=axis*(spread*1.0000);along+=0.0084886947*(spreadSample(point-local,videoLocal,ds,inner,ring)+spreadSample(point-local,videoLocal,-ds,inner,ring));}"
                + ""
                + "along=sqrt(max(vec3(0.),along));"
                + "float lightEnergy=max(dot(centerColor,vec3(.2126,.7152,.0722)),dot(along,vec3(.2126,.7152,.0722)));"
                + "float mixAmount=.82*field*smoothstep(.18,.48,field)*bending*smoothstep(.05,.30,lightEnergy);"
                + "color=mix(color,along,min(.98,mixAmount*(2.*haloGain/(1.+haloGain))));"
                + "}"
                + " return color;}";
        return androidShader ? source.replace("vec", "float") : source;
    }

    final int[] rects;
    final float[] radii;

    private PipLensGeometry(int[] rects, float[] radii) {
        this.rects = rects;
        this.radii = radii;
    }

    static PipLensGeometry map(int[] rects, int menuWidth, int menuHeight, int width, int height, float[] roundness) {
        if (menuWidth <= 0 || menuHeight <= 0 || width <= 0 || height <= 0
                || rects.length % 4 != 0 || rects.length > 4 * CONTROL_COUNT) return new PipLensGeometry(new int[0], new float[0]);
        int[] result = new int[rects.length];
        float[] radii = new float[rects.length / 4];
        int count = 0;
        for (int i = 0; i < rects.length; i += 4) {
            int x = rects[i], y = rects[i + 1], w = rects[i + 2], h = rects[i + 3];
            if (x < 0 || y < 0 || w <= 0 || h <= 0 || x > menuWidth - w || y > menuHeight - h) continue;
            int left = Math.round(x * ((float)width / menuWidth));
            int top = Math.round(y * ((float)height / menuHeight));
            int right = Math.round((x + w) * ((float)width / menuWidth));
            int bottom = Math.round((y + h) * ((float)height / menuHeight));
            if (right == left || bottom == top) continue;
            // Old Shell builds published only capsules. New senders own their outline.
            float fraction = roundness == null || roundness.length != rects.length/4 ? .5f : roundness[i/4];
            if (!Float.isFinite(fraction) || fraction < 0f || fraction > .5f) continue;
            radii[count/4] = Math.min(right-left, bottom-top) * fraction;
            result[count++] = left;
            result[count++] = top;
            result[count++] = right - left;
            result[count++] = bottom - top;
        }
        return count == result.length ? new PipLensGeometry(result, radii)
                : new PipLensGeometry(Arrays.copyOf(result, count), Arrays.copyOf(radii, count/4));
    }

    static boolean accepts(long sessionStart, long lastEvent, long sequence) {
        return sequence >= sessionStart && sequence > lastEvent;
    }
}
