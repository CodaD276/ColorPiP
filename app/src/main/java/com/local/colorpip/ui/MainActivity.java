package com.local.colorpip.ui;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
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
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipGlassProfile;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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
import java.util.Set;
import android.util.LruCache;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppearanceActivity {
    private String[] appearanceLabels;
    private String[] menuLabels;

    private enum FilterMode {
        CUSTOM,
        PIP_APPS,
        ALL
    }

    private static final int REQ_BACKUP_EXPORT = 3001;
    private static final int REQ_BACKUP_IMPORT = 3002;

    private static final int[] MENU_TIMEOUT_VALUES = {1500, 2500, 3500, 5000};

    private static final Set<String> KNOWN_MEDIA_PACKAGES = new HashSet<>(Arrays.asList(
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
    // An Activity is scoped to one Android user. A package change invalidates both maps.
    private final Map<String, Set<ImageView>> waitingIcons = new HashMap<>();
    private final ExecutorService documents = Executors.newSingleThreadExecutor();
    private final LruCache<String, Drawable> iconCache = new LruCache<>(72);
    private AppConfigSheetDialog appSheet;

    private ThemePalette palette;
    private PackageManager pm;

    private List<AppEntry> allApps = new ArrayList<>();
    private List<AppEntry> filteredApps = new ArrayList<>();

    private FilterMode currentFilter = FilterMode.PIP_APPS;
    private String searchQuery = "";
    private CompletableFuture<Void> inventory;
    private final Map<String,String> profileNames = new HashMap<>();
    private boolean isLoading() { return inventory == null || !inventory.isDone(); }

    StudioChrome studio;
    private PipEditor editor;
    private android.widget.ScrollView settings;
    private IosSegmentedControl filter;
    private int savedListIndex, savedListTop;

    private TextView diagBadgeView;
    private TextView statusDetail;
    private OrbitView statusOrbit;
    private LinearLayout statusCard;
    private TextView menuStyleValue;
    private TextView appsHeaderView;
    private EditText searchInputView;
    private ImageView searchClearView;
    private int pingGeneration;
    private boolean legacyPip;
    private QuickTour tour;
    private TextView windowSettingsRow;

    private ListView listView;
    private AppListAdapter listAdapter;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        appearanceLabels = getResources().getStringArray(R.array.appearance_labels);
        menuLabels = getResources().getStringArray(R.array.menu_style_labels);
        palette = ThemePalette.of(this);
        pm = getPackageManager();

        buildContentView();
        if (savedInstanceState != null) {
            editor.restore(savedInstanceState);
            Bundle sheet = savedInstanceState.getBundle("appSheet");
            if (sheet != null) openAppConfigSheet(new AppEntry(sheet.getString("pkg"),
                    sheet.getString("label"), false, false, false), sheet);
            currentFilter = FilterMode.values()[savedInstanceState.getInt("filter", 1)];
            filter.setSelectedIndex(currentFilter.ordinal(), false);
            searchInputView.setText(savedInstanceState.getString("query", ""));
            savedListIndex = savedInstanceState.getInt("index");
            savedListTop = savedInstanceState.getInt("top");
            int y = savedInstanceState.getInt("settings");
            settings.post(() -> settings.scrollTo(0, y));
        }
        studio.show(savedInstanceState == null ? 0 : savedInstanceState.getInt("page"));
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
        }
        configureEdgeToEdge();
        IntentFilter changes = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        changes.addAction(Intent.ACTION_PACKAGE_REMOVED);
        changes.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(packageChanges, changes, RECEIVER_NOT_EXPORTED);
        else registerReceiver(packageChanges, changes);
        if (studio.current() == 1) loadAppsAsync();
        else loadProfileNames();
        tour = new QuickTour(this, palette, this::showTourPage);
        tour.openIfNeeded(savedInstanceState);
    }

    // Only the explicit profiles need a label in the home scope picker.
    private void loadProfileNames() {
        List<String> profiles = prefsStore.getOverriddenPackages();
        if (profiles.isEmpty()) return;
        packageReader.execute(() -> {
            Map<String,String> labels = new HashMap<>();
            for (String pkg : profiles) {
                if (Thread.currentThread().isInterrupted()) return;
                try { labels.put(pkg, pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()); }
                catch (PackageManager.NameNotFoundException removed) { /* Keep the stored package ID. */ }
            }
            mainHandler.post(() -> profileNames.putAll(labels));
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatusSection();
        if (studio.current() == 1) applyFilterAndSort();
    }

    @Override
    protected void onDestroy() {
        ++pingGeneration;
        tour.close();
        mainHandler.removeCallbacksAndMessages(null);
        if (appSheet != null) appSheet.close();
        unregisterReceiver(packageChanges);
        packageReader.shutdownNow();
        executor.shutdownNow();
        waitingIcons.clear();
        documents.shutdown();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode != REQ_BACKUP_EXPORT && requestCode != REQ_BACKUP_IMPORT) return;
        documents.execute(() -> {
            try {
                if (requestCode == REQ_BACKUP_EXPORT) {
                    byte[] bytes = prefsStore.exportDocument().getBytes(StandardCharsets.UTF_8);
                    // Validate before opening a destination which may truncate an existing document.
                    try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                        if (stream == null) throw new IOException();
                        stream.write(bytes);
                    }
                    documentMessage(R.string.backup_saved);
                } else {
                    String raw;
                    try (InputStream stream = getContentResolver().openInputStream(uri)) {
                        if (stream == null) throw new IOException();
                        raw = PrefsStore.readDocument(stream);
                    }
                    PrefsStore.ImportPreview preview = prefsStore.previewImport(raw);
                    mainHandler.post(() -> showImportPreview(preview));
                }
            } catch (PrefsStore.BackupTooLarge limit) {
                documentMessage(R.string.cp_backup_limit);
            } catch (IOException | RuntimeException error) {
                documentMessage(requestCode == REQ_BACKUP_EXPORT ? R.string.export_error : R.string.cp_read_error);
            }
        });
    }

    private void documentMessage(int message) {
        mainHandler.post(() -> {
            if (!isDestroyed() && !isFinishing()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
    }

    private void showImportPreview(PrefsStore.ImportPreview preview) {
        if (isDestroyed() || isFinishing()) return;
        if (preview == null) {
            reportSave(PrefsStore.ImportResult.INVALID);
            return;
        }
        String summary = getString(preview.complete ? R.string.replace_notice : R.string.merge_notice)
                + getString(R.string.file_summary, preview.supplied, preview.changed, preview.removed);
        if (preview.changesLoop()) summary += "\n" + getString(R.string.cp_loop_import);
        StudioSheet sheet = new StudioSheet(this, palette,
                getString(preview.complete ? R.string.replace_backup : R.string.merge_backup)).note(summary);
        sheet.primary(getString(preview.complete ? R.string.replace : R.string.merge), () -> restoreDocument(preview, true));
        if (preview.changesLoop())
            sheet.secondary(getString(R.string.cp_keep_loop), () -> restoreDocument(preview, false));
        sheet.secondary(getString(R.string.cancel), () -> {}).show();
    }

    private void restoreDocument(PrefsStore.ImportPreview preview, boolean motion) {
        documents.execute(() -> {
            PrefsStore.ImportResult result = prefsStore.restore(preview, motion);
            mainHandler.post(() -> {
                if (isDestroyed() || isFinishing() || !reportSave(result)) return;
                if (result == PrefsStore.ImportResult.SAVED) notifySaved();
                recreate();
            });
        });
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
        listView = new ListView(this);
        listView.setId(android.R.id.list);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setClipToPadding(false);
        listView.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        listView.setPadding(0, 0, 0, palette.dp(16));

        listAdapter = new AppListAdapter();
        listView.setAdapter(listAdapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (isLoading()) {
                    return;
                }
                int dataPos = position - listView.getHeaderViewsCount();
                if (dataPos < 0 || dataPos >= filteredApps.size()) {
                    return;
                }
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                showAppActions(filteredApps.get(dataPos));
            }
        });

        LinearLayout applications = new LinearLayout(this);
        applications.setOrientation(LinearLayout.VERTICAL);
        applications.addView(buildSearchAndTabs());
        appsHeaderView = SettingRows.sectionHeader(this, palette, getString(R.string.section_apps), 6);
        applications.addView(appsHeaderView);
        applications.addView(listView, new LinearLayout.LayoutParams(-1, 0, 1));
        settings = new android.widget.ScrollView(this);
        settings.setClipToPadding(false);
        settings.setPadding(0, 0, 0, palette.dp(20));
        settings.addView(buildSettings());
        editor = new PipEditor(this, palette);
        studio = new StudioChrome(this, palette, editor, applications, settings);
        setContentView(studio);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", studio.current());
        out.putInt("filter", currentFilter.ordinal());
        out.putString("query", searchQuery);
        out.putInt("index", listView.getFirstVisiblePosition());
        if (listView.getChildCount() > 0) out.putInt("top", listView.getChildAt(0).getTop());
        out.putInt("settings", settings.getScrollY());
        editor.saveState(out);
        tour.saveState(out);
        if (appSheet != null) appSheet.saveState(out);
    }

    @Override protected void onPause() {
        if (editor.trying) editor.setTrial(false);
        super.onPause();
    }

    @Override public void onBackPressed() { goBack(); }

    private void goBack() {
        if (studio.current() != 0) switchPage(0);
        else if (!editor.back()) editor.leave(this::finish);
    }

    void layoutChanged() {
        // The store already sent the scoped update. Layout edits do not change the loaded build.
        applyFilterAndSort();
    }

    void switchPage(int target) {
        if (target == studio.current()) return;
        Runnable navigate = () -> {
            if (studio.current() == 0) {
                editor.setTrial(false);
                editor.setExpanded(false);
            }
            if (studio.current() == 1) {
                searchInputView.clearFocus();
                getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            }
            if (target == 2) menuStyleValue.setText(menuLabels[prefsStore.getGlobalConfig().menuStyle]);
            if (target == 0) editor.reload();
            if (target == 1) {
                loadAppsAsync();
                applyFilterAndSort();
            }
            studio.show(target);
            if (target != 1) refreshStatusSection();
        };
        if (studio.current() == 0) editor.leave(navigate);
        else navigate.run();
    }

    void editorApps(java.util.function.Consumer<List<AppEntry>> ready) {
        loadAppsAsync();
        inventory.thenRun(() -> ready.accept(new ArrayList<>(allApps)));
    }

    void showProfileHelp() {
        new StudioSheet(this, palette, getString(R.string.rc6_app_info))
                .note(getString(R.string.rc6_profile_note))
                .note(getString(R.string.rc6_compat_note)).show();
    }

    void showMotion() {
        boolean loop = FacetDrawable.isLoop(this);
        new StudioSheet(this, palette, getString(R.string.rc6_motion))
                .option(getString(R.string.rc6_loop), R.drawable.ic_cp_restore, getString(R.string.rc6_loop_note), loop,
                        () -> FacetDrawable.setMode(this, true))
                .option(getString(R.string.rc6_tap), R.drawable.ic_cp_play, getString(R.string.rc6_tap_note), !loop,
                        () -> FacetDrawable.setMode(this, false))
                .note(getString(R.string.rc6_motion_detail)).show();
    }

    String appName(String pkg) {
        if (isLoading()) return profileNames.getOrDefault(pkg, pkg);
        for (AppEntry app : allApps) if (pkg.equals(app.packageName)) return app.label;
        return pkg;
    }

    private void showTourPage(int step) {
        // Switch the real pages without entering an editing session or committing any changes.
        int page = step <= 1 ? 0 : step == 2 ? 1 : 2;
        if (page == 0 && studio.current() != 0) editor.reload();
        studio.show(page);
        if (page == 1) loadAppsAsync();
        if (page == 2) settings.post(() -> {
            if (!tour.at(step)) return;
            int top = 0;
            if (step == 3) {
                android.graphics.Rect bounds = new android.graphics.Rect();
                windowSettingsRow.getDrawingRect(bounds);
                settings.offsetDescendantRectToMyCoords(windowSettingsRow, bounds);
                top = bounds.top - palette.dp(30);
            }
            settings.scrollTo(0, top);
        });
    }

    private void showAppActions(AppEntry app) {
        boolean custom = prefsStore.hasAppOverride(app.packageName);
        boolean layout = prefsStore.getConfigForPackage(app.packageName).hasLayoutOverride;
        StudioSheet sheet = new StudioSheet(this, palette, app.label);
        sheet.option(getString(R.string.edit_layout), R.drawable.ic_cp_window, layout ? getString(R.string.uses_layout) : getString(R.string.follows_global), false, () -> {
            editor.open(app.packageName, app.label);
            switchPage(0);
        });
        WindowSheet.landscapeOption(this, palette, sheet, app.packageName);
        sheet.option(getString(R.string.app_features), R.drawable.ic_cp_tool, getString(R.string.app_features_note), false,
                () -> openAppConfigSheet(app));
        if (app.support != null) {
            sheet.option(getString(R.string.bili_version_link), R.drawable.ic_cp_info, app.support.displayVersion(this),
                    false, () -> SupportSheet.show(this, palette, app.support));
            sheet.note(getString(R.string.scope_player_note, app.packageName));
        }
        if (custom || prefsStore.hasSavedProfile(app.packageName)) sheet.danger(custom ? getString(R.string.reset_app) : getString(R.string.clear_disabled), () -> restoreApp(app.packageName, app.label, this::notifySaved));
        sheet.show();
    }

    void restoreApp(String pkg, String label, Runnable after) {
        new StudioSheet(this, palette, getString(R.string.reset_app_confirm))
                .note(getString(R.string.reset_app_message, label))
                .danger(getString(R.string.reset_app), () -> {
                    PrefsStore.ImportResult result = prefsStore.clearAppOverride(pkg);
                    if (!reportSave(result)) return;
                    if (result == PrefsStore.ImportResult.SAVED || studio.current() == 0) after.run();
                    layoutChanged();
                }).secondary(getString(R.string.cancel), () -> {}).show();
    }

    private LinearLayout group(LinearLayout parent, boolean inSheet) {
        LinearLayout card = SettingRows.makeCard(this, palette,
                inSheet ? palette.sheetCellBackground : palette.secondarySystemGroupedBackground);
        if (!inSheet) FrostFrame.surface(card, palette.unit(5));
        ((LinearLayout.LayoutParams) card.getLayoutParams()).topMargin =
                parent.getChildCount() == 0 || parent.getChildAt(parent.getChildCount()-1) instanceof TextView
                        ? palette.dp(3) : palette.dp(14);
        parent.addView(card);
        return card;
    }

    private void divide(LinearLayout card) {
        card.addView(SettingRows.insetSeparator(this, palette));
    }

    private TextView settingRow(LinearLayout card, String title, int resource, String summary, Runnable action) {
        if (card.getChildCount() != 0) divide(card);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(palette.dp(52));
        int inset = palette.unit(4);
        row.setPadding(inset, palette.dp(11), inset, palette.dp(11));
        row.setBackground(UiDrawables.filledButtonBackground(0, palette.rowHighlight, 0));
        row.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        TextView label = StudioChrome.label(this, palette, title, palette.type(3.8f), palette.label);
        label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        label.setSingleLine(false);
        label.setCompoundDrawablePadding(palette.unit(2.7f));
        label.setCompoundDrawables(StudioChrome.icon(this, palette, resource, 18, palette.systemBlue), null, null, null);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = StudioChrome.label(this, palette, summary, palette.type(3.25f), palette.secondaryLabel);
        value.setCompoundDrawables(null, null, StudioChrome.icon(this, palette, R.drawable.ic_cp_right, 13, palette.tertiaryLabel), null);
        value.setCompoundDrawablePadding(palette.unit(1.6f));
        value.setMaxWidth(Math.max(palette.dp(96),palette.unit(35)));
        value.setSingleLine(false);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(value);
        card.addView(row);
        return value;
    }

    private void addStatusCard(LinearLayout parent) {
        statusCard = new LinearLayout(this);
        statusCard.setGravity(Gravity.CENTER_VERTICAL);
        statusCard.setPadding(palette.dp(16), palette.dp(14), palette.dp(16), palette.dp(14));
        statusCard.setOnClickListener(v -> startActivity(new Intent(this, DiagnosticsActivity.class)));
        statusCard.setBackground(StudioChrome.glass(palette,palette.dp(23),false));
        FrostFrame.surface(statusCard,palette.dp(23));
        statusOrbit = new OrbitView(this);
        statusCard.addView(statusOrbit,new LinearLayout.LayoutParams(palette.dp(40),palette.dp(40)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(palette.dp(14),0,palette.dp(6),0);
        diagBadgeView = StudioChrome.label(this,palette,getString(R.string.checking),17,palette.label);
        diagBadgeView.setTypeface(palette.fontSheet);
        diagBadgeView.setGravity(Gravity.START);
        diagBadgeView.setSingleLine(false);
        labels.addView(diagBadgeView);
        statusDetail = StudioChrome.label(this,palette,"",12,palette.secondaryLabel);
        statusDetail.setGravity(Gravity.START);
        statusDetail.setSingleLine(false);
        statusDetail.setPadding(0,palette.dp(4),0,0);
        labels.addView(statusDetail);
        statusCard.addView(labels,new LinearLayout.LayoutParams(0,-2,1f));
        ImageView more = new ImageView(this);
        more.setImageDrawable(StudioChrome.icon(this,palette,R.drawable.ic_cp_right,16,palette.secondaryLabel));
        statusCard.addView(more,new LinearLayout.LayoutParams(palette.dp(16),palette.dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2);
        lp.setMargins(palette.unit(4.4f),palette.dp(4),palette.unit(4.4f),0);
        parent.addView(statusCard,lp);
    }

    private View buildSettings() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        PipConfig g = prefsStore.getGlobalConfig();
        addStatusCard(body);
        LinearLayout status = group(body, false);
        SettingRows.addSwitchRow(status, palette, getString(R.string.enable_pip), null, g.globalEnabled, value -> {
            writeSetting(prefsStore.putBoolean(PipConstants.KEY_GLOBAL_ENABLED, value));
            refreshStatusSection();
        });
        settingRow(status, getString(R.string.diagnose), R.drawable.ic_cp_diag, "",
                () -> startActivity(new Intent(this, DiagnosticsActivity.class)));
        settingRow(status, getString(R.string.source_controls), R.drawable.ic_rc6_layers, "",
                () -> DiagnosticsActivity.openControls(this));
        settingRow(status, getString(R.string.feedback_preview), R.drawable.ic_rc6_shield, "",
                () -> DiagnosticsActivity.openFeedback(this));

        body.addView(SettingRows.sectionHeader(this,palette,getString(R.string.rc6_preferences),18));
        LinearLayout options = group(body, false);
        settingRow(options, getString(R.string.appearance), R.drawable.ic_cp_sun, appearanceLabels[appearance()], this::showAppearance);
        settingRow(options, getString(R.string.language_entry), R.drawable.ic_cp_language,
                AppLanguage.description(this, AppLanguage.choice(this)), () -> AppLanguage.show(this, palette));
        windowSettingsRow = settingRow(options, getString(R.string.window_margins), R.drawable.ic_cp_window, "", this::showWindowSettings);
        menuStyleValue = settingRow(options, getString(R.string.menu_gestures), R.drawable.ic_cp_move,
                menuLabels[g.menuStyle], this::showMenuSettings);
        settingRow(options, getString(R.string.playback_captions), R.drawable.ic_cp_play, "", this::showPlaybackSettings);

        body.addView(SettingRows.sectionHeader(this,palette,getString(R.string.rc6_more),18));
        LinearLayout more = group(body, false);
        settingRow(more, getString(R.string.sandbox), R.drawable.ic_cp_box, "",
                () -> startActivity(new Intent(this, PipSandboxActivity.class)));
        settingRow(more, getString(R.string.tour_name), R.drawable.ic_cp_play, getString(R.string.tour_time),
                () -> tour.start());
        settingRow(more, getString(R.string.backups), R.drawable.ic_cp_restore, "", this::showBackupSettings);
        settingRow(more, getString(R.string.about_colorpip), R.drawable.ic_cp_info, PipConstants.MODULE_VERSION_NAME,
                () -> AboutSheet.show(this, palette));
        return body;
    }

    private void showAppearance() {
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.appearance));
        for (int i = 0; i < appearanceLabels.length; i++) {
            int mode = i;
            sheet.option(appearanceLabels[i], 0, null, mode == appearance(), () -> {
                if (mode == appearance()) return;
                if (!reportSave(prefsStore.putInt(PipConstants.KEY_APPEARANCE, mode))) return;
                recreate();
            });
        }
        sheet.note(getString(R.string.appearance_tip, getString(R.string.menu_gestures)));
        sheet.option(getString(R.string.rc6_motion), R.drawable.ic_rc6_tune,
                getString(FacetDrawable.isLoop(this) ? R.string.rc6_loop : R.string.rc6_tap),
                false, this::showMotion).show();
    }

    private void showWindowSettings() {
        PipConfig g = prefsStore.getGlobalConfig();
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.window_margins));
        String span = g.minWidthPct + "%   ·   " + g.defaultWidthPct + "%   ·   " + g.maxWidthPct + "%";
        sheet.option(getString(R.string.size_range), R.drawable.ic_cp_window, span, false, () -> {
            editor.open(null, getString(R.string.global));
            switchPage(0);
            editor.showRange();
        });
        WindowSheet.landscapeOption(this, palette, sheet, null);
        sheet.option(getString(R.string.edge_margin), R.drawable.ic_cp_move, WindowSheet.edgeLabel(g),
                false, () -> WindowSheet.edge(this, palette));
        LinearLayout card = group(sheet.content(), true);
        IosSwitchView[] tiny = new IosSwitchView[1];
        tiny[0] = SettingRows.addSwitchRow(card, palette, getString(R.string.allow_tiny), null, g.allowTinyPip, enabled -> {
            if (!enabled) {
                writeSetting(prefsStore.putBoolean(PipConstants.KEY_ALLOW_TINY_PIP, false));
                return;
            }
            StudioSheet confirm = new StudioSheet(this, palette, getString(R.string.allow_tiny_confirm))
                    .note(getString(R.string.allow_tiny_note))
                    .primary(getString(R.string.allowed), () -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_ALLOW_TINY_PIP, true)))
                    .secondary(getString(R.string.cancel), () -> tiny[0].setChecked(false, true));
            confirm.setOnCancelListener(dialog -> tiny[0].setChecked(false, true));
            confirm.show();
        });
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.remember_size),
                getString(legacyPip ? R.string.legacy_size_note : R.string.remember_size_note), g.rememberPipSize,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_REMEMBER_PIP_SIZE, value)));
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.unlock_ratio), getString(R.string.unlock_ratio_note), g.unlockAspectRatio,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_UNLOCK_ASPECT_RATIO, value)));
        sheet.show();
    }

    private void showMenuSettings() {
        PipConfig g = prefsStore.getGlobalConfig();
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.menu_gestures));
        LinearLayout controls = group(sheet.content(), true);
        LinearLayout ios = new LinearLayout(this);
        ios.setOrientation(LinearLayout.VERTICAL);
        ios.setVisibility(g.menuStyle == PipConstants.MENU_STYLE_IOS ? View.VISIBLE : View.GONE);
        SettingRows.addSegmentedRow(controls, palette, getString(R.string.menu_layout), menuLabels, g.menuStyle, mode -> {
            writeSetting(prefsStore.putInt(PipConstants.KEY_MENU_STYLE, mode));
            menuStyleValue.setText(menuLabels[mode]);
            ios.setVisibility(mode == PipConstants.MENU_STYLE_IOS ? View.VISIBLE : View.GONE);
        });
        controls.addView(ios);
        divide(ios);
        SettingRows.addSegmentedRow(ios, palette, getString(R.string.control_appearance), appearanceLabels,
                prefsStore.raw().getInt(PipConstants.KEY_MENU_APPEARANCE, appearance()),
                mode -> writeSetting(prefsStore.putInt(PipConstants.KEY_MENU_APPEARANCE, mode)));
        divide(ios);
        LinearLayout optics = new LinearLayout(this);
        optics.setOrientation(LinearLayout.VERTICAL);
        TextView staticNote = SettingRows.sectionFooter(this, palette, getString(R.string.static_material_note));
        staticNote.setPadding(palette.unit(4), 0, palette.unit(4), palette.dp(12));
        SettingRows.IntValueCallback showOptics = mode -> {
            boolean visual = mode == PipConstants.IOS_RENDER_VISUAL;
            optics.setVisibility(visual ? View.VISIBLE : View.GONE);
            staticNote.setVisibility(visual ? View.GONE : View.VISIBLE);
        };
        SettingRows.addSegmentedRow(ios, palette, getString(R.string.control_material), getResources().getStringArray(R.array.ios_render_labels), g.iosRenderMode,
                index -> {
                    if (writeSetting(prefsStore.putInt(PipConstants.KEY_IOS_RENDER_MODE, index)))
                        showOptics.onValueChanged(index);
                });
        ios.addView(staticNote);
        ios.addView(optics);
        showOptics.onValueChanged(g.iosRenderMode);
        divide(optics);
        PipGlassProfile.Control blur = PipGlassProfile.Control.BACKDROP_BLUR;
        SettingRows.addSliderRow(optics, palette, getString(blur.label),
                blur.sliderPosition(blur.minValue()), blur.sliderPosition(blur.maxValue()),
                blur.sliderPosition(g.glassProfile.percent(blur)), blur.sliderPosition(blur.defaultValue),
                blur::sliderLabel, position -> writeSetting(prefsStore.putInt(blur.key, blur.rawAtPosition(position))));
        divide(optics);
        SettingRows.addSwitchRow(optics, palette, getString(R.string.refraction), getString(R.string.six_controls), g.videoRefraction,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_VIDEO_REFRACTION, value)));
        divide(ios);
        LinearLayout fixedSeek = new LinearLayout(this);
        fixedSeek.setOrientation(LinearLayout.VERTICAL);
        fixedSeek.setVisibility(g.proportionalScrub ? View.GONE : View.VISIBLE);
        SettingRows.addSegmentedRow(ios, palette, getString(R.string.seek_style),
                new String[]{getString(R.string.fixed_interval), getString(R.string.relative_interval)},
                g.proportionalScrub ? 1 : 0, mode -> {
                    if (writeSetting(prefsStore.putInt(PipConstants.KEY_SCRUB_MODE, mode)))
                        fixedSeek.setVisibility(mode == 0 ? View.VISIBLE : View.GONE);
                });
        ios.addView(fixedSeek);
        divide(fixedSeek);
        SettingRows.addSliderRow(fixedSeek, palette, getString(R.string.scrub_seconds), 1,
                PipConstants.MAX_SCRUB_SEC_PER_100_DP, g.scrubSecondsPer100Dp, PipConstants.DEFAULT_SCRUB_SEC_PER_100_DP,
                value -> value + getString(R.string.seconds),
                value -> writeSetting(prefsStore.putInt(PipConstants.KEY_SCRUB_SEC_PER_100_DP, value)));
        divide(controls);
        SettingRows.addDurationRow(controls, palette, getString(R.string.auto_hide), g.menuTimeoutMs, MENU_TIMEOUT_VALUES,
                1000, ms -> writeSetting(prefsStore.putInt(PipConstants.KEY_MENU_TIMEOUT_MS, ms)));
        if (legacyPip) sheet.note(getString(R.string.legacy_gestures));
        LinearLayout gestures = group(sheet.content(), true);
        SettingRows.addSegmentedRow(gestures, palette, getString(R.string.double_tap), getResources().getStringArray(R.array.double_tap_labels), g.doubleTapMode,
                index -> writeSetting(prefsStore.putInt(PipConstants.KEY_DOUBLE_TAP_MODE, index)));
        divide(gestures);
        SettingRows.addSegmentedRow(gestures, palette, getString(R.string.drag_bounce), getResources().getStringArray(R.array.spring_labels), g.springPreset,
                index -> writeSetting(prefsStore.putInt(PipConstants.KEY_SPRING_PRESET, index)));
        divide(gestures);
        SettingRows.addSwitchRow(gestures, palette, getString(R.string.float_free), getString(R.string.float_free_note), g.freeFloat,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_FREE_FLOAT, value)));
        divide(gestures);
        SettingRows.addSwitchRow(gestures, palette, getString(R.string.prevent_dismiss), getString(R.string.prevent_dismiss_note), g.disableDragDismiss,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_DISABLE_DRAG_DISMISS, value)));
        sheet.show();
    }

    private void showPlaybackSettings() {
        PipConfig g = prefsStore.getGlobalConfig();
        StudioSheet sheet = new StudioSheet(this, palette, getString(R.string.playback_captions));
        LinearLayout card = group(sheet.content(), true);
        SettingRows.addSwitchRow(card, palette, getString(R.string.custom_playback), getString(R.string.custom_playback_note), g.customMenuSeek,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_CUSTOM_MENU_SEEK, value)));
        divide(card);
        SettingRows.addSeekStepRow(card, palette, getString(R.string.skip_interval), g.seekStepSec,
                seconds -> writeSetting(prefsStore.putInt(PipConstants.KEY_SEEK_STEP_SEC, seconds)));
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.auto_close), getString(R.string.auto_close_note), g.closeOnCompletion,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_CLOSE_ON_COMPLETION, value)));
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.match_frame_rate), getString(R.string.match_frame_rate_note), g.frameRateSynergy,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_FRAME_RATE_SYNERGY, value)));
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.limit_hdr), getString(R.string.pip_only), g.suppressHdrHeadroom,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_SUPPRESS_HDR_HEADROOM, value)));
        divide(card);
        SettingRows.addSwitchRow(card, palette, getString(R.string.guard_captions), getString(R.string.guard_captions_note), g.edgeGuard,
                value -> writeSetting(prefsStore.putBoolean(PipConstants.KEY_EDGE_GUARD, value)));
        sheet.show();
    }

    private void showBackupSettings() {
        new StudioSheet(this, palette, getString(R.string.backups))
                .option(getString(R.string.export_all), R.drawable.ic_cp_box, getString(R.string.cp_backup_note), false, this::launchBackupExport)
                .option(getString(R.string.restore_backup), R.drawable.ic_cp_restore, getString(R.string.restore_backup_note), false, this::launchBackupImport)
                .danger(getString(R.string.reset_global), () -> new StudioSheet(this, palette, getString(R.string.reset_global_confirm))
                        .note(getString(R.string.reset_global_note))
                        .danger(getString(R.string.reset), () -> {
                            PrefsStore.ImportResult result = prefsStore.resetGlobalToDefaults();
                            if (!reportSave(result)) return;
                            if (result == PrefsStore.ImportResult.SAVED)
                                Toast.makeText(this, getString(R.string.reset_done), Toast.LENGTH_SHORT).show();
                            recreate();
                        }).secondary(getString(R.string.cancel), () -> {}).show()).show();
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
            Toast.makeText(this, getString(R.string.no_picker), Toast.LENGTH_SHORT).show();
        }
    }

    private void launchBackupImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_BACKUP_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, getString(R.string.no_picker), Toast.LENGTH_SHORT).show();
        }
    }

    private View buildSearchAndTabs() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(palette.unit(4.4f), palette.dp(2), palette.unit(4.4f), palette.dp(4));

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(UiDrawables.roundRect(palette.navBarTranslucent, palette.dp(17), 0, 0));
        searchBox.setPadding(palette.dp(14), 0, palette.dp(4), 0);
        searchBox.setMinimumHeight(palette.dp(46));

        ImageView sIcon = new ImageView(this);
        sIcon.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_cp_search, palette.secondaryLabel));
        searchBox.addView(sIcon, new LinearLayout.LayoutParams(palette.dp(16), palette.dp(16)));

        searchInputView = new EditText(this);
        searchInputView.setHint(R.string.search_apps_hint);
        searchInputView.setHintTextColor(palette.secondaryLabel);
        searchInputView.setTextColor(palette.label);
        searchInputView.setTextSize(palette.type(3.65f));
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
        searchClearView.setImageDrawable(UiDrawables.tintedVector(this, R.drawable.ic_cp_x, palette.secondaryLabel));
        searchClearView.setContentDescription(getString(R.string.rc6_search_clear));
        int pad = palette.dp(13);
        searchClearView.setPadding(pad,pad,pad,pad);
        searchClearView.setVisibility(View.GONE);
        searchClearView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchInputView.setText("");
            }
        });
        searchBox.addView(searchClearView, new LinearLayout.LayoutParams(palette.dp(44), palette.dp(44)));

        wrap.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        IosSegmentedControl seg = filter = new IosSegmentedControl(
                this,
                palette,
                new String[]{getString(R.string.tab_custom), getString(R.string.tab_pip), getString(R.string.tab_all)},
                1);
        FrostFrame.surface(searchBox, palette.dp(17));
        FrostFrame.surface(seg, palette.dp(19));
        seg.setBackground(UiDrawables.roundRect(palette.dark ? 0x99304760 : 0x38ecf6ff, palette.dp(19), 0, 0));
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

    private void showStatus(String status, boolean good) {
        boolean enabled = prefsStore.getGlobalConfig().globalEnabled;
        String title = !enabled ? getString(R.string.rc6_status_disabled)
                : good ? getString(R.string.rc6_enabled) : status;
        boolean warning = enabled && !good;
        int ink = warning ? (palette.dark ? 0xffffd083 : 0xff914800) : palette.label;
        diagBadgeView.setText(title);
        diagBadgeView.setTextColor(ink);
        statusDetail.setText(!enabled ? getString(R.string.rc6_status_off)
                : good ? "SystemUI · " + PipConstants.MODULE_VERSION_NAME
                : getString(status.equals(getString(R.string.reload_required))
                         ? R.string.rc6_status_update : R.string.rc6_status_hint));
        statusOrbit.setColor(warning ? ink : palette.dark ? 0xff8abfdf : 0xff3d668e);
        statusOrbit.setActive(enabled && good);
        statusCard.setBackground(warning ? UiDrawables.roundRect(palette.dark ? 0xf54c3512 : 0xffffefd5,
                palette.dp(23),0,0) : StudioChrome.glass(palette,palette.dp(23),false));
        editor.status(title, enabled && good);
    }

    private void refreshStatusSection() {
        final int gen = ++pingGeneration;
        SystemUiStatus.query(this, mainHandler, (status, extras) -> {
            if (gen != pingGeneration) return;
            legacyPip = status == SystemUiStatus.READY && "PiP".equals(SystemUiStatus.engine(extras));
            showStatus(getString(status.label), status == SystemUiStatus.READY);
        });
    }

    private final BroadcastReceiver packageChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String pkg = intent.getData().getSchemeSpecificPart();
            if (inventory == null && !prefsStore.hasAppOverride(pkg)) return;
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            iconCache.remove(pkg);
            waitingIcons.remove(pkg);
            refreshPackage(pkg);
        }
    };
    private final ExecutorService packageReader = Executors.newSingleThreadExecutor();

    private void refreshPackage(String pkg) {
        packageReader.execute(() -> {
            AppEntry current;
            try {
                current = appEntry(pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES));
            } catch (PackageManager.NameNotFoundException removed) {
                current = null;
            }
            AppEntry updated = current;
            mainHandler.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (inventory == null) {
                    if (updated == null) profileNames.remove(pkg);
                    else profileNames.put(pkg, updated.label);
                    return;
                }
                allApps.removeIf(app -> pkg.equals(app.packageName));
                if (updated != null) {
                    int at = Collections.binarySearch(allApps,updated,appOrder());
                    allApps.add(at < 0 ? -at - 1 : at,updated);
                }
                applyFilterAndSort();
            });
        });
    }

    private AppEntry appEntry(PackageInfo pi) {
        ApplicationInfo ai = pi.applicationInfo;
        if (ai == null) return null;
        String pkg = pi.packageName;
        boolean supportsPip = hasPipActivity(pi.activities);
        boolean isSystem = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        boolean isMedia = KNOWN_MEDIA_PACKAGES.contains(pkg) || PipConstants.isBiliFamilyPackage(pkg)
                || pkg.contains("danmaku") || pkg.contains("emby") || pkg.contains("jellyfin")
                || pkg.contains("mpv") || pkg.contains("vlc");
        if (!supportsPip && !isMedia && isSystem) return null;
        CharSequence name = ai.loadLabel(pm);
        String label = name != null ? name.toString().trim() : "";
        return new AppEntry(pkg, label.isEmpty() ? pkg : label, supportsPip, isSystem, isMedia,
                BiliCompatibility.from(pi));
    }

    private Comparator<AppEntry> appOrder() {
        Collator collator = Collator.getInstance(getResources().getConfiguration().getLocales().get(0));
        return Comparator.comparing((AppEntry a) -> !a.isKnownMedia)
                .thenComparing(a -> !a.supportsPip)
                .thenComparing((a,b) -> collator.compare(a.label, b.label));
    }

    private void loadAppsAsync() {
        if (inventory != null) return;
        inventory = new CompletableFuture<>();
        packageReader.execute(() -> {
            List<AppEntry> entries = new ArrayList<>();
            for (PackageInfo pi : pm.getInstalledPackages(PackageManager.GET_ACTIVITIES)) {
                if (Thread.currentThread().isInterrupted()) return;
                AppEntry entry = appEntry(pi);
                if (entry != null) entries.add(entry);
            }
            entries.sort(appOrder());
            mainHandler.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                allApps = entries;
                inventory.complete(null);
                applyFilterAndSort();
                listView.setSelectionFromTop(savedListIndex, savedListTop);
                profileNames.clear();
            });
        });
    }

    // ActivityInfo.FLAG_SUPPORTS_PICTURE_IN_PICTURE in the platform (not in SDK stubs).
    private static final int SUPPORTS_PIP = 0x00400000;

    private static boolean hasPipActivity(ActivityInfo[] activities) {
        if (activities == null) return false;
        for (ActivityInfo info : activities) {
            if (info != null && (info.flags & SUPPORTS_PIP) != 0) return true;
        }
        return false;
    }

    private void applyFilterAndSort() {
        if (isLoading()) return;
        String q = searchQuery.toLowerCase(Locale.ROOT);
        // Package order is prepared off the UI thread. Search only partitions
        // the stable list once, with no repeated preference reads in a sort.
        List<AppEntry> filtered = new ArrayList<>();
        List<AppEntry> inherited = new ArrayList<>();
        Set<String> customPackages = new HashSet<>(prefsStore.getOverriddenPackages());
        for (AppEntry entry : allApps) {
            boolean custom = customPackages.contains(entry.packageName);
            if (currentFilter == FilterMode.CUSTOM && !custom) {
                continue;
            }
            if (currentFilter == FilterMode.PIP_APPS && !entry.supportsPip && !entry.isKnownMedia && !custom) {
                continue;
            }
            if (!q.isEmpty()
                    && !entry.label.toLowerCase(Locale.ROOT).contains(q)
                    && !entry.packageName.toLowerCase(Locale.ROOT).contains(q)
                    && !(entry.support != null && ("bilibili".contains(q) || "b站".contains(q)))) {
                continue;
            }
            (custom ? filtered : inherited).add(entry);
        }
        filtered.addAll(inherited);
        filteredApps = filtered;
        appsHeaderView.setText(getString(R.string.section_apps) + "  " + filteredApps.size()
                + (currentFilter == FilterMode.CUSTOM ? "" : getString(R.string.app_count_custom) + customPackages.size()));
        listAdapter.notifyDataSetChanged();
    }

    private void openAppConfigSheet(AppEntry app) {
        openAppConfigSheet(app, null);
    }

    private void openAppConfigSheet(AppEntry app, Bundle restored) {
        appSheet = new AppConfigSheetDialog(this, palette, app, restored);
        appSheet.show();
    }

    private boolean writeSetting(PrefsStore.ImportResult result) {
        if (reportSave(result)) return true;
        // Rebind immediate settings to the restored store, preserving the editor draft.
        recreate();
        return false;
    }

    private void notifySaved() {
        Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show();
    }

    private final class AppListAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return isLoading() ? 1 : Math.max(1, filteredApps.size());
        }

        @Override
        public Object getItem(int position) {
            return (!isLoading() && position < filteredApps.size()) ? filteredApps.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (isLoading()) {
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
                empty.setText(getString(R.string.no_apps));
                empty.setTextColor(palette.secondaryLabel);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(palette.dp(24), palette.dp(32), palette.dp(24), palette.dp(32));
                return empty;
            }

            AppRow holder = convertView != null && convertView.getTag() instanceof AppRow
                    ? (AppRow) convertView.getTag() : new AppRow();
            holder.bind(filteredApps.get(position), position == 0, position == filteredApps.size() - 1);
            return holder.rowWrap;
        }
    }

    private final class AppRow {
        final int gap = palette.unit(2.6f), r = gap + palette.unit(2.5f);
        final FrameLayout rowWrap;
        final LinearLayout row;
        final AppIdentity identity;
        final TextView tagTv;
        final ImageView iconView;
        final View sep;

        AppRow() {
            rowWrap = new FrameLayout(MainActivity.this);
            rowWrap.setPadding(palette.unit(4.4f), 0, palette.unit(4.4f), 0);

            row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(gap, gap, palette.unit(3), gap);
            row.setMinimumHeight(palette.dp(68));
            iconView = new ImageView(MainActivity.this);
            UiDrawables.applyRoundedRectClip(iconView, r - gap);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(palette.unit(10.5f), palette.unit(10.5f));
            ilp.rightMargin = palette.unit(2.7f);
            row.addView(iconView, ilp);

            identity = new AppIdentity(MainActivity.this, palette);
            row.addView(identity, new LinearLayout.LayoutParams(0, -2, 1f));

            tagTv = new TextView(MainActivity.this);
            tagTv.setTextSize(palette.type(3.15f));
            tagTv.setMaxWidth(palette.unit(23));
            tagTv.setPadding(palette.dp(8), palette.dp(3), palette.dp(8), palette.dp(3));
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagLp.rightMargin = palette.dp(8);
            row.addView(tagTv, tagLp);

            ImageView chev = new ImageView(MainActivity.this);
            chev.setImageDrawable(UiDrawables.tintedVector(
                    MainActivity.this, R.drawable.ic_cp_right, palette.tertiaryLabel));
            row.addView(chev, new LinearLayout.LayoutParams(palette.dp(12), palette.dp(12)));

            rowWrap.addView(row, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            sep = new View(MainActivity.this);
            sep.setBackgroundColor(palette.separator);
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, palette.hairlinePx());
            slp.gravity = Gravity.BOTTOM;
            slp.leftMargin = gap + ilp.width + ilp.rightMargin;
            slp.rightMargin = palette.unit(4);
            rowWrap.addView(sep, slp);
            rowWrap.setTag(this);
        }

        void bind(AppEntry entry, boolean first, boolean last) {
            row.setBackground(UiDrawables.groupedRowBackground(palette.secondarySystemGroupedBackground,
                    palette.rowHighlight, first ? r : 0f, last ? r : 0f));
            sep.setVisibility(last ? View.GONE : View.VISIBLE);
            identity.bind(entry);
            boolean custom = prefsStore.hasAppOverride(entry.packageName);
            tagTv.setText(custom ? getString(R.string.custom) : entry.supportsPip ? getString(R.string.native_tag) : entry.isKnownMedia ? getString(R.string.media) : getString(R.string.other));
            tagTv.setTextColor(custom ? palette.systemBlue : palette.secondaryLabel);
            tagTv.setTypeface(custom ? palette.fontSemibold : palette.fontRegular);
            tagTv.setBackground(custom ? UiDrawables.roundRect(palette.tagBlueBg, palette.dpF(15f), 0, 0) : null);
            String pkg = entry.packageName;
            Drawable cached = iconCache.get(pkg);
            if (cached != null && cached == iconView.getDrawable() && pkg.equals(iconView.getTag())) return;
            iconView.setTag(pkg);
            iconView.setImageDrawable(cached);
            if (cached != null || executor.isShutdown()) return;
            Set<ImageView> views = waitingIcons.get(pkg);
            if (views != null) {
                views.add(iconView);
                return;
            }
            Set<ImageView> request = new HashSet<>();
            request.add(iconView);
            waitingIcons.put(pkg, request);
            executor.execute(() -> {
                Drawable icon;
                try { icon = pm.getApplicationIcon(pkg); }
                catch (PackageManager.NameNotFoundException | RuntimeException removed) { icon = null; }
                Drawable result = icon;
                mainHandler.post(() -> {
                    if (waitingIcons.get(pkg) != request) return;
                    waitingIcons.remove(pkg);
                    if (result == null || isDestroyed()) return;
                    iconCache.put(pkg, result);
                    for (ImageView target : request)
                        if (pkg.equals(target.getTag())) target.setImageDrawable(result);
                });
            });
        }
    }
}
