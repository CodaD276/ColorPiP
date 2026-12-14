package com.local.colorpip.ui;

import com.local.colorpip.R;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.core.PrefsStore;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ShellRepairHelper;

import java.util.HashMap;
import java.util.Locale;

/** Per-app changes stay local until the user saves the sheet. */
public final class AppConfigSheetDialog {


    private final MainActivity activity;
    private final ThemePalette palette;
    private final AppEntry app;
    private final PipConfig current;
    private final PrefsStore prefs;
    private final Bundle edits;
    private final StudioSheet dialog;
    private boolean overrideEnabled;
    private boolean playback;
    private final java.util.List<View> layoutFields = new java.util.ArrayList<>();
    private final java.util.List<View> playbackFields = new java.util.ArrayList<>();

    AppConfigSheetDialog(MainActivity activity, ThemePalette palette, AppEntry app, Bundle restored) {
        this.activity = activity;
        this.palette = palette;
        this.app = app;
        prefs = activity.prefsStore;
        current = prefs.getSavedConfig(app.packageName);
        dialog = new StudioSheet(activity, palette, app.label);
        edits = restored == null ? new Bundle() : restored.getBundle("edits");
        overrideEnabled = restored == null ? prefs.hasAppOverride(app.packageName) : restored.getBoolean("enabled");
        playback = restored == null ? prefs.playbackSelected(app.packageName) : restored.getBoolean("playback");
    }

    void saveState(Bundle out) {
        if (!dialog.isShowing()) return;
        Bundle state = new Bundle();
        state.putString("pkg", app.packageName);
        state.putString("label", app.label);
        state.putBoolean("enabled", overrideEnabled);
        state.putBoolean("playback", playback);
        state.putBundle("edits", new Bundle(edits));
        out.putBundle("appSheet", state);
    }

    void close() { dialog.dismiss(); }

    private static void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) enable(group.getChildAt(i), enabled);
        }
    }

    private void refreshFields() {
        for (View view : layoutFields) enable(view, overrideEnabled);
        for (View view : playbackFields) enable(view, overrideEnabled && playback);
    }

    public void show() {
        LinearLayout body = dialog.content();

        // Card 1: Per-app override toggle
        LinearLayout cardEnable = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSwitchRow(
                cardEnable,
                palette,
                activity.getString(R.string.app_custom),
                activity.getString(R.string.app_custom_note),
                overrideEnabled,
                value -> { overrideEnabled = value; refreshFields(); });
        if (!prefs.playbackSelected(app.packageName)) {
            cardEnable.addView(SettingRows.insetSeparator(activity, palette));
            SettingRows.addSwitchRow(cardEnable, palette, activity.getString(R.string.app_playback), activity.getString(R.string.app_playback_note),
                    playback, value -> { playback = value; refreshFields(); });
            layoutFields.add(cardEnable.getChildAt(cardEnable.getChildCount() - 1));
        }
        body.addView(SettingRows.sectionHeader(activity, palette, app.packageName, 14));
        body.addView(cardEnable);

        // Card 2: Window geometry & controls
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        final int shortEdgePx = Math.min(dm.widthPixels, dm.heightPixels);
        body.addView(SettingRows.sectionHeader(activity, palette, activity.getString(R.string.window_playback), 16));
        LinearLayout cardWin = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSliderRow(cardWin, palette, activity.getString(R.string.corner_radius), 0, 36, edits.getInt(PipConstants.SUFFIX_CORNER_DP, current.cornerRadiusDp),
                PipConstants.DEFAULT_CORNER_RADIUS_DP,
                value -> value + " dp · " + palette.dp(value) + "px",
                value -> edits.putInt(PipConstants.SUFFIX_CORNER_DP, value));
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(cardWin, palette, activity.getString(R.string.start_width), current.minWidthPct,
                current.maxWidthPct, edits.getInt(PipConstants.SUFFIX_DEFAULT_WIDTH_PCT, current.defaultWidthPct),
                PipConstants.DEFAULT_WIDTH_PCT,
                value -> value + "% · " + Math.round(shortEdgePx * (value / 100f)) + "px",
                value -> edits.putInt(PipConstants.SUFFIX_DEFAULT_WIDTH_PCT, value));
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        int firstPlaybackRow = cardWin.getChildCount();
        SettingRows.addSeekStepRow(cardWin, palette, activity.getString(R.string.skip_step), edits.getInt(PipConstants.SUFFIX_SEEK_STEP_SEC, current.seekStepSec), seconds -> edits.putInt(PipConstants.SUFFIX_SEEK_STEP_SEC, seconds));
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                cardWin,
                palette,
                activity.getString(R.string.audio_focus_guard),
                activity.getString(R.string.audio_guard_note),
                edits.getBoolean(PipConstants.SUFFIX_AUDIO_GUARD, current.audioFocusGuard),
                value -> edits.putBoolean(PipConstants.SUFFIX_AUDIO_GUARD, value));
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                cardWin,
                palette,
                activity.getString(R.string.hdr_limit),
                activity.getString(R.string.hdr_limit_note),
                edits.getBoolean(PipConstants.SUFFIX_SUPPRESS_HDR, current.suppressHdrHeadroom),
                value -> edits.putBoolean(PipConstants.SUFFIX_SUPPRESS_HDR, value));
        for (int i = 0; i < cardWin.getChildCount(); i++)
            (i < firstPlaybackRow ? layoutFields : playbackFields).add(cardWin.getChildAt(i));
        body.addView(cardWin);

        // Card 3: Native PiP takeover, subtitles & smart-collapsible danmaku controls
        body.addView(SettingRows.sectionHeader(activity, palette, activity.getString(R.string.app_takeover), 16));
        LinearLayout cardDm = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSwitchRow(
                cardDm,
                palette,
                activity.getString(R.string.native_pip),
                activity.getString(R.string.native_pip_note),
                edits.getBoolean(PipConstants.SUFFIX_FALLBACK_PIP, current.fallbackNativePip),
                value -> edits.putBoolean(PipConstants.SUFFIX_FALLBACK_PIP, value));
        cardDm.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(cardDm, palette, activity.getString(R.string.subtitle_scale), 80, 240, edits.getInt(PipConstants.SUFFIX_SUBTITLE_SCALE_PCT, current.subtitleScalePct),
                PipConstants.DEFAULT_SUBTITLE_SCALE_PCT,
                value -> value + "%",
                value -> edits.putInt(PipConstants.SUFFIX_SUBTITLE_SCALE_PCT, value));

        String pkgLower = app.packageName != null ? app.packageName.toLowerCase(Locale.ROOT) : "";
        boolean isDanmakuApp = PipConstants.isBiliFamilyPackage(app.packageName)
                || pkgLower.contains("danmaku")
                || pkgLower.contains("dandan")
                || pkgLower.contains("kazumi")
                || pkgLower.contains("ani")
                || (current.danmakuScalePct != PipConstants.DEFAULT_DANMAKU_SCALE_PCT
                || current.danmakuArea != PipConstants.DEFAULT_DANMAKU_AREA
                || !current.danmakuKeep);

        final LinearLayout danmakuGroup = new LinearLayout(activity);
        danmakuGroup.setOrientation(LinearLayout.VERTICAL);
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                danmakuGroup,
                palette,
                activity.getString(R.string.keep_comments),
                activity.getString(R.string.keep_comments_note),
                edits.getBoolean(PipConstants.SUFFIX_DANMAKU_KEEP, current.danmakuKeep),
                value -> edits.putBoolean(PipConstants.SUFFIX_DANMAKU_KEEP, value));
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(danmakuGroup, palette, activity.getString(R.string.comment_scale), 80, 260, edits.getInt(PipConstants.SUFFIX_DANMAKU_SCALE_PCT, current.danmakuScalePct),
                PipConstants.DEFAULT_DANMAKU_SCALE_PCT,
                value -> value + "%",
                value -> edits.putInt(PipConstants.SUFFIX_DANMAKU_SCALE_PCT, value));
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSegmentedRow(danmakuGroup, palette, activity.getString(R.string.comment_area), activity.getResources().getStringArray(R.array.danmaku_area_labels), edits.getInt(PipConstants.SUFFIX_DANMAKU_AREA, current.danmakuArea),
                index -> edits.putInt(PipConstants.SUFFIX_DANMAKU_AREA, index));
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                danmakuGroup,
                palette,
                activity.getString(R.string.avoid_subtitles),
                activity.getString(R.string.avoid_subtitles_note),
                edits.getBoolean(PipConstants.SUFFIX_DANMAKU_AVOID_SUB, current.danmakuAvoidSubtitle),
                value -> edits.putBoolean(PipConstants.SUFFIX_DANMAKU_AVOID_SUB, value));

        if (!isDanmakuApp) {
            danmakuGroup.setVisibility(View.GONE);
            cardDm.addView(SettingRows.insetSeparator(activity, palette));
            final TextView toggleTv = new TextView(activity);
            toggleTv.setText(activity.getString(R.string.expand_comments));
            toggleTv.setTextColor(palette.systemBlue);
            toggleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_SUBHEAD);
            toggleTv.setTypeface(palette.fontRegular);
            toggleTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            toggleTv.setPadding(palette.dp(16), palette.dp(12), palette.dp(16), palette.dp(12));
            toggleTv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    boolean expanded = danmakuGroup.getVisibility() == View.VISIBLE;
                    danmakuGroup.setVisibility(expanded ? View.GONE : View.VISIBLE);
                    toggleTv.setText(expanded ? activity.getString(R.string.expand_comments) : activity.getString(R.string.collapse_comments));
                }
            });
            cardDm.addView(toggleTv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        cardDm.addView(danmakuGroup, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        playbackFields.add(cardDm);
        refreshFields();
        body.addView(cardDm);
        dialog.submit(activity.getString(R.string.done), true, () -> save(false));
        if (!PipConstants.MODULE_PACKAGE.equals(app.packageName)) {
            dialog.submit(activity.getString(R.string.save_reload), false, () -> save(true));
        }
        dialog.show();
    }

    private boolean save(boolean reload) {
        HashMap<String, Object> changes = new HashMap<>();
        for (String key : edits.keySet()) changes.put(key, edits.get(key));
        PrefsStore.ImportResult result = prefs.saveAppOverride(app.packageName, overrideEnabled, playback, changes);
        if (!activity.reportSave(result)) return false;
        activity.layoutChanged();
        if (result == PrefsStore.ImportResult.SYNC_FAILED) return true;
        if (!reload) {
            Toast.makeText(activity, activity.getString(R.string.saved), Toast.LENGTH_SHORT).show();
            return true;
        }
        new Thread(() -> {
            ShellRepairHelper.CmdResult stopped = ShellRepairHelper.forceStopPackage(app.packageName);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (activity.isDestroyed() || activity.isFinishing()) return;
                if (stopped.ok) {
                    Toast.makeText(activity, activity.getString(R.string.saved_reloaded) + app.label, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, activity.getString(R.string.saved_manual), Toast.LENGTH_SHORT).show();
                    ShellRepairHelper.openAppDetailsSettings(activity, app.packageName);
                }
            });
        }, "ColorPiP-Reload").start();
        return true;
    }
}
