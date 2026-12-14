package com.local.colorpip.ui;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.TouchDelegate;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.R;

/** A normal list row keeps its own click target. Only the support chip opens the version sheet. */
final class AppIdentity extends LinearLayout {
    private final MainActivity host;
    private final ThemePalette p;
    private final TextView title, subtitle;
    private LinearLayout heading;
    private TextView badge;
    private BiliCompatibility support;

    AppIdentity(MainActivity host, ThemePalette p) {
        super(host);
        this.host = host;
        this.p = p;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(host);
        title.setTextSize(p.type(3.8f));
        title.setTextColor(p.label);
        title.setTypeface(p.fontMedium);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        addView(title);
        subtitle = new TextView(host);
        subtitle.setTextSize(p.type(3.1f));
        subtitle.setTextColor(p.secondaryLabel);
        subtitle.setSingleLine();
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        addView(subtitle);
    }

    private void addBadge() {
        heading = new LinearLayout(host);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        removeView(title);
        heading.addView(title, new LayoutParams(-2, -2));
        badge = StudioChrome.label(host, p, "", p.type(2.95f), p.systemBlue);
        badge.setTypeface(p.fontSemibold);
        badge.setPadding(p.dp(6), p.dp(3), p.dp(6), p.dp(3));
        badge.setBackground(UiDrawables.filledButtonBackground(p.tagBlueBg, p.rowHighlight, p.dp(10)));
        badge.setOnClickListener(v -> SupportSheet.show(host, p, support));
        badge.setFocusable(false);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        heading.addView(badge, new LayoutParams(-2, -2));
        addView(heading, 0, new LayoutParams(-1, -2));
    }

    void bind(AppEntry app) {
        title.setText(app.label);
        subtitle.setText(app.packageName);
        support = app.support;
        if (support == null) {
            if (badge != null) {
                badge.setVisibility(GONE);
                badge.setContentDescription(null);
                setTouchDelegate(null);
                setMinimumHeight(0);
            }
            return;
        }
        if (badge == null) addBadge();
        badge.setVisibility(VISIBLE);
        badge.setText(support.badge());
        badge.setContentDescription(host.getString(R.string.bili_read, app.label));
        setMinimumHeight(p.dp(48));
    }

    @Override protected void onMeasure(int width, int height) {
        if (support != null) {
            int gap = p.dp(6);
            float need = title.getPaint().measureText(title.getText().toString())
                    + badge.getPaint().measureText(badge.getText().toString()) + p.dp(12) + gap;
            boolean stack = MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED && need > MeasureSpec.getSize(width);
            heading.setOrientation(stack ? VERTICAL : HORIZONTAL);
            ((LayoutParams)badge.getLayoutParams()).leftMargin = stack ? 0 : gap;
        }
        super.onMeasure(width, height);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (support == null) return;
        Rect hit = new Rect();
        badge.getDrawingRect(hit);
        offsetDescendantRectToMyCoords(badge, hit);
        int top = Math.max(0, hit.centerY() - p.dp(24));
        if (heading.getOrientation() == VERTICAL) top = Math.max(top, hit.top - p.dp(3));
        top = Math.min(top, getHeight() - p.dp(48));
        hit.set(hit.left - p.dp(3), top, hit.right + p.dp(3), Math.max(hit.bottom, top + p.dp(48)));
        setTouchDelegate(new TouchDelegate(hit, badge));
    }
}
