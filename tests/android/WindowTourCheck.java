package com.local.colorpip.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.widget.TextView;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;
import com.local.colorpip.R;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "zh-rCN-w360dp-h760dp-xxhdpi")
public class WindowTourCheck {
    private static final String APP = "example.player";

    private static TextView action(MainActivity host, int id) {
        Dialog sheet = StudioCheck.dialog();
        TextView button = StudioCheck.named(sheet.getWindow().getDecorView(), host.getString(id));
        assertNotNull(host.getString(id), button);
        return button;
    }

    @Test public void upgradeTourUsesRealPagesAndDoesNotMutateSettings() {
        Context app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences(PipConstants.PREFS_NAME, 0).edit().putInt("default_width_pct",65).commit();
        PrefsStore seed = new PrefsStore(app);
        Map<String, ?> before = seed.raw().getAll();
        Intent launch = new Intent(Intent.ACTION_MAIN).setClass(app, MainActivity.class);
        try (var c = Robolectric.buildActivity(MainActivity.class,launch).setup()) {
            MainActivity host = c.get();
            StudioCheck.insets(host);
            StudioCheck.settle(host);
            assertTrue(action(host,R.string.tour_next).getBackground() instanceof FacetDrawable);
            action(host,R.string.tour_next).performClick();
            action(host,R.string.tour_next).performClick();
            assertEquals(1,host.studio.current());
            c.recreate();
            host = c.get();
            StudioCheck.insets(host);
            StudioCheck.settle(host);
            assertEquals(1,host.studio.current());
            action(host,R.string.tour_prev).performClick();
            assertEquals(0,host.studio.current());
            for (int i=0;i<3;i++) action(host,R.string.tour_next).performClick();
            assertEquals(2,host.studio.current());
            action(host,R.string.tour_done).performClick();
            assertEquals(0,host.studio.current());
            assertEquals(before,seed.raw().getAll());
        }
        try (var c = Robolectric.buildActivity(MainActivity.class,launch).setup()) {
            MainActivity host = c.get();
            StudioCheck.insets(host);
            StudioCheck.settle(host);
            Dialog d = ShadowDialog.getLatestDialog();
            assertTrue(d == null || !d.isShowing());
            host.switchPage(2);
            StudioCheck.clickRow(host,host.getString(R.string.tour_name));
            action(host,R.string.tour_skip).performClick();
            assertEquals(before,seed.raw().getAll());
            assertEquals(0,host.studio.current());
        }
    }

    @Test public void settingsAreDraftedAndOnlySavedOnConfirmation() {
        try (var c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host=c.get();
            StudioCheck.insets(host);
            host.switchPage(2);
            StudioCheck.settle(host);
            PrefsStore store=host.prefsStore;
            WindowSheet.edge(host,ThemePalette.of(host));
            action(host,R.string.edge_relative).performClick();
            StudioCheck.named(StudioCheck.dialog().getWindow().getDecorView(),"+").performClick();
            assertFalse(store.getGlobalConfig().relativeEdge);
            action(host,R.string.save).performClick();
            assertTrue(store.getGlobalConfig().relativeEdge);
            int last=store.getGlobalConfig().edgeValue;
            WindowSheet.edge(host,ThemePalette.of(host));
            action(host,R.string.edge_fixed).performClick();
            action(host,R.string.edge_relative).performClick();
            action(host,R.string.save).performClick();
            assertEquals(last,store.getGlobalConfig().edgeValue);
            StudioSheet parent=new StudioSheet(host,ThemePalette.of(host),"test");
            WindowSheet.landscapeOption(host,ThemePalette.of(host),parent,null);
            parent.show();
            ((android.view.ViewGroup)parent.content().getChildAt(0)).getChildAt(0).performClick();
            action(host,R.string.landscape_follow).performClick();
            assertTrue(store.getGlobalConfig().hasLandscapeSize());
            action(host,R.string.save).performClick();
            assertFalse(store.getGlobalConfig().hasLandscapeSize());
        }
    }

    @Test public void landscapeEditsLeaveDormantGroupsAlone() {
        PrefsStore store = new PrefsStore(RuntimeEnvironment.getApplication());
        String pkg = PipConstants.BILI_PACKAGE;
        assertEquals(22,store.getSavedConfig(pkg).cornerRadiusDp);
        assertEquals(26,store.getConfigForPackage(pkg).cornerRadiusDp);
        assertTrue(store.saveLandscape(pkg,new int[]{56,73,90}).saved());
        PipConfig active = store.getConfigForPackage(pkg);
        assertEquals(73,active.widthPct(1,true));
        assertEquals(26,active.cornerRadiusDp);
        assertFalse(active.hasLayoutOverride);
        assertFalse(active.hasPlaybackOverride);
        assertTrue(store.saveLandscape(pkg,null).saved());
        assertFalse(store.hasAppOverride(pkg));
        assertEquals(22,store.getSavedConfig(pkg).cornerRadiusDp);
        assertEquals(68,store.getConfigForPackage(pkg).widthPct(1,true));
        assertTrue(store.saveAppOverride(pkg,true,true,Map.of(PipConstants.SUFFIX_DEFAULT_WIDTH_PCT,64)).saved());
        assertTrue(store.saveLandscape(pkg,new int[]{60,70,85}).saved());
        assertTrue(store.saveLandscape(pkg,null).saved());
        active = store.getConfigForPackage(pkg);
        assertTrue(active.hasLayoutOverride);
        assertTrue(active.hasPlaybackOverride);
        assertEquals(64,active.widthPct(1,true));
        assertEquals(64,active.widthPct(1,false));
    }

    @Test public void overRangeConversionAndResetRemainDrafts() {
        try (var c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host=c.get();
            StudioCheck.insets(host);
            StudioCheck.settle(host);
            PrefsStore store = host.prefsStore;
            assertTrue(store.saveEdge(true,800).saved());
            WindowSheet.edge(host,ThemePalette.of(host));
            action(host,R.string.edge_fixed).performClick();
            action(host,R.string.save).performClick();
            assertTrue(store.getGlobalConfig().relativeEdge);
            WindowSheet.edge(host,ThemePalette.of(host));
            action(host,R.string.edge_fixed).performClick();
            StudioCheck.named(StudioCheck.dialog().getWindow().getDecorView(),"−").performClick();
            action(host,R.string.save).performClick();
            assertFalse(store.getGlobalConfig().relativeEdge);
            assertEquals(240,store.getGlobalConfig().edgeValue);
            WindowSheet.edge(host,ThemePalette.of(host));
            action(host,R.string.reset_field).performClick();
            assertEquals(240,store.getGlobalConfig().edgeValue);
            action(host,R.string.save).performClick();
            assertEquals(100,store.getGlobalConfig().edgeValue);
        }
    }

    @Test public void independentLayoutAndLegacyImport() throws Exception {
        PrefsStore store = new PrefsStore(RuntimeEnvironment.getApplication());
        PipConfig global = store.getGlobalConfig();
        assertTrue(global.hasLandscapeSize());
        assertEquals(68, global.widthPct(1,true));
        assertEquals(58, global.widthPct(1,false));
        assertTrue(store.saveLandscape(APP,new int[]{60,70,85}).saved());
        PipConfig app = store.getConfigForPackage(APP);
        assertTrue(app.hasAppOverride);
        assertFalse(app.hasLayoutOverride);
        assertFalse(app.usesOwnSize(false));
        assertTrue(app.usesOwnSize(true));
        assertFalse(app.hasPlaybackOverride);
        assertEquals(70,app.widthPct(1,true));
        assertEquals(58,app.widthPct(1,false));
        assertTrue(store.saveEdge(true,275).saved());
        assertEquals(35,store.getGlobalConfig().edgePx(2772,1272,3.5f));
        String snapshot=store.exportDocument();
        assertFalse(snapshot.contains("colorpip_tour"));
        assertTrue(store.putBoolean(PipConstants.KEY_GLOBAL_ENABLED,false).saved());
        assertTrue(store.importBackup("{\"entries\":{\"edge_margin_dp\":7}}").saved());
        assertFalse(store.getGlobalConfig().globalEnabled);
        assertTrue(store.importBackup("{\"schema\":\"colorpip_backup_v1\",\"versionCode\":125,"
                + "\"entries\":{\"edge_margin_dp\":7}}").saved());
        assertFalse(store.getGlobalConfig().relativeEdge);
        assertEquals(70,store.getGlobalConfig().edgeValue);
        assertTrue(store.importBackup(snapshot).saved());
        assertTrue(store.getGlobalConfig().relativeEdge);
        assertEquals(70,store.getConfigForPackage(APP).widthPct(1,true));
        JSONObject bad=new JSONObject(snapshot);
        bad.getJSONObject("entries").put("app:example.player:landscape_max_width_pct",45);
        assertEquals(PrefsStore.ImportResult.INVALID,store.importBackup(bad.toString()));
        assertEquals(85,store.getConfigForPackage(APP).widthPct(2,true));
        String old="{\"schema\":\"colorpip_backup_v1\",\"versionCode\":125,\"entries\":"
            +"{\"global_enabled\":true,\"min_width_pct\":58,\"default_width_pct\":65,\"max_width_pct\":91,"
            +"\"corner_radius_dp\":26,\"menu_style\":1,\"edge_margin_dp\":8}}";
        assertTrue(store.importBackup(old).saved());
        assertFalse(store.getGlobalConfig().hasLandscapeSize());
        assertEquals(65,store.getGlobalConfig().widthPct(1,true));
        assertEquals(91,store.getGlobalConfig().widthPct(2,true));
        assertFalse(store.getGlobalConfig().relativeEdge);
        assertTrue(store.saveEdge(false,85).saved());
        assertEquals(85,store.getGlobalConfig().edgeValue);
        assertTrue(store.resetGlobalToDefaults().saved());
        assertEquals(100,store.getGlobalConfig().edgeValue);
    }
}
