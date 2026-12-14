package com.local.colorpip.xposed;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;

/** Draw the task lenses, scrim and icons in the same animated Shell view. */
final class PipMenuLayer extends LayerDrawable {
    private final ColorDrawable empty;
    private final ColorDrawable scrim;
    private final View owner;

    private PipMenuLayer(View owner, int tint) {
        super(new Drawable[]{new ColorDrawable(), new ColorDrawable(tint)});
        this.owner = owner;
        empty = (ColorDrawable) getDrawable(0);
        scrim = (ColorDrawable) getDrawable(1);
    }

    static PipMenuLayer install(View menu, View root, View container, int tint) {
        View owner = container != null ? container : root != null ? root : menu;
        if (menu != owner) menu.setBackground(null);
        if (root != null && root != owner && root != menu) root.setBackground(null);
        Drawable background = owner.getBackground();
        if (background instanceof PipMenuLayer) {
            PipMenuLayer layer = (PipMenuLayer) background;
            if (layer.scrim.getColor() != tint) layer.scrim.setColor(tint);
            return layer;
        }
        PipMenuLayer layer = new PipMenuLayer(owner, tint);
        owner.setBackground(layer);
        return layer;
    }

    boolean ready(View menu) {
        return owner.getBackground() == this && !owner.isLayoutRequested() && !menu.isLayoutRequested()
                && owner.getWidth() == menu.getWidth() && owner.getHeight() == menu.getHeight()
                && menu.getWidth() > 0 && menu.getHeight() > 0;
    }

    void bind(Drawable lens) {
        if (getDrawable(0) == lens) return;
        setDrawable(0, lens);
        invalidateSelf();
    }

    void release(Drawable lens) {
        if (getDrawable(0) == lens) bind(empty);
    }
}
