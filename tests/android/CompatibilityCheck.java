package com.local.colorpip.ui;

import android.content.ClipboardManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import java.util.Map;

import static org.junit.Assert.*;
import static com.local.colorpip.ui.StudioCheck.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
public class CompatibilityCheck {
    private static BiliCompatibility lookup(String pkg, String version, long code, String abi) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        info.versionName = version;
        info.setLongVersionCode(code);
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.nativeLibraryDir = abi == null ? null : "/data/app/sample/lib/" + abi;
        return BiliCompatibility.from(info);
    }

    @Test public void editionVersionAndBuildAreIndependent() {
        String pkg = PipConstants.BILI_PACKAGE;
        assertNull(lookup(pkg + ".copy", "9.17.0", 9170300, "arm64"));
        assertNull(lookup("com.bilibili.app", "9.17.0", 9170300, "arm64"));
        BiliCompatibility base = lookup(pkg, "9.17.0", 9170300, "arm64");
        assertEquals(R.string.bili_supported, base.result);
        assertEquals(R.string.bili_checked, lookup(pkg, "9.18.0", 9180300, "arm64").result);
        assertEquals(R.string.bili_checked, lookup(pkg, "9.22.0", 9220300, "arm64").result);
        assertEquals(R.string.bili_changed, lookup(pkg, "9.23.0", 9230300, "arm64").result);
        assertEquals(R.string.bili_old_records, lookup(pkg, "9.16.1", 9161100, "arm").result);
        assertEquals(R.string.bili_different, lookup(pkg, "9.17.0", 9170300, null).result);
        assertEquals(R.string.bili_different, lookup(pkg, "9.17.0", 9170300, "x86_64").result);
        assertEquals(R.string.bili_different, lookup(pkg, "9.17.0", (1L<<32)+9170300, "arm64").result);
        assertEquals(R.string.bili_unverified, lookup(pkg, null, 9170300, "arm64").result);
        assertEquals(R.string.bili_unverified, lookup(pkg, "9.99", 999, "arm64").result);
        assertEquals(11, base.versions(R.string.bili_old_records).split("·").length);
        BiliCompatibility hd = lookup(PipConstants.BILI_HD_PACKAGE, "2.5.0", 2050200, "arm64");
        assertEquals(R.string.bili_details, hd.badge());
        assertTrue(hd.versions(R.string.bili_supported).isEmpty());
        assertEquals(R.string.bili_limited, hd.result);
        assertEquals(R.string.bili_limited, lookup(PipConstants.BILI_IN_PACKAGE, "6.10.0", 9220200, null).result);
        assertEquals(R.string.bili_unverified, lookup(PipConstants.BILI_IN_PACKAGE, "9.17.0", 9170300, "arm64").result);
    }

    @Test public void badgeDisclosureCopyAndReuse() throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = controller.get();
            insets(h);
            h.switchPage(1);
            settle(h);
            BiliCompatibility profile = lookup(PipConstants.BILI_PACKAGE, "9.17.0", 9170300, "arm64");
            AppIdentity view = new AppIdentity(h, ThemePalette.of(h));
            view.bind(new AppEntry(PipConstants.BILI_PACKAGE, "哔哩哔哩", true, false, true, profile));
            int width = (int)(98 * h.getResources().getDisplayMetrics().density);
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0);
            view.layout(0, 0, width, view.getMeasuredHeight());
            TextView badge = named(view, "特殊适配");
            assertNotNull(badge);
            assertTrue(badge.getContentDescription().toString().contains("哔哩哔哩"));
            assertEquals(0, badge.getLayout().getEllipsisCount(0));
            assertNotNull(view.getTouchDelegate());
            assertTrue(badge.performClick());
            snapSheet(h, "support-zh");
            View sheet = dialog().getWindow().getDecorView();
            assertNotNull(named(sheet, "国内版 · 9.17.0\n基础播放已适配"));
            assertTrue(named(sheet, "其他已核查版本").performClick());
            assertTrue(named(sheet, "收起版本列表").performClick());
            assertTrue(named(sheet, "复制版本信息").performClick());
            String text = h.getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString();
            assertTrue(text.contains("国内版") && text.contains("9.17.0") && text.contains(PipConstants.MODULE_VERSION_NAME));
            view.bind(new AppEntry("com.example.other", "哔哩哔哩", false, false, false));
            assertEquals(View.GONE, badge.getVisibility());
            assertNull(view.getTouchDelegate());
            assertNull(badge.getContentDescription());
        }
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h690dp-xxhdpi")
    public void englishNavigationAndLanguagePicker() throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = controller.get();
            insets(h);
            assertEquals("Global", h.getString(R.string.global));
            // A saved label belongs to the old locale. Preserve the draft, not the global label.
            PipEditor editor = field(h, "editor");
            android.os.Bundle state = new android.os.Bundle();
            editor.draft = editor.draft.with(com.local.colorpip.core.PipLayout.X, 29, true);
            editor.saveState(state);
            state.putString("studio.name", "全局配置");
            editor.restore(state);
            assertEquals("Global", field(editor, "name"));
            assertEquals(29, editor.draft.get(com.local.colorpip.core.PipLayout.X));
            editor.open(null, "Global");
            assertEquals("Close settings", h.getString(R.string.parameters, "Close"));
            assertEquals("Increase Radius", h.getString(R.string.increase, "Radius"));
            assertEquals("Enter Default, now 58%", h.getString(R.string.enter_number, "Default", "58%"));
            snap(h, "home-en");
            h.switchPage(2);
            settle(h);
            snap(h, "settings-en");
            Map<String,?> settings = h.prefsStore.raw().getAll();
            clickRow(h, "语言");
            snapSheet(h, "picker-en");
            View picker = dialog().getWindow().getDecorView();
            assertNotNull(named(picker, "System default"));
            assertNotNull(named(picker, "English"));
            assertTrue(named(picker, "简体中文").performClick());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("zh-CN", AppLanguage.choice(controller.get()));
            assertEquals(settings, controller.get().prefsStore.raw().getAll());
            if (Build.VERSION.SDK_INT < 33) {
                assertEquals("Language", controller.get().getString(R.string.language_entry));
                assertEquals(2, controller.get().studio.current());
            }
        }
    }

    @Test @Config(qualifiers="zh-rTW-w364dp-h792dp-night-xxhdpi")
    public void traditionalChineseUsesSimplifiedInterface() throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = controller.get();
            insets(h);
            assertEquals("设置", h.getString(R.string.settings));
            assertEquals("Language", h.getString(R.string.language_entry));
            h.switchPage(2);
            settle(h);
            clickRow(h, "Language");
            assertNotNull(named(dialog().getWindow().getDecorView(), "跟随系统"));
            dialog().dismiss();
        }
    }
}
