package com.local.colorpip.ui;

import android.graphics.Insets;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipLayout;
import com.local.colorpip.core.PipSizing;
import com.local.colorpip.core.PrefsStore;

import static com.local.colorpip.ui.StudioSheet.decimal;

/** Keep a local draft until Save. The display preview and Shell share PipSizing. */
final class WindowSheet {
    private final MainActivity host;
    private final ThemePalette p;
    private final StudioSheet sheet;
    private final PipConfig cfg;
    private final LinearLayout card;
    private final TextView result;
    private final int w, h, shortSide;
    private final Insets safe;
    private final WindowSketch preview;

    static String edgeLabel(PipConfig cfg) {
        return cfg.relativeEdge ? decimal(cfg.edgeValue, 2) + "%" : decimal(cfg.edgeValue, 1) + " dp";
    }

    static void landscapeOption(MainActivity host, ThemePalette p, StudioSheet parent, String pkg) {
        PipConfig cfg = host.prefsStore.getConfigForPackage(pkg);
        String summary = pkg != null && !cfg.usesOwnSize(true)
                ? host.getString(R.string.follows_global)
                : cfg.hasLandscapeSize()
                ? cfg.widthPct(0, true) + " · " + cfg.widthPct(1, true) + " · " + cfg.widthPct(2, true) + "%"
                : host.getString(R.string.landscape_follow);
        parent.option(host.getString(R.string.landscape_size), R.drawable.ic_cp_window, summary, false,
                () -> new WindowSheet(host, p, cfg, true).landscape(pkg));
    }

    static void edge(MainActivity host, ThemePalette p) {
        new WindowSheet(host, p, host.prefsStore.getGlobalConfig(), false).margin();
    }

    private WindowSheet(MainActivity activity, ThemePalette palette, PipConfig config, boolean horizontal) {
        host = activity;
        p = palette;
        cfg = config;
        sheet = new StudioSheet(host, p, host.getString(horizontal ? R.string.landscape_size : R.string.edge_margin));
        WindowMetrics display = host.getWindowManager().getMaximumWindowMetrics();
        Rect screen = display.getBounds();
        shortSide = Math.min(screen.width(), screen.height());
        boolean rotate = horizontal && screen.height() > screen.width();
        w = rotate ? screen.height() : screen.width();
        h = rotate ? screen.width() : screen.height();
        Insets cut = display.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        safe = rotate ? Insets.of(cut.top, cut.right, cut.bottom, cut.left) : cut;
        preview = new WindowSketch(host, p, cfg, w, h, horizontal);
        sheet.content().addView(preview, new LinearLayout.LayoutParams(-1, horizontal ? p.unit(40) : p.unit(34)));
        result = StudioChrome.label(host, p, "", p.type(3.5f), p.secondaryLabel);
        result.setPadding(p.dp(12), p.dp(6), p.dp(12), p.dp(10));
        result.setSingleLine(false);
        sheet.content().addView(result);
        card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiDrawables.roundRect(p.sheetCellBackground, p.unit(5), 0, 0));
        int pad = p.unit(3);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(p.unit(4), 0, p.unit(4), 0);
        sheet.content().addView(card, lp);
    }

    private void landscape(String pkg) {
        int[] ratios = new int[3];
        for (int i = 0; i < 3; i++) ratios[i] = cfg.widthPct(i, true);
        int[] names = {R.string.min_ratio, R.string.default_ratio, R.string.max_ratio};
        int[] defaults = {58, 68, 88};
        int[] separate = ratios.clone();
        boolean inheritGlobal = pkg != null && !cfg.hasLayoutOverride;
        PipConfig parent = inheritGlobal ? host.prefsStore.getGlobalConfig() : cfg;
        boolean custom = cfg.hasLandscapeSize() && (pkg == null || cfg.usesOwnSize(true));
        IosSegmentedControl mode = new IosSegmentedControl(host, p, new String[]{
                host.getString(inheritGlobal ? R.string.follows_global : R.string.landscape_follow),
                host.getString(R.string.landscape_separate)}, custom ? 1 : 0);
        card.addView(mode);
        Adjust[] rows = new Adjust[3];
        java.util.function.IntConsumer refresh = index -> {
            for (int i = 0; i < 3; i++) rows[i].show(ratios[i], i == index);
            int edge = cfg.edgePx(w, h, p.density);
            int sw = Math.max(1, w - safe.left - safe.right - 2 * edge);
            int sh = Math.max(1, h - safe.top - safe.bottom - 2 * edge);
            DisplayMetrics dm = host.getResources().getDisplayMetrics();
            int[] size = PipSizing.dimensions(w,h,sw,sh,PipSizing.REFERENCE_ASPECT,ratios[index] / 100f,
                    p.density, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, dm),cfg.allowTinyPip);
            preview.show(safe, edge, size, index == PipLayout.MAX);
            int permille = Math.round(1000f * size[0] * size[1] / sw / sh);
            String label = host.getString(R.string.landscape_result, size[0], size[1], decimal(permille, 1));
            int extra = size[0] - Math.round(shortSide * ratios[index] / 100f);
            if (Math.abs(extra) > 1) label += " · " + host.getString(extra > 0
                    ? R.string.landscape_minimum : R.string.landscape_capped);
            result.setText(label);
        };
        boolean[] follow = {!custom};
        for (int i = 0; i < rows.length; i++) {
            final int index = i;
            rows[i] = new Adjust(names[i], n -> {
                if (ratios[index] != n) {
                    PipSizing.moveRatio(ratios,index,n);
                    follow[0] = false;
                    mode.setSelectedIndex(1, true);
                }
                refresh.accept(index);
            });
            rows[i].range(PipSizing.MIN_PERCENT,100,1,0,"%",defaults[i]);
        }
        mode.setOnSegmentSelectedListener(selected -> {
            if (selected == 0) System.arraycopy(ratios, 0, separate, 0, 3);
            follow[0] = selected == 0;
            for (int i = 0; i < 3; i++) ratios[i] = follow[0] ? parent.widthPct(i, inheritGlobal) : separate[i];
            refresh.accept(PipLayout.SIZE);
        });
        refresh.accept(PipLayout.SIZE);
        sheet.note(host.getString(R.string.landscape_note));
        if (inheritGlobal)
            sheet.note(host.getString(R.string.landscape_app));
        sheet.submit(host.getString(R.string.save),true,() -> {
            if (follow[0] && !custom) return true;
            if (!host.reportSave(host.prefsStore.saveLandscape(pkg, follow[0] ? null : ratios))) return false;
            if (pkg != null) host.layoutChanged();
            return true;
        });
        sheet.show();
    }
    private void margin() {
        IosSegmentedControl unit = new IosSegmentedControl(host, p, new String[]{
                host.getString(R.string.edge_fixed),host.getString(R.string.edge_relative)}, cfg.relativeEdge ? 1 : 0);
        card.addView(unit);
        // Keep the amount in the last edited unit. Toggling the display twice must not introduce drift.
        class Amount {
            boolean relative = cfg.relativeEdge, editedUnit = cfg.relativeEdge;
            int edited = cfg.edgeValue;
            float px() { return PipSizing.edgeDistance(shortSide, p.density, editedUnit, edited); }
            int current() {
                if (relative == editedUnit) return edited;
                int n = Math.round(relative ? px() * 10000f / shortSide : px() * 10f / p.density);
                return n + Integer.signum(Math.round(px()) - PipSizing.edgePx(w,h,p.density,relative,n));
            }
        }
        Amount amount = new Amount();
        Adjust row = new Adjust(R.string.edge_margin, null);
        TextView limit = StudioChrome.label(host,p,host.getString(R.string.edge_constraint),p.type(3.2f),p.secondaryLabel);
        limit.setSingleLine(false);
        card.addView(limit);
        Runnable redraw = () -> {
            boolean relative = amount.relative;
            int n = amount.current(), usualMax = relative ? 800 : 240;
            float pixels = PipSizing.edgeDistance(shortSide, p.density, relative, n);
            int px = Math.round(pixels);
            // A converted value can be shown outside the editable range (e.g. 8% = 28.8 dp).
            row.range(0, usualMax, relative ? 10 : 1, relative ? 2 : 1,
                    relative ? "%" : " dp", PipConstants.DEFAULT_EDGE_MARGIN_DP * 10);
            row.show(n,true);
            limit.setVisibility(n > usualMax ? View.VISIBLE : View.GONE);
            preview.show(safe, px, null, false);
            result.setText(host.getString(R.string.edge_result, px,
                    decimal(relative ? Math.round(pixels * 10 / p.density) : n, 1),
                    decimal(relative ? n : Math.round(pixels * 10000f / shortSide), 2)));
        };
        unit.setOnSegmentSelectedListener(index -> { amount.relative = index == 1; redraw.run(); });
        row.edit = n -> { amount.editedUnit = amount.relative; amount.edited = n; redraw.run(); };
        row.reset = () -> {
            unit.setSelectedIndex(0, true);
            amount.relative = false;
            row.edit.accept(row.fallback);
        };
        redraw.run();
        sheet.note(host.getString(R.string.edge_note));
        TextView reset = sheet.actionButton(host.getString(R.string.reset_field), p.systemBlue, false);
        reset.setOnClickListener(v -> row.reset.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(p.unit(4.4f), p.dp(8), p.unit(4.4f), 0);
        sheet.content().addView(reset, lp);
        sheet.submit(host.getString(R.string.save),true,() -> {
            int value = amount.current();
            boolean relative = value > row.max ? amount.editedUnit : amount.relative;
            if (value > row.max) value = amount.edited;
            if (relative == cfg.relativeEdge && value == cfg.edgeValue) return true;
            return host.reportSave(host.prefsStore.saveEdge(relative,value));
        });
        sheet.show();
    }

    private final class Adjust {
        final TextView title, value, minus, plus;
        final SeekBar seek;
        int min, max, step, decimals, fallback, now;
        String suffix;
        java.util.function.IntConsumer edit;
        Runnable reset = () -> edit.accept(fallback);

        Adjust(int name, java.util.function.IntConsumer onChange) {
            edit = onChange;
            String label = host.getString(name);
            LinearLayout head = new LinearLayout(host);
            head.setGravity(Gravity.CENTER_VERTICAL);
            title = StudioChrome.label(host,p,label,p.type(3.7f),p.label);
            title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            title.setSingleLine(false);
            head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            value = StudioChrome.label(host,p,"",p.type(3.8f),p.systemBlue);
            value.setTypeface(p.fontSemibold);
            value.setMinWidth(p.dp(65));
            value.setMinHeight(p.dp(44));
            boolean inline = name != R.string.edge_margin
                    && host.getResources().getConfiguration().fontScale <= 1.15f
                    && shortSide / p.density >= 340;
            LinearLayout bar = new LinearLayout(host);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            if (inline) {
                head.addView(bar, new LinearLayout.LayoutParams(0, -2, 1.95f));
                head.setMinimumHeight(p.dp(60));
            }
            head.addView(value);
            card.addView(head);
            minus = adjustButton("−",R.string.edge_less,label);
            plus = adjustButton("+",R.string.edge_more,label);
            bar.addView(minus);
            seek = new SeekBar(host);
            seek.setContentDescription(label);
            SettingRows.styleSlider(seek,p,20);
            bar.addView(seek,new LinearLayout.LayoutParams(0,p.dp(44),1));
            bar.addView(plus);
            if (!inline) card.addView(bar);
            minus.setOnClickListener(v -> edit.accept(now > max ? max : Math.max(min,now-step)));
            plus.setOnClickListener(v -> edit.accept(Math.min(max,now+step)));
            if (name != R.string.edge_margin) title.setOnClickListener(v -> edit.accept(now));
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar s) {
                    if (name != R.string.edge_margin || now > max) edit.accept(Math.min(now, max));
                }
                public void onStopTrackingTouch(SeekBar s) {}
                public void onProgressChanged(SeekBar s,int n,boolean user) { if (user) edit.accept(min+n); }
            });
            value.setOnClickListener(v -> new StudioSheet(host,p,label).number(Math.min(now,max),min,max,decimals,
                    decimal(min, decimals)+" – "+decimal(max, decimals)+suffix,
                    n -> { edit.accept(n); return true; },reset));
        }

        void range(int low,int high,int increment,int digits,String unit,int reset) {
            min=low; max=high; step=increment; decimals=digits; suffix=unit; fallback=reset;
            seek.setMax(max-min);
        }
        void show(int n,boolean active) {
            now=n;
            title.setTextColor(active ? p.systemBlue : p.label);
            value.setText(decimal(n, decimals)+suffix);
            value.setContentDescription(title.getText()+" "+value.getText());
            seek.setStateDescription(value.getText());
            seek.setProgress(Math.min(n,max)-min);
            minus.setEnabled(n>min);
            plus.setEnabled(n<max);
            minus.setAlpha(n>min ? 1f : .36f);
            plus.setAlpha(n<max ? 1f : .36f);
        }
        TextView adjustButton(String mark,int description,String name) {
            TextView button = StudioChrome.label(host,p,mark,p.type(5.5f),p.systemBlue);
            button.setContentDescription(host.getString(description,name));
            button.setMinimumWidth(p.dp(44));
            button.setMinimumHeight(p.dp(44));
            return button;
        }
    }
}
