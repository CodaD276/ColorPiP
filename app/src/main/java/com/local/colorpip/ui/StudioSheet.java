package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import com.local.colorpip.R;

/** A single bottom sheet for settings, choices, confirmations and exact numeric input. */
final class StudioSheet extends Dialog {
    private final ThemePalette p;
    private final FrostFrame panel;
    private final LinearLayout body;
    private final FrameLayout header;
    private final ScrollView scroll;
    private final FrameLayout scrim;
    private final boolean blur;
    private EditText input;
    private float offset;
    private ValueAnimator settling;
    private LinearLayout choices;

    StudioSheet(Activity owner, ThemePalette palette, String title) {
        this(owner, palette, title, false);
    }

    StudioSheet(Activity owner, ThemePalette palette, String title, boolean showPage) {
        super(owner, R.style.SheetDialogTheme);
        p = palette;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setOwnerActivity(owner);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDecorFitsSystemWindows(false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        blur = !showPage && window.getWindowManager().isCrossWindowBlurEnabled();
        if (blur) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            lp.setBlurBehindRadius(p.dp(16));
            window.setAttributes(lp);
        }
        scrim = new FrameLayout(getContext());
        scrim.setBackgroundColor(showPage ? 0x1807142c : blur ? 0x3807142c : 0x6107142c);
        scrim.setOnClickListener(v -> cancel());
        int radius = p.dp(32), button = p.dp(34), pad = radius - button / 2;
        int height = 2 * radius;
        panel = new FrostFrame(getContext());
        panel.setClickable(true);
        panel.setBackground(UiDrawables.topRoundedRect(blur ? p.sheetBackground : p.sheetBackground | 0xff000000, radius));
        // API 31 and 32 can clip a round rect, but not a path with only two rounded corners.
        panel.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline out) {
                out.setRoundRect(0, 0, v.getWidth(), v.getHeight() + radius, radius);
            }
        });
        panel.setClipToOutline(true);
        scrim.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, height, 0, p.dp(18));
        body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, p.dp(6), 0, 0);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        panel.addView(scroll, new FrameLayout.LayoutParams(-1, -2));

        header = new PanelHandle(getContext(), new SheetDrag());
        View grip = new View(getContext());
        grip.setBackground(UiDrawables.roundRect(p.tertiaryLabel, p.dp(3), 0, 0));
        grip.setAlpha(.5f);
        FrameLayout.LayoutParams gripLp = new FrameLayout.LayoutParams(p.unit(9), p.unit(.95f), Gravity.CENTER_HORIZONTAL);
        gripLp.topMargin = p.unit(1.5f);
        header.addView(grip, gripLp);
        TextView heading = StudioChrome.label(getContext(), p, title, p.type(4.8f), p.label);
        heading.setTypeface(p.fontSheet);
        heading.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        heading.setPadding(p.unit(4.4f), 0, button + 2 * pad, 0);
        header.addView(heading, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout close = new FrameLayout(getContext());
        close.setOnClickListener(v -> cancel());
        close.setContentDescription(getContext().getString(R.string.object_close));
        ImageView x = new ImageView(getContext());
        x.setBackground(UiDrawables.circle(p.searchFill));
        x.setImageDrawable(UiDrawables.tintedVector(getContext(), R.drawable.ic_cp_x, p.secondaryLabel));
        x.setPadding(p.unit(1.75f), p.unit(1.75f), p.unit(1.75f), p.unit(1.75f));
        close.addView(x, new FrameLayout.LayoutParams(button, button, Gravity.CENTER));
        header.addView(close, new FrameLayout.LayoutParams(height, height, Gravity.END));
        panel.addView(header, new FrameLayout.LayoutParams(-1, height));
        panel.pin(scroll, header, p.dp(14));
        scroll.setOnScrollChangeListener((v, xNow, y, xOld, oldY) -> {
            panel.invalidate();
            if ((y > 0) != (oldY > 0)) {
                header.setBackground(y > 0 ? UiDrawables.topRoundedRect(p.navBarTranslucent, radius) : null);
            }
        });
        scrim.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            int screen = owner.getResources().getDisplayMetrics().heightPixels;
            int top = ime > 0 ? safe.top : Math.max(safe.top, Math.round(screen * .09f));
            v.setPadding(safe.left, top, safe.right, ime);
            scroll.setPadding(0, height, 0, ime > 0 ? p.dp(10) : Math.max(safe.bottom + p.dp(8), p.dp(24)));
            return insets;
        });
        setContentView(scrim);
    }

    private final class SheetDrag implements PanelHandle.Drag {
        private float start;

        public void start() {
            panel.animate().cancel();
            if (settling != null) settling.cancel();
            start = panel.getTranslationY() - (panel.getScaleY() - 1) * panel.getHeight();
            panel.setPivotY(panel.getHeight());
        }

        public void move(float dy) {
            float y = start + dy;
            position(y < 0 ? PanelHandle.resist(y, Math.min(p.dp(16), panel.getHeight() * .035f)) : y);
        }

        public void release(float velocity, boolean cancelled) {
            boolean close = !cancelled && offset > 0 &&
                    offset + velocity * .11f > Math.min(p.dp(96), panel.getHeight() * .32f);
            settling = PanelHandle.spring(offset, close ? panel.getHeight() : 0, velocity,
                    StudioSheet.this::position, close ? StudioSheet.this::cancel : null);
        }
    }

    private void position(float y) {
        offset = y;
        panel.setTranslationY(Math.max(0, y));
        panel.setScaleY(1 + Math.min(.035f, Math.max(0, -y) / Math.max(1, panel.getHeight())));
    }

    @Override protected void onStop() {
        if (settling != null) settling.cancel();
        panel.animate().cancel();
        scrim.animate().cancel();
        position(0);
        super.onStop();
    }

    @Override public void show() {
        super.show();
        Window window = getWindow();
        window.setLayout(-1, -1);
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        window.getInsetsController().setSystemBarsAppearance(p.dark ? 0 : bars, bars);
        if (ValueAnimator.areAnimatorsEnabled()) {
            scrim.setAlpha(.25f);
            scrim.animate().alpha(1).setDuration(180).start();
            panel.setTranslationY(p.dp(70));
            panel.animate().translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        }
        if (input != null) {
            input.requestFocus();
            input.selectAll();
            input.post(() -> {
                if (isShowing()) window.getInsetsController().show(WindowInsets.Type.ime());
            });
        }
    }

    LinearLayout content() { return body; }

    private LinearLayout.LayoutParams inset(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(p.unit(4.4f), p.dp(top), p.unit(4.4f), 0);
        return lp;
    }

    StudioSheet note(CharSequence message) {
        TextView label = new TextView(getContext());
        label.setText(message);
        label.setTextSize(p.type(3.25f));
        label.setTypeface(p.fontRegular);
        label.setTextColor(p.secondaryLabel);
        label.setLineSpacing(0, 1.18f);
        label.setPadding(p.unit(1.4f), p.dp(2), p.unit(1.4f), p.dp(6));
        body.addView(label, inset(6));
        choices = null;
        return this;
    }

    StudioSheet option(String text, int icon, String detail, boolean selected, Runnable action) {
        TextView row = optionRow(text, icon, detail, selected);
        if (selected) FacetDrawable.apply(row, p, 14);
        else row.setBackground(UiDrawables.filledButtonBackground(Color.TRANSPARENT, p.rowHighlight, 0));
        row.setOnClickListener(v -> { dismiss(); action.run(); });
        return this;
    }

    StudioSheet detail(String title, String message) {
        optionRow(title, 0, message, false);
        return this;
    }

    void disclosure(String more, String less, String details) {
        TextView row = optionRow(more, 0, null, false);
        TextView versions = new TextView(getContext());
        versions.setText(details);
        versions.setPadding(p.unit(4), 0, p.unit(4), p.dp(12));
        choices.addView(versions, new LinearLayout.LayoutParams(-1, -2));
        versions.setTextColor(p.secondaryLabel);
        versions.setTextSize(p.type(3.4f));
        versions.setVisibility(View.GONE);
        row.setTextColor(p.systemBlue);
        row.setBackground(UiDrawables.filledButtonBackground(Color.TRANSPARENT, p.rowHighlight, 0));
        row.setOnClickListener(v -> {
            boolean expand = versions.getVisibility() == View.GONE;
            row.setText(expand ? less : more);
            versions.setVisibility(expand ? View.VISIBLE : View.GONE);
        });
    }

    private TextView optionRow(String text, int icon, String detail, boolean selected) {
        if (choices == null) {
            choices = new LinearLayout(getContext());
            choices.setOrientation(LinearLayout.VERTICAL);
            choices.setBackground(UiDrawables.roundRect(p.sheetCellBackground, p.unit(5), 0, 0));
            choices.setClipToOutline(true);
            body.addView(choices, inset(6));
        } else choices.addView(SettingRows.insetSeparator(getContext(), p));
        TextView row = StudioChrome.label(getContext(), p, text, p.type(3.8f), selected ? Color.WHITE : p.label);
        row.setSingleLine(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setCompoundDrawablePadding(p.unit(2.7f));
        row.setCompoundDrawables(icon == 0 ? null : StudioChrome.icon(getContext(), p, icon, 18, selected ? Color.WHITE : p.systemBlue), null,
                selected ? StudioChrome.icon(getContext(), p, R.drawable.ic_cp_check, 17, Color.WHITE) : null, null);
        row.setSelected(selected);
        row.setMinimumHeight(p.dp(52));
        row.setPadding(p.unit(4), p.dp(11), p.unit(4), p.dp(11));
        if (detail != null) {
            android.text.SpannableString value = new android.text.SpannableString(text + "\n" + detail);
            value.setSpan(new android.text.style.RelativeSizeSpan(.83f), text.length(), value.length(), 0);
            value.setSpan(new android.text.style.ForegroundColorSpan(selected ? Color.WHITE : p.secondaryLabel), text.length(), value.length(), 0);
            row.setText(value);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (selected) {
            int inset = p.dp(6);
            lp.setMargins(inset, inset, inset, inset);
            row.setPadding(p.unit(4) - inset, p.dp(9), p.unit(4) - inset, p.dp(9));
        }
        choices.addView(row, lp);
        return row;
    }

    private TextView button(String text, int color, boolean primary, Runnable action) {
        TextView button = actionButton(text, color, primary);
        body.addView(button, inset(8));
        button.setOnClickListener(v -> { dismiss(); action.run(); });
        choices = null;
        return button;
    }

    TextView actionButton(String text, int color, boolean primary) {
        TextView button = StudioChrome.label(getContext(), p, text, p.type(3.95f), color);
        if (primary) button.setTypeface(p.fontSemibold);
        button.setMinimumHeight(p.dp(50));
        button.setSingleLine(false);
        button.setPadding(p.dp(6), p.dp(8), p.dp(6), p.dp(8));
        if (primary) FacetDrawable.apply(button, p, 18);
        else button.setBackground(UiDrawables.filledButtonBackground(p.searchFill, p.rowHighlight, p.dp(18)));
        return button;
    }

    StudioSheet primary(String title, Runnable action) {
        button(title, Color.WHITE, true, action);
        return this;
    }

    void submit(String text, boolean primary, java.util.function.BooleanSupplier save) {
        TextView action = button(text, primary ? Color.WHITE : p.systemBlue, primary, () -> {});
        action.setOnClickListener(v -> { if (save.getAsBoolean()) dismiss(); else FacetDrawable.pulse(v); });
    }

    StudioSheet secondary(String title, Runnable action) {
        button(title, p.systemBlue, false, action);
        return this;
    }

    StudioSheet danger(String title, Runnable action) {
        button(title, p.systemRed, false, action);
        return this;
    }

    interface NumberHandler { boolean accept(int n); }

    private NumberHandler preview;
    void observeNumber(NumberHandler observer) { preview = observer; }

    void number(int now, int min, int max, String hint, NumberHandler apply, Runnable reset) {
        number(now, min, max, 0, hint, apply, reset);
    }

    static String decimal(int amount, int decimals) {
        return java.math.BigDecimal.valueOf(amount, decimals).stripTrailingZeros().toPlainString();
    }

    private int readAmount(int decimals) {
        String text = input.getText().toString().trim().replace(',', '.').replace('٫', '.');
        try {
            return decimals == 0 ? Integer.parseInt(text)
                    : new java.math.BigDecimal(text).movePointRight(decimals).intValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return Integer.MIN_VALUE;
        }
    }

    void number(int now, int min, int max, int decimals, String hint, NumberHandler apply, Runnable reset) {
        input = new EditText(getContext());
        input.setInputType(InputType.TYPE_CLASS_NUMBER | (min < 0 ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0)
                | (decimals > 0 ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setText(decimal(now, decimals));
        input.setContentDescription(getContext().getString(R.string.numeric_input));
        input.setGravity(Gravity.CENTER);
        input.setTextColor(p.systemBlue);
        input.setTypeface(p.fontSheet);
        input.setTextSize(p.type(7));
        input.setBackground(UiDrawables.roundRect(p.sheetCellBackground, p.unit(4), 0, 0));
        input.setMinimumHeight(p.dp(68));
        input.setSingleLine();
        body.addView(input, inset(4));
        note(hint);
        TextView error = new TextView(getContext());
        error.setTextColor(p.systemRed);
        error.setVisibility(View.GONE);
        body.addView(error, inset(2));
        TextView done = button(getContext().getString(R.string.done), Color.WHITE, true, () -> {});
        done.setOnClickListener(v -> {
            int n = readAmount(decimals);
            if (n >= min && n <= max && apply.accept(n)) {
                dismiss();
                return;
            }
            FacetDrawable.pulse(v);
            error.setText(n < min || n > max ? getContext().getString(R.string.edge_input_range,
                    decimal(min, decimals), decimal(max, decimals)) : getContext().getString(R.string.invalid_bounds));
            error.setVisibility(View.VISIBLE);
            error.announceForAccessibility(error.getText());
        });
        input.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(android.text.Editable s) {
                error.setVisibility(View.GONE);
                int n = readAmount(decimals);
                if (preview != null && n >= min && n <= max) preview.accept(n);
            }
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            done.performClick();
            return true;
        });
        secondary(getContext().getString(R.string.reset_field), reset);
        show();
    }
}
