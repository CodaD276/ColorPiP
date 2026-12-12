package com.local.colorpip.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Shared HIG-styled grouped setting row builders (switches, sliders, segmented rows, headers, footers)
 * reused cleanly across MainActivity, AppConfigSheetDialog, and DiagnosticsActivity.
 */
public final class SettingRows {

    public interface IntValueCallback {
        void onValueChanged(int value);
    }

    public interface BoolValueCallback {
        void onValueChanged(boolean value);
    }

    public interface ValueFormatter {
        String format(int value);
    }

    private SettingRows() {}

    public static TextView sectionHeader(Context ctx, ThemePalette palette, String text, int topPadDp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(palette.secondaryLabel);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        tv.setTypeface(palette.fontRegular);
        tv.setPadding(palette.dp(32), palette.dp(topPadDp), palette.dp(24), palette.dp(6));
        return tv;
    }

    public static TextView sectionFooter(Context ctx, ThemePalette palette, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(palette.secondaryLabel);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        tv.setTypeface(palette.fontRegular);
        tv.setLineSpacing(palette.dpF(2f), 1.0f);
        tv.setPadding(palette.dp(32), palette.dp(6), palette.dp(32), palette.dp(10));
        return tv;
    }

    public static View insetSeparator(Context ctx, ThemePalette palette) {
        View sep = new View(ctx);
        sep.setBackgroundColor(palette.separator);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx());
        lp.leftMargin = palette.dp(16);
        sep.setLayoutParams(lp);
        return sep;
    }

    public static LinearLayout makeCard(Context ctx, ThemePalette palette, int bgColor) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiDrawables.roundRect(bgColor, palette.dpF(12f), 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = palette.dp(16);
        lp.rightMargin = palette.dp(16);
        card.setLayoutParams(lp);
        return card;
    }

    public static IosSwitchView addSwitchRow(
            LinearLayout card,
            ThemePalette palette,
            String title,
            String subtitle,
            boolean initial,
            final BoolValueCallback callback) {
        Context ctx = card.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(palette.dp(48));
        row.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(10));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        titleTv.setTypeface(palette.fontRegular);
        textCol.addView(titleTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextColor(palette.secondaryLabel);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
            subTv.setTypeface(palette.fontRegular);
            subTv.setLineSpacing(palette.dpF(1.5f), 1.0f);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = palette.dp(2);
            textCol.addView(subTv, subLp);
        }

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final IosSwitchView sw = new IosSwitchView(ctx, palette);
        sw.setChecked(initial, false);
        sw.setOnCheckedChangeListener(new IosSwitchView.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(IosSwitchView view, boolean isChecked) {
                if (callback != null) {
                    callback.onValueChanged(isChecked);
                }
            }
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = palette.dp(12);
        row.addView(sw, swLp);

        card.addView(row);
        return sw;
    }

    public static SeekBar addSliderRow(
            LinearLayout card,
            ThemePalette palette,
            String title,
            final String unit,
            final int min,
            int max,
            int initial,
            final IntValueCallback callback) {
        return addSliderRow(card, palette, title, min, max, initial, initial, new ValueFormatter() {
            @Override
            public String format(int value) {
                return value + unit;
            }
        }, false, callback);
    }

    public static SeekBar addSliderRow(
            LinearLayout card,
            ThemePalette palette,
            String title,
            final int min,
            final int max,
            int initial,
            final int defaultValue,
            final ValueFormatter formatter,
            final IntValueCallback callback) {
        return addSliderRow(card, palette, title, min, max, initial, defaultValue, formatter, true, callback);
    }

    private static SeekBar addSliderRow(
            LinearLayout card,
            ThemePalette palette,
            String title,
            final int min,
            final int max,
            int initial,
            final int defaultValue,
            final ValueFormatter formatter,
            final boolean enableTapReset,
            final IntValueCallback callback) {
        final Context ctx = card.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(10));

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        titleTv.setTypeface(palette.fontRegular);
        header.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView valueTv = new TextView(ctx);
        valueTv.setText(formatter.format(initial));
        valueTv.setTextColor(palette.systemBlue);
        valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_SUBHEAD);
        valueTv.setTypeface(palette.fontSemibold);
        valueTv.setPadding(palette.dp(8), palette.dp(2), 0, palette.dp(2));
        header.addView(valueTv);
        row.addView(header);

        final SeekBar sb = new SeekBar(ctx);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max - min, initial - min)));
        sb.setPadding(palette.dp(8), palette.dp(6), palette.dp(8), palette.dp(2));
        sb.setSplitTrack(false);

        GradientDrawable trackBg = UiDrawables.roundRect(palette.searchFill, palette.dpF(3f), 0, 0);
        GradientDrawable fillBg = UiDrawables.roundRect(palette.systemBlue, palette.dpF(3f), 0, 0);
        ClipDrawable clip = new ClipDrawable(fillBg, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[]{trackBg, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        sb.setProgressDrawable(ld);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setSize(palette.dp(22), palette.dp(22));
        thumb.setColor(Color.WHITE);
        thumb.setStroke(palette.dp(1), palette.dark ? 0x33FFFFFF : 0x22000000);
        sb.setThumb(thumb);
        sb.getThumb().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                valueTv.setText(formatter.format(val));
                if (fromUser && callback != null) {
                    callback.onValueChanged(val);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        if (enableTapReset) {
            valueTv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int clampedDef = Math.max(min, Math.min(max, defaultValue));
                    int curVal = min + sb.getProgress();
                    if (curVal == clampedDef) {
                        return;
                    }
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    sb.setProgress(clampedDef - min);
                    valueTv.setText(formatter.format(clampedDef));
                    if (callback != null) {
                        callback.onValueChanged(clampedDef);
                    }
                    Toast.makeText(ctx, "已复位为默认 " + formatter.format(clampedDef), Toast.LENGTH_SHORT).show();
                }
            });
        }

        row.addView(sb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
        return sb;
    }

    public static LinearLayout addCollapsibleGroup(
            LinearLayout card,
            ThemePalette palette,
            final String expandLabel,
            final String collapseLabel) {
        Context ctx = card.getContext();
        final LinearLayout group = new LinearLayout(ctx);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setVisibility(View.GONE);

        final TextView toggleTv = new TextView(ctx);
        toggleTv.setText(expandLabel);
        toggleTv.setTextColor(palette.systemBlue);
        toggleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_SUBHEAD);
        toggleTv.setTypeface(palette.fontRegular);
        toggleTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        toggleTv.setMinimumHeight(palette.dp(44));
        toggleTv.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(10));
        toggleTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                boolean expanded = group.getVisibility() == View.VISIBLE;
                group.setVisibility(expanded ? View.GONE : View.VISIBLE);
                toggleTv.setText(expanded ? expandLabel : collapseLabel);
            }
        });
        card.addView(toggleTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(group, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return group;
    }

    static void addSeekStepRow(LinearLayout card, ThemePalette palette, String title, int current,
                               java.util.function.IntConsumer save) {
        int[] steps = {5, 10, 15, 30};
        int selected = java.util.Arrays.binarySearch(steps, current);
        if (selected < 0) {
            selected = -selected - 1;
            steps = java.util.Arrays.copyOf(steps, steps.length + 1);
            System.arraycopy(steps, selected, steps, selected + 1, steps.length - selected - 1);
            steps[selected] = current;
        }
        String[] labels = new String[steps.length];
        for (int i = 0; i < steps.length; i++) labels[i] = steps[i] + " 秒";
        final int[] values = steps;
        addSegmentedRow(card, palette, title, labels, selected, index -> save.accept(values[index]));
    }

    public static IosSegmentedControl addSegmentedRow(
            LinearLayout card,
            ThemePalette palette,
            String title,
            String[] labels,
            int initialIndex,
            final IosSegmentedControl.OnSegmentSelectedListener listener) {
        Context ctx = card.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(12));

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        titleTv.setTypeface(palette.fontRegular);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = palette.dp(8);
        row.addView(titleTv, tLp);

        IosSegmentedControl seg = new IosSegmentedControl(ctx, palette, labels, initialIndex);
        seg.setOnSegmentSelectedListener(listener);
        row.addView(seg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
        return seg;
    }
}
