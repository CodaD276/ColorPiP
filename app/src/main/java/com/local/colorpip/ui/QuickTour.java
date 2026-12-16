package com.local.colorpip.ui;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.R;

import java.util.function.IntConsumer;

/** A single sheet over the real pages. Keeps progress separate from exportable settings. */
final class QuickTour {
    private static final String STEP = "tourStep";
    private static final int REVISION = 1;
    private static final int[] TITLES = {R.string.tour_head_1, R.string.tour_head_2,
            R.string.tour_head_3, R.string.tour_head_4, R.string.tour_head_5};
    private static final int[] TEXT = {R.string.tour_body_1, R.string.tour_body_2,
            R.string.tour_body_3, R.string.tour_body_4, R.string.tour_body_5};

    private final MainActivity owner;
    private final ThemePalette p;
    private final SharedPreferences progress;
    private final IntConsumer display;
    private StudioSheet sheet;
    private TextView title, detail, previous, next;
    private final View[] dots = new View[TITLES.length];
    private int index = -1;

    QuickTour(MainActivity owner, ThemePalette palette, IntConsumer display) {
        this.owner = owner;
        p = palette;
        this.display = display;
        progress = owner.getSharedPreferences("colorpip_tour", Context.MODE_PRIVATE);
    }

    void openIfNeeded(Bundle state) {
        int step = state == null ? -1 : state.getInt(STEP, -1);
        if (step < 0) {
            if (state != null || progress.getInt("seen", 0) >= REVISION
                    || !Intent.ACTION_MAIN.equals(owner.getIntent().getAction())) return;
            step = 0;
        }
        index = step;
        owner.getWindow().getDecorView().post(() -> {
            if (index >= 0 && !owner.isFinishing() && !owner.isDestroyed()) start();
        });
    }

    void saveState(Bundle state) { if (index >= 0) state.putInt(STEP, index); }
    boolean at(int step) { return index == step; }

    void start() {
        if (sheet != null) return;
        sheet = new StudioSheet(owner, p, owner.getString(R.string.tour_name), true);
        sheet.setOnCancelListener(dialog -> finish());
        LinearLayout body = sheet.content();
        int inset = p.unit(5);
        body.setPadding(inset, 0, inset, 0);
        LinearLayout row = new LinearLayout(owner);
        row.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(row);
        for (int i = 0; i < dots.length; i++) {
            dots[i] = new View(owner);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(p.dp(17), p.dp(4));
            lp.rightMargin = p.dp(5);
            row.addView(dots[i], lp);
        }
        row.addView(new View(owner), new LinearLayout.LayoutParams(0, 1, 1));
        TextView skip = StudioChrome.label(owner, p, owner.getString(R.string.tour_skip), p.type(3.6f), p.systemBlue);
        skip.setMinimumHeight(p.dp(44));
        skip.setMinimumWidth(p.dp(55));
        skip.setOnClickListener(v -> finish());
        row.addView(skip);
        title = StudioChrome.label(owner, p, "", p.type(5.1f), p.label);
        title.setSingleLine(false);
        title.setGravity(Gravity.START);
        title.setTypeface(p.fontSheet);
        title.setAccessibilityHeading(true);
        body.addView(title);
        detail = StudioChrome.label(owner, p, "", p.type(3.7f), p.secondaryLabel);
        detail.setSingleLine(false);
        detail.setTypeface(p.fontRegular);
        detail.setGravity(Gravity.START);
        detail.setLineSpacing(0, 1.2f);
        detail.setPadding(0, p.dp(8), 0, p.dp(18));
        body.addView(detail);
        LinearLayout buttons = new LinearLayout(owner);
        body.addView(buttons);
        previous = sheet.actionButton(owner.getString(R.string.tour_prev), p.systemBlue, false);
        next = sheet.actionButton("", Color.WHITE, true);
        LinearLayout.LayoutParams back = new LinearLayout.LayoutParams(0, -1, .65f);
        back.rightMargin = p.dp(10);
        buttons.addView(previous, back);
        buttons.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
        previous.setOnClickListener(v -> show(index - 1));
        next.setOnClickListener(v -> {
            FacetDrawable.pulse(v);
            if (index == TITLES.length - 1) finish();
            else show(index + 1);
        });
        show(Math.max(index, 0));
        sheet.show();
    }

    private void show(int step) {
        index = step;
        display.accept(step);
        for (int i = 0; i < dots.length; i++)
            dots[i].setBackground(UiDrawables.roundRect(i <= step ? p.systemBlue : p.separator, p.dp(2), 0, 0));
        title.setText((step + 1) + " / " + TITLES.length + "   " + owner.getString(TITLES[step]));
        detail.setText(TEXT[step]);
        previous.setVisibility(step == 0 ? View.GONE : View.VISIBLE);
        next.setText(step == TITLES.length - 1 ? R.string.tour_done : R.string.tour_next);
        if (sheet.isShowing()) title.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
    }

    private void finish() {
        progress.edit().putInt("seen", REVISION).apply();
        close();
        display.accept(0);
    }

    void close() {
        index = -1;
        if (sheet != null) sheet.dismiss();
        sheet = null;
        title = detail = previous = next = null;
        java.util.Arrays.fill(dots, null);
    }
}
