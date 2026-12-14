package com.local.colorpip.ui;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Center the icon and its caption as one unit, independently of font ascent and descent. */
final class IconLabel extends LinearLayout {
    private final ThemePalette p;
    private final ImageView symbol;
    private final TextView caption;
    private final boolean navigation;

    IconLabel(Context context, ThemePalette palette, String text, boolean nav) {
        super(context);
        p = palette;
        navigation = nav;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setBaselineAligned(false);
        setFocusable(true);
        setContentDescription(text);
        int size = p.dp(nav ? 23 : 19);
        symbol = new ImageView(context);
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(symbol, new LayoutParams(size, size));
        caption = StudioChrome.label(context, p, text, 12, p.secondaryLabel);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        caption.setAutoSizeTextTypeUniformWithConfiguration(p.dp(8), p.dp(12), 1, TypedValue.COMPLEX_UNIT_PX);
        LayoutParams lp = new LayoutParams(-1, p.dp(17));
        lp.topMargin = p.dp(nav ? 2 : 5);
        addView(caption, lp);
    }

    void caption(String text) {
        caption.setText(text);
        setContentDescription(text);
    }

    void display(int resource, boolean active) {
        int color = active ? (navigation ? p.systemBlue : android.graphics.Color.WHITE) : p.secondaryLabel;
        if (!navigation && isSelected() != active) {
            if (active) FacetDrawable.apply(this, p, 16);
            else setBackground(null);
        }
        setSelected(active);
        symbol.setImageDrawable(UiDrawables.tintedVector(getContext(), resource, color));
        caption.setTextColor(color);
        caption.setTypeface(navigation ? (active ? p.fontSheet : p.fontNav) : p.fontMedium);
    }
}
