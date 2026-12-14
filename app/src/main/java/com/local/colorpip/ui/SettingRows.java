package com.local.colorpip.ui;

import com.local.colorpip.R;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
        tv.setTextSize(palette.type(3.1f));
        tv.setTypeface(palette.fontSemibold);
        tv.setPadding(palette.unit(8.4f), palette.dp(topPadDp), palette.unit(8.4f), palette.dp(6));
        return tv;
    }

    public static TextView sectionFooter(Context ctx, ThemePalette palette, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(palette.secondaryLabel);
        tv.setTextSize(palette.type(3.1f));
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
        lp.leftMargin = palette.unit(4);
        sep.setLayoutParams(lp);
        return sep;
    }

    public static LinearLayout makeCard(Context ctx, ThemePalette palette, int bgColor) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiDrawables.roundRect(bgColor, palette.unit(5), 0, 0));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = palette.unit(4.4f);
        lp.rightMargin = palette.unit(4.4f);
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
        row.setPadding(palette.unit(4), palette.dp(10), palette.unit(4), palette.dp(10));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(palette.type(3.8f));
        titleTv.setTypeface(palette.fontMedium);
        textCol.addView(titleTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextColor(palette.secondaryLabel);
            subTv.setTextSize(palette.type(3.1f));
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

        textCol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        sw.setContentDescription(subtitle == null ? title : title + "，" + subtitle);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setOnClickListener(v -> sw.performClick());
        card.addView(row);
        return sw;
    }

    static void styleSlider(SeekBar slider, ThemePalette palette, int thumbDp) {
        int size = palette.dp(thumbDp);
        slider.setSplitTrack(false);
        slider.setPadding(size / 2, 0, size / 2, 0);
        slider.setProgressTintList(ColorStateList.valueOf(palette.systemBlue));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(palette.dark ? 0xff48596f : 0xffd8e1ed));
        GradientDrawable thumb = UiDrawables.circle(palette.dark ? 0xfff4f8ff : Color.WHITE);
        thumb.setSize(size, size);
        thumb.setStroke(palette.hairlinePx(), 0x55306095);
        slider.setThumb(thumb);
        slider.setThumbOffset(size / 2);
    }

    static void addSliderRow(LinearLayout card, ThemePalette palette, String title, int min, int max,
                             int initial, int defaultValue, ValueFormatter formatter, IntValueCallback callback) {
        final Context ctx = card.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(palette.unit(4), palette.dp(10), palette.unit(4), palette.dp(10));

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(palette.type(3.8f));
        titleTv.setTypeface(palette.fontMedium);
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
        sb.setContentDescription(title);
        sb.setStateDescription(valueTv.getText());
        styleSlider(sb, palette, 20);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            private int start;

            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                valueTv.setText(formatter.format(val));
                seekBar.setStateDescription(valueTv.getText());
                if (fromUser && !dragging) {
                    callback.onValueChanged(val);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                start = seekBar.getProgress();
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                dragging = false;
                if (seekBar.getProgress() != start) callback.onValueChanged(min + seekBar.getProgress());
            }
        });

        valueTv.setOnClickListener(v -> {
            int def = Math.max(min, Math.min(max, defaultValue));
            if (min + sb.getProgress() == def) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            sb.setProgress(def - min);
            callback.onValueChanged(def);
            Toast.makeText(ctx, ctx.getString(R.string.reset_value) + formatter.format(def), Toast.LENGTH_SHORT).show();
        });
        row.addView(sb, new LinearLayout.LayoutParams(-1, palette.dp(34)));
        card.addView(row);
    }

    static void addSeekStepRow(LinearLayout card, ThemePalette palette, String title, int current,
                               java.util.function.IntConsumer save) {
        addDurationRow(card, palette, title, current, new int[]{5, 10, 15, 30}, 1, save);
    }

    static void addDurationRow(LinearLayout card, ThemePalette palette, String title, int current,
                               int[] steps, int units, java.util.function.IntConsumer save) {
        int selected = java.util.Arrays.binarySearch(steps, current);
        if (selected < 0) {
            selected = -selected - 1;
            steps = java.util.Arrays.copyOf(steps, steps.length + 1);
            System.arraycopy(steps, selected, steps, selected + 1, steps.length - selected - 1);
            steps[selected] = current;
        }
        String[] labels = new String[steps.length];
        for (int i = 0; i < steps.length; i++)
            labels[i] = java.math.BigDecimal.valueOf(steps[i]).divide(java.math.BigDecimal.valueOf(units))
                    .stripTrailingZeros().toPlainString() + card.getContext().getString(R.string.seconds);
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
        row.setPadding(palette.unit(4), palette.dp(10), palette.unit(4), palette.dp(12));

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(palette.type(3.8f));
        titleTv.setTypeface(palette.fontMedium);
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
