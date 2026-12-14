package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipLayout;
import com.local.colorpip.core.PrefsStore;

import java.util.ArrayDeque;

import static com.local.colorpip.core.PipLayout.*;
import static com.local.colorpip.ui.StudioChrome.icon;
import static com.local.colorpip.ui.StudioChrome.label;

final class PipEditor extends LinearLayout {
    private final String[] objectNames;
    private static final String[] ASPECTS = {"16:9", "9:16", "21:9", "1:1"};
    private static final float[] RATIOS = {16f / 9, 9f / 16, 21f / 9, 1};
    private final MainActivity host;
    final ThemePalette p;
    private final PrefsStore prefs;
    private final PipCanvas preview;
    private final LinearLayout stage, panel, options, rows, badge;
    final LinearLayout actions;
    private final OrbitView orbit;
    private final TextView status, cancel, save, scope, trial, aspectButton, hint, handle, range, more, replay;
    private final TextView position;
    private final ImageView expand;
    private final TextView undo, reset;
    private final boolean bigText, english;
    private final FrameLayout grip;
    private final View separator;
    private final HorizontalScrollView strip;
    private final ScrollView scroll;
    private final IconLabel[] tabs = new IconLabel[7];
    private final Parameter[] params = new Parameter[4];
    private final ArrayDeque<Edit> history = new ArrayDeque<>();
    private PipLayout original, gesture;
    PipConfig config;
    PipLayout draft;
    String pkg;
    private String name;
    int object;
    private int ratio;
    private boolean large, wide, limits, compactTitle;
    boolean trying, focused;
    Insets insets = Insets.NONE;
    private int stageHeight;
    private final int radius, inset;
    private int level = 1;
    private final int[] stops = new int[3];
    private float pullStart, shownHeight = Float.NaN;
    private ValueAnimator settling;
    private boolean toolbarReady, wasDirty, wasTrying;
    private int stepKey = -1;
    private long stepTime;

    PipEditor(MainActivity activity, ThemePalette palette) {
        super(activity);
        objectNames = getResources().getStringArray(R.array.names);
        host = activity;
        p = palette;
        prefs = host.prefsStore;
        Configuration screenConfig = getResources().getConfiguration();
        bigText = screenConfig.fontScale >= 1.20f;
        english = !"zh".equals(screenConfig.getLocales().get(0).getLanguage());
        radius = p.dp(30);
        inset = p.dp(10);
        setOrientation(VERTICAL);

        actions = row();
        badge = row();
        badge.setPadding(p.dp(11), 0, p.dp(8), 0);
        badge.setOnClickListener(v -> host.startActivity(new Intent(host, DiagnosticsActivity.class)));
        orbit = new OrbitView(host);
        badge.addView(orbit, new LayoutParams(p.dp(19), p.dp(19)));
        status = label(host, p, host.getString(R.string.checking), p.type(3.16f), p.label);
        status.setPadding(p.dp(6), 0, 0, 0);
        status.setTypeface(p.fontSemibold);
        status.setCompoundDrawablePadding(p.dp(4));
        status.setMinWidth(p.dp(58));
        badge.addView(status, new LayoutParams(-2, -1));
        actions.addView(badge, new LayoutParams(-2, p.dp(35)));
        FrostFrame.surface(badge, p.dp(18));
        status(status.getText().toString(), false);

        stage = new LinearLayout(host);
        stage.setOrientation(VERTICAL);
        addView(stage, new LayoutParams(-1, 0));
        LinearLayout tools = row();
        scope = pill("", false, v -> chooseScope());
        scope.setTypeface(p.fontSemibold);
        scope.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        tools.addView(scope, new LayoutParams(-2, p.dp(34)));
        tools.addView(new View(host), new LayoutParams(0, 1, 1));
        aspectButton = pill(ASPECTS[0], false, v -> chooseAspect());
        aspectButton.setCompoundDrawables(null, null, icon(host, p, R.drawable.ic_cp_down, 13, p.label), null);
        tools.addView(aspectButton, new LayoutParams(-2, p.dp(34)));
        LayoutParams expandLp = new LayoutParams(p.dp(34), p.dp(34));
        expandLp.leftMargin = p.dp(8);
        expand = tool(R.drawable.ic_cp_expand, host.getString(R.string.full_editor), v -> setExpanded(!large));
        expand.setBackground(glassPill());
        tools.addView(expand, expandLp);
        stage.addView(tools, new LayoutParams(-1, p.dp(44)));
        FrameLayout screen = new FrameLayout(host);
        preview = new PipCanvas(this);
        screen.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        replay = pill(host.getString(R.string.editor_replay), true, v -> {
            preview.resetPreview();
            showReplay(false);
        });
        replay.setVisibility(GONE);
        screen.addView(replay, new FrameLayout.LayoutParams(-2, p.dp(40), Gravity.CENTER));
        stage.addView(screen, new LayoutParams(-1, 0, 1));

        LinearLayout foot = row();
        undo = toolLabel(R.drawable.ic_cp_undo, R.string.undo, R.string.undo, v -> undo());
        reset = toolLabel(R.drawable.ic_cp_restore, R.string.editor_reset, R.string.reset_object, v -> resetSelection());
        foot.addView(undo, new LayoutParams(-2, -1));
        foot.addView(reset, new LayoutParams(-2, -1));
        hint = label(host, p, "", 12, p.secondaryLabel);
        hint.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        hint.setPadding(p.dp(6), 0, p.dp(4), 0);
        hint.setOnClickListener(v -> Toast.makeText(host, hint.getText(), Toast.LENGTH_SHORT).show());
        foot.addView(hint, new LayoutParams(0, -1, 1));
        trial = pill(host.getString(R.string.try_layout), true, v -> setTrial(!trying));
        foot.addView(trial, new LayoutParams(-2, p.dp(34)));
        cancel = label(host, p, "", 13, p.secondaryLabel);
        cancel.setCompoundDrawables(icon(host, p, R.drawable.ic_cp_x, 18, p.secondaryLabel), null, null, null);
        cancel.setPadding(p.dp(12), 0, 0, 0);
        cancel.setContentDescription(host.getString(R.string.editor_discard));
        cancel.setOnClickListener(v -> leave(() -> {}));
        foot.addView(cancel, new LayoutParams(p.dp(42), -1));
        save = pill("", true, v -> {
            if (pkg == null) new EditorTargets(host, this, original).choose(this::commit);
            else commit();
        });
        save.setMaxWidth(p.unit(37));
        foot.addView(save, new LayoutParams(-2, p.dp(34)));
        stage.addView(foot, new LayoutParams(-1, p.dp(44)));

        panel = new LinearLayout(host);
        panel.setOrientation(VERTICAL);
        panel.setBackground(StudioChrome.glass(p, radius, false));
        panel.setClipToOutline(true);
        // Clip the bottom inset too. The collapsed card consists of the handle and this inset only.
        panel.setPadding(0, 0, 0, p.dp(6));
        FrostFrame.surface(panel, radius);
        addView(panel, new LayoutParams(-1, 0, 1));
        grip = new PanelHandle(host, new PanelDrag());
        View notch = new View(host);
        notch.setBackground(UiDrawables.roundRect(p.dark ? 0xff395570 : 0xffcbd9e8, p.dp(3), 0, 0));
        grip.addView(notch, new FrameLayout.LayoutParams(p.dp(38), p.dp(5), Gravity.CENTER));
        handle = label(host, p, "", 13, p.secondaryLabel);
        handle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        handle.setPadding(p.dp(16), 0, p.dp(16), 0);
        handle.setTypeface(p.fontSemibold);
        grip.addView(handle, new FrameLayout.LayoutParams(-1, -1));
        range = label(host, p, "", 13, p.systemBlue);
        range.setTypeface(p.fontSemibold);
        range.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        range.setPadding(p.dp(16), 0, 0, 0);
        range.setOnClickListener(v -> toggleRange());
        position = label(host, p, "", 12, p.secondaryLabel);
        position.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.dp(bigText ? 14 : 12));
        position.setPadding(0, 0, p.dp(42), 0);
        grip.addView(position, new FrameLayout.LayoutParams(-2, -1, Gravity.END));
        grip.addView(range, new FrameLayout.LayoutParams(-2, -1, Gravity.START));
        grip.setOnClickListener(v -> level(level == 0 ? 1 : level == 1 && !wide ? 2 : 0));
        panel.addView(grip, new LayoutParams(-1, p.dp(44)));
        strip = new HorizontalScrollView(host);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(true);
        options = row();
        options.setBaselineAligned(false);
        strip.addView(options, new HorizontalScrollView.LayoutParams(-2, -1));
        LayoutParams stripLp = new LayoutParams(-1, p.dp(58));
        stripLp.leftMargin = stripLp.rightMargin = inset;
        panel.addView(strip, stripLp);
        separator = new View(host);
        separator.setBackgroundColor(p.separator);
        LayoutParams border = new LayoutParams(-1, p.hairlinePx());
        border.topMargin = inset;
        border.leftMargin = border.rightMargin = p.dp(16);
        panel.addView(separator, border);
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            IconLabel tab = tabs[i] = new IconLabel(host, p, objectNames[i], false);
            tab.setOnClickListener(v -> select(index));
            tab.setContentDescription(host.getString(R.string.parameters, objectNames[i]));
        }
        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        rows = new LinearLayout(host);
        rows.setOrientation(VERTICAL);
        android.graphics.drawable.GradientDrawable rule = UiDrawables.roundRect(p.separator, 0, 0, 0);
        rule.setSize(-1, p.hairlinePx());
        rows.setDividerDrawable(rule);
        rows.setShowDividers(SHOW_DIVIDER_MIDDLE);
        rows.setDividerPadding(p.dp(16));
        rows.setPadding(p.dp(16), 0, p.dp(16), 0);
        for (int i = 0; i < params.length; i++) {
            params[i] = new Parameter();
            rows.addView(params[i].line, new LayoutParams(-1, p.dp(44)));
        }
        more = label(host, p, "", 13, p.systemBlue);
        more.setOnClickListener(v -> toggleRange());
        rows.addView(more, new LayoutParams(-1, p.dp(44)));
        scroll.addView(rows);
        panel.addView(scroll, new LayoutParams(-1, 0, 1));
        open(null, host.getString(R.string.global));
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setBaselineAligned(false);
        return line;
    }

    private android.graphics.drawable.Drawable glassPill() {
        return UiDrawables.roundRect(p.dark ? 0x70182d43 : 0x6cffffff,
                p.dp(18), p.dark ? 0x30ffffff : 0xc0ffffff, p.hairlinePx());
    }

    private TextView pill(String text, boolean blue, OnClickListener listener) {
        TextView v = label(host, p, text, 13, blue ? Color.WHITE : p.label);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.min(v.getTextSize(), p.dp(15)));
        if (blue) FacetDrawable.apply(v, p, 18);
        else v.setBackground(glassPill());
        v.setOnClickListener(button -> {
            if (blue) FacetDrawable.pulse(button);
            listener.onClick(button);
        });
        v.setPadding(p.dp(11), 0, p.dp(11), 0);
        v.setCompoundDrawablePadding(p.dp(4));
        return v;
    }

    private TextView toolLabel(int symbol, int name, int description, OnClickListener action) {
        TextView v = label(host, p, host.getString(name), 13, p.secondaryLabel);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.min(v.getTextSize(), p.dp(15)));
        v.setCompoundDrawables(icon(host, p, symbol, 17, p.secondaryLabel), null, null, null);
        v.setCompoundDrawablePadding(p.dp(4));
        v.setPadding(0, 0, p.dp(13), 0);
        v.setContentDescription(host.getString(description));
        v.setOnClickListener(action);
        return v;
    }

    private ImageView tool(int resource, String description, OnClickListener action) {
        ImageView button = new ImageView(host);
        button.setImageDrawable(icon(host, p, resource, 19, p.secondaryLabel));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(description);
        button.setOnClickListener(action);
        return button;
    }

    void arrange(boolean horizontal, boolean expanded, int height, Insets safe) {
        if (!insets.equals(safe)) {
            insets = safe;
            preview.sync();
        }
        wide = horizontal;
        stageHeight = height;
        setOrientation(wide ? HORIZONTAL : VERTICAL);
        int side = wide ? p.dp(12) : p.unit(4.4f);
        setPadding(side, expanded ? p.dp(8) : 0, side, 0);
    }

    @Override protected void onMeasure(int ws, int hs) {
        int available = Math.max(0, MeasureSpec.getSize(hs) - getPaddingTop() - getPaddingBottom());
        int breadth = MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight();
        int gap = p.dp(10);
        LayoutParams top = (LayoutParams) stage.getLayoutParams();
        LayoutParams bottom = (LayoutParams) panel.getLayoutParams();
        bottom.topMargin = wide ? 0 : gap;
        bottom.leftMargin = wide ? gap : 0;
        bottom.width = wide ? 0 : -1;
        bottom.height = wide ? -1 : 0;
        top.weight = wide && !large ? 1.15f : 0;
        top.width = wide && !large ? 0 : -1;
        int normal = Math.max(p.dp(146), Math.min(stageHeight, available - p.dp(bigText ? 222 : 208)));
        int tall = Math.max(p.dp(146), Math.min(normal, available - p.dp(374)));
        int gripHeight = grip.getLayoutParams().height;
        int compact = Math.max(0, available - gap - gripHeight - panel.getPaddingBottom());
        stops[0] = compact;
        stops[1] = Math.min(compact, normal);
        stops[2] = Math.min(compact, tall);
        int target = Float.isNaN(shownHeight) ? stops[level] : Math.round(shownHeight);
        top.height = large || wide ? -1 : Math.max(0, Math.min(compact + panel.getPaddingBottom(), target));
        int stageWidth = wide && !large ? Math.round((breadth - gap) * 1.15f / 2.15f) : breadth;
        int panelWidth = wide ? breadth - stageWidth - gap : breadth;
        int maxScopeWidth = Math.max(p.dp(60), stageWidth - p.dp(126));
        if (scope.getMaxWidth() != maxScopeWidth) scope.setMaxWidth(maxScopeWidth);
        // Dragging and snapping change the viewport, never the density of the controls inside it.
        int normalHeight = wide ? available : available - stops[1] - gap;
        boolean shortPanel = normalHeight < p.dp(218);
        int stripHeight = p.dp(shortPanel ? 50 : 58);
        int borderGap = p.dp(shortPanel ? 6 : 10);
        ((LayoutParams) separator.getLayoutParams()).topMargin = borderGap;
        strip.getLayoutParams().height = stripHeight;
        int state = !wide && top.height >= compact ? GONE : VISIBLE;
        strip.setVisibility(state);
        separator.setVisibility(state);
        scroll.setVisibility(state);
        if (ios()) {
            int minTab = p.dp(english ? 55 : 44);
            if (getResources().getConfiguration().fontScale > 1.12f) minTab = p.dp(english ? 67 : 59);
            int room = Math.max(0, panelWidth - inset * 2);
            int count = Math.max(1, Math.min(tabs.length, room / minTab));
            position.setVisibility(count == tabs.length || compactTitle ? INVISIBLE : VISIBLE);
            for (int i = 0; i < tabs.length; i++)
                tabs[i].getLayoutParams().width = room / count + (i % count < room % count ? 1 : 0);
        }
        int room = normalHeight - stripHeight - gripHeight - borderGap - p.hairlinePx();
        int minHeight = p.dp(bigText ? 90 : 44);
        int count = Math.max(1, Math.min(5, (room - p.dp(7)) / (minHeight + p.hairlinePx())));
        int h = Math.max(minHeight, Math.min(p.dp(bigText ? 106 : 56), (room - p.dp(8)) / count - p.hairlinePx()));
        for (Parameter param : params) param.line.getLayoutParams().height = h;
        scroll.setPadding(0, 0, 0, Math.max(0, room - count * (h + p.hairlinePx()) - panel.getPaddingBottom()));
        super.onMeasure(ws, hs);
    }

    private boolean nearCompact() {
        return !wide && (Float.isNaN(shownHeight) ? level == 0 : shownHeight > (stops[0] + stops[1]) * .5f);
    }

    private void updateGrip() {
        compactTitle = nearCompact();
        boolean canToggle = object == 0 && pkg == null && !compactTitle;
        range.setVisibility(canToggle ? VISIBLE : GONE);
        if (ios()) position.setText((object + 1) + " / " + tabs.length);
        else position.setVisibility(INVISIBLE);
        handle.setText(compactTitle ? objectNames[object] : canToggle ? "" : host.getString(R.string.editor_layout));
        boolean collapse = !compactTitle && (level == 2 || wide);
        int arrow = collapse ? R.drawable.ic_cp_down : R.drawable.ic_cp_editor_up;
        handle.setCompoundDrawables(null, null, icon(host, p, arrow, 15, p.secondaryLabel), null);
        grip.setContentDescription(host.getString(collapse ? R.string.editor_collapse : R.string.editor_expand));
    }

    private final class PanelDrag implements PanelHandle.Drag {
        public void start() {
            stopSpring();
            pullStart = wide ? panel.getTranslationY() : stage.getHeight();
            if (!wide) {
                shownHeight = pullStart;
                updateGrip();
            }
        }

        public void move(float dy) {
            float value = pullStart + dy;
            if (wide) {
                panel.setTranslationY(value < 0 ? PanelHandle.resist(value, p.dp(14)) : value);
                return;
            }
            if (value < stops[2]) value = stops[2] + PanelHandle.resist(value - stops[2], p.dp(18));
            if (value > stops[0]) value = stops[0] + PanelHandle.resist(value - stops[0], p.dp(6));
            showHeight(value);
        }

        public void release(float velocity, boolean cancelled) {
            if (wide) {
                float y = panel.getTranslationY();
                if (!cancelled && y + .1f * velocity > p.dp(56)) {
                    panel.setTranslationY(0);
                    level(0);
                } else settling = PanelHandle.spring(y, 0, velocity, panel::setTranslationY, null);
                return;
            }
            int next = level;
            if (!cancelled) {
                float projected = shownHeight + .1f * velocity;
                for (int i = 0; i < stops.length; i++)
                    if (Math.abs(projected - stops[i]) < Math.abs(projected - stops[next])) next = i;
            }
            if (trying && next != 0) leaveTrial();
            snapTo(next, velocity);
        }
    }

    private void showHeight(float value) {
        shownHeight = value;
        if (compactTitle != nearCompact()) updateGrip();
        requestLayout();
    }

    private void stopSpring() {
        if (settling != null) settling.cancel();
        settling = null;
    }

    @Override protected void onDetachedFromWindow() {
        stopSpring();
        shownHeight = Float.NaN;
        panel.setTranslationY(0);
        updateGrip();
        super.onDetachedFromWindow();
    }

    private void level(int next) {
        if (trying) leaveTrial();
        if (wide) {
            if (next == 0) setExpanded(true);
            next = 1;
        }
        snapTo(next, 0);
    }

    private void snapTo(int next, float velocity) {
        stopSpring();
        level = next;
        if (!isLaidOut() || wide || large) {
            finishSnap();
            return;
        }
        if (Float.isNaN(shownHeight)) shownHeight = stage.getHeight();
        updateGrip();
        settling = PanelHandle.spring(shownHeight, stops[level], velocity, this::showHeight, this::finishSnap);
    }

    private void finishSnap() {
        shownHeight = Float.NaN;
        updateGrip();
        requestLayout();
    }

    private void fitLabel(TextView view, int maxWidth) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.dp(bigText ? 15 : 13));
        float width = view.getPaint().measureText(view.getText().toString());
        if (width > maxWidth)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, view.getTextSize() * maxWidth / width);
    }

    void status(String text, boolean good) {
        status.setText(text);
        // A wrap-content badge must be measured with its final font. Auto-size
        // can otherwise retain the previous short label's width until relayout.
        fitLabel(status, p.unit(32));
        int color = good ? p.label : p.dark ? 0xffffdb9a : 0xff804200;
        status.setTextColor(color);
        orbit.setColor(color);
        orbit.setActive(good);
        badge.setBackground(good ? glassPill() : UiDrawables.roundRect(p.dark ? 0xe74a321a : 0xfafff0d6, p.dp(18), 0, 0));
        status.setCompoundDrawables(null, null, icon(host, p, R.drawable.ic_cp_right, 12, color), null);
    }


    boolean ios() { return config.menuStyle == PipConstants.MENU_STYLE_IOS; }
    float aspect() { return RATIOS[ratio]; }
    boolean dirty() { return !draft.equals(original); }

    void open(String packageName, String label) {
        pkg = packageName;
        name = pkg == null ? host.getString(R.string.global) : label;
        config = prefs.getConfigForPackage(pkg);
        scope.setText(host.getString(R.string.editor_scope_fmt, name, ios() ? "iOS" : host.getString(R.string.editor_system)));
        scope.setCompoundDrawables(icon(host, p, pkg == null ? R.drawable.ic_cp_editor_globe : R.drawable.ic_cp_apps,
                16, p.label), null, icon(host, p, R.drawable.ic_cp_down, 13, p.label), null);
        toolbarReady = false;
        stepKey = -1;
        original = draft = pkg == null || config.hasLayoutOverride
                ? config.layout : prefs.getSavedConfig(pkg).layout;
        history.clear();
        gesture = null;
        trying = false;
        int mode = prefs.raw().getInt(PipConstants.KEY_MENU_APPEARANCE, host.appearance());
        preview.configure(PipConstants.nightMask(mode, host.getApplicationContext().getResources()
                .getConfiguration().uiMode) == Configuration.UI_MODE_NIGHT_NO);
        options.removeAllViews();
        if (ios()) {
            for (IconLabel tab : tabs) options.addView(tab, new LayoutParams(p.dp(44), -1));
        } else {
            TextView summary = label(host, p, host.getString(R.string.system_layout), 15, p.label);
            summary.setGravity(Gravity.CENTER_VERTICAL);
            summary.setPadding(p.dp(6), 0, 0, 0);
            options.addView(summary, new LayoutParams(0, -1, 1));
            TextView switcher = pill(host.getString(R.string.use_ios), true, v -> chooseStyle());
            options.addView(switcher, new LayoutParams(-2, p.dp(34)));
        }
        bindObject(ios() ? object : 0, false);
        focused = false;
        showReplay(false);
    }

    void reload() {
        if (!dirty()) open(pkg, name);
    }

    void saveState(Bundle out) {
        out.putString("studio.pkg", pkg);
        if (pkg != null) out.putString("studio.name", name);
        out.putIntArray("studio.saved", original.snapshot());
        out.putIntArray("studio.draft", draft.snapshot());
        out.putInt("studio.object", object);
        out.putInt("studio.ratio", ratio);
        out.putBoolean("studio.large", large);
        out.putBoolean("studio.limits", limits);
        out.putBoolean("studio.focus", focused);
        out.putInt("studio.level", level);
        int n = 0;
        for (Edit edit : history) {
            out.putIntArray("studio.undo" + n, edit.before.snapshot());
            out.putInt("studio.target" + n++, edit.range ? -1 : edit.index);
        }
        out.putInt("studio.steps", n);
    }

    void restore(Bundle state) {
        ratio = state.getInt("studio.ratio");
        aspectButton.setText(ASPECTS[ratio]);
        open(state.getString("studio.pkg"), state.getString("studio.name"));
        PipLayout saved = PipLayout.restore(state.getIntArray("studio.saved"));
        PipLayout pending = PipLayout.restore(state.getIntArray("studio.draft"));
        if (pending != null && original.equals(saved)) {
            draft = pending;
            for (int i = 0; i < state.getInt("studio.steps"); i++) {
                int target = state.getInt("studio.target" + i);
                history.addLast(new Edit(PipLayout.restore(state.getIntArray("studio.undo" + i)),
                        Math.max(0, target), target < 0));
            }
        }
        select(ios() ? state.getInt("studio.object") : 0);
        if (state.getBoolean("studio.limits")) showRange();
        focused = state.getBoolean("studio.focus");
        level(state.getInt("studio.level", 1));
        if (state.getBoolean("studio.large")) setExpanded(true);
    }

    private void chooseScope() {
        StudioSheet sheet = new StudioSheet(host, p, host.getString(R.string.object_picker));
        sheet.option(host.getString(R.string.global), R.drawable.ic_cp_window, null, pkg == null,
                () -> { if (pkg != null) leave(() -> open(null, host.getString(R.string.global))); });
        for (String id : prefs.getOverriddenPackages()) {
            String label = host.appName(id);
            sheet.option(label, R.drawable.ic_cp_apps, id, id.equals(pkg),
                    () -> { if (!id.equals(pkg)) leave(() -> open(id, label)); });
        }
        sheet.option(host.getString(R.string.choose_app), R.drawable.ic_cp_plus, null, false, () -> host.switchPage(1));
        if (pkg == null) {
            sheet.secondary(host.getString(R.string.range_prefix) + draft.get(MIN) + "% – " + draft.get(MAX) + "%", this::showRange);
        } else if (config.hasAppOverride) {
            sheet.danger(host.getString(R.string.reset_app), () -> host.restoreApp(pkg, name, () -> open(pkg, name)));
        } else {
            sheet.primary(host.getString(R.string.save_profile), this::commit);
        }
        sheet.secondary(ios() ? host.getString(R.string.switch_default) : host.getString(R.string.switch_ios), this::chooseStyle).show();
    }

    private void chooseStyle() {
        boolean toIos = !ios();
        new StudioSheet(host, p, toIos ? host.getString(R.string.switch_ios_confirm) : host.getString(R.string.switch_default_confirm))
                .note(host.getString(R.string.menu_applies) + (toIos ? host.getString(R.string.menu_editable)
                        : host.getString(R.string.menu_managed)))
                .primary(host.getString(R.string.switch_action), () -> leave(() -> {
                    if (!host.reportSave(prefs.putInt(PipConstants.KEY_MENU_STYLE,
                            toIos ? PipConstants.MENU_STYLE_IOS : PipConstants.MENU_STYLE_CLASSIC))) return;
                    open(pkg, name);
                    host.layoutChanged();
                })).secondary(host.getString(R.string.cancel), () -> {}).show();
    }

    private void chooseAspect() {
        StudioSheet sheet = new StudioSheet(host, p, host.getString(R.string.aspect));
        for (int i = 0; i < ASPECTS.length; i++) {
            int index = i;
            sheet.option(ASPECTS[i], 0, null, index == ratio, () -> {
                ratio = index;
                aspectButton.setText(ASPECTS[index]);
                sync();
            });
        }
        sheet.note(host.getString(R.string.aspect_note)).show();
    }

    void setExpanded(boolean expandStage) {
        large = expandStage;
        host.studio.expand(large);
        panel.setVisibility(large ? GONE : VISIBLE);
        expand.setImageDrawable(icon(host, p, large ? R.drawable.ic_cp_collapse : R.drawable.ic_cp_expand, 19, p.label));
        expand.setContentDescription(large ? host.getString(R.string.back_to_settings) : host.getString(R.string.full_editor));
        requestLayout();
    }

    boolean back() {
        if (trying) setTrial(false);
        else if (large) setExpanded(false);
        else if (limits) select(0);
        else return false;
        return true;
    }

    private void leaveTrial() {
        trying = focused = false;
        preview.resetPreview();
        showReplay(false);
        sync();
    }

    void setTrial(boolean active) {
        active &= ios();
        if (trying == active) return;
        if (!active) {
            leaveTrial();
            if (!wide && !large) level(1);
            return;
        }
        trying = true;
        focused = false;
        preview.resetPreview();
        showReplay(false);
        if (!wide && !large) {
            stopSpring();
            level = 0;
            finishSnap();
        }
        sync();
    }

    void showReplay(boolean hidden) {
        preview.setVisibility(hidden ? INVISIBLE : VISIBLE);
        replay.setVisibility(hidden ? VISIBLE : GONE);
    }

    private void toggleRange() { if (limits) select(0); else showRange(); }

    private int[] fields() {
        if (limits) return new int[]{MIN, SIZE, MAX};
        if (object == 0) return new int[]{SIZE, RADIUS, PipLayout.X, PipLayout.Y};
        int key = scale(object);
        if (object == TRACK) return new int[]{key, THICKNESS, key + 1, key + 2};
        return new int[]{key, key + 1, key + 2};
    }

    void showRange() {
        if (pkg != null) return;
        if (large) setExpanded(false);
        if (trying) setTrial(false);
        if (level == 0) level(1);
        bindObject(0, true);
    }

    void select(int index) {
        if (trying || !ios() && index != 0) return;
        focused = true;
        if (level == 0 && !large) level(1);
        bindObject(index, false);
        if (ios()) FacetDrawable.pulse(tabs[index]);
    }

    private void bindObject(int index, boolean range) {
        if ((trying || !ios()) && index != 0) return;
        limits = range;
        object = index;
        updateGrip();
        scroll.scrollTo(0, 0);
        if (ios()) {
            for (int i = 0; i < tabs.length; i++) {
                IconLabel tab = tabs[i];
                if (tab.getTag() == null || tab.isSelected() != (object == i)) {
                    tab.display(PipCanvas.SYMBOLS[i], object == i);
                    tab.setTag(Boolean.TRUE);
                }
            }
            strip.post(this::revealTab);
        }
        int[] fields = fields();
        for (int i = 0; i < params.length; i++) {
            params[i].line.setVisibility(i < fields.length ? VISIBLE : GONE);
            if (i < fields.length) params[i].bind(fields[i]);
        }
        sync();
    }

    private void revealTab() {
        IconLabel tab = tabs[object];
        if (!ios() || tab.getWidth() == 0) return;
        int x = strip.getScrollX();
        if (tab.getLeft() < x) strip.smoothScrollTo(tab.getLeft(), 0);
        else if (tab.getRight() > x + strip.getWidth()) strip.smoothScrollTo(tab.getRight() - strip.getWidth(), 0);
    }

    String fieldLabel(int key) {
        return key < scale(CLOSE) ? title(key) : objectNames[Math.min(TRACK, 1 + (key - scale(CLOSE)) / 3)]
                + " · " + title(key);
    }

    private String title(int key) {
        switch (key) {
            case MIN: return host.getString(R.string.min_ratio);
            case SIZE: return host.getString(R.string.default_ratio);
            case MAX: return host.getString(R.string.max_ratio);
            case RADIUS: return host.getString(R.string.radius);
            case PipLayout.X: return host.getString(R.string.position_x);
            case PipLayout.Y: return host.getString(R.string.position_y);
            case THICKNESS: return host.getString(R.string.track_width);
            default: return key % 3 == 1 ? host.getString(R.string.offset_x) : key % 3 == 2 ? host.getString(R.string.offset_y)
                    : key == scale(TRACK) ? host.getString(R.string.track_length) : host.getString(R.string.button_size);
        }
    }

    private void toolbar(boolean dirty) {
        if (toolbarReady && wasTrying == trying && wasDirty == dirty) return;
        toolbarReady = true;
        wasDirty = dirty;
        wasTrying = trying;
        save.setVisibility(dirty && !trying ? VISIBLE : GONE);
        cancel.setVisibility(dirty && !trying ? VISIBLE : GONE);
        undo.setVisibility(dirty && !trying ? VISIBLE : GONE);
        undo.setText(bigText || p.unit(100) < p.dp(350) ? "" : host.getString(R.string.undo));
        undo.setMinimumWidth(p.dp(44));
        reset.setVisibility(!dirty && !trying ? VISIBLE : GONE);
        save.setText(pkg == null ? R.string.editor_save_to : R.string.editor_save_app);
        save.setCompoundDrawables(null, null, pkg == null ? icon(host, p, R.drawable.ic_cp_down, 13, Color.WHITE) : null, null);
        trial.setVisibility(ios() ? VISIBLE : GONE);
        trial.setText(trying ? R.string.exit_try : R.string.try_layout);
        boolean soft = dirty && !trying;
        if (soft) trial.setBackground(glassPill());
        else FacetDrawable.apply(trial, p, 18);
        trial.setTextColor(soft ? p.systemBlue : Color.WHITE);
        trial.setCompoundDrawables(icon(host, p, trying ? R.drawable.ic_cp_x : R.drawable.ic_cp_play,
                13, soft ? p.systemBlue : Color.WHITE), null, null, null);
    }

    private void sync() {
        preview.sync();
        boolean dirty = dirty();
        toolbar(dirty);
        undo.setEnabled(!history.isEmpty() || gesture != null && dirty);
        undo.setAlpha(undo.isEnabled() ? 1 : .35f);
        reset.setEnabled(!preview.hidden(object));
        reset.setAlpha(reset.isEnabled() ? 1 : .35f);
        for (int i = 0; i < tabs.length; i++)
            tabs[i].setAlpha(preview.hidden(i) ? .45f : 1f);
        for (Parameter param : params) if (param.line.getVisibility() == VISIBLE) param.update();
        more.setVisibility(object == 0 ? VISIBLE : GONE);
        if (object == 0) {
            String bounds = draft.get(MIN) + "–" + draft.get(MAX) + "%";
            String action = limits ? host.getString(R.string.back_to_window)
                    : host.getString(R.string.range_label) + bounds;
            if (!action.contentEquals(range.getText())) {
                range.setText(action);
                fitLabel(range, p.unit(34));
                more.setText(limits ? host.getString(R.string.back_to_window)
                        : host.getString(R.string.editor_size_range) + "  " + bounds);
            }
            more.setEnabled(pkg == null);
        }
        if (trying) hint.setText(R.string.try_hint);
        else if (!config.globalEnabled) hint.setText(R.string.off_hint);
        else if (!ios()) hint.setText(R.string.system_hint);
        else if (preview.hidden(object)) hint.setText(R.string.hidden_hint);
        else if (preview.adapted(object)) hint.setText(R.string.no_space);
        else hint.setText("");
    }

    void beginEdit() { gesture = draft; }

    void endEdit(boolean discard) {
        if (gesture == null) return;
        if (discard) draft = gesture;
        else push(gesture);
        gesture = null;
        sync();
    }

    private static final class Edit {
        final PipLayout before;
        final int index;
        final boolean range;
        Edit(PipLayout before, int index, boolean range) {
            this.before = before;
            this.index = index;
            this.range = range;
        }
    }

    private void undo() {
        if (history.isEmpty()) return;
        Edit edit = history.removeLast();
        draft = edit.before;
        stepKey = -1;
        bindObject(edit.index, edit.range);
    }

    private void push(PipLayout before) {
        if (before.equals(draft)) return;
        stepKey = -1;
        if (history.size() == 40) history.removeFirst();
        history.addLast(new Edit(before, object, limits));
    }

    static int editorValue(PipLayout layout, int key) {
        int value = layout.get(key);
        return anchor(key) && value == SYSTEM ? 50 : value;
    }

    private int minimum(int key) {
        int min = key == SIZE && pkg != null ? draft.get(MIN) : low(key);
        if (key <= MAX && !config.allowTinyPip) {
            return Math.min(draft.get(key), Math.max(min, preview.readableFloor()));
        }
        return min;
    }

    private int maximum(int key) { return key == SIZE && pkg != null ? draft.get(MAX) : high(key); }

    void change(int key, int value) {
        int next = Math.min(maximum(key), Math.max(minimum(key), value));
        accept(draft.with(key, next, pkg != null));
    }

    private boolean fits(PipLayout next) {
        if (object == 0) return true;
        ControlLayout candidate = preview.geometry(next);
        for (int i = CLOSE; i <= TRACK; i++)
            if (candidate.adapted(i) && (i == object || !preview.adapted(i))) return false;
        return true;
    }

    // Stop at the nearest free edge. The knobs, step buttons and number dialog share these limits.
    private int boundary(int key, int end) {
        int start = draft.get(key);
        if (start == end || fits(draft.with(key, end, pkg != null))) return end;
        while (Math.abs(end - start) > 1) {
            int middle = (start + end) / 2;
            if (fits(draft.with(key, middle, pkg != null))) start = middle;
            else end = middle;
        }
        return start;
    }

    boolean accept(PipLayout next) {
        if (trying || (!ios() && object != 0)) return false;
        if (next.equals(draft)) return true;
        if (!fits(next)) {
            hint.setText(host.getString(R.string.edge_hint));
            return false;
        }
        PipLayout before = draft;
        draft = next;
        if (gesture == null) push(before);
        sync();
        return true;
    }

    private int resetValue(int key) {
        int value = pkg == null ? initial(key) : prefs.getGlobalConfig().layout.get(key);
        return key <= MAX ? Math.max(minimum(key), Math.min(maximum(key), value)) : value;
    }

    private void resetSelection() {
        new StudioSheet(host, p, host.getString(R.string.editor_reset_confirm,
                limits ? host.getString(R.string.editor_size_range) : objectNames[object]))
                .primary(host.getString(R.string.editor_reset_action), this::resetObject)
                .secondary(host.getString(R.string.cancel), () -> {}).show();
    }

    private void resetObject() {
        PipLayout next = draft;
        for (int key : fields()) next = next.with(key, resetValue(key), pkg != null);
        accept(next);
    }

    private void revert() {
        draft = original;
        history.clear();
        setTrial(false);
        sync();
    }

    private boolean commit() {
        PrefsStore.ImportResult result = prefs.saveLayout(pkg, original, draft);
        if (!host.reportSave(result)) return false;
        open(pkg, name);
        host.layoutChanged();
        if (result == PrefsStore.ImportResult.SAVED)
            Toast.makeText(host, pkg == null ? host.getString(R.string.global_saved) : host.getString(R.string.profile_saved), Toast.LENGTH_SHORT).show();
        return true;
    }

    void leave(Runnable proceed) {
        if (!dirty()) {
            proceed.run();
            return;
        }
        new StudioSheet(host, p, host.getString(R.string.save_changes))
                .note(name + host.getString(R.string.unsaved_note))
                .primary(host.getString(R.string.save_continue), () -> { if (commit()) proceed.run(); })
                .danger(host.getString(R.string.discard), () -> { revert(); proceed.run(); })
                .secondary(host.getString(R.string.keep_editing), () -> {}).show();
    }

    private final class Parameter {
        final LinearLayout line = row();
        final TextView caption = label(host, p, "", 13, p.label);
        final TextView value = label(host, p, "", 14, p.systemBlue);
        final SeekBar slider = new SeekBar(host);
        final ImageView minus, plus;
        int key, min, max;

        Parameter() {
            caption.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            caption.setTypeface(p.fontMedium);
            caption.setHorizontallyScrolling(false);
            caption.setAutoSizeTextTypeUniformWithConfiguration(p.dp(10), p.dp(bigText ? 20 : 15), 1, TypedValue.COMPLEX_UNIT_PX);
            value.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            value.setTypeface(p.fontSemibold);
            value.setFontFeatureSettings("tnum");
            value.setHorizontallyScrolling(false);
            value.setAutoSizeTextTypeUniformWithConfiguration(p.dp(10), p.dp(bigText ? 20 : 15), 1, TypedValue.COMPLEX_UNIT_PX);
            minus = tool(R.drawable.ic_cp_minus, null, v -> step(-1));
            plus = tool(R.drawable.ic_cp_plus, null, v -> step(1));
            minus.setColorFilter(p.secondaryLabel);
            plus.setColorFilter(p.secondaryLabel);
            SettingRows.styleSlider(slider, p, 18);
            LinearLayout controls = line;
            int button = p.dp(36);
            if (bigText) {
                line.setOrientation(VERTICAL);
                LinearLayout header = row();
                controls = row();
                line.addView(header, new LayoutParams(-1, 0, 1));
                line.addView(controls, new LayoutParams(-1, p.dp(44)));
                header.addView(caption, new LayoutParams(0, -1, 1));
                header.addView(value, new LayoutParams(p.dp(96), -1));
                button = p.dp(44);
            } else {
                line.addView(caption, new LayoutParams(p.unit(21), -1));
            }
            controls.addView(minus, new LayoutParams(button, -1));
            controls.addView(slider, new LayoutParams(0, -1, 1));
            controls.addView(plus, new LayoutParams(button, -1));
            if (!bigText) line.addView(value, new LayoutParams(p.unit(14), -1));
            value.setOnClickListener(v -> precise());
            caption.setOnClickListener(v -> {
                if (key == SIZE && pkg == null) {
                    if (limits) select(0); else showRange();
                } else precise();
            });
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar bar) { beginEdit(); }
                public void onStopTrackingTouch(SeekBar bar) { endEdit(false); }
                public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                    if (user) {
                        change(key, progress + low(key));
                        update();
                    }
                }
            });
        }

        void bind(int field) {
            key = field;
            caption.setText(title(key));
            caption.setCompoundDrawables(null, null, key == SIZE && pkg == null
                    ? icon(host, p, R.drawable.ic_cp_down, 11, p.secondaryLabel) : null, null);
            slider.setContentDescription(title(key));
            minus.setContentDescription(host.getString(R.string.decrease, title(key)));
            plus.setContentDescription(host.getString(R.string.increase, title(key)));
            min = minimum(key);
            max = maximum(key);
            slider.setMin(0);
            slider.setMax(high(key) - low(key));
        }

        int number() { return editorValue(draft, key); }
        String unit() { return key == RADIUS ? "dp" : "%"; }
        void step(int delta) {
            long now = SystemClock.uptimeMillis();
            boolean group = stepKey == key && now - stepTime < 1200 && !history.isEmpty();
            PipLayout before = draft;
            if (group) beginEdit();
            change(key, number() + delta);
            if (group) {
                gesture = null;
                if (history.getLast().before.equals(draft)) {
                    history.removeLast();
                    stepKey = -1;
                    sync();
                    return;
                }
                sync();
            }
            if (!draft.equals(before)) {
                stepKey = !dirty() && history.isEmpty() ? -1 : key;
                stepTime = now;
            }
        }

        void update() {
            int n = number();
            boolean enabled = !trying && !preview.hidden(object);
            if (gesture == null) {
                min = minimum(key);
                max = maximum(key);
                if (enabled && object != 0 && !preview.adapted(object)) {
                    min = boundary(key, min);
                    max = boundary(key, max);
                }
            }
            if (slider.getMin() > max - low(key)) slider.setMin(0);
            slider.setMax(max - low(key));
            slider.setMin(min - low(key));
            slider.setProgress(n - low(key));
            String text = anchor(key) && draft.get(key) == SYSTEM ? host.getString(R.string.system_value) : n + unit();
            if (!text.contentEquals(value.getText())) {
                value.setText(text);
                slider.setStateDescription(text);
            }
            value.setContentDescription(host.getString(R.string.enter_number, title(key), text));
            line.setAlpha(enabled ? 1f : .45f);
            minus.setEnabled(enabled && n > min);
            plus.setEnabled(enabled && n < max);
            minus.setAlpha(n > min ? 1f : .35f);
            plus.setAlpha(n < max ? 1f : .35f);
            slider.setEnabled(enabled && min < max);
            caption.setEnabled(enabled);
            value.setEnabled(enabled);
        }

        private void precise() {
            String detail = host.getString(R.string.allowed_range) + min + " – " + max + unit();
            if (key <= MAX && pkg == null) detail += host.getString(R.string.min_text) + draft.get(MIN) + host.getString(R.string.default_text) + draft.get(SIZE)
                    + host.getString(R.string.max_text) + draft.get(MAX) + host.getString(R.string.push_note);
            if (anchor(key)) detail += pkg == null ? host.getString(R.string.position_reset_system)
                    : host.getString(R.string.position_reset_global);
            if (offset(key)) detail += host.getString(R.string.relative_to) + (key % 3 == 1 ? host.getString(R.string.width) : host.getString(R.string.height)) + host.getString(R.string.avoid_overlap);
            final PipLayout before = draft;
            StudioSheet sheet = new StudioSheet(host, p, objectNames[object] + " · " + title(key));
            sheet.number(number(), min, max, detail,
                    n -> accept(before.with(key, n, pkg != null)),
                    () -> accept(before.with(key, resetValue(key), pkg != null)));
            sheet.observeNumber(n -> {
                PipLayout next = before.with(key, n, pkg != null);
                if (!fits(next)) return false;
                preview.sync(next);
                return true;
            });
            sheet.setOnDismissListener(dialog -> preview.sync());
        }
    }
}
