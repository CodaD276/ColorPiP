package com.local.colorpip.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ShellRepairHelper;

import java.util.Locale;

/**
 * Per-app PiP rule configuration sheet using crash-safe SheetDialogTheme and edge-to-edge
 * DecorView guards.
 */
public final class AppConfigSheetDialog {

    public interface Callback {
        void onSave(
                String packageName,
                boolean overrideEnabled,
                int cornerDp,
                int defaultWidthPct,
                int seekStepSec,
                boolean suppressHdr,
                boolean audioGuard,
                boolean danmakuKeep,
                int danmakuScalePct,
                int subtitleScalePct,
                int danmakuArea,
                boolean danmakuAvoidSub,
                boolean fallbackPip);

        void onClearOverride(String packageName);
    }

    private static final int[] SEEK_STEPS = {5, 10, 15, 30};
    private static final String[] SEEK_LABELS = {"5 秒", "10 秒", "15 秒", "30 秒"};
    private static final String[] DANMAKU_AREA_LABELS = {"全屏显示", "顶部 1/3", "顶部 1/2"};

    private final Activity activity;
    private final ThemePalette palette;
    private final AppEntry app;
    private final PipConfig current;
    private final Callback callback;

    private Dialog dialog;
    private boolean overrideEnabled;
    private int cornerDp;
    private int defaultWidthPct;
    private int seekStepSec;
    private boolean suppressHdr;
    private boolean audioGuard;
    private boolean danmakuKeep;
    private int danmakuScalePct;
    private int subtitleScalePct;
    private int danmakuArea;
    private boolean danmakuAvoidSub;
    private boolean fallbackPip;

    public AppConfigSheetDialog(
            Activity activity,
            ThemePalette palette,
            AppEntry app,
            PipConfig resolvedConfig,
            Callback callback) {
        this.activity = activity;
        this.palette = palette;
        this.app = app;
        this.current = resolvedConfig;
        this.callback = callback;

        this.overrideEnabled = resolvedConfig.hasAppOverride;
        this.cornerDp = resolvedConfig.cornerRadiusDp;
        this.defaultWidthPct = resolvedConfig.defaultWidthPct;
        this.seekStepSec = resolvedConfig.seekStepSec;
        this.suppressHdr = resolvedConfig.suppressHdrHeadroom;
        this.audioGuard = resolvedConfig.audioFocusGuard;
        this.danmakuKeep = resolvedConfig.danmakuKeep;
        this.danmakuScalePct = resolvedConfig.danmakuScalePct;
        this.subtitleScalePct = resolvedConfig.subtitleScalePct;
        this.danmakuArea = resolvedConfig.danmakuArea;
        this.danmakuAvoidSub = resolvedConfig.danmakuAvoidSubtitle;
        this.fallbackPip = resolvedConfig.fallbackNativePip;
    }

    public void show() {
        dialog = new Dialog(activity, R.style.SheetDialogTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        final FrameLayout scrimRoot = new FrameLayout(activity);
        scrimRoot.setBackgroundColor(palette.dark ? 0x8C000000 : 0x59000000);
        scrimRoot.setAlpha(0f);

        final LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(UiDrawables.topRoundedRect(palette.sheetBackground, palette.dp(16)));
        sheet.setClickable(true);

        final ScrollView scroll = new ScrollView(activity);

        scrimRoot.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int topInset;
                int navBottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                    topInset = sys.top;
                    navBottom = sys.bottom;
                } else {
                    topInset = insets.getSystemWindowInsetTop();
                    navBottom = insets.getSystemWindowInsetBottom();
                }
                v.setPadding(0, topInset + palette.dp(32), 0, 0);
                scroll.setPadding(0, 0, 0, navBottom + palette.dp(20));
                scroll.setClipToPadding(false);
                return insets;
            }
        });

        scrimRoot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissAnimated(sheet, scrimRoot);
            }
        });

        View grabber = new View(activity);
        grabber.setBackground(UiDrawables.roundRect(palette.grabber, palette.dpF(2.5f), 0, 0));
        LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(palette.dp(36), palette.dp(5));
        grabLp.gravity = Gravity.CENTER_HORIZONTAL;
        grabLp.topMargin = palette.dp(8);
        grabLp.bottomMargin = palette.dp(4);
        sheet.addView(grabber, grabLp);

        sheet.addView(buildTopBar(sheet, scrimRoot), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(46)));

        View hairline = new View(activity);
        hairline.setBackgroundColor(palette.separator);
        sheet.addView(hairline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx()));

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Card 1: Per-app override toggle
        LinearLayout cardEnable = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSwitchRow(
                cardEnable,
                palette,
                "启用该应用独立配置",
                "开启后以下参数将覆盖全局默认画中画设定",
                overrideEnabled,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        overrideEnabled = value;
                    }
                });
        body.addView(SettingRows.sectionHeader(activity, palette, app.packageName, 14));
        body.addView(cardEnable);

        // Card 2: Window geometry & controls
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        final int shortEdgePx = Math.min(dm.widthPixels, dm.heightPixels);
        body.addView(SettingRows.sectionHeader(activity, palette, "窗口与播放控制", 16));
        LinearLayout cardWin = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSliderRow(cardWin, palette, "小窗圆角半径", 0, 36, cornerDp,
                PipConstants.DEFAULT_CORNER_RADIUS_DP,
                new SettingRows.ValueFormatter() {
                    @Override
                    public String format(int value) {
                        return value + " dp · " + palette.dp(value) + "px";
                    }
                },
                new SettingRows.IntValueCallback() {
                    @Override
                    public void onValueChanged(int value) {
                        cornerDp = value;
                    }
                });
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(cardWin, palette, "默认开启宽度", 45, 92, defaultWidthPct,
                PipConstants.DEFAULT_WIDTH_PCT,
                new SettingRows.ValueFormatter() {
                    @Override
                    public String format(int value) {
                        return value + "% · " + Math.round(shortEdgePx * (value / 100f)) + "px";
                    }
                },
                new SettingRows.IntValueCallback() {
                    @Override
                    public void onValueChanged(int value) {
                        defaultWidthPct = value;
                    }
                });
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSegmentedRow(cardWin, palette, "快进 / 快退步长", SEEK_LABELS, seekIndex(seekStepSec),
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        seekStepSec = SEEK_STEPS[index];
                    }
                });
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                cardWin,
                palette,
                "小窗音频防打断",
                "画中画播放时忽略其他应用抢占音频焦点造成的自动暂停",
                audioGuard,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        audioGuard = value;
                    }
                });
        cardWin.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                cardWin,
                palette,
                "小窗压低 HDR 峰值提亮",
                "全屏保持完整 HDR/杜比视界；进入小窗时限制过亮峰值以省电护眼",
                suppressHdr,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        suppressHdr = value;
                    }
                });
        body.addView(cardWin);

        // Card 3: Native PiP takeover, subtitles & smart-collapsible danmaku controls
        body.addView(SettingRows.sectionHeader(activity, palette, "接管、字幕与弹幕", 16));
        LinearLayout cardDm = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
        SettingRows.addSwitchRow(
                cardDm,
                palette,
                "一键接管为原生画中画",
                "自动接管后台退出流程，屏蔽自绘悬浮窗与后台听视频冲突，兼容杜比视界/HDR，返回应用无缝续播",
                fallbackPip,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        fallbackPip = value;
                    }
                });
        cardDm.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(cardDm, palette, "小窗字幕字号补偿", 80, 240, subtitleScalePct,
                PipConstants.DEFAULT_SUBTITLE_SCALE_PCT,
                new SettingRows.ValueFormatter() {
                    @Override
                    public String format(int value) {
                        return value + "%";
                    }
                },
                new SettingRows.IntValueCallback() {
                    @Override
                    public void onValueChanged(int value) {
                        subtitleScalePct = value;
                    }
                });

        String pkgLower = app.packageName != null ? app.packageName.toLowerCase(Locale.ROOT) : "";
        boolean isDanmakuApp = PipConstants.isBiliFamilyPackage(app.packageName)
                || pkgLower.contains("danmaku")
                || pkgLower.contains("dandan")
                || pkgLower.contains("kazumi")
                || pkgLower.contains("ani")
                || (current.hasAppOverride && (current.danmakuScalePct != PipConstants.DEFAULT_DANMAKU_SCALE_PCT
                || current.danmakuArea != PipConstants.DEFAULT_DANMAKU_AREA
                || !current.danmakuKeep));

        final LinearLayout danmakuGroup = new LinearLayout(activity);
        danmakuGroup.setOrientation(LinearLayout.VERTICAL);
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                danmakuGroup,
                palette,
                "画中画保留弹幕与字幕",
                "阻止进入原生画中画时自动隐藏弹幕与字幕层",
                danmakuKeep,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        danmakuKeep = value;
                    }
                });
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSliderRow(danmakuGroup, palette, "小窗弹幕字号补偿", 80, 240, danmakuScalePct,
                PipConstants.DEFAULT_DANMAKU_SCALE_PCT,
                new SettingRows.ValueFormatter() {
                    @Override
                    public String format(int value) {
                        return value + "%";
                    }
                },
                new SettingRows.IntValueCallback() {
                    @Override
                    public void onValueChanged(int value) {
                        danmakuScalePct = value;
                    }
                });
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSegmentedRow(danmakuGroup, palette, "小窗弹幕显示区域上限", DANMAKU_AREA_LABELS, danmakuArea,
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        danmakuArea = index;
                    }
                });
        danmakuGroup.addView(SettingRows.insetSeparator(activity, palette));
        SettingRows.addSwitchRow(
                danmakuGroup,
                palette,
                "避让底部字幕",
                "进入小窗后自动隐藏底部弹幕，避免遮挡字幕与主角",
                danmakuAvoidSub,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        danmakuAvoidSub = value;
                    }
                });

        if (!isDanmakuApp) {
            danmakuGroup.setVisibility(View.GONE);
            cardDm.addView(SettingRows.insetSeparator(activity, palette));
            final TextView toggleTv = new TextView(activity);
            toggleTv.setText("展开弹幕高级调节 ▾");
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
                    toggleTv.setText(expanded ? "展开弹幕高级调节 ▾" : "收起弹幕高级调节 ▴");
                }
            });
            cardDm.addView(toggleTv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        cardDm.addView(danmakuGroup, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        body.addView(cardDm);
        body.addView(SettingRows.sectionFooter(
                activity,
                palette,
                "开启后无需手动关闭应用自带的悬浮窗或后台播放设置；退出即丝滑进入原生画中画，点击小窗或应用图标即可按原进度无缝返回。"));

        // Card 4: Quick Maintenance Actions
        if (!PipConstants.MODULE_PACKAGE.equals(app.packageName)) {
            body.addView(SettingRows.sectionHeader(activity, palette, "快捷操作", 10));
            LinearLayout cardAct = SettingRows.makeCard(activity, palette, palette.sheetCellBackground);
            TextView reloadBtn = new TextView(activity);
            reloadBtn.setText("保存并强停重载该应用");
            reloadBtn.setTextColor(palette.systemBlue);
            reloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
            reloadBtn.setTypeface(palette.fontSemibold);
            reloadBtn.setGravity(Gravity.CENTER);
            reloadBtn.setMinimumHeight(palette.dp(46));
            reloadBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    dialog.dismiss();
                    callback.onSave(
                            app.packageName,
                            overrideEnabled,
                            cornerDp,
                            defaultWidthPct,
                            seekStepSec,
                            suppressHdr,
                            audioGuard,
                            danmakuKeep,
                            danmakuScalePct,
                            subtitleScalePct,
                            danmakuArea,
                            danmakuAvoidSub,
                            fallbackPip);
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            final ShellRepairHelper.CmdResult res =
                                    ShellRepairHelper.forceStopPackage(app.packageName);
                            new Handler(Looper.getMainLooper()).post(new Runnable() {
                                @Override
                                public void run() {
                                    if (res.ok) {
                                        Toast.makeText(activity,
                                                "已保存并强停重载 " + app.label, Toast.LENGTH_SHORT).show();
                                    } else {
                                        Toast.makeText(activity,
                                                "已保存（无 Root 强停权限，请手动强停重载）", Toast.LENGTH_SHORT).show();
                                        ShellRepairHelper.openAppDetailsSettings(activity, app.packageName);
                                    }
                                }
                            });
                        }
                    }, "ColorPiP-Reload").start();
                }
            });
            cardAct.addView(reloadBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (overrideEnabled || current.hasAppOverride) {
                cardAct.addView(SettingRows.insetSeparator(activity, palette));
                TextView clearBtn = new TextView(activity);
                clearBtn.setText("清除独立配置（恢复跟随全局）");
                clearBtn.setTextColor(palette.systemRed);
                clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
                clearBtn.setTypeface(palette.fontRegular);
                clearBtn.setGravity(Gravity.CENTER);
                clearBtn.setMinimumHeight(palette.dp(46));
                clearBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        dialog.dismiss();
                        callback.onClearOverride(app.packageName);
                    }
                });
                cardAct.addView(clearBtn, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            body.addView(cardAct);
        }

        scroll.addView(body);
        sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        sheetLp.gravity = Gravity.BOTTOM;
        scrimRoot.addView(sheet, sheetLp);

        sheet.setTranslationY(palette.dp(300));
        dialog.setContentView(scrimRoot);
        configureDialogWindow(dialog.getWindow());
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                configureDialogWindow(dialog.getWindow());
                scrimRoot.animate().alpha(1f).setDuration(220).start();
                sheet.animate()
                        .translationY(0f)
                        .setDuration(280)
                        .setInterpolator(new DecelerateInterpolator(1.6f))
                        .start();
            }
        });
        dialog.show();
    }

    private View buildTopBar(final View sheet, final View scrimRoot) {
        FrameLayout bar = new FrameLayout(activity);
        bar.setPadding(palette.dp(8), 0, palette.dp(8), 0);

        TextView btnCancel = new TextView(activity);
        btnCancel.setText(R.string.btn_cancel);
        btnCancel.setTextColor(palette.systemBlue);
        btnCancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        btnCancel.setTypeface(palette.fontRegular);
        btnCancel.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        btnCancel.setPadding(palette.dp(8), 0, palette.dp(12), 0);
        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissAnimated(sheet, scrimRoot);
            }
        });
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        clp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        bar.addView(btnCancel, clp);

        TextView titleTv = new TextView(activity);
        titleTv.setText(app.label);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_HEADLINE);
        titleTv.setTypeface(palette.fontSemibold);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setMaxWidth(palette.dp(200));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER;
        bar.addView(titleTv, tlp);

        TextView btnDone = new TextView(activity);
        btnDone.setText(R.string.btn_done);
        btnDone.setTextColor(palette.systemBlue);
        btnDone.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        btnDone.setTypeface(palette.fontSemibold);
        btnDone.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        btnDone.setPadding(palette.dp(12), 0, palette.dp(8), 0);
        btnDone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                dialog.dismiss();
                callback.onSave(
                        app.packageName,
                        overrideEnabled,
                        cornerDp,
                        defaultWidthPct,
                        seekStepSec,
                        suppressHdr,
                        audioGuard,
                        danmakuKeep,
                        danmakuScalePct,
                        subtitleScalePct,
                        danmakuArea,
                        danmakuAvoidSub,
                        fallbackPip);
            }
        });
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        dlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        bar.addView(btnDone, dlp);

        return bar;
    }

    private void dismissAnimated(final View sheet, View scrimRoot) {
        scrimRoot.animate().alpha(0f).setDuration(180).start();
        sheet.animate()
                .translationY(palette.dp(320))
                .setDuration(200)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (dialog != null && dialog.isShowing()) {
                            dialog.dismiss();
                        }
                    }
                })
                .start();
    }

    @SuppressWarnings("deprecation")
    private void configureDialogWindow(Window window) {
        if (window == null) {
            return;
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
                | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);

        WindowManager.LayoutParams lp = window.getAttributes();
        if (lp != null) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.dimAmount = 0f;
            if (Build.VERSION.SDK_INT >= 30) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            window.setAttributes(lp);
        }

        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        View decor = window.peekDecorView();
        if (Build.VERSION.SDK_INT >= 30 && decor != null) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(palette.dark ? 0 : mask, mask);
            }
        }
    }

    private static int seekIndex(int sec) {
        for (int i = 0; i < SEEK_STEPS.length; i++) {
            if (SEEK_STEPS[i] == sec) {
                return i;
            }
        }
        return 1;
    }
}
