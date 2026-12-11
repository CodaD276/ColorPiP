package com.local.colorpip.ui;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.ViewOutlineProvider;

public final class UiDrawables {

    private UiDrawables() {}

    public static GradientDrawable roundRect(int fillColor, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(fillColor);
        if (strokePx > 0 && strokeColor != 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    public static GradientDrawable customRoundRect(int fillColor, float topRadiusPx, float bottomRadiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadii(new float[]{
                topRadiusPx, topRadiusPx,
                topRadiusPx, topRadiusPx,
                bottomRadiusPx, bottomRadiusPx,
                bottomRadiusPx, bottomRadiusPx
        });
        return gd;
    }

    public static GradientDrawable topRoundedRect(int fillColor, float topRadiusPx) {
        return customRoundRect(fillColor, topRadiusPx, 0f);
    }

    public static GradientDrawable circle(int fillColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(fillColor);
        return gd;
    }

    public static Drawable groupedRowBackground(
            int normalColor, int pressedColor, float topRadiusPx, float bottomRadiusPx) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(
                new int[]{android.R.attr.state_pressed},
                customRoundRect(pressedColor, topRadiusPx, bottomRadiusPx));
        sld.addState(
                new int[]{},
                customRoundRect(normalColor, topRadiusPx, bottomRadiusPx));
        return sld;
    }

    public static Drawable filledButtonBackground(int normalColor, int pressedColor, float radiusPx) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(
                new int[]{android.R.attr.state_pressed},
                roundRect(pressedColor, radiusPx, 0, 0));
        sld.addState(
                new int[]{},
                roundRect(normalColor, radiusPx, 0, 0));
        return sld;
    }

    public static Drawable tintedVector(Context context, int resId, int tintColor) {
        Drawable raw = context.getDrawable(resId);
        if (raw == null) {
            return null;
        }
        Drawable mutated = raw.mutate();
        mutated.setTint(tintColor);
        return mutated;
    }

    public static void applyRoundedRectClip(View view, final float radiusPx) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx);
            }
        });
        view.setClipToOutline(true);
    }
}
