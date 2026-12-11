package com.local.colorpip.ui;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class IosSegmentedControl extends FrameLayout {

    public interface OnSegmentSelectedListener {
        void onSegmentSelected(int index);
    }

    private final ThemePalette palette;
    private final View thumbView;
    private final LinearLayout labelsRow;
    private final List<TextView> segmentViews = new ArrayList<>();
    private final List<View> dividers = new ArrayList<>();

    private int selectedIndex;
    private OnSegmentSelectedListener listener;

    public IosSegmentedControl(Context context, ThemePalette palette, String[] labels, int initialIndex) {
        super(context);
        this.palette = palette;
        this.selectedIndex = initialIndex;

        int pad = palette.dp(2);
        setPadding(pad, pad, pad, pad);
        setBackground(UiDrawables.roundRect(palette.searchFill, palette.dp(9), 0, 0));

        thumbView = new View(context);
        thumbView.setBackground(UiDrawables.roundRect(
                palette.segmentedThumb,
                palette.dp(7),
                palette.dark ? 0 : 0x12000000,
                palette.dark ? 0 : palette.dp(1)));
        thumbView.setElevation(palette.dpF(1.5f));
        addView(thumbView, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));

        labelsRow = new LinearLayout(context);
        labelsRow.setOrientation(LinearLayout.HORIZONTAL);
        labelsRow.setGravity(Gravity.CENTER_VERTICAL);
        labelsRow.setElevation(palette.dpF(3f));
        labelsRow.setOutlineProvider(null);

        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView tv = new TextView(context);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(palette.dp(4), 0, palette.dp(4), 0);
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (selectedIndex != index) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        setSelectedIndex(index, true);
                        if (listener != null) {
                            listener.onSegmentSelected(index);
                        }
                    }
                }
            });
            labelsRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            segmentViews.add(tv);

            if (i < labels.length - 1) {
                View div = new View(context);
                div.setBackgroundColor(palette.separator);
                labelsRow.addView(div, new LinearLayout.LayoutParams(palette.hairlinePx(), palette.dp(14)));
                dividers.add(div);
            }
        }

        addView(labelsRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateTextAndDividers();
    }

    public void setOnSegmentSelectedListener(OnSegmentSelectedListener listener) {
        this.listener = listener;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (index < 0 || index >= segmentViews.size()) {
            return;
        }
        selectedIndex = index;
        updateTextAndDividers();
        positionThumb(animate);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int hSpec = MeasureSpec.makeMeasureSpec(palette.dp(34), MeasureSpec.EXACTLY);
        super.onMeasure(widthMeasureSpec, hSpec);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed) {
            positionThumb(false);
        }
    }

    private void positionThumb(boolean animate) {
        if (segmentViews.isEmpty()) {
            return;
        }
        int innerWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (innerWidth <= 0) {
            return;
        }
        float segWidth = innerWidth / (float) segmentViews.size();
        ViewGroup.LayoutParams lp = thumbView.getLayoutParams();
        int targetW = Math.round(segWidth);
        if (lp.width != targetW) {
            lp.width = targetW;
            thumbView.setLayoutParams(lp);
        }
        float targetX = segWidth * selectedIndex;
        if (animate) {
            thumbView.animate()
                    .translationX(targetX)
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator(1.5f))
                    .start();
        } else {
            thumbView.animate().cancel();
            thumbView.setTranslationX(targetX);
        }
    }

    private void updateTextAndDividers() {
        for (int i = 0; i < segmentViews.size(); i++) {
            TextView tv = segmentViews.get(i);
            boolean active = (i == selectedIndex);
            tv.setTextColor(active ? palette.label : palette.secondaryLabel);
            tv.setAlpha(1f);
            tv.setTypeface(active ? palette.fontSemibold : palette.fontRegular);
        }
        for (int i = 0; i < dividers.size(); i++) {
            boolean hide = (i == selectedIndex || i + 1 == selectedIndex);
            dividers.get(i).setAlpha(hide ? 0f : 0.45f);
        }
    }
}
