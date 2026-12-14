package com.local.colorpip.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;

import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipGlassProfile;

/** Optical material shared by the SystemUI integration and the standalone preview. */
public final class IosLiquidGlassDrawable extends Drawable {

    public static final int SHAPE_CIRCLE = 0;
    public static final int SHAPE_PILL = 1;
    public static final float GLASS_ROUNDNESS = .5f;

    private final int shapeType;
    private final boolean thinReference;
    private final int renderMode;
    private final float density;

    private final RectF rectF = new RectF();
    private final Path clipPath = new Path();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Drawable blurUnderlay;
    private boolean backdropBound;
    private boolean liveBackdrop;
    private boolean lightAppearance;
    private PipGlassProfile glassProfile = PipGlassProfile.DEFAULT;
    private AgslStage agslStage;
    private Shader fallbackBodyShader;
    private Shader outerRimShader;
    private final Paint glintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float glintStrength = 1f, glintWidth = 1f;
    private int lightAngle = -33;


    private float cornerRadiusPx;
    private float pressFraction;
    private float glassStrength = 1f;
    private int masterAlpha = 255;
    private boolean lastHadBlur;
    private boolean geometryDirty = true;

    public IosLiquidGlassDrawable(int shapeType, int renderMode, float density) {
        this(shapeType, renderMode, density, false);
    }

    IosLiquidGlassDrawable(int shapeType, int renderMode, float density, boolean thinReference) {
        this.thinReference = thinReference;
        this.shapeType = shapeType;
        this.renderMode = renderMode;
        this.density = Math.max(1f, density);

        outerRimPaint.setStyle(Paint.Style.STROKE);
        glintPaint.setStyle(Paint.Style.STROKE);

        if (Build.VERSION.SDK_INT >= 33 && renderMode == PipConstants.IOS_RENDER_VISUAL) {
            try {
                agslStage = new AgslStage(shapeType == SHAPE_PILL, thinReference);
            } catch (Throwable ignored) {
                agslStage = null;
            }
        }
    }

    public static IosLiquidGlassDrawable forCircleButton(int renderMode, float density) {
        return new IosLiquidGlassDrawable(SHAPE_CIRCLE, renderMode, density);
    }

    public static IosLiquidGlassDrawable forPillTrack(int renderMode, float density) {
        return new IosLiquidGlassDrawable(SHAPE_PILL, renderMode, density);
    }

    public static Drawable makeProgressFillDrawable(float pillRadiusPx) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xEDFFFFFF, 0xFFFFFFFF});
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(Math.max(1f, pillRadiusPx));
        return gd;
    }

    public static Drawable makeOverlayScrimDrawable(int renderMode) {
        GradientDrawable gd;
        if (renderMode == PipConstants.IOS_RENDER_PERFORMANCE) {
            gd = new GradientDrawable();
            gd.setColor(0x20000000);
        } else {
            gd = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x26000000, 0x11000000, 0x29000000});
        }
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(0f); // Parent PiP leash hardware G2 corner clips cleanly
        return gd;
    }

    /** Input coordinates start at the top left of this drawable. Null selects overlay rendering. */
    public void setBackdropShader(Shader backdrop) {
        setBackdrop(backdrop, false);
    }

    public void setLiveBackdropShader(Shader backdrop) {
        setBackdrop(backdrop, true);
    }

    private void setBackdrop(Shader backdrop, boolean live) {
        if (agslStage != null) {
            boolean wasLive = liveBackdrop;
            liveBackdrop = live && backdrop != null;
            agslStage.setBackdrop(backdrop, liveBackdrop);
            backdropBound = backdrop != null;
            if (blurUnderlay != null && wasLive != liveBackdrop) blurUnderlay.setVisible(!liveBackdrop, false);
            invalidateSelf();
        }
    }

    public boolean hasBackdrop() {
        return backdropBound;
    }

    public boolean supportsBackdrop() {
        return agslStage != null;
    }

    /** A lens for a view whose backdrop is rendered into the same window target. API 33+. */
    public static android.graphics.RenderEffect windowLens(int width, int height, float density, boolean pill) {
        return windowLens(width,height,density,pill,false);
    }

    public static android.graphics.RenderEffect windowLens(int width, int height, float density, boolean pill, boolean witness) {
        if (width <= 0 || height <= 0 || density <= 0) throw new IllegalArgumentException("lens size");
        AgslStage stage = new AgslStage(pill, false, witness);
        stage.setGeometry(width, height, Math.min(width, height) * 0.5f, false);
        stage.syncDynamic(0f, false, 1f);
        stage.shader.setFloatUniform("uHasFrame", 1f);
        return android.graphics.RenderEffect.createRuntimeShaderEffect(stage.shader, "backdrop");
    }

    public void setBlurUnderlay(Drawable blurUnderlay) {
        if (this.blurUnderlay == blurUnderlay) {
            return;
        }
        this.blurUnderlay = blurUnderlay;
        if (this.blurUnderlay != null) {
            this.blurUnderlay.setAlpha(masterAlpha);
            if (!getBounds().isEmpty()) {
                this.blurUnderlay.setBounds(getBounds());
            }
        }
        boolean hasBlur = hasActiveBlurUnderlay();
        if (hasBlur != lastHadBlur) {
            lastHadBlur = hasBlur;
            geometryDirty = true;
        }
        invalidateSelf();
    }

    public Drawable getBlurUnderlay() {
        return blurUnderlay;
    }

    public void setLightAppearance(boolean light) {
        if (lightAppearance == light) return;
        lightAppearance = light;
        if (agslStage != null) {
            agslStage.shader.setFloatUniform("uLight", light ? 1f : 0f);
            agslStage.shader.setFloatUniform("uTintGain", glassProfile.tintGain(light));
        }
        geometryDirty = true;
        invalidateSelf();
    }

    public void setGlassProfile(PipGlassProfile profile) {
        float oldTint = glassProfile.tintGain(lightAppearance);
        glassProfile = profile;
        float tint = profile.tintGain(lightAppearance);
        if (oldTint != tint) {
            if (agslStage != null) agslStage.shader.setFloatUniform("uTintGain", tint);
            geometryDirty = true;
            invalidateSelf();
        }
        setGlassStrength(profile.factor(PipGlassProfile.Control.OVERALL));
        float strength = profile.factor(PipGlassProfile.Control.GLINT_STRENGTH);
        float width = profile.factor(PipGlassProfile.Control.GLINT_WIDTH);
        int angle = profile.percent(PipGlassProfile.Control.LIGHT_ANGLE);
        if (strength == glintStrength && width == glintWidth && angle == lightAngle) return;
        if (width != glintWidth || angle != lightAngle) geometryDirty = true;
        glintStrength = strength;
        glintWidth = width;
        lightAngle = angle;
        if (agslStage != null) agslStage.setRimLight(angle, strength, width);
        invalidateSelf();
    }

    public void setGlassStrength(float strength) {
        if (glassStrength == strength) return;
        glassStrength = strength;
        if (agslStage != null) agslStage.shader.setFloatUniform("uGlassStrength", strength);
        invalidateSelf();
    }

    public void setPressFraction(float fraction) {
        float clamped = Math.max(0f, Math.min(1f, fraction));
        if (Math.abs(clamped - pressFraction) <= 0.005f) {
            return;
        }
        pressFraction = clamped;
        if (agslStage != null) {
            agslStage.setPressFraction(clamped);
        }
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (blurUnderlay != null) {
            blurUnderlay.setBounds(bounds);
        }
        geometryDirty = true;
    }

    /** The same silhouette is used for the painted material, touch animation and video lens. */
    public float glassCornerRadius() {
        Rect b = getBounds();
        return Math.min(b.width(), b.height()) * GLASS_ROUNDNESS;
    }

    @Override
    public void getOutline(Outline outline) {
        Rect b = getBounds();
        if (b.isEmpty()) {
            return;
        }
        float r = glassCornerRadius();
        if (shapeType == SHAPE_CIRCLE && b.width() == b.height()) {
            outline.setOval(b);
        } else {
            outline.setRoundRect(b, r);
        }
        // The backdrop is visible through this material. Keep its silhouette
        // for clipping, but do not cast the platform's opaque caster shadow.
        outline.setAlpha(0f);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0 || masterAlpha <= 0) {
            return;
        }
        if (geometryDirty) {
            rebuildGeometry(b, w, h);
        }

        if (!liveBackdrop && hasActiveBlurUnderlay()) {
            if (!b.equals(blurUnderlay.getBounds())) {
                blurUnderlay.setBounds(b);
            }
            int save = canvas.save();
            canvas.clipPath(clipPath);
            blurUnderlay.draw(canvas);
            canvas.restoreToCount(save);
        }

        int translateSave = -1;
        if (b.left != 0 || b.top != 0) {
            translateSave = canvas.save();
            canvas.translate(b.left, b.top);
        }

        if (agslStage != null && canvas.isHardwareAccelerated()) {
            agslStage.syncDynamic(pressFraction, hasActiveBlurUnderlay(), masterAlpha / 255f);
            fillPaint.setAlpha(255);
            fillPaint.setShader(agslStage.shader);
            canvas.drawRoundRect(0f, 0f, w, h, cornerRadiusPx, cornerRadiusPx, fillPaint);
        } else {
            drawFallbackGlass(canvas, w, h);
            if (glintWidth > 0f && glintStrength > 0f && glassStrength > 0f) {
                float inset = glintPaint.getStrokeWidth() * .5f;
                glintPaint.setAlpha(Math.min(255, Math.round(masterAlpha * glintStrength * glassStrength * Math.min(1f,glintWidth))));
                canvas.drawRoundRect(inset, inset, w-inset, h-inset, cornerRadiusPx-inset, cornerRadiusPx-inset, glintPaint);
            }
        }

        if (translateSave != -1) {
            canvas.restoreToCount(translateSave);
        }
    }

    private void drawFallbackGlass(Canvas canvas, int w, int h) {
        int fillAlpha = Math.min(255, Math.round(masterAlpha * (0.50f + .50f * glassStrength) * (1f + 0.14f * pressFraction)));
        fillPaint.setShader(fallbackBodyShader);
        fillPaint.setAlpha(fillAlpha);
        canvas.drawRoundRect(0f, 0f, w, h, cornerRadiusPx, cornerRadiusPx, fillPaint);

        if (shapeType == SHAPE_PILL) {
            outerRimPaint.setShader(outerRimShader);
            outerRimPaint.setAlpha(Math.min(255, Math.round(masterAlpha * 0.85f * glassStrength)));
            float halfStroke = outerRimPaint.getStrokeWidth() * 0.5f;
            float r = Math.max(0.5f, cornerRadiusPx - halfStroke);
            canvas.drawRoundRect(halfStroke, halfStroke, w - halfStroke, h - halfStroke, r, r, outerRimPaint);
            return;
        }

        float outerHalf = outerRimPaint.getStrokeWidth() * 0.5f;
        float rOuter = Math.max(1f, cornerRadiusPx - outerHalf);
        outerRimPaint.setShader(outerRimShader);
        outerRimPaint.setAlpha(Math.min(255, Math.round(masterAlpha * (0.90f + 0.10f * pressFraction) * glassStrength)));
        canvas.drawRoundRect(outerHalf, outerHalf, w - outerHalf, h - outerHalf, rOuter, rOuter, outerRimPaint);

    }

    private void rebuildGeometry(Rect b, int w, int h) {
        geometryDirty = false;
        cornerRadiusPx = glassCornerRadius();

        rectF.set(b);
        clipPath.reset();
        clipPath.addRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);

        boolean hasBlur = hasActiveBlurUnderlay();
        lastHadBlur = hasBlur;
        float strokePx = (shapeType == SHAPE_PILL)
                ? Math.max(1f, 0.75f * density)
                : Math.max(1.25f, 1.1f * density);
        outerRimPaint.setStrokeWidth(strokePx);


        if (agslStage != null) {
            agslStage.setGeometry(w, h, cornerRadiusPx, thinReference);
        }

        int bodyTop = lightAppearance ? 0x54606060 : hasBlur ? 0x75101418 : 0x82101418;
        int bodyBottom = lightAppearance ? 0x50494949 : hasBlur ? 0x78101418 : 0x85101418;
        double angle = Math.toRadians(lightAngle);
        float lx = (float)Math.sin(angle), ly = -(float)Math.cos(angle);
        // Project the actual capsule (including its end caps) onto the lighting axis.
        float extent = Math.abs(lx)*(w*.5f-cornerRadiusPx) + Math.abs(ly)*(h*.5f-cornerRadiusPx) + cornerRadiusPx;
        float x1=w*.5f+lx*extent, y1=h*.5f+ly*extent, x2=w-x1, y2=h-y1;
        glintPaint.setStrokeWidth(Math.max(.1f, Math.max(.85f,cornerRadiusPx*.021f)*glintWidth));
        glintPaint.setShader(new LinearGradient(x1,y1,x2,y2,
                new int[]{0x70FFFFFF,0x00FFFFFF,0x00FFFFFF,0x36FFFFFF},
                new float[]{0f,.12f,.92f,1f},Shader.TileMode.CLAMP));
        fallbackBodyShader = new LinearGradient(
                0f, 0f, w, h,
                tintBody(bodyTop), tintBody(bodyBottom),
                Shader.TileMode.CLAMP);

        int[] outerColors = (shapeType == SHAPE_PILL)
                ? new int[]{0x40FFFFFF, 0x09FFFFFF, 0x20FFFFFF}
                : new int[]{0x66FFFFFF, 0x08FFFFFF, 0x24FFFFFF};
        outerRimShader = new LinearGradient(
                x1, y1, x2, y2,
                outerColors, new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);

    }

    private int tintBody(int color) {
        int alpha = Math.min(255, Math.round((color >>> 24) * glassProfile.tintGain(lightAppearance)));
        return (color & 0x00ffffff) | (alpha << 24);
    }

    private boolean hasActiveBlurUnderlay() {
        return renderMode == PipConstants.IOS_RENDER_VISUAL && blurUnderlay != null;
    }

    @Override
    public void setAlpha(int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        if (clamped != masterAlpha) {
            masterAlpha = clamped;
            if (blurUnderlay != null) {
                blurUnderlay.setAlpha(clamped);
            }
            invalidateSelf();
        }
    }

    @Override
    public int getAlpha() {
        return masterAlpha;
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        outerRimPaint.setColorFilter(colorFilter);
        glintPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    /**
     * Isolated API 33+ AGSL RuntimeShader wrapper so ART class verification on API 31/32
     * never links RuntimeShader directly into IosLiquidGlassDrawable.
     */
    private static final class AgslStage {
        private static final String GLASS_AGSL = "uniform shader backdrop;\n"
                + "uniform float2 uSize;\n"
                + "uniform float uRadius, uWidth, uPress, uHasBlur, uHasFrame, uAlpha, uPill, uLive, uSpanCap, uBendRatio, uDispersion, uGlassStrength, uLight, uTintGain;\n"
                + "uniform float4 uRimLight; uniform float2 uGlint;\n"
                + "half4 main(float2 xy) {\n"
                + "    float2 p = xy - uSize * 0.5;\n"
                + "    float2 axis = max(uSize * 0.5 - uRadius, float2(0.0));\n"
                + "    float2 radial = p - clamp(p, -axis, axis);\n"
                + "    float lengthR = length(radial);\n"
                + "    float2 normal = radial / max(0.001, lengthR);\n"
                + "    float depth = uRadius - lengthR;\n"
                + "    float coverage = smoothstep(-0.5, 0.5, depth);\n"
                + "    if (coverage <= 0.0) return half4(0.0);\n"
                + "    float span = min(uWidth, uRadius * uSpanCap);\n"
                + "    float t = clamp(depth / max(0.01, span), 0.0, 1.0);\n"
                + "    float lens = 4.0*t*(1.0-t);\n"
                + "    float2 bend = normal * lens * min(uWidth * uBendRatio, span * 0.72);\n"
                + "    float2 split = bend * uDispersion;\n"
                // Continue the inner shoulder gently towards the centre. Keep dispersion in the accepted rim.
                + "    if (uPill < 0.5 && uDispersion > 0.16 && t > 0.68) {\n"
                + "        float tailDistance = max(0.0, depth / span - 0.68);\n"
                + "        float tail = 0.8704 * exp(-1.6544 * tailDistance);\n"
                + "        tail *= 1.0 - smoothstep(0.72, 1.0, depth / uRadius);\n"
                + "        float blend = smoothstep(0.68, 1.0, t);\n"
                + "        bend = normal * mix(lens, tail, blend) * min(uWidth * uBendRatio, span * 0.72);\n"
                + "    }\n"
                + "    half4 frame = half4(0.0);\n"
                + "    float y = 0.0;\n"
                + "    if (uHasFrame > 0.5) {\n"
                + "        frame = backdrop.eval(xy - bend);\n"
                + "        y = dot(frame.rgb, half3(0.2126,0.7152,0.0722));\n"
                + "        if (lens > 0.001) {\n"
                + "            frame.r = backdrop.eval(xy - bend - split).r;\n"
                + "            frame.b = backdrop.eval(xy - bend + split).b;\n"
                + "        }\n"
                + "    }\n"

                + "    float liveMask = 1.0 - uLive * smoothstep(span * 0.50, span * 1.78, depth);\n"
                + "    frame *= liveMask;\n"
                + "    float tone = mix(mix(0.48,0.35,uHasBlur), 0.18 + 0.29*smoothstep(0.32,0.87,y), uHasFrame);\n"
                + "    tone = mix(tone, tone + 0.05, uPill);\n"
                + "    float sun = max(dot(normal,uRimLight.xy),0.0);\n"
                + "    float bounce = max(dot(normal,uRimLight.zw),0.0);\n"
                + "    float edge = (1.0-smoothstep(0.0,0.88,t)) * (0.035 + 0.34*sun*sun + 0.095*bounce*bounce);\n"
                + "    edge = min(.88,edge*uGlassStrength*(1.0 + 0.15*uPress));\n"
                // Resolve the sharp specular lobe at the same contour used for fill and optics.
                // Straight rails receive a finite reflection; the round caps follow their local normal.
                + "    float linePx=max(.85,uRadius*.021)*uGlint.y;\n"
                + "    float line=clamp(linePx+.45-depth,0.,1.)*min(1.,linePx);\n"
                + "    float axial=uSize.x>=uSize.y ? p.x/(uSize.x*.5) : p.y/(uSize.y*.5);\n"
                + "    float axisLight=uSize.x>=uSize.y ? uRimLight.x : uRimLight.y;\n"
                + "    float endNormal=uSize.x>=uSize.y ? abs(normal.x) : abs(normal.y);\n"
                + "    float rail=uPill*(1.-smoothstep(.05,.65,endNormal));\n"
                + "    float key=smoothstep(.74,.985,sun)*(1.-rail*smoothstep(.16,1.,abs(axial-.56*axisLight)));\n"
                + "    float fill=smoothstep(.86,.99,bounce)*(1.-rail*smoothstep(.16,1.,abs(axial+.56*axisLight)));\n"
                + "    float sharp=line*(.43*key+.20*fill)*uGlint.x*uGlassStrength*mix(1.,.88,uLight);\n"
                + "    edge+=min(.85,sharp)*(1.-edge);\n"
                + "    tone = min(.86,tone*(.50+.50*uGlassStrength));\n"
                + "    tone = min(1.0, tone * mix(1.0, 0.63, uLight) * uTintGain); half3 base = mix(half3(0.035,0.044,0.052),half3(0.36),half(uLight)); half4 body = half4(base*tone,tone) + frame*(1.0-tone);\n"
                + "    return (half4(edge) + body*(1.0-edge)) * (coverage*uAlpha);\n"
                + "}\n";

        final RuntimeShader shader;
        private float lastW = -1f;
        private float lastH = -1f;
        private float lastRadius = -1f;
        private float lastRim = -1f;
        private float lastPress = -1f;
        private float lastBlur = -1f;
        private float lastAlpha = -1f;

        private final Shader empty = new LinearGradient(0, 0, 1, 1, 0, 0, Shader.TileMode.CLAMP);

        void setBackdrop(Shader input, boolean live) {
            shader.setInputShader("backdrop", input == null ? empty : input);
            shader.setFloatUniform("uHasFrame", input == null ? 0f : 1f);
            shader.setFloatUniform("uLive", live ? 1f : 0f);
        }

        AgslStage(boolean pill, boolean thinReference) {
            this(pill, thinReference, false);
        }

        AgslStage(boolean pill, boolean thinReference, boolean witness) {
            String src = GLASS_AGSL;
            if (witness) {
                src = src.replace("float2 p = xy -", "if (xy.x >= uSize.x) return backdrop.eval(xy);"
                        + "if (xy.x > uSize.x*.10 && xy.x < uSize.x*.31 && xy.y > uSize.y*.31 && xy.y < uSize.y*.64)"
                        + " return backdrop.eval(xy+float2(uSize.x,0)); float2 p = xy -");
            }
            this.shader = new RuntimeShader(src);
            shader.setFloatUniform("uLight", 0f);
            shader.setFloatUniform("uTintGain", 1f);
            setRimLight(-33, 1f, 1f);
            shader.setFloatUniform("uPill", pill ? 1f : 0f);
            shader.setFloatUniform("uGlassStrength", 1f);
            // Scale the optical edge inside the silhouette. Reserve a clear core on slim tracks.
            shader.setFloatUniform("uSpanCap", pill && !thinReference ? 0.64f : 0.42f);
            shader.setFloatUniform("uBendRatio", thinReference ? 1f / 1.5f : 0.575f);
            shader.setFloatUniform("uDispersion", thinReference ? 0.15f : 0.22f);
            setBackdrop(null, false);
        }

        void setRimLight(int angle, float strength, float width) {
            double rotation = Math.toRadians(angle + 33);
            float c = (float)Math.cos(rotation), s = (float)Math.sin(rotation);
            shader.setFloatUniform("uRimLight", -.55f*c+.835f*s, -.55f*s-.835f*c,
                    .60f*c-.80f*s, .60f*s+.80f*c);
            shader.setFloatUniform("uGlint", strength, width);
        }

        void setGeometry(float w, float h, float radiusPx, boolean thin) {
            float rimWidthPx = radiusPx * (thin ? .075f : .17f);
            if (w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                shader.setFloatUniform("uSize", w, h);
            }
            if (radiusPx != lastRadius) {
                lastRadius = radiusPx;
                shader.setFloatUniform("uRadius", radiusPx);
            }
            if (rimWidthPx != lastRim) {
                lastRim = rimWidthPx;
                shader.setFloatUniform("uWidth", rimWidthPx);
            }
        }

        void setPressFraction(float press) {
            if (press != lastPress) {
                lastPress = press;
                shader.setFloatUniform("uPress", press);
            }
        }

        void syncDynamic(float press, boolean hasBlur, float alpha) {
            setPressFraction(press);
            float blurFlag = hasBlur ? 1.0f : 0.0f;
            if (blurFlag != lastBlur) {
                lastBlur = blurFlag;
                shader.setFloatUniform("uHasBlur", blurFlag);
            }
            if (alpha != lastAlpha) {
                lastAlpha = alpha;
                shader.setFloatUniform("uAlpha", alpha);
            }
        }
    }
}
