package com.local.colorpip.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipLayout;

/** Static, scaled diagram. Only relaid out on a user edit or a change of display bounds. */
final class WindowSketch extends View {
    private final ThemePalette p;
    private final PipConfig cfg;
    private final int width, height;
    private final boolean landscape;
    private final Drawable lake;
    private final Drawable[] icons = new Drawable[PipLayout.TRACK];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF(), window = new RectF();
    private final Path clip = new Path();
    private ControlLayout controls;
    private DashPathEffect dash;

    WindowSketch(Context context, ThemePalette p, PipConfig cfg, int w, int h, boolean horizontal) {
        super(context);
        this.p=p;
        this.cfg=cfg;
        width=w;
        height=h;
        landscape=horizontal;
        lake = context.getDrawable(R.drawable.cp_lake_still);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (horizontal && cfg.menuStyle == PipConstants.MENU_STYLE_IOS) {
            int[] ids = {0,R.drawable.ic_ios_close,R.drawable.ic_ios_pip_exit,
                    R.drawable.ic_ios_back_10,R.drawable.ic_ios_play,R.drawable.ic_ios_fwd_10};
            for (int i = 1; i < ids.length; i++) icons[i]=UiDrawables.tintedVector(context,ids[i],0xffffffff);
        }
    }

    void show(Insets safe, int px, int[] size, boolean centered) {
        bounds.set(safe.left+px,safe.top+px,width-safe.right-px,height-safe.bottom-px);
        if (landscape) {
            float x = centered ? bounds.centerX() - size[0] * .5f : bounds.right - size[0];
            window.set(x,bounds.bottom-size[1],x+size[0],bounds.bottom);
            if (icons[1] != null) {
                IosPipLayoutMetrics metrics = IosPipLayoutMetrics.compute(size[0],size[1],p.density,
                        cfg.cornerRadiusDp,cfg.customMenuSeek ? 3 : 1,cfg.iosRenderMode,cfg.allowTinyPip,null);
                controls = new ControlLayout(metrics,cfg.layout,p.density);
            }
        } else {
            // Magnify the lower-right corner of the device instead of shrinking a portrait screen to a thumbnail.
            float w = Math.min(width * .46f, bounds.width());
            window.set(bounds.right-w,bounds.bottom-w*9/16,bounds.right,bounds.bottom);
        }
        lake.setBounds(0,0,Math.round(window.width()),Math.round(window.height()));
        clip.rewind();
        float r = cfg.cornerRadiusDp*p.density;
        clip.addRoundRect(0,0,window.width(),window.height(),r,r,Path.Direction.CW);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float scale = landscape ? Math.min((getWidth()-p.unit(8f))/(float)width, getHeight()/(float)height)
                : Math.min(1f, getHeight()/(window.height()+height-bounds.bottom+p.dp(18)));
        if (scale <= 0 || bounds.isEmpty()) return;
        int save = canvas.save();
        float outerW = landscape ? width : (getWidth()-p.unit(8))/scale;
        float outerH = landscape ? height : getHeight()/scale;
        canvas.translate((getWidth()-outerW*scale)*.5f,(getHeight()-outerH*scale)*.5f);
        canvas.scale(scale,scale);
        float r=p.dp(16)/scale;
        paint.setColor(p.tagBlueBg);
        canvas.drawRoundRect(0,0,outerW,outerH,r,r,paint);
        canvas.clipRect(0,0,outerW,outerH);
        canvas.translate(outerW-width,outerH-height);
        paint.setColor(p.systemBlue);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(p.density/scale);
        if (dash == null) dash=new DashPathEffect(new float[]{p.dp(4)/scale,p.dp(3)/scale},0);
        paint.setPathEffect(dash);
        canvas.drawRoundRect(bounds,r*.7f,r*.7f,paint);
        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.FILL);
        canvas.translate(window.left,window.top);
        canvas.clipPath(clip);
        lake.draw(canvas);
        if (controls!=null) {
            for (int i=PipLayout.CLOSE;i<=PipLayout.TRACK;i++) {
                ControlLayout.Box b=controls.get(i);
                if (b==null) continue;
                paint.setColor(0xab102944);
                canvas.drawRoundRect(b.x,b.y,b.right(),b.bottom(),b.h/2f,b.h/2f,paint);
                if (i==PipLayout.TRACK) {
                    paint.setColor(0xdfffffff);
                    canvas.drawRoundRect(b.x+b.w*.05f,b.y+b.h*.4f,b.x+b.w*.46f,b.y+b.h*.6f,b.h,b.h,paint);
                } else {
                    int pad=Math.round(b.h*.22f);
                    icons[i].setBounds(b.x+pad,b.y+pad,b.right()-pad,b.bottom()-pad);
                    icons[i].draw(canvas);
                }
            }
        }
        canvas.restoreToCount(save);
    }
}
