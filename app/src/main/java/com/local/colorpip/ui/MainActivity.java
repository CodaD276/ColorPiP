package com.local.colorpip.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.local.colorpip.R;
import com.local.colorpip.core.ModuleStatus;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipSizing;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ConfigSignals;
import com.local.colorpip.core.PrefsStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppearanceActivity {

    private enum FilterMode {
        CUSTOM,
        PIP_APPS,
        ALL
    }

    private static final int REQ_BACKUP_EXPORT = 3001;
    private static final int REQ_BACKUP_IMPORT = 3002;

    private static final String[] SPRING_LABELS = {"iOS 丝滑", "干脆", "柔和弹", "原生"};
    private static final String[] MENU_STYLE_LABELS = {"经典排版", "仿 iOS"};
    private static final String[] IOS_RENDER_LABELS = {"偏重视觉", "偏重性能"};
    private static final String[] APPEARANCE_LABELS = {"跟随系统", "浅色", "深色"};
    private static final String[] DOUBLE_TAP_LABELS = {"极值二段", "暂停/续播", "系统原生"};
    private static final int[] MENU_TIMEOUT_VALUES = {1500, 2500, 3500, 5000};
    private static final String[] MENU_TIMEOUT_LABELS = {"1.5 秒", "2.5 秒", "3.5 秒", "5 秒"};

    private static final Set<String> KNOWN_MEDIA_PACKAGES = new HashSet<>(Arrays.asList(
            "tv.danmaku.bili",
            "com.bilibili.app.in",
            "com.mb.android",
            "com.google.android.youtube",
            "com.android.chrome",
            "com.brave.browser",
            "org.mozilla.firefox",
            "org.videolan.vlc",
            "com.mxtech.videoplayer.ad",
            "com.local.colorpip"
    ));

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Drawable> iconCache = new ConcurrentHashMap<>();

    private ThemePalette palette;
    private PackageManager pm;

    private List<AppEntry> allApps = new ArrayList<>();
    private List<AppEntry> filteredApps = new ArrayList<>();

    private FilterMode currentFilter = FilterMode.PIP_APPS;
    private String searchQuery = "";
    private boolean isLoading = true;

    private FrameLayout navBarContainer;
    private View navBarBgView;
    private TextView compactTitleView;
    private View navHairlineView;

    private View statusDotView;
    private TextView statusValueView;
    private TextView diagBadgeView;
    private LinearLayout anomalyBannerCard;
    private TextView anomalyBannerTextView;
    private TextView overrideCountValueView;
    private TextView statusFooterView;
    private TextView appsHeaderView;
    private EditText searchInputView;
    private ImageView searchClearView;
    private int pingGeneration;

    private ListView listView;
    private AppListAdapter listAdapter;
    private int statusBarTopInset;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette = ThemePalette.of(this);
        pm = getPackageManager();

        buildContentView();
        configureEdgeToEdge();
        refreshStatusSection();
        loadAppsAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatusSection();
        if (listAdapter != null && !isLoading) {
            applyFilterAndSort();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_BACKUP_EXPORT) {
            String json = prefsStore.exportToJsonString();
            if (json == null) {
                Toast.makeText(this, "导出配置失败", Toast.LENGTH_SHORT).show();
                return;
            }
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os != null) {
                    os.write(json.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    Toast.makeText(this, "已导出配置备份", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, "导出失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_BACKUP_IMPORT) {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    return;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                    if (baos.size() > 512 * 1024) {
                        Toast.makeText(this, "配置文件过大", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                PrefsStore.ImportResult result = prefsStore.importBackup(raw);
                switch (result) {
                    case SAVED:
                    case SYNC_FAILED:
                        Toast.makeText(this, result == PrefsStore.ImportResult.SAVED
                                ? "已从备份恢复全部配置" : "配置已保存，跨进程同步失败，请在诊断中心重新同步",
                                Toast.LENGTH_LONG).show();
                        recreate();
                        break;
                    case WRITE_FAILED:
                        Toast.makeText(this, "保存失败，已保留原配置", Toast.LENGTH_LONG).show();
                        break;
                    case RESTORE_FAILED:
                        Toast.makeText(this, "存储写入失败，请检查可用空间并核对原配置", Toast.LENGTH_LONG).show();
                        break;
                    default:
                        Toast.makeText(this, "备份格式、版本或设置值无效，原配置未更改", Toast.LENGTH_LONG).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, "导入失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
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

    private void buildContentView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(palette.systemGroupedBackground);

        listView = new ListView(this);
        listView.setId(android.R.id.list);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setClipToPadding(false);
        listView.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        listView.setBackgroundColor(palette.systemGroupedBackground);
        listView.addHeaderView(buildListHeader(), null, false);

        listAdapter = new AppListAdapter();
        listView.setAdapter(listAdapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (isLoading) {
                    return;
                }
                int dataPos = position - listView.getHeaderViewsCount();
                if (dataPos < 0 || dataPos >= filteredApps.size()) {
                    return;
                }
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                openAppConfigSheet(filteredApps.get(dataPos));
            }
        });

        buildCompactNavBar();

        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {}

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                updateStickyNavBar();
            }
        });

        root.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(navBarContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(44)));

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
                statusBarTopInset = top;
                int barHeight = palette.dp(44);
                ViewGroup.LayoutParams nlp = navBarContainer.getLayoutParams();
                if (nlp != null && nlp.height != top + barHeight) {
                    nlp.height = top + barHeight;
                    navBarContainer.setLayoutParams(nlp);
                }
                listView.setPadding(0, top + barHeight, 0, bottom + palette.dp(24));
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
        compactTitleView = new TextView(this);
        compactTitleView.setText(R.string.app_name);
        compactTitleView.setTextColor(palette.label);
        compactTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_HEADLINE);
        compactTitleView.setTypeface(palette.fontSemibold);
        compactTitleView.setAlpha(0f);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER;
        inner.addView(compactTitleView, tlp);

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

    private void updateStickyNavBar() {
        if (navBarBgView == null || compactTitleView == null || navHairlineView == null) {
            return;
        }
        int threshold = palette.dp(44);
        int scrollY = 0;
        if (listView.getChildCount() > 0 && listView.getFirstVisiblePosition() == 0) {
            scrollY = Math.max(0, -listView.getChildAt(0).getTop() + listView.getPaddingTop());
        } else if (listView.getFirstVisiblePosition() > 0) {
            scrollY = threshold * 2;
        }
        float alpha = Math.max(0f, Math.min(1f, (scrollY - palette.dp(10)) / (float) threshold));
        navBarBgView.setAlpha(alpha);
        compactTitleView.setAlpha(alpha);
        navHairlineView.setAlpha(alpha);
    }

    private View buildListHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);

        TextView largeTitle = new TextView(this);
        largeTitle.setText(R.string.app_name);
        largeTitle.setTextColor(palette.label);
        largeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_LARGE_TITLE);
        largeTitle.setTypeface(palette.fontBold);
        largeTitle.setPadding(palette.dp(16), palette.dp(4), palette.dp(16), palette.dp(10));
        header.addView(largeTitle);

        // Highlighted anomaly banner (shown only when SystemUI needs restart or hook is inactive)
        anomalyBannerCard = SettingRows.makeCard(this, palette, palette.tagOrangeBg);
        anomalyBannerCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams abLp = (LinearLayout.LayoutParams) anomalyBannerCard.getLayoutParams();
        abLp.bottomMargin = palette.dp(8);
        anomalyBannerCard.setLayoutParams(abLp);
        anomalyBannerTextView = new TextView(this);
        anomalyBannerTextView.setTextColor(palette.systemOrange);
        anomalyBannerTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_FOOTNOTE);
        anomalyBannerTextView.setTypeface(palette.fontSemibold);
        anomalyBannerTextView.setLineSpacing(palette.dpF(1.5f), 1.0f);
        anomalyBannerTextView.setPadding(palette.dp(14), palette.dp(10), palette.dp(14), palette.dp(10));
        anomalyBannerCard.addView(anomalyBannerTextView);
        anomalyBannerCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                startActivity(new Intent(MainActivity.this, DiagnosticsActivity.class));
            }
        });
        header.addView(anomalyBannerCard);

        // Status & Sandbox section
        header.addView(SettingRows.sectionHeader(this, palette, getString(R.string.section_status), 4));
        LinearLayout statusCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        addStatusRow(statusCard);
        statusCard.addView(SettingRows.insetSeparator(this, palette));
        addDiagnosticsRow(statusCard);
        statusCard.addView(SettingRows.insetSeparator(this, palette));
        addOverrideCountRow(statusCard);
        statusCard.addView(SettingRows.insetSeparator(this, palette));
        addSandboxRow(statusCard);
        header.addView(statusCard);

        statusFooterView = SettingRows.sectionFooter(this, palette, getString(R.string.status_footer_inactive));
        header.addView(statusFooterView);

        header.addView(SettingRows.sectionHeader(this, palette, "外观", 8));
        LinearLayout appearanceCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        SettingRows.addSegmentedRow(appearanceCard, palette, "设置界面外观",
                APPEARANCE_LABELS, appearance(), mode -> {
                    if (mode != appearance()) {
                        prefsStore.putInt(PipConstants.KEY_APPEARANCE, mode);
                        recreate();
                    }
                });
        header.addView(appearanceCard);

        // Global Card 1: Window & Sizing
        DisplayMetrics dm = getResources().getDisplayMetrics();
        PipConfig g = prefsStore.getGlobalConfig();
        header.addView(SettingRows.sectionHeader(this, palette, "窗口与尺寸", 8));
        LinearLayout winCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);

        SettingRows.addSwitchRow(
                winCard,
                palette,
                "启用画中画增强",
                "总开关：关闭后完全交还系统原生画中画处理",
                g.globalEnabled,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_GLOBAL_ENABLED, value);
                        notifySaved();
                    }
                });
        winCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSliderRow(winCard, palette, "连续圆角半径", 0, 36, g.cornerRadiusDp,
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
                        prefsStore.putInt(PipConstants.KEY_CORNER_RADIUS_DP, value);
                    }
                });
        winCard.addView(SettingRows.insetSeparator(this, palette));
        FrameLayout sizePreview = new FrameLayout(this);
        winCard.addView(sizePreview, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, palette.dp(86)));
        View previewWindow = new View(this);
        previewWindow.setBackground(UiDrawables.roundRect(palette.separator, palette.dpF(8f), 0, 0));
        sizePreview.addView(previewWindow);
        sizePreview.setContentDescription("16:9 浮窗大小预览");

        final String warning = "继续缩小可能使弹幕和字幕难以阅读，部分控件可能显示不全或难以点击。";
        final IosSwitchView[] tinySwitch = new IosSwitchView[1];
        final android.widget.SeekBar[] sizes = new android.widget.SeekBar[3];
        final int[] lower = {PipSizing.MIN_PERCENT, PipConstants.MIN_DEFAULT_WIDTH, 65};
        final int normalMinimum = Math.min(75, Math.max(lower[0], (int) Math.ceil(
                previewPipSize(dm, lower[0], g.edgeMarginDp, false)[0] * 100.0
                        / Math.min(dm.widthPixels, dm.heightPixels))));
        final boolean[] allowTiny = {g.allowTinyPip};
        tinySwitch[0] = SettingRows.addSwitchRow(winCard, palette, "允许突破最小尺寸", warning,
                g.allowTinyPip, enabled -> {
                    if (!enabled) {
                        allowTiny[0] = false;
                        prefsStore.putBoolean(PipConstants.KEY_ALLOW_TINY_PIP, false);
                        sizes[0].setMin(normalMinimum - lower[0]);
                        updateSizePreview(previewWindow, dm, sizes[0].getProgress() + lower[0],
                                g.edgeMarginDp, false);
                        return;
                    }
                    new AlertDialog.Builder(this).setTitle("允许突破最小尺寸")
                            .setMessage(warning)
                            .setPositiveButton("允许", (dialog, which) -> {
                                allowTiny[0] = true;
                                prefsStore.putBoolean(PipConstants.KEY_ALLOW_TINY_PIP, true);
                                sizes[0].setMin(0);
                            })
                            .setNegativeButton("取消", (dialog, which) -> tinySwitch[0].setChecked(false, true))
                            .setOnCancelListener(dialog -> tinySwitch[0].setChecked(false, true))
                            .show();
                });
        final int[] upper = {75, PipConstants.MAX_DEFAULT_WIDTH, 100};
        final int[] current = {g.minWidthPct, g.defaultWidthPct, g.maxWidthPct};
        final int[] defaults = {PipConstants.DEFAULT_MIN_WIDTH_PCT,
                PipConstants.DEFAULT_WIDTH_PCT, PipConstants.DEFAULT_MAX_WIDTH_PCT};
        final String[] labels = {"最小浮窗大小", "默认浮窗大小", "最大浮窗大小"};
        final String[] keys = {PipConstants.KEY_MIN_WIDTH_PCT,
                PipConstants.KEY_DEFAULT_WIDTH_PCT, PipConstants.KEY_MAX_WIDTH_PCT};
        for (int i = 0; i < sizes.length; i++) {
            final int index = i;
            winCard.addView(SettingRows.insetSeparator(this, palette));
            sizes[i] = SettingRows.addSliderRow(winCard, palette, labels[i], lower[i], upper[i],
                    current[i], defaults[i], value -> formatPipSize(dm, value, g.edgeMarginDp, allowTiny[0]),
                    value -> {
                        // Move the other size limits only when the selected value crosses them.
                        for (int j = 0; j < sizes.length; j++) {
                            int old = current[j];
                            current[j] = j < index ? Math.min(old, value) : j > index ? Math.max(old, value) : value;
                        }
                        java.util.Map<String, Integer> changes = new java.util.LinkedHashMap<>();
                        for (int j = 0; j < sizes.length; j++) {
                            current[j] = Math.min(upper[j], Math.max(lower[j], current[j]));
                            sizes[j].setProgress(current[j] - lower[j]);
                            changes.put(keys[j], current[j]);
                        }
                        prefsStore.putSizeLimits(changes, keys[index]);
                        updateSizePreview(previewWindow, dm, current[index], g.edgeMarginDp, allowTiny[0]);
                    });
        }
        if (!allowTiny[0]) sizes[0].setMin(normalMinimum - lower[0]);
        updateSizePreview(previewWindow, dm, g.defaultWidthPct, g.edgeMarginDp, allowTiny[0]);
        winCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                winCard,
                palette,
                "连续播放记忆上次尺寸",
                "重新进入画中画时自动沿用上一次调节的窗口大小（调节默认宽度后重置）",
                g.rememberPipSize,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_REMEMBER_PIP_SIZE, value);
                        notifySaved();
                    }
                });
        winCard.addView(SettingRows.insetSeparator(this, palette));
        LinearLayout winAdvGroup = SettingRows.addCollapsibleGroup(
                winCard, palette, "展开边距与比例进阶项 ▾", "收起边距与比例进阶项 ▴");
        winAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSliderRow(winAdvGroup, palette, "贴边安全边距", 0, 20, g.edgeMarginDp,
                PipConstants.DEFAULT_EDGE_MARGIN_DP,
                new SettingRows.ValueFormatter() {
                    @Override
                    public String format(int value) {
                        return value + " dp · " + palette.dp(value) + "px";
                    }
                },
                new SettingRows.IntValueCallback() {
                    @Override
                    public void onValueChanged(int value) {
                        prefsStore.putInt(PipConstants.KEY_EDGE_MARGIN_DP, value);
                    }
                });
        winAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                winAdvGroup,
                palette,
                "解除 2.39:1 极端宽高比限制（进阶）",
                "放宽 9:16 竖屏或 21:9 超宽电影进入原生画中画限制；需勾选「系统框架」生效",
                g.unlockAspectRatio,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_UNLOCK_ASPECT_RATIO, value);
                        notifySaved();
                    }
                });
        header.addView(winCard);
        header.addView(SettingRows.sectionFooter(this, palette, "提示：轻点滑块右侧蓝色数值即可一键复位该项默认值。"));

        // Global Card 2: Gestures & Floating Menu
        header.addView(SettingRows.sectionHeader(this, palette, "手势与悬浮菜单", 10));
        LinearLayout physicsCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        SettingRows.addSegmentedRow(physicsCard, palette, "双击小窗行为", DOUBLE_TAP_LABELS, g.doubleTapMode,
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        prefsStore.putInt(PipConstants.KEY_DOUBLE_TAP_MODE, index);
                        notifySaved();
                    }
                });
        physicsCard.addView(SettingRows.insetSeparator(this, palette));
        final LinearLayout iosRenderGroup = new LinearLayout(this);
        iosRenderGroup.setOrientation(LinearLayout.VERTICAL);
        iosRenderGroup.setVisibility(g.menuStyle == PipConstants.MENU_STYLE_IOS ? View.VISIBLE : View.GONE);
        iosRenderGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSegmentedRow(iosRenderGroup, palette, "仿 iOS 小窗控件外观", APPEARANCE_LABELS,
                prefsStore.raw().getInt(PipConstants.KEY_MENU_APPEARANCE, PipConstants.APPEARANCE_SYSTEM),
                mode -> prefsStore.putInt(PipConstants.KEY_MENU_APPEARANCE, mode));
        iosRenderGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSegmentedRow(iosRenderGroup, palette, "仿 iOS 控件材质", IOS_RENDER_LABELS, g.iosRenderMode,
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        prefsStore.putInt(PipConstants.KEY_IOS_RENDER_MODE, index);
                        notifySaved();
                    }
                });
        SettingRows.addSegmentedRow(iosRenderGroup, palette, "进度条拖动方式",
                new String[]{"固定秒数", "按全片比例"}, prefsStore.raw().getInt(PipConstants.KEY_SCRUB_MODE, PipConstants.DEFAULT_SCRUB_MODE),
                mode -> prefsStore.putInt(PipConstants.KEY_SCRUB_MODE, mode));
        PipGlassProfile.Control blur = PipGlassProfile.Control.BACKDROP_BLUR;
        SettingRows.addSliderRow(iosRenderGroup, palette, blur.label,
                blur.sliderPosition(blur.minValue()), blur.sliderPosition(blur.maxValue()),
                blur.sliderPosition(g.glassProfile.percent(blur)), blur.sliderPosition(blur.defaultValue),
                blur::sliderLabel, position -> prefsStore.putInt(blur.key, blur.rawAtPosition(position)));
        SettingRows.addSwitchRow(iosRenderGroup, palette, "折射和色散",
                "统一控制系统画中画的六个控件，关闭后保留菜单和播放操作", g.videoRefraction,
                value -> {
                    prefsStore.putBoolean(PipConstants.KEY_VIDEO_REFRACTION, value);
                    notifySaved();
                });

        SettingRows.addSegmentedRow(physicsCard, palette, "悬浮窗菜单排版", MENU_STYLE_LABELS, g.menuStyle,
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        prefsStore.putInt(PipConstants.KEY_MENU_STYLE, index);
                        iosRenderGroup.setVisibility(
                                index == PipConstants.MENU_STYLE_IOS ? View.VISIBLE : View.GONE);
                        notifySaved();
                    }
                });
        physicsCard.addView(iosRenderGroup);
        physicsCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(physicsCard, palette, "播完后自动关闭小窗",
                "播放器确认已播完时关闭小窗；暂停、缓冲和继续连播时保留", g.closeOnCompletion,
                value -> prefsStore.putBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION, value));

        physicsCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSegmentedRow(physicsCard, palette, "控件自动隐藏时长", MENU_TIMEOUT_LABELS,
                timeoutIndex(g.menuTimeoutMs),
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        prefsStore.putInt(PipConstants.KEY_MENU_TIMEOUT_MS, MENU_TIMEOUT_VALUES[index]);
                        notifySaved();
                    }
                });
        physicsCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSeekStepRow(physicsCard, palette, "全局默认快进步长", g.seekStepSec, seconds -> {
            prefsStore.putInt(PipConstants.KEY_SEEK_STEP_SEC, seconds);
            notifySaved();
        });
        physicsCard.addView(SettingRows.insetSeparator(this, palette));
        LinearLayout gestureAdvGroup = SettingRows.addCollapsibleGroup(
                physicsCard, palette, "展开拖拽手感与防误触项 ▾", "收起拖拽手感与防误触项 ▴");
        gestureAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSegmentedRow(gestureAdvGroup, palette, "拖拽与回弹手感", SPRING_LABELS, g.springPreset,
                new IosSegmentedControl.OnSegmentSelectedListener() {
                    @Override
                    public void onSegmentSelected(int index) {
                        prefsStore.putInt(PipConstants.KEY_SPRING_PRESET, index);
                        notifySaved();
                    }
                });
        gestureAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                gestureAdvGroup,
                palette,
                "完全自由悬停（关闭横向磁吸）",
                "开启后小窗松手不再强制吸附左右边缘；大窗（≥74%）默认自动居中",
                g.freeFloat,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_FREE_FLOAT, value);
                        notifySaved();
                    }
                });
        gestureAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                gestureAdvGroup,
                palette,
                "禁止底部拖拽关闭小窗",
                "隐藏拖动时底部弹出的大号「×」并禁用磁吸误关；关闭小窗时轻点小窗右上角「×」即可",
                g.disableDragDismiss,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_DISABLE_DRAG_DISMISS, value);
                        notifySaved();
                    }
                });
        gestureAdvGroup.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                gestureAdvGroup,
                palette,
                "iOS 极简菜单快进控制",
                "将画中画中央控制区统一替换为「后退 N 秒 / 暂停 / 快进 N 秒」",
                g.customMenuSeek,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, value);
                        notifySaved();
                    }
                });
        header.addView(physicsCard);

        // Global Card 3: Playback Synergy & Maintenance Backup
        header.addView(SettingRows.sectionHeader(this, palette, "播放协同与配置维护", 14));
        LinearLayout powerCard = SettingRows.makeCard(this, palette, palette.secondarySystemGroupedBackground);
        SettingRows.addSwitchRow(
                powerCard,
                palette,
                "视频帧率低功耗协同",
                "仅对小窗图层软上报实际视频帧率：背景静止时助力 LTPO 降刷省电",
                g.frameRateSynergy,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_FRAME_RATE_SYNERGY, value);
                        notifySaved();
                    }
                });
        powerCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                powerCard,
                palette,
                "小窗压低 HDR 峰值提亮",
                "关闭时保留原生 HDR / 杜比视界；开启后仅在小窗状态抑制刺眼提亮并省电",
                g.suppressHdrHeadroom,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_SUPPRESS_HDR_HEADROOM, value);
                        notifySaved();
                    }
                });
        powerCard.addView(SettingRows.insetSeparator(this, palette));
        SettingRows.addSwitchRow(
                powerCard,
                palette,
                "字幕与弹幕边缘防裁切",
                "默认开启：自动检测并钳位越界字幕及弹幕安全区，避免小窗边缘与圆角裁切",
                g.edgeGuard,
                new SettingRows.BoolValueCallback() {
                    @Override
                    public void onValueChanged(boolean value) {
                        prefsStore.putBoolean(PipConstants.KEY_EDGE_GUARD, value);
                        notifySaved();
                    }
                });
        powerCard.addView(SettingRows.insetSeparator(this, palette));
        LinearLayout backupGroup = SettingRows.addCollapsibleGroup(
                powerCard, palette, "展开配置备份与恢复选项 ▾", "收起配置备份与恢复选项 ▴");
        backupGroup.addView(SettingRows.insetSeparator(this, palette));
        backupGroup.addView(makeCenteredRow("导出全部配置备份 (.json)", palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                launchBackupExport();
            }
        }));
        backupGroup.addView(SettingRows.insetSeparator(this, palette));
        backupGroup.addView(makeCenteredRow("从备份文件恢复配置 (.json)", palette.systemBlue, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                launchBackupImport();
            }
        }));
        backupGroup.addView(SettingRows.insetSeparator(this, palette));
        backupGroup.addView(makeCenteredRow("恢复全局默认配置", palette.systemRed, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                confirmResetGlobalDefaults();
            }
        }));
        powerCard.addView(SettingRows.insetSeparator(this, palette));
        powerCard.addView(makeCenteredRow(getString(R.string.open_source_license), palette.systemBlue,
                view -> showOpenSourceLicense()));
        header.addView(powerCard);

        // App list header, search & filter pills
        appsHeaderView = SettingRows.sectionHeader(this, palette, getString(R.string.section_apps), 16);
        header.addView(appsHeaderView);

        header.addView(buildSearchAndTabs());
        return header;
    }

    private void showOpenSourceLicense() {
        String license = getString(R.string.open_source_summary);
        try (InputStream input = getAssets().open("LICENSE")) {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) text.write(buffer, 0, count);
            license += "\n\n" + new String(text.toByteArray(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ignored) {}
        new AlertDialog.Builder(this).setTitle(R.string.open_source_license).setMessage(license)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void confirmResetGlobalDefaults() {
        new AlertDialog.Builder(this)
                .setTitle("恢复全局默认配置")
                .setMessage("将圆角、缩放范围、手感、菜单控制及帧率 HDR 等全部全局参数重置为出厂推荐值（保留各应用独立配置）？")
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton("恢复默认", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        prefsStore.resetGlobalToDefaults();
                        Toast.makeText(MainActivity.this, "已恢复全局默认配置", Toast.LENGTH_SHORT).show();
                        recreate();
                    }
                })
                .show();
    }

    private void addStatusRow(LinearLayout card) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(palette.dp(46));
        row.setPadding(palette.dp(16), 0, palette.dp(16), 0);

        TextView label = new TextView(this);
        label.setText(R.string.row_module_status);
        label.setTextColor(palette.label);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusDotView = new View(this);
        statusDotView.setBackground(UiDrawables.circle(palette.systemOrange));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(palette.dp(8), palette.dp(8));
        dlp.rightMargin = palette.dp(6);
        row.addView(statusDotView, dlp);

        statusValueView = new TextView(this);
        statusValueView.setTextColor(palette.secondaryLabel);
        statusValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        row.addView(statusValueView);
        card.addView(row);
    }

    private void addDiagnosticsRow(LinearLayout card) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(palette.dp(46));
        row.setPadding(palette.dp(16), 0, palette.dp(16), 0);
        row.setClickable(true);
        row.setBackground(UiDrawables.groupedRowBackground(
                palette.secondarySystemGroupedBackground, palette.rowHighlight, 0f, 0f));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                startActivity(new Intent(MainActivity.this, DiagnosticsActivity.class));
            }
        });

        TextView label = new TextView(this);
        label.setText(R.string.row_diagnostics);
        label.setTextColor(palette.label);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        diagBadgeView = new TextView(this);
        diagBadgeView.setText("检测中");
        diagBadgeView.setTextColor(palette.secondaryLabel);
        diagBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_SUBHEAD);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = palette.dp(6);
        row.addView(diagBadgeView, blp);

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_chevron_right, palette.tertiaryLabel));
        row.addView(chev, new LinearLayout.LayoutParams(palette.dp(12), palette.dp(12)));
        card.addView(row);
    }

    private void addOverrideCountRow(LinearLayout card) {
        LinearLayout countRow = new LinearLayout(this);
        countRow.setOrientation(LinearLayout.HORIZONTAL);
        countRow.setGravity(Gravity.CENTER_VERTICAL);
        countRow.setMinimumHeight(palette.dp(44));
        countRow.setPadding(palette.dp(16), 0, palette.dp(16), 0);

        TextView clabel = new TextView(this);
        clabel.setText("已独立配置应用");
        clabel.setTextColor(palette.label);
        clabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        countRow.addView(clabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        overrideCountValueView = new TextView(this);
        overrideCountValueView.setTextColor(palette.secondaryLabel);
        overrideCountValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        countRow.addView(overrideCountValueView);
        card.addView(countRow);
    }

    private View makeCenteredRow(String title, int textColor, View.OnClickListener listener) {
        TextView row = new TextView(this);
        row.setText(title);
        row.setTextColor(textColor);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        row.setTypeface(palette.fontRegular);
        row.setGravity(Gravity.CENTER);
        row.setMinimumHeight(palette.dp(46));
        row.setOnClickListener(listener);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void launchBackupExport() {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "ColorPiP-Backup-" + ts + ".json");
        try {
            startActivityForResult(intent, REQ_BACKUP_EXPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "未找到可用的系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchBackupImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_BACKUP_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "未找到可用的系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void addSandboxRow(LinearLayout card) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(palette.dp(48));
        row.setPadding(palette.dp(16), 0, palette.dp(16), 0);
        row.setClickable(true);
        row.setBackground(UiDrawables.groupedRowBackground(
                palette.secondarySystemGroupedBackground, palette.rowHighlight, 0f, palette.dpF(12f)));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                startActivity(new Intent(MainActivity.this, PipSandboxActivity.class));
            }
        });

        TextView title = new TextView(this);
        title.setText(R.string.row_sandbox);
        title.setTextColor(palette.systemBlue);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        title.setTypeface(palette.fontSemibold);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_chevron_right, palette.systemBlue));
        row.addView(chev, new LinearLayout.LayoutParams(palette.dp(14), palette.dp(14)));
        card.addView(row);
    }

    private View buildSearchAndTabs() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(palette.dp(16), palette.dp(2), palette.dp(16), palette.dp(8));

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(UiDrawables.roundRect(palette.searchFill, palette.dp(10), 0, 0));
        searchBox.setPadding(palette.dp(10), 0, palette.dp(8), 0);

        ImageView sIcon = new ImageView(this);
        sIcon.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_search, palette.secondaryLabel));
        searchBox.addView(sIcon, new LinearLayout.LayoutParams(palette.dp(16), palette.dp(16)));

        searchInputView = new EditText(this);
        searchInputView.setHint(R.string.search_apps_hint);
        searchInputView.setHintTextColor(palette.secondaryLabel);
        searchInputView.setTextColor(palette.label);
        searchInputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
        searchInputView.setBackground(null);
        searchInputView.setSingleLine(true);
        searchInputView.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInputView.setPadding(palette.dp(8), palette.dp(7), palette.dp(8), palette.dp(7));
        searchInputView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s != null ? s.toString().trim() : "";
                if (searchClearView != null) {
                    searchClearView.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                }
                applyFilterAndSort();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        searchBox.addView(searchInputView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchClearView = new ImageView(this);
        searchClearView.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_clear, palette.secondaryLabel));
        searchClearView.setVisibility(View.GONE);
        searchClearView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchInputView.setText("");
            }
        });
        searchBox.addView(searchClearView, new LinearLayout.LayoutParams(palette.dp(18), palette.dp(18)));

        wrap.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        IosSegmentedControl seg = new IosSegmentedControl(
                this,
                palette,
                new String[]{getString(R.string.tab_custom), getString(R.string.tab_pip), getString(R.string.tab_all)},
                1);
        seg.setOnSegmentSelectedListener(new IosSegmentedControl.OnSegmentSelectedListener() {
            @Override
            public void onSegmentSelected(int index) {
                if (index == 0) {
                    currentFilter = FilterMode.CUSTOM;
                } else if (index == 1) {
                    currentFilter = FilterMode.PIP_APPS;
                } else {
                    currentFilter = FilterMode.ALL;
                }
                applyFilterAndSort();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = palette.dp(10);
        wrap.addView(seg, slp);
        return wrap;
    }

    private String formatPipSize(DisplayMetrics dm, int value, int marginDp, boolean allowTiny) {
        int[] size = previewPipSize(dm, value, marginDp, allowTiny);
        return value + "% · " + size[0] + " × " + size[1];
    }

    private static int[] previewPipSize(DisplayMetrics dm, int value, int marginDp, boolean allowTiny) {
        int margin = Math.round(marginDp * dm.density);
        return PipSizing.dimensions(dm.widthPixels, dm.heightPixels,
                Math.max(1, dm.widthPixels - 2 * margin), Math.max(1, dm.heightPixels - 4 * margin),
                PipSizing.REFERENCE_ASPECT, value / 100f, dm.density,
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, dm), allowTiny);
    }

    private void updateSizePreview(View previewWindow, DisplayMetrics dm, int value,
                                   int marginDp, boolean allowTiny) {
        int[] size = previewPipSize(dm, value, marginDp, allowTiny);
        int width = Math.round(palette.dp(144) * (float) size[0] / Math.min(dm.widthPixels, dm.heightPixels));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                width, Math.round(width / PipSizing.REFERENCE_ASPECT), Gravity.CENTER);
        previewWindow.setLayoutParams(params);
    }

    private void refreshStatusSection() {
        final boolean selfHook = ModuleStatus.isSelfHookActive();
        final boolean worldOk = prefsStore.isWorldReadable();
        if (selfHook && worldOk) {
            statusDotView.setBackground(UiDrawables.circle(palette.systemGreen));
            statusValueView.setText(R.string.status_active);
            statusFooterView.setText(R.string.status_footer_active);
        } else if (selfHook) {
            statusDotView.setBackground(UiDrawables.circle(palette.systemOrange));
            statusValueView.setText(R.string.status_restricted);
            statusFooterView.setText(R.string.status_footer_inactive);
        } else {
            statusDotView.setBackground(UiDrawables.circle(palette.systemOrange));
            statusValueView.setText(R.string.status_inactive);
            statusFooterView.setText(R.string.status_footer_inactive);
        }
        overrideCountValueView.setText(String.valueOf(prefsStore.countOverriddenApps()));

        if (!selfHook || !worldOk) {
            if (diagBadgeView != null) {
                diagBadgeView.setText("待修复");
                diagBadgeView.setTextColor(palette.systemOrange);
            }
            if (anomalyBannerCard != null && anomalyBannerTextView != null) {
                anomalyBannerTextView.setText(selfHook
                        ? "跨进程配置文件权限受限，点击进入诊断中心一键修复 ›"
                        : "模块尚未在 LSPosed 激活，点击进入诊断中心查看排查步骤 ›");
                anomalyBannerCard.setVisibility(View.VISIBLE);
            }
            return;
        }

        final int gen = ++pingGeneration;
        final boolean[] handled = {false};
        try {
            ConfigSignals.ping(this, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (gen != pingGeneration || handled[0]) {
                        return;
                    }
                    handled[0] = true;
                    Bundle extras = getResultExtras(true);
                    boolean alive = getResultCode() == RESULT_OK && extras != null
                            && extras.getBoolean("alive", false);
                    int sysCode = (extras != null) ? extras.getInt("version_code", 0) : 0;
                    String sysVer = (extras != null) ? extras.getString("version_name", "") : "";
                    updateHandshakeBanner(alive, sysCode, sysVer);
                }
            }, mainHandler);
        } catch (Throwable ignored) {
            handled[0] = true;
            updateHandshakeBanner(false, 0, "");
        }

        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen == pingGeneration && !handled[0]) {
                    // A delayed reply for this generation can still clear the warning.
                    updateHandshakeBanner(false, 0, "");
                }
            }
        }, DiagnosticsActivity.PING_TIMEOUT_MS);
    }

    private void updateHandshakeBanner(boolean sysUiAlive, int sysCode, String sysVer) {
        if (sysUiAlive && sysCode == PipConstants.MODULE_VERSION_CODE) {
            if (diagBadgeView != null) {
                diagBadgeView.setText("全链路正常");
                diagBadgeView.setTextColor(palette.systemGreen);
            }
            if (anomalyBannerCard != null) {
                anomalyBannerCard.setVisibility(View.GONE);
            }
        } else {
            if (diagBadgeView != null) {
                diagBadgeView.setText("待重启生效");
                diagBadgeView.setTextColor(palette.systemOrange);
            }
            if (anomalyBannerCard != null && anomalyBannerTextView != null) {
                anomalyBannerTextView.setText(sysUiAlive
                        ? "检测到 SystemUI 仍运行旧版 v" + sysVer + "，点此进入诊断中心一键重启生效 ›"
                        : "检测到 SystemUI 尚未加载新版 v" + PipConstants.MODULE_VERSION_NAME + "，点此进入诊断中心一键重启 ›");
                anomalyBannerCard.setVisibility(View.VISIBLE);
            }
        }
    }

    private void loadAppsAsync() {
        isLoading = true;
        listAdapter.notifyDataSetChanged();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                List<PackageInfo> packages = pm.getInstalledPackages(PackageManager.GET_ACTIVITIES);
                final List<AppEntry> result = new ArrayList<>();
                for (PackageInfo pi : packages) {
                    ApplicationInfo ai = pi.applicationInfo;
                    if (ai == null) {
                        continue;
                    }
                    String pkg = ai.packageName;
                    boolean supportsPip = hasPipActivity(pi.activities);
                    boolean isSystem = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                    boolean isMedia = KNOWN_MEDIA_PACKAGES.contains(pkg)
                            || PipConstants.isBiliFamilyPackage(pkg)
                            || pkg.contains("danmaku")
                            || pkg.contains("emby")
                            || pkg.contains("jellyfin")
                            || pkg.contains("mpv")
                            || pkg.contains("vlc");
                    if (!supportsPip && !isMedia && isSystem) {
                        continue;
                    }
                    CharSequence labelCs = ai.loadLabel(pm);
                    String label = labelCs != null ? labelCs.toString().trim() : pkg;
                    if (label.isEmpty()) {
                        label = pkg;
                    }
                    result.add(new AppEntry(pkg, label, supportsPip, isSystem, isMedia));
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        allApps = result;
                        isLoading = false;
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private static boolean hasPipActivity(ActivityInfo[] activities) {
        if (activities == null) {
            return false;
        }
        Method m = null;
        try {
            m = ActivityInfo.class.getMethod("supportsPictureInPicture");
        } catch (NoSuchMethodException ignored) {}
        for (ActivityInfo info : activities) {
            if (info == null) {
                continue;
            }
            if (m != null) {
                try {
                    if (Boolean.TRUE.equals(m.invoke(info))) {
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
            if ((info.flags & 0x00400000) != 0) {
                return true;
            }
        }
        return false;
    }

    private void applyFilterAndSort() {
        String q = searchQuery.toLowerCase(Locale.ROOT);
        List<AppEntry> filtered = new ArrayList<>();
        for (AppEntry entry : allApps) {
            boolean custom = prefsStore.hasAppOverride(entry.packageName);
            if (currentFilter == FilterMode.CUSTOM && !custom) {
                continue;
            }
            if (currentFilter == FilterMode.PIP_APPS && !entry.supportsPip && !entry.isKnownMedia && !custom) {
                continue;
            }
            if (!q.isEmpty()
                    && !entry.label.toLowerCase(Locale.ROOT).contains(q)
                    && !entry.packageName.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            filtered.add(entry);
        }

        final Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(filtered, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                boolean ca = prefsStore.hasAppOverride(a.packageName);
                boolean cb = prefsStore.hasAppOverride(b.packageName);
                if (ca != cb) {
                    return ca ? -1 : 1;
                }
                if (a.isKnownMedia != b.isKnownMedia) {
                    return a.isKnownMedia ? -1 : 1;
                }
                if (a.supportsPip != b.supportsPip) {
                    return a.supportsPip ? -1 : 1;
                }
                return collator.compare(a.label, b.label);
            }
        });
        filteredApps = filtered;
        appsHeaderView.setText(getString(R.string.section_apps) + " (" + filteredApps.size() + ")");
        listAdapter.notifyDataSetChanged();
    }

    private void openAppConfigSheet(AppEntry app) {
        PipConfig cfg = prefsStore.getConfigForPackage(app.packageName);
        new AppConfigSheetDialog(
                this,
                palette,
                app,
                cfg,
                new AppConfigSheetDialog.Callback() {
                    @Override
                    public void onSave(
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
                            boolean fallbackPip) {
                        prefsStore.saveAppOverride(
                                packageName,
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
                        refreshStatusSection();
                        applyFilterAndSort();
                        notifySaved();
                    }

                    @Override
                    public void onClearOverride(String packageName) {
                        prefsStore.clearAppOverride(packageName);
                        refreshStatusSection();
                        applyFilterAndSort();
                        Toast.makeText(MainActivity.this, "已清除独立配置，恢复跟随全局", Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    private void notifySaved() {
        Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show();
    }

    private static int timeoutIndex(int ms) {
        for (int i = 0; i < MENU_TIMEOUT_VALUES.length; i++) {
            if (MENU_TIMEOUT_VALUES[i] == ms) {
                return i;
            }
        }
        return 2; // 3500ms default
    }


    private final class AppListAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return isLoading ? 1 : Math.max(1, filteredApps.size());
        }

        @Override
        public Object getItem(int position) {
            return (!isLoading && position < filteredApps.size()) ? filteredApps.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (isLoading) {
                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setGravity(Gravity.CENTER);
                box.setPadding(palette.dp(24), palette.dp(32), palette.dp(24), palette.dp(32));
                ProgressBar pb = new ProgressBar(MainActivity.this);
                box.addView(pb);
                TextView tv = new TextView(MainActivity.this);
                tv.setText(R.string.loading_apps);
                tv.setTextColor(palette.secondaryLabel);
                tv.setPadding(0, palette.dp(10), 0, 0);
                box.addView(tv);
                return box;
            }

            if (filteredApps.isEmpty()) {
                TextView empty = new TextView(MainActivity.this);
                empty.setText("未找到符合条件的应用");
                empty.setTextColor(palette.secondaryLabel);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(palette.dp(24), palette.dp(32), palette.dp(24), palette.dp(32));
                return empty;
            }

            final AppEntry entry = filteredApps.get(position);
            boolean first = position == 0;
            boolean last = position == filteredApps.size() - 1;
            float r = palette.dpF(12f);

            FrameLayout rowWrap = new FrameLayout(MainActivity.this);
            rowWrap.setPadding(palette.dp(16), 0, palette.dp(16), 0);

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(palette.dp(14), palette.dp(10), palette.dp(14), palette.dp(10));
            row.setBackground(UiDrawables.groupedRowBackground(
                    palette.secondarySystemGroupedBackground,
                    palette.rowHighlight,
                    first ? r : 0f,
                    last ? r : 0f));

            final ImageView iconView = new ImageView(MainActivity.this);
            UiDrawables.applyRoundedRectClip(iconView, palette.dpF(8f));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(palette.dp(36), palette.dp(36));
            ilp.rightMargin = palette.dp(12);
            row.addView(iconView, ilp);

            Drawable cached = iconCache.get(entry.packageName);
            if (cached != null) {
                iconView.setImageDrawable(cached);
            } else {
                iconView.setImageDrawable(null);
                iconView.setTag(entry.packageName);
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final Drawable loaded = pm.getApplicationIcon(entry.packageName);
                            iconCache.put(entry.packageName, loaded);
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (entry.packageName.equals(iconView.getTag())) {
                                        iconView.setImageDrawable(loaded);
                                    }
                                }
                            });
                        } catch (Throwable ignored) {}
                    }
                });
            }

            LinearLayout textCol = new LinearLayout(MainActivity.this);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(MainActivity.this);
            titleTv.setText(entry.label);
            titleTv.setTextColor(palette.label);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_BODY);
            titleTv.setTypeface(palette.fontRegular);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(titleTv);

            TextView pkgTv = new TextView(MainActivity.this);
            pkgTv.setText(entry.packageName);
            pkgTv.setTextColor(palette.secondaryLabel);
            pkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_CAPTION);
            pkgTv.setSingleLine(true);
            pkgTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(pkgTv);

            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            boolean custom = prefsStore.hasAppOverride(entry.packageName);
            TextView tagTv = new TextView(MainActivity.this);
            tagTv.setText(custom ? "已自定义" : (entry.supportsPip ? "原生 PiP" : "媒体"));
            tagTv.setTextColor(custom ? palette.systemBlue : palette.secondaryLabel);
            tagTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, ThemePalette.TEXT_CAPTION);
            tagTv.setTypeface(custom ? palette.fontSemibold : palette.fontRegular);
            tagTv.setPadding(palette.dp(8), palette.dp(3), palette.dp(8), palette.dp(3));
            if (custom) {
                tagTv.setBackground(UiDrawables.roundRect(palette.tagBlueBg, palette.dpF(6f), 0, 0));
            }
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagLp.rightMargin = palette.dp(8);
            row.addView(tagTv, tagLp);

            ImageView chev = new ImageView(MainActivity.this);
            chev.setImageDrawable(UiDrawables.tintedVector(
                    MainActivity.this, R.drawable.ic_chevron_right, palette.tertiaryLabel));
            row.addView(chev, new LinearLayout.LayoutParams(palette.dp(12), palette.dp(12)));

            rowWrap.addView(row, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (!last) {
                View sep = new View(MainActivity.this);
                sep.setBackgroundColor(palette.separator);
                FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx());
                slp.gravity = Gravity.BOTTOM;
                slp.leftMargin = palette.dp(62);
                rowWrap.addView(sep, slp);
            }
            return rowWrap;
        }
    }
}
