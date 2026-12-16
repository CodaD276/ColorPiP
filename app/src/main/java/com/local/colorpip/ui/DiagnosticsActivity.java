package com.local.colorpip.ui;

import android.app.AppOpsManager;
import android.app.PictureInPictureParams;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.ControlSource;
import com.local.colorpip.core.DiagLogBuffer;
import com.local.colorpip.core.ModuleStatus;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe;
import com.local.colorpip.core.ShellRepairHelper;
import com.local.colorpip.core.PrefsStore;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen iOS Inset-Grouped Diagnostics & Repair Center featuring a 4-layer
 * full-chain architecture topology, live SystemUI handshake, zero-root system_server
 * probe, inline process-level repairs, and sanitized log export.
 */
public class DiagnosticsActivity extends AppearanceActivity {

    private static final String EXTRA_PAGE = "diagnostics_page";
    private static final String CONTROLS = "controls";
    private static final String FEEDBACK = "feedback";

    static void openControls(Context host) {
        host.startActivity(new Intent(host, DiagnosticsActivity.class).putExtra(EXTRA_PAGE, CONTROLS));
    }

    static void openFeedback(Context host) {
        host.startActivity(new Intent(host, DiagnosticsActivity.class).putExtra(EXTRA_PAGE, FEEDBACK));
    }

    static final long SCAN_TIMEOUT_MS = 2500L;
    private static final int REQ_EXPORT_LOG = 4001;

    static final class DiagReport {
        boolean selfHook;
        Boolean worldReadable;
        boolean sysServerLiveProbe;
        boolean sysServerLogActive;
        SystemUiStatus systemUi = SystemUiStatus.OFFLINE;
        String optics;
        boolean sysUiAlive;
        int sysUiVersionCode;
        String sysUiVersionName = "";
        Boolean sysUiPrefsReadable, sysUiShellSupported, sysUiG2Ready;
        Boolean expandSupported, menuAttached, menuUsed, customCloseSupported;
        String sysUiShellRuntime = "";
        String systemUiPackage = "?", launcherPackage = "?";
        String lspFilteredLogs = "";
        final List<AppDiagItem> appItems = new ArrayList<>();
        final LinkedHashMap<String, ProcessProbe.Reply> processes = new LinkedHashMap<>();
        int appLookupError;

        ControlSource controls = ControlSource.UNKNOWN;

        int systemLabel() {
            return systemUi.label;
        }

        String feedback() {
            return DiagnosticEvidence.feedback(this);
        }

        void readSystemUi(boolean success, Bundle extras) {
            readSystemUi(SystemUiStatus.from(success, extras), extras);
        }

        void readSystemUi(SystemUiStatus status, Bundle extras) {
            systemUi = status;
            sysUiAlive = extras != null && status != SystemUiStatus.OFFLINE;
            Bundle data = sysUiAlive ? extras : Bundle.EMPTY;
            controls = ControlSource.parse(data.getString(ControlSource.KEY));
            optics = data.getString("optics_status");
            sysUiVersionCode = data.getInt("version_code", 0);
            sysUiVersionName = data.getString("version_name", "").trim();
            sysUiPrefsReadable = SystemUiStatus.flag(data, "prefs_readable");
            sysUiShellSupported = SystemUiStatus.shellSupported(data);
            expandSupported = SystemUiStatus.flag(data, "expand_supported");
            menuAttached = SystemUiStatus.flag(data, "menu_attached");
            menuUsed = SystemUiStatus.flag(data, "menu_used");
            customCloseSupported = SystemUiStatus.flag(data, "custom_close_supported");
            sysUiShellRuntime = SystemUiStatus.engine(data);
            sysUiG2Ready = SystemUiStatus.flag(data, "g2_ready");
        }
    }

    static final class AppDiagItem {
        final String pkg;
        final String label;
        final boolean installed;
        final Boolean pipAllowed;
        final boolean overridden;
        final boolean fallbackPip;
        final BiliCompatibility support;

        boolean isPlayerTarget() {
            return installed && (PipConstants.isBiliFamilyPackage(pkg) || overridden)
                    && !DiagnosticEvidence.FRAMEWORK.equals(pkg) && !DiagnosticEvidence.LAUNCHER.equals(pkg)
                    && !PipConstants.SYSTEMUI_PACKAGE.equals(pkg) && !PipConstants.MODULE_PACKAGE.equals(pkg);
        }

        AppDiagItem(String pkg, String label, boolean installed, Boolean pipAllowed,
                boolean overridden, boolean fallbackPip, BiliCompatibility support) {
            this.support = support;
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

    private LinearLayout summaryCard, versionComparison, versionPair, evidenceCard, repairs;
    private OrbitView summaryRing;
    private TextView summaryTitleView, summarySubtitleView, versionReason, recheck;
    private DiagnosticRoute topologyContainer;
    private Runnable loadRepairs;
    private String pendingPage;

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

        pendingPage = savedInstanceState == null ? getIntent().getStringExtra(EXTRA_PAGE)
                : savedInstanceState.getString(EXTRA_PAGE);
        buildUi();
        configureEdgeToEdge();
    }

    // Returning directly from a player is an opportunity to query it before
    // background freezing. Do not wake players, poll, or rescan on dialog focus.
    @Override protected void onStart() {
        super.onStart();
        runDiagnosticsAsync();
    }

    @Override protected void onStop() {
        activeScan = null;
        scanning = false;
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(EXTRA_PAGE, pendingPage);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        if (!scanning) openPendingPage();
    }

    private void openPendingPage() {
        if (pendingPage == null || !resumed) return;
        String target = pendingPage;
        pendingPage = null;
        if (CONTROLS.equals(target)) showControls(currentReport);
        else if (FEEDBACK.equals(target)) previewFeedback(currentReport);
    }

    private boolean resumed;

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        activeScan = null;
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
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
                    Toast.makeText(this, getString(R.string.diagnostic_saved), Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, getString(R.string.save_failure) + t.getMessage(), Toast.LENGTH_SHORT).show();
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

    private LinearLayout.LayoutParams margins(int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(palette.unit(4), palette.dp(gap), palette.unit(4), 0);
        return lp;
    }

    private TextView title() {
        TextView title = StudioChrome.label(this, palette, getString(R.string.diag_title), 20, palette.label);
        title.setTypeface(palette.fontSheet);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        title.setPadding(palette.unit(5), 0, palette.dp(64), 0);
        title.setAutoSizeTextTypeUniformWithConfiguration(palette.dp(13), palette.dp(21),
                1, TypedValue.COMPLEX_UNIT_PX);
        return title;
    }

    private TextView caption(int sp, int color) {
        TextView view = new TextView(this);
        view.setTextSize(sp);
        view.setTypeface(palette.fontRegular);
        view.setTextColor(color);
        return view;
    }

    private void disclosure(int label, View content, Runnable onExpand) {
        TextView button = caption(14, palette.label);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setTypeface(palette.fontMedium);
        button.setMinimumHeight(palette.dp(50));
        button.setPadding(palette.dp(16), palette.dp(10), palette.dp(16), palette.dp(10));
        button.setBackground(UiDrawables.roundRect(palette.secondarySystemGroupedBackground, palette.dp(18), 0, 0));
        button.setText(label);
        button.setCompoundDrawablePadding(palette.dp(8));
        Runnable update = () -> {
            boolean expanded = content.getVisibility() == View.VISIBLE;
            button.setCompoundDrawablesRelative(null, null, StudioChrome.icon(this, palette,
                    expanded ? R.drawable.ic_cp_collapse : R.drawable.ic_cp_down, 17, palette.secondaryLabel), null);
            button.setContentDescription(getString(expanded ? R.string.diag_collapse : R.string.diag_expand, getString(label)));
        };
        content.setVisibility(View.GONE);
        update.run();
        button.setOnClickListener(v -> {
            boolean show = content.getVisibility() == View.GONE;
            if (show && onExpand != null) onExpand.run();
            content.setVisibility(show ? View.VISIBLE : View.GONE);
            update.run();
        });
        bodyLayout.addView(button, margins(12));
        bodyLayout.addView(content, margins(8));
    }

    private void buildUi() {
        FrostFrame root = new FrostFrame(this);
        StudioChrome.addSky(root, palette);
        scrollView = new ScrollView(this);
        scrollView.setClipToPadding(false);
        scrollView.setBackgroundColor(palette.sheetBackground);

        bodyLayout = new LinearLayout(this);
        bodyLayout.setOrientation(LinearLayout.VERTICAL);
        bodyLayout.addView(new android.widget.Space(this), new LinearLayout.LayoutParams(-1, palette.dp(56)));

        summaryCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        summaryCard.setOrientation(LinearLayout.HORIZONTAL);
        summaryCard.setGravity(Gravity.CENTER_VERTICAL);
        summaryCard.setPadding(palette.dp(16), palette.dp(15), palette.dp(16), palette.dp(15));
        summaryRing = new OrbitView(this);
        summaryRing.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        summaryCard.addView(summaryRing, new LinearLayout.LayoutParams(palette.dp(46), palette.dp(46)));
        LinearLayout summaryLabels = new LinearLayout(this);
        summaryLabels.setOrientation(LinearLayout.VERTICAL);
        summaryTitleView = caption(17, palette.label);
        summaryTitleView.setTypeface(palette.fontSemibold);
        summaryTitleView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        summarySubtitleView = caption(12, palette.secondaryLabel);
        summaryLabels.addView(summaryTitleView);
        summaryLabels.addView(summarySubtitleView);
        LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(0, -2, 1);
        summaryParams.setMarginStart(palette.dp(14));
        summaryCard.addView(summaryLabels, summaryParams);
        bodyLayout.addView(summaryCard, margins(10));

        evidenceCard = new LinearLayout(this);
        evidenceCard.setOrientation(LinearLayout.VERTICAL);
        bodyLayout.addView(evidenceCard, new LinearLayout.LayoutParams(-1, -2));
        versionComparison = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        versionPair = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        evidenceCard.addView(versionComparison, margins(12));
        evidenceCard.addView(versionPair, margins(12));
        versionReason = caption(13, palette.secondaryLabel);
        versionReason.setLineSpacing(palette.dpF(2), 1f);
        versionReason.setPadding(palette.dp(6), 0, palette.dp(6), 0);
        evidenceCard.addView(versionReason, margins(8));

        TextView details = caption(13, palette.secondaryLabel);
        details.setText(R.string.active_versions);
        details.setTypeface(palette.fontSemibold);
        details.setMinimumHeight(palette.dp(44));
        details.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        details.setPadding(palette.dp(6), 0, palette.dp(8), 0);
        details.setCompoundDrawablesRelative(null, null, StudioChrome.icon(this, palette,
                R.drawable.ic_cp_info, 16, palette.secondaryLabel), null);
        details.setOnClickListener(v -> showVersions(currentReport));
        evidenceCard.addView(details, margins(4));
        topologyContainer = new DiagnosticRoute(this, palette);
        evidenceCard.addView(topologyContainer, margins(0));

        LinearLayout check = new LinearLayout(this);
        check.setGravity(Gravity.CENTER);
        check.setMinimumHeight(palette.dp(50));
        check.setPadding(palette.dp(12), palette.dp(10), palette.dp(12), palette.dp(10));
        FacetDrawable.apply(check, palette, 18);
        ImageView reset = new ImageView(this);
        reset.setImageDrawable(StudioChrome.icon(this, palette, R.drawable.ic_cp_restore, 17, Color.WHITE));
        check.addView(reset, new LinearLayout.LayoutParams(palette.dp(17), palette.dp(17)));
        recheck = caption(15, Color.WHITE);
        recheck.setText(R.string.recheck);
        recheck.setTypeface(palette.fontSemibold);
        recheck.setPaddingRelative(palette.dp(8), 0, 0, 0);
        check.addView(recheck);
        check.setOnClickListener(v -> {
            if (!scanning) {
                FacetDrawable.pulse(v);
                runDiagnosticsAsync();
            }
        });
        evidenceCard.addView(check, margins(14));
        evidenceCard.addView(SettingRows.sectionFooter(this, palette, getString(R.string.diag_read_only)));
        evidenceCard.addView(SettingRows.sectionHeader(this, palette, getString(R.string.diag_feedback), 8));
        LinearLayout feedback = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        addActionRow(feedback, getString(R.string.source_controls), palette.label, v -> showControls(currentReport));
        feedback.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(feedback, getString(R.string.feedback_preview), palette.label, v -> previewFeedback(currentReport));
        feedback.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(feedback, getString(R.string.copy_safe), palette.systemBlue,
                v -> copyText(currentReport.feedback(), R.string.safe_copied));
        evidenceCard.addView(feedback);
        evidenceCard.setVisibility(View.GONE);
        repairs = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        disclosure(R.string.diag_repair, repairs, this::populateRepairs);

        LinearLayout logCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        SettingRows.addSwitchRow(
                logCard,
                palette,
                getString(R.string.hide_packages),
                getString(R.string.hide_packages_note),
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
        addActionRow(logCard, getString(R.string.save_report), palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                launchSaveLogDocument();
            }
        });
        logCard.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(logCard, getString(R.string.share_report), palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                shareDiagnosticReport();
            }
        });
        logCard.addView(SettingRows.insetSeparator(this, palette));
        addActionRow(logCard, getString(R.string.copy_report), palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                copyDiagnosticReport();
            }
        });
        disclosure(R.string.diagnostic_export, logCard, null);

        scrollView.addView(bodyLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildCompactNavBar();
        root.pin(scrollView, navBarContainer, palette.dp(15));
        root.addView(navBarContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(56)));

        scrollView.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                root.invalidate();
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
                int barHeight = palette.dp(56);
                ViewGroup.LayoutParams nlp = navBarContainer.getLayoutParams();
                if (nlp != null && nlp.height != top + barHeight) {
                    nlp.height = top + barHeight;
                    navBarContainer.setLayoutParams(nlp);
                }
                int left = insets.getSystemWindowInsetLeft(), right = insets.getSystemWindowInsetRight();
                navBarContainer.setPadding(left, 0, right, 0);
                scrollView.setPadding(left, top, right, bottom + palette.dp(28));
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

        compactTitleView = title();
        inner.addView(compactTitleView, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription(getString(R.string.diag_close));
        close.setOnClickListener(v -> finish());
        ImageView glyph = new ImageView(this);
        glyph.setBackground(UiDrawables.circle(palette.searchFill));
        glyph.setImageDrawable(StudioChrome.icon(this, palette, R.drawable.ic_cp_x, 20, palette.secondaryLabel));
        glyph.setScaleType(ImageView.ScaleType.CENTER);
        close.addView(glyph, new FrameLayout.LayoutParams(palette.dp(34), palette.dp(34), Gravity.CENTER));
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(palette.dp(48), palette.dp(48),
                Gravity.CENTER_VERTICAL | Gravity.END);
        closeLp.setMarginEnd(palette.dp(8));
        inner.addView(close, closeLp);

        navHairlineView = new View(this);
        navHairlineView.setBackgroundColor(palette.separator);
        navHairlineView.setAlpha(0f);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx());
        hlp.gravity = Gravity.BOTTOM;
        inner.addView(navHairlineView, hlp);

        navBarContainer.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(56), Gravity.BOTTOM));
    }

    private void updateStickyNavBar(int scrollY) {
        if (navBarBgView == null || compactTitleView == null || navHairlineView == null) {
            return;
        }
        float alpha = Math.max(0f, Math.min(1f, scrollY / (float) palette.dp(24)));
        navBarBgView.setAlpha(alpha);
        navHairlineView.setAlpha(alpha);
    }

    private void runDiagnosticsAsync() {
        if (scanning || isFinishing() || executor.isShutdown()) {
            return;
        }
        scanning = true;
        summaryRing.setColor(palette.systemBlue);
        summaryRing.setActive(true);
        summaryTitleView.setText(R.string.diag_checking);
        summarySubtitleView.setText(getString(R.string.diag_summary, "Android " + Build.VERSION.RELEASE));
        summaryTitleView.setTextColor(palette.label);
        recheck.setText(R.string.diag_checking);

        activeScan = new Scan();
        activeScan.start();
    }

    // Only the active scan may publish. A timed-out request can still receive its ordered
    // broadcast later, and a slow diagnostic-log read may finish during the next scan.
    private Scan activeScan;

    private final class Scan {
        final DiagReport report = new DiagReport();
        final Runnable deadline = this::publish;
        boolean systemDone, localDone;
        int pending;

        boolean active() {
            return activeScan == this && !isFinishing() && !executor.isShutdown();
        }

        void start() {
            report.appLookupError = R.string.diag_targets_timeout;
            report.selfHook = ModuleStatus.isSelfHookActive();
            mainHandler.postDelayed(deadline, SCAN_TIMEOUT_MS);
            SystemUiStatus.query(DiagnosticsActivity.this, mainHandler, this::finishSystem);
            query(DiagnosticEvidence.FRAMEWORK);
            query(DiagnosticEvidence.LAUNCHER);
            executor.execute(this::readLocal);
        }

        private void finishSystem(SystemUiStatus status, Bundle data) {
            if (!active() || systemDone) return;
            systemDone = true;
            report.readSystemUi(status, data);
            checkDone();
        }

        private void query(String pkg) {
            report.processes.put(pkg, null);
            pending++;
            ProcessProbe.query(DiagnosticsActivity.this, pkg, mainHandler, reply -> {
                if (!active()) return;
                report.processes.put(pkg, reply);
                pending--;
                checkDone();
            });
        }

        private String installedVersion(String pkg) {
            try {
                PackageInfo info = getPackageManager().getPackageInfo(pkg, 0);
                return (info.versionName == null ? "?" : info.versionName) + " (" + info.getLongVersionCode() + ")";
            } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
                return "?";
            }
        }

        private void readLocal() {
            // Never hand the worker a report that the UI may already have published.
            boolean readable = prefsStore.isWorldReadable();
            boolean probe = probeSystemServerActive();
            String systemUi = installedVersion(PipConstants.SYSTEMUI_PACKAGE);
            String launcher = installedVersion(DiagnosticEvidence.LAUNCHER);
            List<AppDiagItem> items = new ArrayList<>();
            try {
                collectTargetAppsStatus(items);
                mainHandler.post(() -> onTargets(systemUi, launcher, readable, probe, items));
            } catch (RuntimeException unavailable) {
                mainHandler.post(() -> onTargets(systemUi, launcher, readable, probe, null));
            }
            String logs = ShellRepairHelper.readFilteredLsposedLogs(45);
            mainHandler.post(() -> {
                if (!active()) return;
                report.lspFilteredLogs = logs;
                report.sysServerLogActive = logs.contains("[SysSrv]");
                localDone = true;
                checkDone();
            });
        }

        private void onTargets(String systemUi, String launcher, boolean readable, boolean probe,
                List<AppDiagItem> items) {
            if (!active()) return;
            report.systemUiPackage = systemUi;
            report.launcherPackage = launcher;
            report.worldReadable = readable;
            report.sysServerLiveProbe = probe;
            report.appLookupError = items == null ? R.string.diag_targets_unavailable : 0;
            if (items == null) return;
            report.appItems.addAll(items);
            for (AppDiagItem item : items) {
                if (item.isPlayerTarget()) query(item.pkg);
            }
        }

        private void checkDone() {
            if (localDone && systemDone && pending == 0) publish();
        }

        private void publish() {
            if (!active()) return;
            activeScan = null;
            mainHandler.removeCallbacks(deadline);
            if (!systemDone) report.systemUi = SystemUiStatus.TIMEOUT;
            if (pending != 0) {
                ProcessProbe.Reply timeout = new ProcessProbe.Reply(ProcessProbe.State.TIMEOUT, "", 0, false);
                report.processes.replaceAll((pkg, reply) -> reply == null ? timeout : reply);
            }
            scanning = false;
            renderDiagnostics(report);
            openPendingPage();
        }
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

    private void collectTargetAppsStatus(List<AppDiagItem> items) {
        Set<String> pkgs = new LinkedHashSet<>();
        pkgs.add(PipConstants.BILI_PACKAGE);
        pkgs.add(PipConstants.BILI_HD_PACKAGE);
        pkgs.add(PipConstants.BILI_IN_PACKAGE);
        pkgs.addAll(prefsStore.getOverriddenPackages());

        AppOpsManager aom = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        for (String pkg : pkgs) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            boolean installed = false;
            String label = pkg;
            Boolean pipAllowed = null;
            BiliCompatibility support = null;
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, 0);
                ApplicationInfo ai = pi.applicationInfo;
                support = BiliCompatibility.from(pi);
                installed = true;
                CharSequence cs = ai.loadLabel(pm);
                if (cs != null && cs.length() > 0) {
                    label = cs.toString().trim();
                }
                if (aom != null) {
                    int mode = (Build.VERSION.SDK_INT >= 29)
                            ? aom.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, ai.uid, pkg)
                            : aom.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, ai.uid, pkg);
                    if (mode != AppOpsManager.MODE_DEFAULT) pipAllowed = mode == AppOpsManager.MODE_ALLOWED;
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                installed = false;
            } catch (Throwable ignored) {}

            PipConfig cfg = prefsStore.getConfigForPackage(pkg);
            if (!installed && !cfg.hasAppOverride) {
                continue;
            }
            items.add(new AppDiagItem(
                    pkg, label, installed, pipAllowed, cfg.hasAppOverride, cfg.fallbackNativePip, support));
        }
    }

    private String opticsLabel(String status) {
        if (status == null) return getString(R.string.optics_idle);
        String prefix = "静态玻璃 · ";
        boolean fallback = status.startsWith(prefix);
        String detail = fallback ? status.substring(prefix.length()) : status;
        int id;
        switch (detail) {
            case "等待小窗": id = R.string.optics_idle; break;
            case "等待首帧": id = R.string.wait_first; break;
            case "SDR · 播放器": id = R.string.sdr_player; break;
            case "无可用画面": id = R.string.no_frame; break;
            case "播放器未响应": id = R.string.unresponsive; break;
            case "系统不支持取样": id = R.string.unsupported_sampling; break;
            case "等待小窗图层": id = R.string.waiting_surface; break;
            case "系统取样接口不可用": id = R.string.unsupported_capture; break;
            case "视频取样已关闭": id = R.string.sampling_disabled; break;
            case "无可用视频区域": id = R.string.no_video; break;
            case "受保护窗口": id = R.string.secure_window; break;
            case "受保护画面": id = R.string.protected_content; break;
            case "无法确认输出属性": id = R.string.unconfirmed_output; break;
            case "播放器 · 无法核实原生首帧，保持输出": id = R.string.keep_first; break;
            case "播放器 · 原生接续未确认，保持输出": id = R.string.keep_output; break;
            case "取样受限或格式未知": id = R.string.capture_restricted; break;
            case "HDR 增益图不可用": id = R.string.no_gainmap; break;
            case "SDR · 系统画面": id = R.string.sdr_task; break;
            case "HDR · 原生视频 · 控件取基础画面": id = R.string.hdr_task; break;
            case "当前系统不支持动态材质": id = R.string.static_only; break;
            case "没有可用画面": id = R.string.no_capture; break;
            case "材质绘制不可用": id = R.string.draw_unavailable; break;
            default: return status;
        }
        return (fallback ? getString(R.string.static_glass) : "") + getString(id);
    }

    private String versionText(String name, int code, boolean showCode) {
        String version = name.isEmpty() ? getString(R.string.unknown) : "v" + name;
        return showCode && code > 0 ? version + " (" + code + ")" : version;
    }

    private void addVersion(LinearLayout target, int label, String value, boolean warn) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(palette.dp(15), palette.dp(12), palette.dp(15), palette.dp(12));
        if (warn) column.setBackground(UiDrawables.customRoundRect(palette.tagOrangeBg, 0, palette.unit(5)));
        TextView name = caption(13, warn ? warningText() : palette.label);
        name.setTypeface(palette.fontMedium);
        name.setText(label);
        column.addView(name);
        TextView version = caption(13, palette.secondaryLabel);
        version.setText(value);
        version.setPadding(0, palette.dp(3), 0, 0);
        column.addView(version);
        boolean pair = target.getOrientation() == LinearLayout.HORIZONTAL;
        target.addView(column, new LinearLayout.LayoutParams(pair ? 0 : -1, pair ? -1 : -2, pair ? 1 : 0));
    }

    private int warningText() {
        return palette.dark ? 0xffffca7e : 0xff8d4800;
    }

    private int statusExplanation(SystemUiStatus result) {
        switch (result) {
            case READY: return R.string.diag_matching;
            case VERSION_MISMATCH: return R.string.diag_reload_ui;
            case OFFLINE: return R.string.diag_retry_ui;
            case TIMEOUT: return R.string.diag_timeout_ui;
            case UNAVAILABLE: return R.string.diag_dispatch_ui;
            case UNKNOWN: return R.string.diag_missing;
            case UNREADABLE: return R.string.diag_prefs;
            case UNSUPPORTED: return R.string.diag_unsupported;
            default: throw new AssertionError(result);
        }
    }

    private void populateRepairs() {
        if (loadRepairs != null) {
            loadRepairs.run();
            loadRepairs = null;
        }
    }

    void renderDiagnostics(DiagReport r) {
        currentReport = r;
        DiagnosticEvidence evidence = new DiagnosticEvidence(this, r);
        evidenceCard.setVisibility(View.VISIBLE);
        boolean l1Ok = Boolean.TRUE.equals(r.worldReadable);
        PipConfig cfg = prefsStore.getGlobalConfig();
        boolean l2Needed = cfg.globalEnabled && (cfg.unlockAspectRatio || hasAnyFallbackPip(r));
        boolean partial = evidence.readinessUnknown || cfg.unlockAspectRatio && evidence.aspectFallback
                || cfg.menuStyle == PipConstants.MENU_STYLE_IOS && Boolean.FALSE.equals(r.expandSupported);
        boolean l2Ok = evidence.frameworkReady;
        boolean l3Fresh = r.systemUi == SystemUiStatus.READY;
        boolean mismatch = r.systemUi == SystemUiStatus.VERSION_MISMATCH;
        boolean l4Ok = allInstalledAppsPipAllowed(r);

        int issues = 0;
        if (!l1Ok) issues++;
        if ((l2Needed && !l2Ok) || evidence.frameworkChanged) issues++;
        if (evidence.launcherChanged) issues++;
        if (!l3Fresh) issues++;
        if (!l4Ok || evidence.playersChanged) issues++;
        boolean changed = evidence.frameworkChanged || evidence.launcherChanged || evidence.playersChanged;

        String issueCount = getString(R.string.issues_count_prefix) + issues + getString(R.string.issues_count_suffix);
        boolean warn = cfg.globalEnabled && (issues > 0 || partial);
        summaryCard.setBackground(UiDrawables.roundRect(warn
                ? (palette.dark ? 0xff473118 : 0xffffefd4) : palette.secondarySystemGroupedBackground,
                palette.unit(5), 0, 0));
        summaryRing.setColor(warn ? warningText() : palette.dark ? palette.systemBlue : palette.secondaryLabel);
        summaryRing.setActive(cfg.globalEnabled && !warn);
        summaryTitleView.setTextColor(warn ? warningText() : palette.label);
        if (!cfg.globalEnabled) summaryTitleView.setText(R.string.disabled);
        else if (!l3Fresh) summaryTitleView.setText(r.systemLabel());
        else if (changed) summaryTitleView.setText(R.string.diag_version_warning);
        else if (partial) summaryTitleView.setText(R.string.diag_partial);
        else if (issues == 0) summaryTitleView.setText(R.string.all_clear);
        else summaryTitleView.setText(issueCount);

        recheck.setText(R.string.recheck);

        boolean showCode = mismatch && r.sysUiVersionCode != PipConstants.MODULE_VERSION_CODE;
        String running = r.sysUiAlive ? versionText(r.sysUiVersionName, r.sysUiVersionCode, showCode)
                : getString(r.systemLabel());
        summarySubtitleView.setText(getString(R.string.diag_summary,
                r.sysUiAlive ? running : "Android " + Build.VERSION.RELEASE));
        versionComparison.removeAllViews();
        versionPair.removeAllViews();
        versionComparison.setVisibility(mismatch ? View.VISIBLE : View.GONE);
        versionPair.setVisibility(mismatch ? View.GONE : View.VISIBLE);
        LinearLayout versions = mismatch ? versionComparison : versionPair;
        android.content.res.Configuration screen = getResources().getConfiguration();
        versions.setOrientation(l3Fresh && screen.screenWidthDp >= 360 && screen.fontScale <= 1.15f
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        addVersion(versions, R.string.version_installed,
                versionText(PipConstants.MODULE_VERSION_NAME, PipConstants.MODULE_VERSION_CODE, showCode), false);
        addVersion(versions, R.string.diag_running, running, !l3Fresh && cfg.globalEnabled);
        String message = getString(!cfg.globalEnabled ? R.string.disabled
                : l3Fresh && changed ? R.string.diag_reload_affected : statusExplanation(r.systemUi));
        if (cfg.globalEnabled && changed) message += "\n" + evidence.reloadAdvice(this);
        versionReason.setText(warn && issues > 1 ? message + " · " + issueCount : message);
        topologyContainer.bind(r, evidence, running, cfg.globalEnabled);

        repairs.removeAllViews();
        loadRepairs = () -> renderRepairs(r, evidence, l1Ok, l2Needed, l3Fresh, mismatch, l4Ok);
        if (repairs.getVisibility() == View.VISIBLE) populateRepairs();
        refreshLogPreview();
    }

    private void renderRepairs(DiagReport r, DiagnosticEvidence evidence, boolean l1Ok, boolean l2Needed,
            boolean l3Fresh, boolean mismatch, boolean l4Ok) {
        TextView environment = caption(12, palette.secondaryLabel);
        environment.setPadding(palette.dp(16), palette.dp(12), palette.dp(16), 0);
        environment.setText(deviceEnvLine());
        repairs.addView(environment);

        // Layer 1: Module & Cross-process Config Base
        String l1Status = getString(r.worldReadable == null ? R.string.unconfirmed
                : l1Ok ? R.string.ok : R.string.restricted);
        int l1Color = l1Ok ? palette.systemGreen : palette.systemOrange;
        String l1Detail = (r.selfHook ? getString(R.string.self_hook) + getString(R.string.ok)
                : getString(R.string.diag_self_optional)) + getString(R.string.readability) + l1Status;
        addTopologyNode(
                "L1",
                getString(R.string.module_and_settings),
                l1Status,
                l1Color,
                l1Detail,
                getString(R.string.sync_settings),
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        PrefsStore.ImportResult result = prefsStore.repairPermissionsAndResync(DiagnosticsActivity.this);
                        if (result == PrefsStore.ImportResult.SAVED)
                            Toast.makeText(DiagnosticsActivity.this, getString(R.string.resynced), Toast.LENGTH_SHORT).show();
                        else reportSave(result);
                        runDiagnosticsAsync();
                    }
                });

        addFlowConnector(getString(R.string.xshared_readonly));

        // Layer 2: system_server
        String l2Status;
        int l2Color;
        if (evidence.frameworkChanged) {
            l2Status = getString(R.string.diag_other_version);
            l2Color = palette.systemOrange;
        } else if (evidence.frameworkReady) {
            l2Status = getString(R.string.ready);
            l2Color = palette.systemGreen;
        } else if (evidence.frameworkUnavailable) {
            l2Status = getString(R.string.cp_not_ready);
            l2Color = palette.systemOrange;
        } else if (r.sysServerLogActive) {
            l2Status = getString(R.string.historic);
            l2Color = palette.systemBlue;
        } else if (l2Needed) {
            l2Status = getString(R.string.diag_ready_unknown);
            l2Color = palette.systemOrange;
        } else {
            l2Status = getString(R.string.optional_disabled);
            l2Color = palette.secondaryLabel;
        }
        String l2Detail = evidence.framework + "\n" + evidence.frameworkCapabilities + getString(R.string.framework_duty)
                + "\n" + getString(R.string.diag_scope);
        addTopologyNode(
                "L2",
                getString(R.string.framework_layer),
                l2Status,
                l2Color,
                l2Detail,
                null,
                false,
                null);

        addFlowConnector(getString(R.string.framework_connector));

        // Layer 3: SystemUI PiP or PiP2
        String l3Status = l3Fresh ? getString(R.string.online_version) + r.sysUiVersionName : getString(r.systemLabel());
        int l3Color = l3Fresh ? palette.systemGreen : palette.systemOrange;
        StringBuilder l3Detail = new StringBuilder();
        if (r.sysUiAlive) {
            l3Detail.append(getString(R.string.pip_engine)).append(r.sysUiShellRuntime.isEmpty()
                            ? getString(R.string.unknown) : r.sysUiShellRuntime)
                    .append(getString(R.string.g2_support)).append(getString(r.sysUiG2Ready == null ? R.string.unknown
                            : r.sysUiG2Ready ? R.string.available : R.string.basic_corners))
                    .append(getString(R.string.sysui_settings)).append(getString(r.sysUiPrefsReadable == null
                            ? R.string.unconfirmed : r.sysUiPrefsReadable ? R.string.ok : R.string.not_readable))
                    .append(getString(R.string.render_summary)).append(opticsLabel(r.optics))
                    .append('\n').append(evidence.menuCapabilities);
            if (!l3Fresh) l3Detail.append('\n');
        }
        if (!l3Fresh) l3Detail.append(getString(statusExplanation(r.systemUi)));
        addTopologyNode(
                "L3",
                getString(R.string.diag_ui_layer),
                l3Status,
                l3Color,
                l3Detail.toString(),
                getString(R.string.restart_sysui),
                mismatch,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmRestartSystemUi();
                    }
                });

        addFlowConnector(getString(R.string.leash_connector));

        // Layer 4: Target Video Apps
        String l4Status = r.appLookupError != 0 ? getString(R.string.diag_unavailable)
                : evidence.playersChanged ? getString(R.string.diag_other_version)
                : r.appItems.isEmpty() ? getString(R.string.no_targets)
                : getString(l4Ok ? R.string.permissions_ok : R.string.check_needed);
        int l4Color = l4Ok && !evidence.playersChanged ? palette.systemGreen : palette.systemOrange;
        StringBuilder l4Detail = new StringBuilder();
        for (int i = 0; i < r.appItems.size(); i++) {
            AppDiagItem item = r.appItems.get(i);
            if (i > 0) {
                l4Detail.append('\n');
            }
            l4Detail.append(item.label).append(" (").append(item.pkg).append("): ");
            if (!item.installed) {
                l4Detail.append(getString(R.string.not_installed));
            } else {
                if (item.support != null) {
                    l4Detail.append(item.support.displayVersion(this)).append(" · ")
                            .append(getString(item.support.result)).append('\n');
                    l4Detail.append(getString(R.string.scope_player_note, item.pkg)).append('\n');
                }
                if (item.isPlayerTarget()) l4Detail.append("ColorPiP · ")
                        .append(evidence.playerStatus(this, item.pkg, r.processes.get(item.pkg))).append('\n');
                l4Detail.append(getString(R.string.pip_permission)).append(item.pipAllowed == null ? getString(R.string.unknown) : item.pipAllowed ? getString(R.string.allowed) : getString(R.string.denied));
                if (item.overridden) {
                    l4Detail.append(getString(R.string.has_profile));
                }
                if (item.installed && item.fallbackPip) {
                    l4Detail.append(getString(R.string.takeover_enabled));
                }
            }
        }
        if (l4Detail.length() == 0) {
            l4Detail.append(getString(r.appLookupError != 0 ? r.appLookupError : R.string.no_profiles));
        } else {
            l4Detail.append("\n\n").append(getString(R.string.diag_scope));
        }
        addTopologyNodeWithDualActions(
                "L4",
                getString(R.string.target_apps),
                l4Status,
                l4Color,
                l4Detail.toString(),
                getString(R.string.restart_apps),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showForceStopAppChooser(r);
                    }
                },
                getString(R.string.manage_pip),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showPipPermissionChooser(r);
                    }
                });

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
            boolean stack = action2Title != null && (getResources().getConfiguration().screenWidthDp < 400
                    || getResources().getConfiguration().fontScale > 1.05f);
            btnBar.setOrientation(stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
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
                if (stack) p2lp.topMargin = palette.dp(8);
                else p2lp.leftMargin = palette.dp(8);
                btnBar.addView(p2, p2lp);
            }
            node.addView(btnBar, bblp);
        }

        repairs.addView(node);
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
        btn.setMinimumHeight(palette.dp(44));
        btn.setGravity(Gravity.CENTER);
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

        repairs.addView(conn);
    }

    private void confirmRestartSystemUi() {
        new StudioSheet(this, palette, getString(R.string.restart_system_ui))
                .note(getString(R.string.restart_system_ui_note))
                .danger(getString(R.string.restart_system_ui_only), () -> {
                    summaryRing.setColor(palette.systemBlue);
                    summaryRing.setActive(true);
                    summaryTitleView.setText(getString(R.string.restarting_system_ui));
                    executor.execute(() -> {
                        ShellRepairHelper.CmdResult result = ShellRepairHelper.restartSystemUiOnly();
                        mainHandler.post(() -> {
                            if (isFinishing() || executor.isShutdown()) return;
                            if (result.ok) mainHandler.postDelayed(this::runDiagnosticsAsync, 2800L);
                            else {
                                Toast.makeText(this, getString(R.string.root_required), Toast.LENGTH_LONG).show();
                                runDiagnosticsAsync();
                            }
                        });
                    });
                }).secondary(getString(R.string.cancel), () -> {}).show();
    }

    private void showPipPermissionChooser(DiagReport report) {
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.manage_pip));
        for (AppDiagItem item : report.appItems) {
            if (!item.installed) continue;
            sheet.option(item.label, R.drawable.ic_cp_apps, item.pkg, false,
                    () -> ShellRepairHelper.openSystemPipSettings(this, item.pkg));
        }
        sheet.secondary(getString(R.string.all_apps), () -> ShellRepairHelper.openSystemPipSettings(this, null)).show();
    }

    private void showForceStopAppChooser(DiagReport r) {
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.stop_video_apps));
        boolean found = false;
        for (AppDiagItem item : r.appItems) {
            if (!item.installed) continue;
            found = true;
            sheet.option(item.label, R.drawable.ic_cp_apps, item.pkg, false, () -> executor.execute(() -> {
                ShellRepairHelper.CmdResult result = ShellRepairHelper.forceStopPackage(item.pkg);
                mainHandler.post(() -> {
                    if (isFinishing() || executor.isShutdown()) return;
                    if (result.ok) {
                        Toast.makeText(this, getString(R.string.stopped_prefix) + item.label, Toast.LENGTH_SHORT).show();
                        runDiagnosticsAsync();
                    } else {
                        Toast.makeText(this, getString(R.string.root_app_details), Toast.LENGTH_SHORT).show();
                        ShellRepairHelper.openAppDetailsSettings(this, item.pkg);
                    }
                });
            }));
        }
        if (found) sheet.secondary(getString(R.string.cancel), () -> {}).show();
        else Toast.makeText(this, getString(R.string.no_target_installed), Toast.LENGTH_SHORT).show();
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
            sb.append(getString(R.string.lines_prefix)).append(lines.length).append(getString(R.string.lines_suffix));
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
        sb.append("Installed SystemUI: ").append(r.systemUiPackage)
                .append(" | Launcher: ").append(r.launcherPackage).append('\n');
        sb.append("Display: ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                .append(" density=").append(dm.density).append('\n');

        sb.append("\n[1] 4-Layer Chain Status\n");
        sb.append("L1 SelfHook=").append(r.selfHook)
                .append(", PrefsWorldReadable=").append(r.worldReadable).append('\n');
        sb.append("L2 SystemServerProbe=").append(r.sysServerLiveProbe)
                .append(", LogDetected=").append(r.sysServerLogActive).append('\n');
        sb.append("L3 SystemUIAlive=").append(r.sysUiAlive)
                .append(", Version=").append(r.sysUiVersionName).append(" (").append(r.sysUiVersionCode).append(')')
                .append(", ShellSupported=").append(r.sysUiShellSupported)
                .append(", ShellRuntime=").append(r.sysUiShellRuntime)
                .append(", G2Corner=").append(r.sysUiG2Ready)
                .append(", SysUIPrefs=").append(r.sysUiPrefsReadable)
                .append(", MenuAttached=").append(r.menuAttached).append(", MenuUsed=").append(r.menuUsed)
                .append(", CustomClose=").append(r.customCloseSupported).append('\n');
        sb.append("L4 TargetApps:\n");
        DiagnosticNames names = new DiagnosticNames(maskThirdPartyPkgs);
        sb.append("SystemUI=").append(r.systemUi).append(" optics=").append(names.mask(opticsLabel(r.optics))).append('\n');
        for (AppDiagItem item : r.appItems) {
            String p = names.mask(item.pkg);
            ProcessProbe.Reply reply = r.processes.get(item.pkg);
            sb.append("  - ").append(p)
                    .append(" installed=").append(item.installed)
                    .append(" pipAllowed=").append(item.pipAllowed)
                    .append(" override=").append(item.overridden)
                    .append(" fallbackPip=").append(item.fallbackPip)
                    .append(reply == null ? "" : reply.videoSummary())
                    .append('\n');
        }

        sb.append("\n[2] Global Config Snapshot\n");
        PipConfig g = prefsStore.getGlobalConfig();
        sb.append("enabled=").append(g.globalEnabled)
                .append(" corner=").append(g.cornerRadiusDp).append("dp")
                .append(" width=[").append(g.minWidthPct).append(',').append(g.defaultWidthPct).append(',').append(g.maxWidthPct).append("]%")
                .append(" rememberSize=").append(g.rememberPipSize)
                .append(" margin=").append(g.relativeEdge ? g.edgeValue / 100f + "%" : g.edgeValue / 10f + "dp")
                .append(" landscape=").append(g.widthPct(0, true)).append('/').append(g.widthPct(1, true))
                .append('/').append(g.widthPct(2, true)).append(g.hasLandscapeSize() ? "% custom" : "% inherited").append('\n');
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
            sb.append("--- App/UI ---\n").append(names.mask(uiRing)).append('\n');
        }
        if (r.lspFilteredLogs != null && !r.lspFilteredLogs.isEmpty()) {
            sb.append("\n[4] LSPosed Filtered [ColorPiP] Logs\n");
            sb.append(names.mask(r.lspFilteredLogs)).append('\n');
        }
        return sb.toString();
    }

    /** Per-report aliases cover unconfigured apps in logs too. Never substitute a package prefix. */
    static final class DiagnosticNames {
        private static final Pattern PACKAGE = Pattern.compile("(?<![\\w.])[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+(?!\\w)");
        private final LinkedHashMap<String,String> aliases = new LinkedHashMap<>();
        private final boolean enabled;
        DiagnosticNames(boolean enabled) { this.enabled = enabled; }

        String mask(String input) {
            if (!enabled || input == null) return input;
            Matcher m = PACKAGE.matcher(input);
            StringBuffer out = new StringBuffer();
            while (m.find()) {
                String value = m.group();
                if (PipConstants.MODULE_PACKAGE.equals(value) || PipConstants.SYSTEMUI_PACKAGE.equals(value)) continue;
                String name = aliases.computeIfAbsent(value, ignored -> "app_" + (aliases.size() + 1));
                m.appendReplacement(out, name);
            }
            m.appendTail(out);
            return out.toString();
        }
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
            Toast.makeText(this, getString(R.string.fallback_clipboard), Toast.LENGTH_SHORT).show();
            copyDiagnosticReport();
        }
    }

    private void shareDiagnosticReport() {
        String text = buildExportText(currentReport, sanitizePackages);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "ColorPiP v" + PipConstants.MODULE_VERSION_NAME + getString(R.string.diagnostics_suffix));
        send.putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(send, getString(R.string.share_log)));
        } catch (Throwable t) {
            copyDiagnosticReport();
        }
    }

    private void showVersions(DiagReport r) {
        DiagnosticEvidence evidence = new DiagnosticEvidence(this, r);
        String runtime = r.sysUiAlive ? versionText(r.sysUiVersionName, r.sysUiVersionCode, true)
                : getString(r.systemLabel());
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.active_versions))
                .note(getString(R.string.same_installed) + " · "
                        + versionText(PipConstants.MODULE_VERSION_NAME, PipConstants.MODULE_VERSION_CODE, true))
                .note("SystemUI · " + runtime + (r.sysUiAlive ? "\n" + getString(r.systemLabel()) : ""))
                .note(getString(R.string.diag_process_pair, evidence.framework, evidence.launcher))
                .note(getString(R.string.diag_player) + "\n" + evidence.playerDetails);
        sheet.note(getString(R.string.diag_component_versions, r.systemUiPackage, r.launcherPackage));
        if (r.systemUi != SystemUiStatus.READY) sheet.note(getString(statusExplanation(r.systemUi)));
        String advice = evidence.reloadAdvice(this);
        if (!advice.isEmpty()) sheet.note(advice);
        sheet.note(getString(R.string.diag_scope)).show();
    }

    private void showControls(DiagReport r) {
        int description = r.controls == ControlSource.COLORPIP ? R.string.source_own
                : r.controls == ControlSource.PLAYER ? R.string.source_player : R.string.source_unknown;
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.source_controls))
                .note(getString(description));
        if (r.sysUiAlive) sheet.note(DiagnosticEvidence.menuCapabilities(this, r));
        sheet.note(getString(R.string.render_summary).trim() + " "
                        + (r.sysUiAlive && r.optics != null ? opticsLabel(r.optics) : getString(R.string.unknown)))
                .note(getString(R.string.source_at_scan))
                .show();
    }

    private void previewFeedback(DiagReport report) {
        String text = report.feedback();
        new StudioSheet(this, palette, getString(R.string.feedback_preview))
                .note(text)
                .note(getString(R.string.safe_fields))
                .primary(getString(R.string.copy_safe), () -> copyText(text, R.string.safe_copied))
                .show();
    }

    private void copyDiagnosticReport() {
        copyText(buildExportText(currentReport, sanitizePackages), R.string.copied_log);
    }

    private void copyText(String text, int message) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ColorPiP Diagnostics", text));
            Toast.makeText(this, getString(message), Toast.LENGTH_SHORT).show();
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
        if (textColor == palette.label) {
            row.setCompoundDrawablesRelative(null, null,
                    StudioChrome.icon(this, palette, R.drawable.ic_cp_right, 15, palette.secondaryLabel), null);
            row.setCompoundDrawablePadding(palette.dp(8));
        }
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
            if (item.installed && item.fallbackPip) {
                return true;
            }
        }
        return false;
    }

    private boolean allInstalledAppsPipAllowed(DiagReport r) {
        boolean checked = false;
        for (AppDiagItem item : r.appItems) {
            if (!item.installed) continue;
            if (!Boolean.TRUE.equals(item.pipAllowed)) return false;
            checked = true;
        }
        return checked;
    }
}
