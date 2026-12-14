package com.local.colorpip.xposed;

import android.graphics.*;
import android.hardware.DataSpace;
import com.local.colorpip.core.PipGlassProfile;
import java.io.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OpticsTest {
    @Test public void decoderFrameRequiresSdrTransfer() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        for (int space : new int[]{DataSpace.DATASPACE_SRGB, DataSpace.DATASPACE_DISPLAY_P3,
                DataSpace.DATASPACE_BT709, DataSpace.DATASPACE_BT601_525})
            assertTrue(SdrGlassRenderer.sdrFrame(space));
        for (int space : new int[]{DataSpace.DATASPACE_UNKNOWN, DataSpace.DATASPACE_SRGB_LINEAR,
                DataSpace.DATASPACE_BT2020_PQ, DataSpace.DATASPACE_BT2020_HLG})
            assertFalse(SdrGlassRenderer.sdrFrame(space));
    }

    @Test public void metadataIdentitySurvivesActionChanges() {
        android.media.MediaMetadata.Builder builder = new android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID,"one")
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION,2500);
        Object first=PipWindow.itemKey(3L,builder.build());
        builder.putString(android.media.MediaMetadata.METADATA_KEY_TITLE,"Paused");
        assertEquals(first,PipWindow.itemKey(3L,builder.build()));
        assertNotEquals(first,PipWindow.itemKey(4L,builder.build()));
        builder.putString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID,"two");
        assertNotEquals(first,PipWindow.itemKey(3L,builder.build()));
        assertNotEquals(first,PipWindow.itemKey(3L,null));
    }

    // Allow native Skia to evaluate AGSL on a CPU bitmap in this offline process.
    private static Canvas raster(Bitmap pixels) throws Exception {
        Canvas canvas=new Canvas(pixels);
        Canvas.class.getMethod("setHwFeaturesInSwModeEnabled",boolean.class).invoke(canvas,true);
        return canvas;
    }

    private void extendedColorInRealShader() throws Exception {
        RuntimeShader shader=new RuntimeShader(PipLensGeometry.workingColor(true)
                +"uniform float3 signal;half4 main(float2 p){return half4(lensRGB(signal),1.);}");
        Bitmap pixels=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);
        Paint paint=new Paint();
        for(float peak:new float[]{0f,.25f,1f,2f,4f,8f,16f}) {
            shader.setFloatUniform("signal",peak,peak*.5f,peak*.125f);
            paint.setShader(shader);
            raster(pixels).drawPaint(paint);
            int p=pixels.getPixel(2,2);
            assertEquals(255*Math.min(1f,peak),Color.red(p),1);
            assertEquals(127.5f*Math.min(1f,peak),Color.green(p),1);
            assertEquals(31.875f*Math.min(1f,peak),Color.blue(p),1);
        }
    }

    @Test public void controlledHdrBase() {
        Bitmap copy=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);
        copy.eraseColor(0xff404e80);
        assertTrue(PipMenuCapture.prepareLensBitmap(copy,false));
        assertFalse(PipMenuCapture.prepareLensBitmap(copy,true));
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            Bitmap gain=Bitmap.createBitmap(4,4,Bitmap.Config.ALPHA_8);
            copy.setGainmap(new Gainmap(gain));
            assertTrue(copy.hasGainmap());
            assertTrue(PipMenuCapture.prepareLensBitmap(copy,true));
            assertFalse(copy.hasGainmap());
            assertEquals(0xff404e80,copy.getPixel(0,0));
            assertFalse(gain.isRecycled());
        }
    }

    @Test public void nativeEdgeSpread() {
        verifyBlur(6f);
        for (int shortSide : new int[]{18,56,64})
            verifyBlur(PipBackdropBlur.sigma(shortSide, PipGlassProfile.DEFAULT.backdropBlurGain()));
    }

    private static void verifyBlur(float sigma) {
        Paint p=new Paint();
        p.setMaskFilter(new BlurMaskFilter(PipBackdropBlur.androidRadius(sigma),BlurMaskFilter.Blur.NORMAL));
        Bitmap target=Bitmap.createBitmap(160,100,Bitmap.Config.ARGB_8888);
        new Canvas(target).drawRect(0,0,80,100,p);
        int width=0;
        for(int i=25;i<140;i++) {
            int alpha=Color.alpha(target.getPixel(i,50));
            if (alpha>25 && alpha<230) width++;
        }
        PipBackdropBlur.Kernel k=new PipBackdropBlur.Kernel();
        k.update(sigma);
        int spread=0;
        for(int x=-50;x<=50;x++) {
            double weight=x<0?k.center:0;
            for(int j=0;j<k.pairs;j++) {
                double distance=k.taps[2*j], gain=k.taps[2*j+1];
                for(int sign:new int[]{-1,1}) weight+=gain*Math.max(0,Math.min(1,-x+sign*distance));
            }
            if (weight*255>25 && weight*255<230) spread++;
        }
        System.out.println("10-90 edge: sigma="+sigma+" mask="+width+"px taps="+spread+"px");
        assertEquals(spread,width,3);
    }

    @Test public void materialOnSixControlsOrUnsupportedShader() throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            // Android 12 / 12L have no public RuntimeShader constructor.
            assertNull(PipEdgeMaterial.tryCreate());
            return;
        }
        // Some older desktop Skia runtimes reject even this minimal Android shader.
        // Prove the product factory chooses the unsupported path, never pass a null shader to a view.
        try {
            new RuntimeShader("uniform shader video;half4 main(float2 p){return video.eval(p);}");
        } catch (IllegalArgumentException noEval) {
            assertNull(PipEdgeMaterial.tryCreate());
            System.out.println("UNSUPPORTED shader.eval: safe fallback only");
            return;
        }
        extendedColorInRealShader();
        int w=432,h=252;
        PipEdgeMaterial material=PipEdgeMaterial.tryCreate();
        assertNotNull(material);
        int[] key=PipGlassProfile.DEFAULT.toValues();
        key[PipGlassProfile.Control.BACKDROP_BLUR.ordinal()]=0;
        PipLensGeometry g=PipLensGeometry.map(new int[]{16,16,56,56,360,16,56,56,
                94,94,64,64,184,94,64,64,274,94,64,64,18,208,396,18},w,h,w,h,null);
        assertEquals(24,g.rects.length);
        int[] ref=null;
        for(int strength:new int[]{1,2,4,8}) {
            Bitmap signal=Bitmap.createBitmap(w,h,Bitmap.Config.RGBA_F16,true,
                    ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB));
            java.nio.ShortBuffer raw=java.nio.ShortBuffer.allocate(4*w*h);
            for (int y=0;y<h;y++) for(int x=0;x<w;x++) {
                float f=(x%19)/20f;
                raw.put(android.util.Half.toHalf((float)strength)).put(android.util.Half.toHalf(f*strength))
                   .put(android.util.Half.toHalf((1-f)*strength)).put(android.util.Half.toHalf(1f));
            }
            signal.copyPixelsFromBuffer(raw.rewind());
            raw.clear();
            signal.copyPixelsToBuffer(raw);
            assertEquals(strength,android.util.Half.toFloat(raw.get(0)),.02f);
            assertEquals(strength*.5f,android.util.Half.toFloat(raw.get(41)),.02f);
            RuntimeShader probe=new RuntimeShader("uniform shader inputTex;half4 main(float2 p){return half4(inputTex.eval(p).rgb/8.,1.);}");
            probe.setInputShader("inputTex",new BitmapShader(signal,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP));
            Bitmap sample=Bitmap.createBitmap(16,2,Bitmap.Config.ARGB_8888);
            Paint meter=new Paint();
            meter.setShader(probe);
            raster(sample).drawPaint(meter);
            assertEquals(strength*255f/8,Color.red(sample.getPixel(0,0)),2f);
            assertEquals(strength*255f/16,Color.green(sample.getPixel(10,0)),2f);
            material.setProfile(PipGlassProfile.fromValues(key,PipGlassProfile.DEFAULT));
            material.bind(signal,w,h);
            Bitmap result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            material.draw(raster(result),g);
            int[] pixels=new int[w*h];
            result.getPixels(pixels,0,w,0,0,w,h);
            int changed=0,peak=0;
            for(int i=0;i<pixels.length;i++) {
                if (pixels[i]!=0) changed++;
                if (ref!=null) {
                    assertEquals(Color.alpha(ref[i]),Color.alpha(pixels[i]));
                    if(Color.alpha(ref[i])<250) continue;
                    for(int s=0;s<24;s+=8) peak=Math.max(peak,Math.abs(((ref[i]>>s)&255)-((pixels[i]>>s)&255)));
                }
            }
            assertTrue(changed>15000 && changed<30000);
            assertEquals(0,pixels[0]);
            for(int i=0;i<24;i+=4) assertEquals(255,Color.alpha(result.getPixel(
                g.rects[i]+g.rects[i+2]/2,g.rects[i+1]+g.rects[i+3]/2)));
            assertTrue("Peak error "+peak,peak<=3);
            if(ref==null) ref=pixels;
            System.out.println("EXTENDED "+strength+"x coverage="+changed+" peak="+peak);
            try(FileOutputStream out=new FileOutputStream(new File(System.getenv("CPUI"),"lens-"+strength+".png"))) {
                result.compress(Bitmap.CompressFormat.PNG,100,out);
            }
            // Recording, not a pixel readback. Check the real blur and clip
            // chain for the same six F16 lenses, including cached replays.
            PipGlassProfile.Control blur=PipGlassProfile.Control.BACKDROP_BLUR;
            for (int level:new int[]{blur.defaultValue,blur.baseline,blur.maxValue()}) {
                key[blur.ordinal()]=level;
                material.setProfile(PipGlassProfile.fromValues(key,PipGlassProfile.DEFAULT));
                RenderNode node=new RenderNode("fixture");
                node.setPosition(0,0,w,h);
                for(int i=0;i<2;i++) {
                    material.draw(node.beginRecording(),g);
                    node.endRecording();
                    assertTrue(node.hasDisplayList());
                }
                verifyBlurLayers(material,g,level/100f);
            }
            key[blur.ordinal()]=0;
        }
    }

    private static void verifyBlurLayers(PipEdgeMaterial material,PipLensGeometry g,float gain) throws Exception {
        var layers=PipEdgeMaterial.class.getDeclaredField("layers");
        layers.setAccessible(true);
        Object[] controls=(Object[])layers.get(material);
        assertEquals(g.rects.length/4,controls.length);
        for(int i=0;i<controls.length;i++) {
            Object layer=controls[i];
            assertNotNull(layer);
            var sigma=layer.getClass().getDeclaredField("sigma");
            var blur=layer.getClass().getDeclaredField("blur");
            var node=layer.getClass().getDeclaredField("node");
            sigma.setAccessible(true);blur.setAccessible(true);node.setAccessible(true);
            int side=Math.min(g.rects[i*4+2],g.rects[i*4+3]);
            assertEquals(PipBackdropBlur.sigma(side,gain),sigma.getFloat(layer),.0001f);
            assertNotNull(blur.get(layer));
            assertTrue(((RenderNode)node.get(layer)).hasDisplayList());
        }
    }

    private static void layout(android.widget.FrameLayout view, int w, int h) {
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
    }

    @Test public void firstFrameAfterResizeUsesLaidOutControlNotStaleDrawable() {
        var context = RuntimeEnvironment.getApplication();
        var menu = new android.widget.FrameLayout(context);
        var control = new android.view.View(context);
        var face = com.local.colorpip.ui.IosLiquidGlassDrawable.forCircleButton(1, 1f);
        control.setBackground(face);
        menu.addView(control, 96, 96);
        layout(menu, 640, 360);
        face.setBounds(0, 0, 96, 96);
        control.setLayoutParams(new android.widget.FrameLayout.LayoutParams(60, 60));
        control.setTranslationX(170f);
        control.setTranslationY(82f);
        layout(menu, 400, 225);
        assertEquals(96, face.getBounds().width());
        RectF bounds = new RectF();
        PipGlassMenu.mapControl(control, menu, bounds);
        assertEquals(new RectF(170, 82, 230, 142), bounds);
        control.setScaleX(.8f);
        control.setScaleY(.8f);
        PipGlassMenu.mapControl(control, menu, bounds);
        assertEquals(48, bounds.width(), .01f);
        assertEquals(200, bounds.centerX(), .01f);
        assertEquals(112, bounds.centerY(), .01f);
    }

    @Test public void pausedLensAndIconShareMenuAlphaAndResizeTogether() {
        var ctx = RuntimeEnvironment.getApplication();
        var menu = new android.widget.FrameLayout(ctx);
        var root = new android.widget.FrameLayout(ctx);
        var group = new android.widget.FrameLayout(ctx);
        var glyph = new android.view.View(ctx);
        glyph.setBackgroundColor(Color.WHITE);
        menu.addView(root, -1, -1);
        root.addView(group, -1, -1);
        group.addView(glyph, 40, 40);
        PipMenuLayer panel = PipMenuLayer.install(menu, root, group, 0);
        assertNull(menu.getBackground());
        assertNull(root.getBackground());
        assertSame(panel, group.getBackground());
        assertFalse(panel.ready(menu));
        layout(menu, 400, 220);
        assertTrue(panel.ready(menu));
        var first = new android.graphics.drawable.ColorDrawable(Color.RED);
        var second = new android.graphics.drawable.ColorDrawable(Color.RED);
        panel.bind(first);
        assertSame(panel, PipMenuLayer.install(menu, root, group, 0));
        for (int width : new int[]{400, 250, 400}) {
            menu.requestLayout();
            assertFalse(panel.ready(menu));
            layout(menu, width, 220);
            assertTrue(panel.ready(menu));
            Bitmap frame = Bitmap.createBitmap(width, 220, Bitmap.Config.ARGB_8888);
            for (float opacity : new float[]{0, .08f, .3f, .6f, 1, .85f, .2f, 0}) {
                // No sample invalidation during the animation, just as for a paused video.
                group.setAlpha(opacity);
                frame.eraseColor(Color.BLACK);
                menu.draw(new Canvas(frame));
                int lens = Color.red(frame.getPixel(width/2, 60));
                int icon = Color.green(frame.getPixel(20, 20));
                assertEquals(Math.round(255*opacity), lens, 2);
                assertEquals(lens, icon, 2);
            }
            assertEquals(width, first.getBounds().width());
        }
        panel.bind(second);
        panel.release(first);
        assertSame(second, panel.getDrawable(0));
        panel.release(second);
        assertNull(second.getCallback());
        assertNotSame(first, panel.getDrawable(0));
        menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, Boolean.FALSE);
        assertFalse(SystemUiPipHook.isMenuActiveOrShowing(menu));
        menu.setTag(SystemUiPipHook.TAG_MENU_INTENDED_ACTIVE, Boolean.TRUE);
        assertTrue(SystemUiPipHook.isMenuActiveOrShowing(menu));
    }
}
