package com.local.colorpip.ui;

import android.app.LocaleManager;
import android.content.Context;
import android.os.Build;
import android.os.LocaleList;

import com.local.colorpip.R;
import java.util.Locale;

/** Keep the interface language private to ColorPiP. It never enters module preferences. */
final class AppLanguage {
    private static final String LOCAL = "interface_language";
    private static final String CHINESE = "zh-CN";
    private static final String ENGLISH = "en";

    private AppLanguage() {}

    static String choice(Context context) {
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleList selected = context.getSystemService(LocaleManager.class).getApplicationLocales();
            if (selected.isEmpty()) return "";
            return "zh".equals(selected.get(0).getLanguage()) ? CHINESE : ENGLISH;
        }
        return context.getSharedPreferences(LOCAL, Context.MODE_PRIVATE).getString("tag", "");
    }

    static Locale override(Context base, String choice) {
        if (Build.VERSION.SDK_INT < 33 && !choice.isEmpty()) return Locale.forLanguageTag(choice);
        // Simplified Chinese is the only Chinese translation, including for Hant system locales.
        Locale first = base.getResources().getConfiguration().getLocales().get(0);
        if ("zh".equals(first.getLanguage()) && !Locale.SIMPLIFIED_CHINESE.equals(first)) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        return null;
    }

    static String description(Context context, String tag) {
        if (CHINESE.equals(tag)) return "简体中文";
        if (ENGLISH.equals(tag)) return "English";
        return context.getString(R.string.language_system);
    }

    static void show(MainActivity host, ThemePalette p) {
        String selected = choice(host);
        StudioSheet sheet = new StudioSheet(host, p, "语言 · Language");
        for (String tag : new String[]{"", CHINESE, ENGLISH}) {
            sheet.option(description(host, tag), 0, null, selected.equals(tag), () -> {
                if (selected.equals(tag)) return;
                if (Build.VERSION.SDK_INT >= 33) {
                    host.getSystemService(LocaleManager.class).setApplicationLocales(LocaleList.forLanguageTags(tag));
                } else {
                    host.getSharedPreferences(LOCAL, Context.MODE_PRIVATE).edit().putString("tag", tag).apply();
                    host.recreate();
                }
            });
        }
        sheet.show();
    }
}
