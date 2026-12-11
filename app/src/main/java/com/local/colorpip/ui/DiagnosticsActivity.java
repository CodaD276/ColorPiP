package com.local.colorpip.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.DiagLogBuffer;
import com.local.colorpip.core.ModuleStatus;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;
import com.local.colorpip.core.ShellRepairHelper;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen iOS Inset-Grouped Diagnostics & Repair Center featuring a 4-layer
 * full-chain architecture topology, live SystemUI handshake, zero-root system_server
 * probe, inline process-level repairs, and sanitized log export.
 */
public class DiagnosticsActivity extends AppearanceActivity {

    private static final int REQ_EXPORT_LOG = 4001;

    private static final class DiagReport {
        boolean selfHook;
        boolean worldReadable;
        boolean sysServerLiveProbe;
        boolean sysServerLogActive;
        boolean sysUiAlive;
        int sysUiVersionCode;
        String sysUiVersionName = "";
        int sysUiPid;
        boolean sysUiPrefsReadable;
        boolean sysUiShellSupported;
        String sysUiShellRuntime = "";
        boolean sysUiG2Ready;
        String sysUiActivePkg = "";
        String sysUiRingLogs = "";
        String lspFilteredLogs = "";
        final List<AppDiagItem> appItems = new ArrayList<>();
    }

    private static final class AppDiagItem {
        final String pkg;
        final String label;
        final boolean installed;
        final boolean pipAllowed;
        final boolean overridden;
        final boolean fallbackPip;

        AppDiagItem(String pkg, String label, boolean installed, boolean pipAllowed,
                boolean overridden, boolean fallbackPip) {
            this.pkg = pkg;
            this.label = label;
            this.installed = installed;
            this.pipAllowed = pipAllowed;
            this.overridden = overridden;
            this.fallbackPip = fallbackPip;
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ThemePalette palette;
    private PackageManager pm;

    private FrameLayout navBarContainer;
    private View navBarBgView;
    private TextView compactTitleView;
    private View navHairlineView;
    private ScrollView scrollView;
    private LinearLayout bodyLayout;

    // Summary banner views
    private View summaryDotView;
    private TextView summaryTitleView;
    private TextView summarySubtitleView;

    // 4-Layer topology container
    private LinearLayout topologyContainer;

    // Log preview
    private TextView logPreviewTv;
    private boolean sanitizePackages = true;
    private volatile DiagReport currentReport = new DiagReport();
    private volatile boolean scanning;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette = ThemePalette.of(this);
        pm = getPackageManager();

        buildUi();
        configureEdgeToEdge();
        runDiagnosticsAsync();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_EXPORT_LOG && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String reportText = buildExportText(currentReport, sanitizePackages);
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os != null) {
                    os.write(reportText.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    Toast.makeText(this, "已保存诊断日志", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, "保存失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void configureEdgeToEdge() {
        Window window = getWindow();
        if (window == null) {
            return;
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

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(palette.systemGroupedBackground);

        scrollView = new ScrollView(this);
        scrollView.setClipToPadding(false);
        scrollView.setBackgroundColor(palette.systemGroupedBackground);

        bodyLayout = new LinearLayout(this);
        bodyLayout.setOrientation(LinearLayout.VERTICAL);

        TextView largeTitle = new TextView(this);
        largeTitle.setText("诊断与修复中心");
        largeTitle.setTextColor(palette.label);
        largeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        largeTitle.setTypeface(palette.fontBold);
        largeTitle.setPadding(palette.dp(16), palette.dp(4), palette.dp(16), palette.dp(10));
        bodyLayout.addView(largeTitle);

        // Top Summary Card
        LinearLayout summaryCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        LinearLayout sumRow = new LinearLayout(this);
        sumRow.setOrientation(LinearLayout.VERTICAL);
        sumRow.setPadding(palette.dp(16), palette.dp(14), palette.dp(16), palette.dp(14));

        LinearLayout sumHead = new LinearLayout(this);
        sumHead.setOrientation(LinearLayout.HORIZONTAL);
        sumHead.setGravity(Gravity.CENTER_VERTICAL);

        summaryDotView = new View(this);
        summaryDotView.setBackground(UiDrawables.circle(palette.systemBlue));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(palette.dp(10), palette.dp(10));
        dlp.rightMargin = palette.dp(8);
        sumHead.addView(summaryDotView, dlp);

        summaryTitleView = new TextView(this);
        summaryTitleView.setText("正在执行全链路握手检测…");
        summaryTitleView.setTextColor(palette.label);
        summaryTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_HEADLINE);
        summaryTitleView.setTypeface(palette.fontSemibold);
        sumHead.addView(summaryTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sumRow.addView(sumHead);

        summarySubtitleView = new TextView(this);
        summarySubtitleView.setText(deviceEnvLine());
        summarySubtitleView.setTextColor(palette.secondaryLabel);
        summarySubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        summarySubtitleView.setLineSpacing(palette.dpF(2f), 1.0f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = palette.dp(6);
        sumRow.addView(summarySubtitleView, slp);
        summaryCard.addView(sumRow);
        bodyLayout.addView(summaryCard);

        // 4-Layer Topology Section
        bodyLayout.addView(SettingRows.sectionHeader(this, palette, "全链路分层架构与状态", 16));
        topologyContainer = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        bodyLayout.addView(topologyContainer);
        bodyLayout.addView(SettingRows.sectionFooter(
                this,
                palette,
                "全链路按「模块配置底座 → 系统框架授权 → SystemUI PiP2 接管 → 视频应用执行」上下游协同工作；任意一层异常均可点击对应层右侧按钮对症修复。"));

        // Exportable Logs Section
        bodyLayout.addView(SettingRows.sectionHeader(this, palette, "诊断日志与导出", 12));
        LinearLayout logCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        SettingRows.addSwitchRow(
                logCard,
                palette,
                "导出时脱敏第三方应用包名",
                "分享给他人或上传社区排查时自动隐藏个人已装视频应用名称",
                sanitizePackages,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        sanitizePackages = value;
                        refreshLogPreview();
                    }
                });
        logCard.addView(SettingRows.insetSeparator(this, palette));

        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setPadding(palette.dp(14), palette.dp(10), palette.dp(14), palette.dp(10));
        logPreviewTv = new TextView(this);
        logPreviewTv.setTypeface(Typeface.MONOSPACE);
        logPreviewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        logPreviewTv.setTextColor(palette.secondaryLabel);
        logPreviewTv.setTextIsSelectable(true);
        logPreviewTv.setLineSpacing(palette.dpF(1.5f), 1.0f);
        logPreviewTv.setBackground(UiDrawables.roundRect(palette.searchFill, palette.dpF(8f), 0, 0));
        logPreviewTv.setPadding(palette.dp(10), palette.dp(8), palette.dp(10), palette.dp(8));
        previewBox.addView(logPreviewTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        logCard.addView(previewBox);

        logCard.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(logCard, "保存诊断日志文件 (.log)", palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                launchSaveLogDocument();
            }
        });
        logCard.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(logCard, "通过系统面板分享报告", palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                shareDiagnosticReport();
            }
        });
        logCard.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(logCard, "一键复制完整诊断日志", palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                copyDiagnosticReport();
            }
        });
        bodyLayout.addView(logCard);

        scrollView.addView(bodyLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildCompactNavBar();
        root.addView(navBarContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(44)));

        scrollView.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                updateStickyNavBar(scrollY);
            }
        });

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top;
                int bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                    top = sys.top;
                    bottom = sys.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                int barHeight = palette.dp(44);
                ViewGroup.LayoutParams nlp = navBarContainer.getLayoutParams();
                if (nlp != null && nlp.height != top + barHeight) {
                    nlp.height = top + barHeight;
                    navBarContainer.setLayoutParams(nlp);
                }
                scrollView.setPadding(0, top + barHeight, 0, bottom + palette.dp(28));
                return insets;
            }
        });

        setContentView(root);
    }

    private void buildCompactNavBar() {
        navBarContainer = new FrameLayout(this);
        navBarBgView = new View(this);
        navBarBgView.setBackgroundColor(palette.navBarTranslucent);
        navBarBgView.setAlpha(0f);
        navBarContainer.addView(navBarBgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout inner = new FrameLayout(this);

        TextView backBtn = new TextView(this);
        backBtn.setText("‹ 返回");
        backBtn.setTextColor(palette.systemBlue);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        backBtn.setTypeface(palette.fontRegular);
        backBtn.setGravity(Gravity.CENTER_VERTICAL);
        backBtn.setPadding(palette.dp(14), 0, palette.dp(14), 0);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                finish();
            }
        });
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        blp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        inner.addView(backBtn, blp);

        compactTitleView = new TextView(this);
        compactTitleView.setText("诊断与修复中心");
        compactTitleView.setTextColor(palette.label);
        compactTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_HEADLINE);
        compactTitleView.setTypeface(palette.fontSemibold);
        compactTitleView.setAlpha(0f);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER;
        inner.addView(compactTitleView, tlp);

        TextView recheckBtn = new TextView(this);
        recheckBtn.setText("重新检测");
        recheckBtn.setTextColor(palette.systemBlue);
        recheckBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_SUBHEAD);
        recheckBtn.setTypeface(palette.fontSemibold);
        recheckBtn.setGravity(Gravity.CENTER_VERTICAL);
        recheckBtn.setPadding(palette.dp(14), 0, palette.dp(14), 0);
        recheckBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                runDiagnosticsAsync();
            }
        });
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        inner.addView(recheckBtn, rlp);

        navHairlineView = new View(this);
        navHairlineView.setBackgroundColor(palette.separator);
        navHairlineView.setAlpha(0f);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx());
        hlp.gravity = Gravity.BOTTOM;
        inner.addView(navHairlineView, hlp);

        navBarContainer.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(44), Gravity.BOTTOM));
    }

    private void updateStickyNavBar(int scrollY) {
        if (navBarBgView == null || compactTitleView == null || navHairlineView == null) {
            return;
        }
        int threshold = palette.dp(40);
        float alpha = Math.max(0f, Math.min(1f, (scrollY - palette.dp(8)) / (float) threshold));
        navBarBgView.setAlpha(alpha);
        compactTitleView.setAlpha(alpha);
        navHairlineView.setAlpha(alpha);
    }

    private void runDiagnosticsAsync() {
        if (scanning) {
            return;
        }
        scanning = true;
        summaryDotView.setBackground(UiDrawables.circle(palette.systemBlue));
        summaryTitleView.setText("正在执行全链路握手检测…");

        final DiagReport report = new DiagReport();
        report.selfHook = ModuleStatus.isSelfHookActive();
        report.worldReadable = prefsStore.isWorldReadable();
        report.sysServerLiveProbe = probeSystemServerActive();
        collectTargetAppsStatus(report);

        // Fire non-blocking ordered broadcast handshake to SystemUI
        Intent ping = new Intent(PipConstants.ACTION_DIAG_PING)
                .setPackage(PipConstants.SYSTEMUI_PACKAGE);
        final boolean[] pingFinished = {false};

        BroadcastReceiver resultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (pingFinished[0]) {
                    return;
                }
                pingFinished[0] = true;
                Bundle extras = getResultExtras(true);
                if (getResultCode() == RESULT_OK && extras != null && extras.getBoolean("alive", false)) {
                    report.sysUiAlive = true;
                    report.sysUiVersionCode = extras.getInt("version_code", 0);
                    report.sysUiVersionName = extras.getString("version_name", "");
                    report.sysUiPid = extras.getInt("pid", 0);
                    report.sysUiPrefsReadable = extras.getBoolean("prefs_readable", false);
                    report.sysUiShellSupported = extras.getBoolean("shell_supported", extras.getBoolean("pip2_ready"));
                    report.sysUiShellRuntime = extras.getString("shell_runtime", "");
                    report.sysUiG2Ready = extras.getBoolean("g2_ready", false);
                    report.sysUiActivePkg = extras.getString("active_pkg", "");
                    report.sysUiRingLogs = extras.getString("sysui_logs", "");
                }
                completeDiagnosticsTail(report);
            }
        };

        try {
            sendOrderedBroadcast(ping, null, resultReceiver, mainHandler, RESULT_CANCELED, null, null);
        } catch (Throwable ignored) {
            pingFinished[0] = true;
            completeDiagnosticsTail(report);
        }

        // Guard timeout in case SystemUI is running an older version without ACTION_DIAG_PING handler
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!pingFinished[0]) {
                    pingFinished[0] = true;
                    completeDiagnosticsTail(report);
                }
            }
        }, 420L);
    }

    private void completeDiagnosticsTail(final DiagReport report) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String lspLogs = ShellRepairHelper.readFilteredLsposedLogs(45);
                report.lspFilteredLogs = lspLogs;
                if (!lspLogs.isEmpty() && lspLogs.contains("[SysSrv]")) {
                    report.sysServerLogActive = true;
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        scanning = false;
                        currentReport = report;
                        renderDiagnostics(report);
                    }
                });
            }
        });
    }

    private boolean probeSystemServerActive() {
        try {
            // DiagnosticsActivity does NOT declare supportsPictureInPicture="true".
            // SystemServerAspectHook intercepts DiagnosticsActivity's call cleanly with no exception;
            // stock system_server throws IllegalStateException.
            setPictureInPictureParams(new PictureInPictureParams.Builder().build());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void collectTargetAppsStatus(DiagReport report) {
        Set<String> pkgs = new LinkedHashSet<>();
        pkgs.add(PipConstants.BILI_PACKAGE);
        pkgs.addAll(prefsStore.getOverriddenPackages());

        AppOpsManager aom = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        for (String pkg : pkgs) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            boolean installed = false;
            String label = pkg;
            boolean pipAllowed = true;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                installed = true;
                CharSequence cs = ai.loadLabel(pm);
                if (cs != null && cs.length() > 0) {
                    label = cs.toString().trim();
                }
                if (aom != null) {
                    int mode = (Build.VERSION.SDK_INT >= 29)
                            ? aom.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, ai.uid, pkg)
                            : aom.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, ai.uid, pkg);
                    pipAllowed = (mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT);
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                installed = false;
            } catch (Throwable ignored) {}

            PipConfig cfg = prefsStore.getConfigForPackage(pkg);
            if (!installed && !PipConstants.BILI_PACKAGE.equals(pkg) && !cfg.hasAppOverride) {
                continue;
            }
            report.appItems.add(new AppDiagItem(
                    pkg, label, installed, pipAllowed, cfg.hasAppOverride, cfg.fallbackNativePip));
        }
    }

    private void renderDiagnostics(DiagReport r) {
        boolean l1Ok = r.selfHook && r.worldReadable;
        boolean l2Needed = prefsStore.getGlobalConfig().unlockAspectRatio || hasAnyFallbackPip(r);
        boolean l2Ok = r.sysServerLiveProbe || r.sysServerLogActive;
        boolean l3Fresh = r.sysUiAlive && r.sysUiVersionCode == PipConstants.MODULE_VERSION_CODE && r.sysUiShellSupported;
        boolean l4Ok = allInstalledAppsPipAllowed(r);

        int issues = 0;
        if (!l1Ok) issues++;
        if (l2Needed && !l2Ok) issues++;
        if (!l3Fresh) issues++;
        if (!l4Ok) issues++;

        if (issues == 0) {
            summaryDotView.setBackground(UiDrawables.circle(palette.systemGreen));
            summaryTitleView.setText("全链路 4 层协同正常");
        } else {
            summaryDotView.setBackground(UiDrawables.circle(palette.systemOrange));
            summaryTitleView.setText("检测到 " + issues + " 项待修复或重启生效");
        }
        summarySubtitleView.setText(deviceEnvLine() + "\n"
                + (r.sysUiAlive
                ? "SystemUI 内存版本: v" + r.sysUiVersionName + " (" + r.sysUiVersionCode + ") · PID " + r.sysUiPid
                : "SystemUI 未响应。请检查 LSPosed 的系统界面作用域和重启状态。"));

        topologyContainer.removeAllViews();

        // Layer 1: Module & Cross-process Config Base
        String l1Status = l1Ok ? "已激活" : (r.selfHook ? "权限受限" : "未激活");
        int l1Color = l1Ok ? palette.systemGreen : palette.systemOrange;
        String l1Detail = "自身 Hook: " + (r.selfHook ? "正常" : "未注入（请在 LSPosed 勾选画中画增强）")
                + "\n跨进程配置可读性 (0664): " + (r.worldReadable ? "正常" : "受限");
        addTopologyNode(
                "L1",
                "模块与配置底座",
                l1Status,
                l1Color,
                l1Detail,
                "同步配置与边界",
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String note = prefsStore.repairPermissionsAndResync(DiagnosticsActivity.this);
                        Toast.makeText(DiagnosticsActivity.this,
                                "已重新下发配置与边界同步 (" + note + ")", Toast.LENGTH_SHORT).show();
                        runDiagnosticsAsync();
                    }
                });

        addFlowConnector("XSharedPreferences 跨进程只读下发");

        // Layer 2: system_server
        String l2Status;
        int l2Color;
        if (r.sysServerLiveProbe) {
            l2Status = "已就绪 (v1.6.0)";
            l2Color = palette.systemGreen;
        } else if (r.sysServerLogActive) {
            l2Status = "已挂载旧版";
            l2Color = palette.systemBlue;
        } else if (l2Needed) {
            l2Status = "待配置";
            l2Color = palette.systemOrange;
        } else {
            l2Status = "按需未启用";
            l2Color = palette.secondaryLabel;
        }
        String l2Detail = "实时 Binder 探针: " + (r.sysServerLiveProbe
                ? "已拦截（system_server 活跃）"
                : (r.sysServerLogActive ? "检测到旧版日志（核心功能正常）" : "未检测到 system_server 作用域"))
                + "\n职责: 极端宽高比解锁 & 原生 PiP 窗口授权"
                + (l2Needed && !l2Ok ? "\n提示: 请在 LSPosed 勾选「系统框架 (android)」后按系统习惯安排重启" : "");
        addTopologyNode(
                "L2",
                "系统框架层 (system_server)",
                l2Status,
                l2Color,
                l2Detail,
                null,
                false,
                null);

        addFlowConnector("ActivityRecord 窗口权限 & Task 传递");

        // Layer 3: SystemUI PiP2
        String l3Status;
        int l3Color;
        boolean highlightRestart = false;
        if (l3Fresh) {
            l3Status = "实时在线 v" + r.sysUiVersionName;
            l3Color = palette.systemGreen;
        } else if (!r.sysUiAlive) {
            l3Status = "需重启或未勾选";
            l3Color = palette.systemOrange;
            highlightRestart = true;
        } else {
            l3Status = "版本落后 (" + r.sysUiVersionCode + "≠" + PipConstants.MODULE_VERSION_CODE + ")";
            l3Color = palette.systemOrange;
            highlightRestart = true;
        }
        StringBuilder l3Detail = new StringBuilder();
        if (r.sysUiAlive) {
            l3Detail.append("画中画引擎 ").append(r.sysUiShellRuntime.isEmpty()
                            ? (r.sysUiShellSupported ? "等待系统初始化" : "当前固件接口未匹配")
                            : r.sysUiShellRuntime)
                    .append(" · 硬件 G2 圆角: ").append(r.sysUiG2Ready ? "可用" : "降级普通圆角")
                    .append("\nSystemUI 读配置: ").append(r.sysUiPrefsReadable ? "正常" : "不可读");
            if (r.sysUiActivePkg != null && !r.sysUiActivePkg.isEmpty()) {
                l3Detail.append(" · 最近小窗: ").append(r.sysUiActivePkg);
            }
        } else {
            l3Detail.append("未收到 v").append(PipConstants.MODULE_VERSION_NAME).append(" 实时握手应答。\n")
                    .append("若你刚刚升级模块 APK，请点击右侧「重启 SystemUI」令内存热更新（不会重启手机）。");
        }
        addTopologyNode(
                "L3",
                "系统界面层 (SystemUI PiP2)",
                l3Status,
                l3Color,
                l3Detail.toString(),
                "重启 SystemUI",
                highlightRestart,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmRestartSystemUi();
                    }
                });

        addFlowConnector("SurfaceControl Leash 挂接与手势/控件分发");

        // Layer 4: Target Video Apps
        String l4Status = l4Ok ? "状态正常" : "权限受限";
        int l4Color = l4Ok ? palette.systemGreen : palette.systemOrange;
        StringBuilder l4Detail = new StringBuilder();
        for (int i = 0; i < r.appItems.size(); i++) {
            AppDiagItem item = r.appItems.get(i);
            if (i > 0) {
                l4Detail.append('\n');
            }
            l4Detail.append(item.label).append(" (").append(item.pkg).append("): ");
            if (!item.installed) {
                l4Detail.append("未安装");
            } else {
                l4Detail.append("系统PiP=").append(item.pipAllowed ? "允许" : "禁止");
                if (item.overridden) {
                    l4Detail.append(" · 已独立配置");
                }
                if (item.fallbackPip) {
                    l4Detail.append(" · 已开启原生接管");
                }
            }
        }
        if (l4Detail.length() == 0) {
            l4Detail.append("暂无检测到独立配置的视频应用");
        }
        addTopologyNodeWithDualActions(
                "L4",
                "目标视频应用层 (App)",
                l4Status,
                l4Color,
                l4Detail.toString(),
                "强停重载应用",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showForceStopAppChooser(r);
                    }
                },
                "系统 PiP 权限",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        ShellRepairHelper.openSystemPipSettings(DiagnosticsActivity.this, PipConstants.BILI_PACKAGE);
                    }
                });

        refreshLogPreview();
    }

    private void addTopologyNode(
            String layerCode,
            String title,
            String badgeText,
            int badgeColor,
            String detail,
            String actionTitle,
            boolean highlightAction,
            View.OnClickListener actionListener) {
        addTopologyNodeInternal(layerCode, title, badgeText, badgeColor, detail,
                actionTitle, highlightAction, actionListener, null, null);
    }

    private void addTopologyNodeWithDualActions(
            String layerCode,
            String title,
            String badgeText,
            int badgeColor,
            String detail,
            String action1,
            View.OnClickListener l1,
            String action2,
            View.OnClickListener l2) {
        addTopologyNodeInternal(layerCode, title, badgeText, badgeColor, detail,
                action1, false, l1, action2, l2);
    }

    private void addTopologyNodeInternal(
            String layerCode,
            String title,
            String badgeText,
            int badgeColor,
            String detail,
            String action1Title,
            boolean highlightAction1,
            View.OnClickListener action1Listener,
            String action2Title,
            View.OnClickListener action2Listener) {
        LinearLayout node = new LinearLayout(this);
        node.setOrientation(LinearLayout.VERTICAL);
        node.setPadding(palette.dp(16), palette.dp(12), palette.dp(16), palette.dp(12));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView layerPill = new TextView(this);
        layerPill.setText(layerCode);
        layerPill.setTextColor(palette.systemBlue);
        layerPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_CAPTION);
        layerPill.setTypeface(palette.fontBold);
        layerPill.setBackground(UiDrawables.roundRect(palette.tagBlueBg, palette.dpF(6f), 0, 0));
        layerPill.setPadding(palette.dp(7), palette.dp(2), palette.dp(7), palette.dp(2));
        LinearLayout.LayoutParams lplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lplp.rightMargin = palette.dp(8);
        topRow.addView(layerPill, lplp);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextColor(palette.label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        titleTv.setTypeface(palette.fontSemibold);
        topRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View dot = new View(this);
        dot.setBackground(UiDrawables.circle(badgeColor));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(palette.dp(7), palette.dp(7));
        dlp.rightMargin = palette.dp(5);
        topRow.addView(dot, dlp);

        TextView statusTv = new TextView(this);
        statusTv.setText(badgeText);
        statusTv.setTextColor(badgeColor);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        statusTv.setTypeface(palette.fontSemibold);
        topRow.addView(statusTv);

        node.addView(topRow);

        TextView detailTv = new TextView(this);
        detailTv.setText(detail);
        detailTv.setTextColor(palette.secondaryLabel);
        detailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        detailTv.setLineSpacing(palette.dpF(2f), 1.0f);
        LinearLayout.LayoutParams dtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtlp.topMargin = palette.dp(6);
        dtlp.leftMargin = palette.dp(28);
        node.addView(detailTv, dtlp);

        if (action1Title != null && action1Listener != null) {
            LinearLayout btnBar = new LinearLayout(this);
            btnBar.setOrientation(LinearLayout.HORIZONTAL);
            btnBar.setGravity(Gravity.START);
            LinearLayout.LayoutParams bblp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bblp.topMargin = palette.dp(8);
            bblp.leftMargin = palette.dp(28);

            btnBar.addView(makeActionPill(action1Title, highlightAction1, action1Listener));
            if (action2Title != null && action2Listener != null) {
                TextView p2 = makeActionPill(action2Title, false, action2Listener);
                LinearLayout.LayoutParams p2lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                p2lp.leftMargin = palette.dp(8);
                btnBar.addView(p2, p2lp);
            }
            node.addView(btnBar, bblp);
        }

        topologyContainer.addView(node);
    }

    private TextView makeActionPill(String text, boolean primaryHighlight, final View.OnClickListener listener) {
        TextView btn = new TextView(this);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        btn.setTypeface(palette.fontSemibold);
        if (primaryHighlight) {
            btn.setTextColor(palette.systemOrange);
            btn.setBackground(UiDrawables.roundRect(palette.tagOrangeBg, palette.dpF(8f), 0, 0));
        } else {
            btn.setTextColor(palette.systemBlue);
            btn.setBackground(UiDrawables.roundRect(palette.tagBlueBg, palette.dpF(8f), 0, 0));
        }
        btn.setPadding(palette.dp(12), palette.dp(6), palette.dp(12), palette.dp(6));
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                listener.onClick(v);
            }
        });
        return btn;
    }

    private void addFlowConnector(String relationText) {
        LinearLayout conn = new LinearLayout(this);
        conn.setOrientation(LinearLayout.HORIZONTAL);
        conn.setGravity(Gravity.CENTER_VERTICAL);
        conn.setPadding(palette.dp(26), palette.dp(2), palette.dp(16), palette.dp(2));

        View stem = new View(this);
        stem.setBackgroundColor(palette.separator);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(palette.dp(2), palette.dp(22));
        stLp.rightMargin = palette.dp(10);
        conn.addView(stem, stLp);

        TextView relTv = new TextView(this);
        relTv.setText("↓ " + relationText);
        relTv.setTextColor(palette.tertiaryLabel);
        relTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_CAPTION);
        conn.addView(relTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        topologyContainer.addView(conn);
    }

    private void confirmRestartSystemUi() {
        new AlertDialog.Builder(this)
                .setTitle("重启 SystemUI 进程")
                .setMessage("仅重启「系统界面 (com.android.systemui)」以立即加载最新版画中画增强，绝不会重启手机或系统框架。\n\n屏幕可能短暂黑屏 1–2 秒后自动恢复，确认继续？")
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton("仅重启 SystemUI", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        summaryDotView.setBackground(UiDrawables.circle(palette.systemBlue));
                        summaryTitleView.setText("正在重启 SystemUI 并等待重新握手…");
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final ShellRepairHelper.CmdResult res = ShellRepairHelper.restartSystemUiOnly();
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!res.ok) {
                                            Toast.makeText(DiagnosticsActivity.this,
                                                    "未获取到 Root 权限，请在系统设置或 LSPosed 中手动重启系统界面",
                                                    Toast.LENGTH_LONG).show();
                                            runDiagnosticsAsync();
                                            return;
                                        }
                                        mainHandler.postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                runDiagnosticsAsync();
                                            }
                                        }, 2800L);
                                    }
                                });
                            }
                        });
                    }
                })
                .show();
    }

    private void showForceStopAppChooser(DiagReport r) {
        final List<AppDiagItem> installed = new ArrayList<>();
        for (AppDiagItem item : r.appItems) {
            if (item.installed) {
                installed.add(item);
            }
        }
        if (installed.isEmpty()) {
            Toast.makeText(this, "未找到已安装的目标视频应用", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[installed.size()];
        for (int i = 0; i < installed.size(); i++) {
            labels[i] = installed.get(i).label + " (" + installed.get(i).pkg + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle("选择要强停重载的视频应用")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final AppDiagItem chosen = installed.get(which);
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final ShellRepairHelper.CmdResult res = ShellRepairHelper.forceStopPackage(chosen.pkg);
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (res.ok) {
                                            Toast.makeText(DiagnosticsActivity.this,
                                                    "已强停重载 " + chosen.label, Toast.LENGTH_SHORT).show();
                                            runDiagnosticsAsync();
                                        } else {
                                            Toast.makeText(DiagnosticsActivity.this,
                                                    "无 Root 强停权限，已为你打开系统应用详情页",
                                                    Toast.LENGTH_SHORT).show();
                                            ShellRepairHelper.openAppDetailsSettings(DiagnosticsActivity.this, chosen.pkg);
                                        }
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void refreshLogPreview() {
        if (logPreviewTv == null) {
            return;
        }
        String full = buildExportText(currentReport, sanitizePackages);
        String[] lines = full.split("\n");
        StringBuilder sb = new StringBuilder();
        int max = Math.min(28, lines.length);
        for (int i = 0; i < max; i++) {
            sb.append(lines[i]).append('\n');
        }
        if (lines.length > max) {
            sb.append("... (共 ").append(lines.length).append(" 行，点击下方按钮导出/分享完整日志)");
        }
        logPreviewTv.setText(sb.toString().trim());
    }

    private String buildExportText(DiagReport r, boolean maskThirdPartyPkgs) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("=== ColorPiP Full-Chain Diagnostic Report ===\n");
        sb.append("GeneratedAt: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())).append('\n');
        sb.append("Module: v").append(PipConstants.MODULE_VERSION_NAME)
                .append(" (code=").append(PipConstants.MODULE_VERSION_CODE).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        DisplayMetrics dm = getResources().getDisplayMetrics();
        sb.append("Display: ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                .append(" density=").append(dm.density).append('\n');

        sb.append("\n[1] 4-Layer Chain Status\n");
        sb.append("L1 SelfHook=").append(r.selfHook)
                .append(", PrefsWorldReadable=").append(r.worldReadable).append('\n');
        sb.append("L2 SystemServerProbe=").append(r.sysServerLiveProbe)
                .append(", LogDetected=").append(r.sysServerLogActive).append('\n');
        sb.append("L3 SystemUIAlive=").append(r.sysUiAlive)
                .append(", Version=").append(r.sysUiVersionName).append(" (").append(r.sysUiVersionCode).append(')')
                .append(", PID=").append(r.sysUiPid)
                .append(", ShellSupported=").append(r.sysUiShellSupported)
                .append(", ShellRuntime=").append(r.sysUiShellRuntime)
                .append(", G2Corner=").append(r.sysUiG2Ready)
                .append(", SysUIPrefs=").append(r.sysUiPrefsReadable).append('\n');
        sb.append("L4 TargetApps:\n");
        for (AppDiagItem item : r.appItems) {
            String p = maskPackageIfNeeded(item.pkg, maskThirdPartyPkgs);
            sb.append("  - ").append(p)
                    .append(" installed=").append(item.installed)
                    .append(" pipAllowed=").append(item.pipAllowed)
                    .append(" override=").append(item.overridden)
                    .append(" fallbackPip=").append(item.fallbackPip)
                    .append('\n');
        }

        sb.append("\n[2] Global Config Snapshot\n");
        PipConfig g = prefsStore.getGlobalConfig();
        sb.append("enabled=").append(g.globalEnabled)
                .append(" corner=").append(g.cornerRadiusDp).append("dp")
                .append(" width=[").append(g.minWidthPct).append(',').append(g.defaultWidthPct).append(',').append(g.maxWidthPct).append("]%")
                .append(" rememberSize=").append(g.rememberPipSize)
                .append(" margin=").append(g.edgeMarginDp).append("dp\n");
        sb.append("doubleTapMode=").append(g.doubleTapMode)
                .append(" menuStyle=").append(g.menuStyle)
                .append(" menuTimeoutMs=").append(g.menuTimeoutMs)
                .append(" seekStep=").append(g.seekStepSec).append("s")
                .append(" spring=").append(g.springPreset)
                .append(" freeFloat=").append(g.freeFloat)
                .append(" unlockAR=").append(g.unlockAspectRatio).append('\n');

        sb.append("\n[3] In-Memory Ring Events\n");
        String uiRing = DiagLogBuffer.dump();
        if (!uiRing.isEmpty()) {
            sb.append("--- App/UI ---\n").append(maskTextPackagesIfNeeded(uiRing, r, maskThirdPartyPkgs)).append('\n');
        }
        if (r.sysUiRingLogs != null && !r.sysUiRingLogs.isEmpty()) {
            sb.append("--- SystemUI ---\n").append(maskTextPackagesIfNeeded(r.sysUiRingLogs, r, maskThirdPartyPkgs)).append('\n');
        }
        if (r.lspFilteredLogs != null && !r.lspFilteredLogs.isEmpty()) {
            sb.append("\n[4] LSPosed Filtered [ColorPiP] Logs\n");
            sb.append(maskTextPackagesIfNeeded(r.lspFilteredLogs, r, maskThirdPartyPkgs)).append('\n');
        }
        return sb.toString();
    }

    private String maskPackageIfNeeded(String pkg, boolean mask) {
        if (!mask || pkg == null || pkg.isEmpty()
                || "android".equals(pkg)
                || PipConstants.SYSTEMUI_PACKAGE.equals(pkg)
                || PipConstants.MODULE_PACKAGE.equals(pkg)
                || PipConstants.BILI_PACKAGE.equals(pkg)) {
            return pkg;
        }
        return "app_" + Integer.toHexString(pkg.hashCode() & 0xFFFF);
    }

    private String maskTextPackagesIfNeeded(String text, DiagReport r, boolean mask) {
        if (!mask || text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        Map<String, ?> all = prefsStore.raw().getAll();
        if (all != null) {
            for (String pkg : prefsStore.getOverriddenPackages()) {
                String masked = maskPackageIfNeeded(pkg, true);
                if (!masked.equals(pkg)) {
                    out = out.replace(pkg, masked);
                }
            }
        }
        for (AppDiagItem item : r.appItems) {
            String masked = maskPackageIfNeeded(item.pkg, true);
            if (!masked.equals(item.pkg)) {
                out = out.replace(item.pkg, masked);
            }
        }
        return out;
    }

    private void launchSaveLogDocument() {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "ColorPiP-Diag-v" + PipConstants.MODULE_VERSION_NAME + "-" + ts + ".log");
        try {
            startActivityForResult(intent, REQ_EXPORT_LOG);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器，已复制到剪贴板", Toast.LENGTH_SHORT).show();
            copyDiagnosticReport();
        }
    }

    private void shareDiagnosticReport() {
        String text = buildExportText(currentReport, sanitizePackages);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "ColorPiP v" + PipConstants.MODULE_VERSION_NAME + " 诊断日志");
        send.putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(send, "分享诊断日志"));
        } catch (Throwable t) {
            copyDiagnosticReport();
        }
    }

    private void copyDiagnosticReport() {
        String text = buildExportText(currentReport, sanitizePackages);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ColorPiP Diagnostics", text));
            Toast.makeText(this, "已复制全链路诊断日志", Toast.LENGTH_SHORT).show();
        }
    }

    private void addActionRow(LinearLayout card, String title, int textColor, View.OnClickListener listener) {
        TextView row = new TextView(this);
        row.setText(title);
        row.setTextColor(textColor);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        row.setTypeface(palette.fontRegular);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        row.setMinimumHeight(palette.dp(46));
        row.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(10));
        row.setOnClickListener(listener);
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private String deviceEnvLine() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int shortEdge = Math.min(dm.widthPixels, dm.heightPixels);
        int longEdge = Math.max(dm.widthPixels, dm.heightPixels);
        return Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                + " · " + shortEdge + "×" + longEdge + " · APK v" + PipConstants.MODULE_VERSION_NAME;
    }

    private boolean hasAnyFallbackPip(DiagReport r) {
        for (AppDiagItem item : r.appItems) {
            if (item.fallbackPip) {
                return true;
            }
        }
        return false;
    }

    private boolean allInstalledAppsPipAllowed(DiagReport r) {
        for (AppDiagItem item : r.appItems) {
            if (item.installed && !item.pipAllowed) {
                return false;
            }
        }
        return true;
    }
}
