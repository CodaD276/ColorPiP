package com.local.colorpip.ui;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.R;

/** Four observations from one check. Selection changes only the local explanation. */
final class DiagnosticRoute extends LinearLayout {
    private final ThemePalette p;
    private final TextView note;
    private final Step[] steps;
    private int selected = 1;

    DiagnosticRoute(DiagnosticsActivity host, ThemePalette palette) {
        super(host);
        p = palette;
        setOrientation(VERTICAL);
        setPadding(p.dp(13), p.dp(12), p.dp(13), p.dp(14));
        setBackground(UiDrawables.roundRect(p.secondarySystemGroupedBackground, p.unit(5), 0, 0));
        steps = new Step[]{
                new Step(host.getString(R.string.diag_framework), R.drawable.ic_diag_layers),
                new Step("SystemUI", R.drawable.ic_cp_window),
                new Step(host.getString(R.string.diag_launcher), R.drawable.ic_cp_home),
                new Step(host.getString(R.string.diag_player), R.drawable.ic_cp_play)
        };
        for (int i = 0; i < steps.length; i++) {
            if (i != 0) addConnector();
            final int index = i;
            steps[i].setOnClickListener(v -> select(index, true));
            addView(steps[i], new LayoutParams(-1, -2));
        }
        View separator = new View(host);
        separator.setBackgroundColor(p.separator);
        LayoutParams rule = new LayoutParams(-1, p.hairlinePx());
        rule.setMargins(p.dp(5), p.dp(10), p.dp(5), p.dp(10));
        addView(separator, rule);
        note = new TextView(host);
        note.setTextSize(13);
        note.setTextColor(p.secondaryLabel);
        note.setLineSpacing(p.dpF(2), 1f);
        note.setPadding(p.dp(5), 0, p.dp(5), 0);
        note.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(note, new LayoutParams(-1, -2));
    }

    void bind(DiagnosticsActivity.DiagReport report, DiagnosticEvidence evidence, String running, boolean enabled) {
        String scope = getContext().getString(R.string.diag_scope);
        steps[0].bind(evidence.framework, evidence.frameworkCapabilities + getContext().getString(R.string.diag_framework_note)
                + "\n" + scope, enabled && (evidence.frameworkChanged || evidence.frameworkUnavailable));
        boolean issue = enabled && report.systemUi != SystemUiStatus.READY;
        String detail = getContext().getString(R.string.diag_actual);
        if (report.systemUi == SystemUiStatus.UNREADABLE) detail += "\n" + getContext().getString(R.string.cp_read_fail);
        else if (report.systemUi == SystemUiStatus.UNKNOWN) detail += "\n" + getContext().getString(R.string.diag_missing);
        else if (report.systemUi == SystemUiStatus.UNSUPPORTED) detail += "\n" + getContext().getString(R.string.diag_unsupported);
        else if (report.systemUi == SystemUiStatus.READY && report.menuUsed != null) {
            detail += "\n" + report.sysUiShellRuntime + " · " + getContext().getString(
                    report.menuUsed ? R.string.cp_menu_used : R.string.cp_menu_wait);
            if (Boolean.FALSE.equals(report.expandSupported))
                detail += "\n" + getContext().getString(R.string.cp_stock_expand);
        }
        steps[1].bind(issue ? getContext().getString(report.systemLabel()) : running, detail, issue);
        steps[2].bind(evidence.launcher, getContext().getString(R.string.diag_launcher_note)
                + "\n" + scope, enabled && evidence.launcherChanged);
        steps[3].bind(evidence.players, (evidence.players.equals(evidence.playerDetails)
                ? "" : evidence.playerDetails + "\n\n") + getContext().getString(R.string.diag_player_note)
                + "\n" + scope, enabled && evidence.playersChanged);
        select(selected, false);
    }

    private void select(int index, boolean tapped) {
        if (index != selected) steps[selected].highlight(false);
        selected = index;
        Step step = steps[index];
        step.highlight(true);
        note.setText(step.explanation);
        if (tapped && !step.warning) FacetDrawable.pulse(step);
    }

    private void addConnector() {
        FrameLayout track = new FrameLayout(getContext());
        track.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        View stem = new View(getContext());
        stem.setBackgroundColor(p.secondaryLabel);
        track.addView(stem, new FrameLayout.LayoutParams(p.hairlinePx(), -1, Gravity.CENTER));
        View marker = new View(getContext());
        marker.setBackgroundColor(p.systemBlue);
        track.addView(marker, new FrameLayout.LayoutParams(p.dp(5), p.dp(5), Gravity.CENTER));
        LayoutParams lp = new LayoutParams(p.dp(18), p.dp(13));
        lp.setMarginStart(p.dp(12));
        addView(track, lp);
    }

    private final class Step extends LinearLayout {
        final TextView title, subtitle;
        final ImageView icon;
        String explanation;
        boolean warning, lit;

        Step(String name, int drawable) {
            super(DiagnosticRoute.this.getContext());
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(p.dp(58));
            setPadding(p.dp(12), p.dp(8), p.dp(12), p.dp(8));
            setFocusable(true);
            icon = new ImageView(getContext());
            icon.setImageResource(drawable);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(icon, new LayoutParams(p.dp(18), p.dp(18)));
            LinearLayout column = new LinearLayout(getContext());
            column.setOrientation(VERTICAL);
            title = new TextView(getContext());
            title.setText(name);
            title.setTypeface(p.fontSemibold);
            title.setTextSize(14);
            column.addView(title);
            subtitle = new TextView(getContext());
            subtitle.setTextSize(12);
            column.addView(subtitle);
            LayoutParams text = new LayoutParams(0, -2, 1);
            text.setMarginStart(p.dp(12));
            addView(column, text);
            highlight(false);
        }

        void bind(String status, String detail, boolean changed) {
            subtitle.setText(status);
            explanation = detail;
            if (warning != changed) {
                warning = changed;
                if (!isSelected()) highlight(false);
            }
        }

        void highlight(boolean active) {
            boolean on = active && !warning;
            int foreground = warning ? (p.dark ? 0xffffca7e : 0xff8d4800)
                    : on ? Color.WHITE : p.label;
            title.setTextColor(foreground);
            subtitle.setTextColor(warning || on ? foreground : p.secondaryLabel);
            icon.setColorFilter(foreground);
            if (on) {
                if (!lit) FacetDrawable.apply(this, p, 14);
            } else {
                setBackground(warning ? UiDrawables.roundRect(p.tagOrangeBg, p.dp(14),
                        active ? foreground : 0, active ? p.hairlinePx() : 0) : null);
            }
            lit = on;
            setSelected(active);
        }
    }
}
