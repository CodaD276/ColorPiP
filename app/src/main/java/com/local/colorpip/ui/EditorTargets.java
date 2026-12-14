package com.local.colorpip.ui;

import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.PipLayout;
import com.local.colorpip.core.PrefsStore;

import java.util.List;
import java.util.Locale;

import static com.local.colorpip.core.PipLayout.*;

/** Explicit destinations for a global draft. The live app configuration is
 * untouched until the user confirms the delta against its saved layout. */
final class EditorTargets {
    private final MainActivity host;
    private final ThemePalette p;
    private final PipEditor editor;
    private final PipLayout before, draft;

    EditorTargets(MainActivity host, PipEditor editor, PipLayout before) {
        this.editor = editor;
        this.host = host;
        this.p = editor.p;
        this.before = before;
        this.draft = editor.draft;
    }

    private boolean edited(int key) {
        return key != MIN && key != MAX && before.get(key) != draft.get(key);
    }

    void choose(Runnable saveGlobal) {
        boolean appFields = false;
        for (int key = SIZE; key <= THICKNESS; key++) appFields |= edited(key);
        StudioSheet sheet = new StudioSheet(host, p, host.getString(R.string.editor_save_to));
        if (appFields) {
            sheet.option(host.getString(R.string.editor_save_one), R.drawable.ic_cp_apps,
                    host.getString(R.string.editor_save_one_note), false, this::chooseApp);
        } else {
            sheet.note(host.getString(R.string.editor_save_limits));
        }
        sheet.option(host.getString(R.string.editor_save_global), R.drawable.ic_cp_editor_globe,
                host.getString(R.string.editor_save_global_note), false, saveGlobal)
                .secondary(host.getString(R.string.keep_editing), () -> {}).show();
    }

    private void chooseApp() {
        StudioSheet dialog = new StudioSheet(host, p, host.getString(R.string.editor_save_one));
        EditText search = new EditText(host);
        search.setHint(R.string.editor_search);
        search.setTextColor(p.label);
        search.setHintTextColor(p.secondaryLabel);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE);
        search.setSingleLine();
        search.setTextSize(15);
        search.setPadding(p.dp(14), 0, p.dp(14), 0);
        search.setBackground(UiDrawables.roundRect(p.searchFill, p.dp(14), 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, p.dp(46));
        lp.setMargins(p.unit(4), p.dp(6), p.unit(4), 0);
        dialog.content().addView(search, lp);
        LinearLayout results = new LinearLayout(host);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setBackground(UiDrawables.roundRect(p.sheetCellBackground, p.dp(18), 0, 0));
        LinearLayout.LayoutParams rows = new LinearLayout.LayoutParams(-1, -2);
        rows.setMargins(p.unit(4), p.dp(12), p.unit(4), 0);
        dialog.content().addView(results, rows);
        results.addView(StudioChrome.label(host, p, host.getString(R.string.loading_apps), 14, p.secondaryLabel),
                new LinearLayout.LayoutParams(-1, p.dp(52)));
        dialog.show();
        host.editorApps(apps -> {
            if (!dialog.isShowing()) return;
            TextWatcher filter = new TextWatcher() {
                public void beforeTextChanged(CharSequence text, int start, int old, int count) {}
                public void onTextChanged(CharSequence text, int start, int old, int count) {}
                public void afterTextChanged(Editable text) {
                    results.removeAllViews();
                    append(dialog, results, apps, text.toString().trim().toLowerCase(Locale.ROOT), 0);
                }
            };
            search.addTextChangedListener(filter);
            filter.afterTextChanged(search.getText());
        });
    }

    // Bounded row creation, even when every installed package matches.
    private void append(StudioSheet dialog, LinearLayout rows, List<AppEntry> apps, String q, int start) {
        int added = 0;
        for (int i = start; i < apps.size(); i++) {
            AppEntry app = apps.get(i);
            if (!q.isEmpty() && !app.label.toLowerCase(Locale.ROOT).contains(q)
                    && !app.packageName.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (added++ == 20) {
                int next = i;
                TextView more = StudioChrome.label(host, p, host.getString(R.string.editor_next), 14, p.systemBlue);
                more.setOnClickListener(v -> { rows.removeView(v); append(dialog, rows, apps, q, next); });
                rows.addView(more, new LinearLayout.LayoutParams(-1, p.dp(48)));
                return;
            }
            TextView item = StudioChrome.label(host, p, app.label, 15, p.label);
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setPadding(p.dp(16), p.dp(10), p.dp(16), p.dp(10));
            item.setBackground(UiDrawables.filledButtonBackground(Color.TRANSPARENT, p.rowHighlight, p.dp(14)));
            item.setSingleLine(false);
            item.setMaxLines(3);
            item.setText(new android.text.SpannableStringBuilder(app.label).append('\n')
                    .append(app.packageName, new android.text.style.RelativeSizeSpan(.8f),
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
            item.setOnClickListener(v -> { dialog.dismiss(); confirm(app); });
            rows.addView(item, new LinearLayout.LayoutParams(-1, -2));
        }
        if (rows.getChildCount() == 0)
            rows.addView(StudioChrome.label(host, p, host.getString(R.string.editor_none), 14, p.secondaryLabel),
                    new LinearLayout.LayoutParams(-1, p.dp(52)));
    }

    static PipLayout merge(PipLayout before, PipLayout draft, PipLayout target) {
        for (int key = SIZE; key <= THICKNESS; key++) {
            if (key != MAX && before.get(key) != draft.get(key))
                target = target.with(key, draft.get(key), true);
        }
        return target;
    }

    private String value(PipLayout layout, int key) {
        if (anchor(key) && layout.get(key) == SYSTEM) return host.getString(R.string.system_value);
        return layout.get(key) + (key == RADIUS ? "dp" : "%");
    }

    private void confirm(AppEntry app) {
        PipLayout saved = host.prefsStore.getSavedConfig(app.packageName).layout;
        PipLayout merged = merge(before, draft, saved);
        boolean keep = before.get(MIN) != draft.get(MIN) || before.get(MAX) != draft.get(MAX);
        StudioSheet dialog = new StudioSheet(host, p, host.getString(R.string.editor_save_one));
        dialog.note(app.label + "\n" + app.packageName);
        for (int key = SIZE; key <= THICKNESS; key++) if (edited(key)) {
            dialog.detail(editor.fieldLabel(key), value(saved, key) + " → " + value(merged, key));
        }
        dialog.note(host.getString(keep ? R.string.editor_save_bounds : R.string.editor_save_global_untouched));
        dialog.submit(host.getString(R.string.editor_save_target, app.label), true, () -> {
            PrefsStore.ImportResult result = host.prefsStore.saveLayout(app.packageName, saved, merged);
            if (!host.reportSave(result)) return false;
            if (!keep) editor.open(app.packageName, app.label);
            host.layoutChanged();
            Toast.makeText(host, host.getString(R.string.editor_custom_ready, app.label), Toast.LENGTH_SHORT).show();
            return true;
        });
        dialog.secondary(host.getString(R.string.keep_editing), () -> {}).show();
    }
}
