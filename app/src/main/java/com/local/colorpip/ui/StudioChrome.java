package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.R;

final class StudioChrome extends FrostFrame {
    private static final int[] ICONS = {R.drawable.ic_cp_home, R.drawable.ic_cp_apps, R.drawable.ic_cp_gear};
    private static final int[] ACTIVE_ICONS = {R.drawable.ic_cp_home_on, R.drawable.ic_cp_apps_on, R.drawable.ic_cp_gear_on};
    private final ThemePalette p;
    private final ImageView sky;
    private final DockBar bar;
    private final FrameLayout dock;
    private final View selection;
    private final FrameLayout stack;
    private final LinearLayout[] pages = new LinearLayout[3];
    private final IconLabel[] links = new IconLabel[3];
    private final PipEditor editor;
    private int page = -1;
    private Insets safe = Insets.NONE;
    private int keyboard;
    private boolean expanded;

    static ImageView addSky(FrameLayout root, ThemePalette p) {
        root.setBackgroundColor(p.systemGroupedBackground);
        ImageView sky = new ImageView(root.getContext());
        sky.setScaleType(ImageView.ScaleType.FIT_XY);
        sky.setImageResource(p.dark ? R.drawable.cp_sky_dark : R.drawable.cp_sky_light);
        sky.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(sky, new LayoutParams(-1, -1));
        // The baked scene covers the full height. The overscan is for page parallax.
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int width = Math.round((r - l) * 1.10f);
            LayoutParams lp = (LayoutParams) sky.getLayoutParams();
            if (lp.width == width) return;
            lp.width = width;
            lp.gravity = Gravity.TOP | Gravity.START;
            sky.setLayoutParams(lp);
        });
        return sky;
    }

    static TextView label(Context context, ThemePalette p, CharSequence text, float size, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(p.fontMedium);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    static Drawable icon(Context context, ThemePalette p, int resource, int size, int color) {
        Drawable d = UiDrawables.tintedVector(context, resource, color);
        d.setBounds(0, 0, p.dp(size), p.dp(size));
        return d;
    }

    static GradientDrawable glass(ThemePalette p, int radius, boolean preview) {
        int[] colors = preview ? (p.dark ? new int[]{0xcc19293d, 0xc41f2e40, 0xf51b2635}
                : new int[]{0xf0ffffff, 0x99ffffff, 0xf2ffffff})
                : p.dark ? new int[]{0xe6202c3c, 0xdb19212f} : new int[]{0xf0ffffff, 0xd9ffffff};
        GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        card.setCornerRadius(radius);
        card.setStroke(p.hairlinePx(), p.dark ? 0x28ffffff : 0xe0ffffff);
        return card;
    }

    StudioChrome(MainActivity host, ThemePalette palette, PipEditor home, View apps, View settings) {
        super(host);
        String[] labels = host.getResources().getStringArray(R.array.labels);
        p = palette;
        editor = home;
        sky = addSky(this, p);
        stack = new FrameLayout(host);
        addView(stack, new LayoutParams(-1, -1));
        dock = new FrameLayout(host);
        dock.setBackground(UiDrawables.roundRect(p.navBarTranslucent, p.dp(38),
                p.dark ? 0x35bad9fa : 0xeaffffff, p.hairlinePx()));
        dock.setElevation(p.dp(4));
        dock.setOutlineAmbientShadowColor(0x36224870);
        dock.setOutlineSpotShadowColor(0x38224870);
        int inset = p.dp(5);
        dock.setPadding(inset, inset, inset, inset);
        staticBackground(sky, host.getDrawable(p.dark ? R.drawable.cp_frost_dark : R.drawable.cp_frost_light),
                dock, p.dp(38));
        addView(dock, new LayoutParams(-1, -2, Gravity.BOTTOM));
        selection = new View(host);
        selection.setBackground(UiDrawables.roundRect(p.dark ? 0x99233850 : 0x164179c5,
                p.dp(32), 0, 0));
        dock.addView(selection, new LayoutParams(0, -1));
        bar = new DockBar(host, selection);
        bar.setGravity(Gravity.CENTER);
        bar.setBaselineAligned(false);
        dock.addView(bar, new LayoutParams(-1, -1));
        settings.setOnScrollChangeListener((v, x, y, oldX, oldY) -> pages[2].invalidate());
        View[] bodies = {home, apps, settings};
        for (int i = 0; i < 3; i++) {
            final int index = i;
            LinearLayout column = new GlassPage() {
                @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                    return page == index && super.dispatchTouchEvent(ev);
                }
            };
            pages[i] = column;
            column.setOrientation(LinearLayout.VERTICAL);
            LinearLayout header = new LinearLayout(host);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(p.unit(4.4f) + p.dp(2), 0, p.unit(4.4f) + p.dp(2), p.dp(3));
            SpannableString name = new SpannableString(i == 0 ? "ColorPiP" : labels[i]);
            if (i == 0) name.setSpan(new ForegroundColorSpan(p.dark ? 0xff91d6ff : 0xff075ca9), 5, 8, 0);
            TextView title = label(host, p, name, 34, p.dark ? 0xffedf5ff : 0xff10233b);
            title.setTypeface(p.fontBold);
            title.setLetterSpacing(i == 0 ? -.055f : -.05f);
            title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            title.setAutoSizeTextTypeUniformWithConfiguration(p.dp(18), p.dp(30), 1, android.util.TypedValue.COMPLEX_UNIT_PX);
            header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
            if (i == 0) header.addView(home.actions);
            else {
                ImageView info = new ImageView(host);
                info.setImageDrawable(icon(host,p,i == 1 ? R.drawable.ic_cp_info : R.drawable.ic_rc6_tune,22,p.label));
                info.setContentDescription(host.getString(i == 1 ? R.string.rc6_app_info : R.string.rc6_motion));
                info.setPadding(p.dp(10),p.dp(10),p.dp(10),p.dp(10));
                info.setOnClickListener(v -> { if (index == 1) host.showProfileHelp(); else host.showMotion(); });
                header.addView(info, new LinearLayout.LayoutParams(p.dp(44),p.dp(44)));
            }
            column.addView(header, new LinearLayout.LayoutParams(-1, p.dp(68)));
            column.addView(bodies[i], new LinearLayout.LayoutParams(-1, 0, 1));
            column.setVisibility(INVISIBLE);
            stack.addView(column, new LayoutParams(-1, -1));

            IconLabel link = links[i] = new IconLabel(host, p, labels[i], true);
            link.setOnClickListener(v -> host.switchPage(index));
            bar.addView(link, new LinearLayout.LayoutParams(0, -1, 1));
        }
        setOnApplyWindowInsetsListener((v, insets) -> {
            Insets next = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            if (!safe.equals(next) || keyboard != ime) {
                safe = next;
                keyboard = ime;
                requestLayout();
            }
            return insets;
        });
    }

    int current() { return page; }

    void expand(boolean value) {
        expanded = value;
        dock.setVisibility(value ? GONE : VISIBLE);
        pages[0].getChildAt(0).setVisibility(value ? GONE : VISIBLE);
        requestLayout();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        boolean wide = w > h;
        int gutter = p.unit(4.4f), gap = p.dp(wide ? 6 : 12);
        int top = safe.top;
        // Large-screen Android can ignore portrait orientation. Keep the sky full bleed.
        int rail = Math.max(0, (w - safe.left - safe.right - p.dp(wide ? 1000 : 600)) / 2);
        int header = p.dp(wide ? 48 : 62);
        int height = p.dp(wide ? 50 : h / p.density < 660 ? 56 : 60);
        int margin = Math.max(safe.bottom, p.dp(wide ? 4 : 10));
        int bottom = expanded ? safe.bottom : margin + height + gap;
        LayoutParams lp = (LayoutParams) dock.getLayoutParams();
        lp.height = height;
        lp.setMargins(safe.left + rail + gutter, 0, safe.right + rail + gutter, margin);
        ((LayoutParams) selection.getLayoutParams()).width =
                Math.max(0, w - lp.leftMargin - lp.rightMargin - dock.getPaddingLeft() - dock.getPaddingRight()) / 3;
        stack.setPadding(safe.left + rail, top, safe.right + rail, bottom);
        for (LinearLayout column : pages) column.getChildAt(0).getLayoutParams().height = header;
        pages[1].setPadding(0, 0, 0, Math.max(0, keyboard - bottom));
        editor.arrange(wide, expanded, Math.round(h * .618f) - top - header, safe);
        super.onMeasure(widthSpec, heightSpec);
    }

    private float drift(int width) {
        return width * (page == 1 ? -.045f : page == 2 ? -.09f : 0f);
    }

    private void refreshGlass() {
        invalidate();
        for (View column : pages) if (column.getVisibility() == VISIBLE) column.invalidate();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        refreshGlass();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        sky.animate().cancel();
        sky.setTranslationX(drift(w));
    }

    void show(int index) {
        if (page == index) return;
        invalidate();
        int old = page;
        page = index;
        boolean animate = old >= 0 && getWidth() > 0 && ValueAnimator.areAnimatorsEnabled();
        bar.select(index, animate);
        int direction = index > old ? 1 : -1;
        sky.animate().cancel();
        if (animate) sky.animate().translationX(drift(getWidth())).setDuration(420)
                .setUpdateListener(animation -> refreshGlass())
                .setInterpolator(new DecelerateInterpolator(1.7f)).start();
        else sky.setTranslationX(drift(getWidth()));
        for (int i = 0; i < 3; i++) {
            View target = pages[i];
            target.animate().cancel();
            boolean active = i == index;
            boolean returning = target.getVisibility() == VISIBLE;
            target.setImportantForAccessibility(active ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (animate && i == old) {
                target.animate().alpha(0).setDuration(135).setStartDelay(0)
                        .withEndAction(() -> target.setVisibility(INVISIBLE)).start();
            } else {
                target.setVisibility(active ? VISIBLE : INVISIBLE);
                if (!animate || !active || !returning) {
                    target.setTranslationX(active && animate ? direction * p.dp(15) : 0);
                    target.setAlpha(active && animate ? 0 : 1);
                }
                if (active) target.invalidate();
            }
            IconLabel link = links[i];
            link.display(active ? ACTIVE_ICONS[i] : ICONS[i], active);
            link.animate().cancel();
            link.setScaleY(1);
            link.setScaleX(1);
            if (active && animate) {
                target.animate().alpha(1).translationX(0).setStartDelay(20).setDuration(255)
                        .setInterpolator(new DecelerateInterpolator(1.45f)).withEndAction(target::invalidate).start();
                link.setScaleX(.95f);
                link.setScaleY(.95f);
                link.animate().scaleX(1).scaleY(1).setDuration(310).setInterpolator(new OvershootInterpolator()).start();
            }
        }
    }
}
