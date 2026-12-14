package com.local.colorpip.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;

public final class ThemePalette {

    public static final float TEXT_LARGE_TITLE = 34f;
    public static final float TEXT_HEADLINE = 17f;
    public static final float TEXT_BODY = 14f;
    public static final float TEXT_SUBHEAD = 13f;
    public static final float TEXT_FOOTNOTE = 12f;
    public static final float TEXT_CAPTION = 12f;

    public final boolean dark;
    public final float density;

    public final Typeface fontRegular;
    public final Typeface fontMedium;
    public final Typeface fontNav;
    public final Typeface fontSemibold;
    public final Typeface fontSheet;
    private final float shortDp;
    public final Typeface fontBold;

    public final int systemBlue;
    public final int systemBluePressed;
    public final int systemGreen;
    public final int systemOrange;
    public final int systemRed;

    public final int label;
    public final int secondaryLabel;
    public final int tertiaryLabel;

    public final int systemGroupedBackground;
    public final int secondarySystemGroupedBackground;
    public final int sheetBackground;
    public final int sheetCellBackground;
    public final int sheetRowHighlight;

    public final int separator;
    public final int searchFill;
    public final int rowHighlight;

    public final int segmentedThumb;
    public final int navBarTranslucent;
    public final int switchTrackOff;
    public final int grabber;

    public final int tagBlueBg;
    public final int tagGreenBg;
    public final int tagOrangeBg;

    private ThemePalette(boolean dark, float density, float shortDp) {
        this.shortDp = Math.max(320, Math.min(shortDp, 420));
        this.dark = dark;
        this.density = density;

        this.fontRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        this.fontMedium = Typeface.create(fontRegular, 500, false);
        this.fontNav = Typeface.create(fontRegular, 550, false);
        this.fontSemibold = Typeface.create(fontRegular, 630, false);
        this.fontSheet = Typeface.create(fontRegular, 650, false);
        this.fontBold = Typeface.create(fontRegular, 720, false);

        if (dark) {
            this.systemBlue = 0xFF80CEFF;
            this.systemBluePressed = 0xFF006AE0;
            this.systemGreen = 0xFF30D158;
            this.systemOrange = 0xFFFF9F0A;
            this.systemRed = 0xFFFF453A;

            this.label = 0xFFFFFFFF;
            this.secondaryLabel = 0xFFB9CCE0;
            this.tertiaryLabel = 0xFF97A7BE;

            this.systemGroupedBackground = 0xFF0B1421;
            this.secondarySystemGroupedBackground = 0xC91A2B40;
            this.sheetBackground = 0xE1101F32;
            this.sheetCellBackground = 0xF51A2C42;
            this.sheetRowHighlight = 0xFF3A3A3C;

            this.separator = 0x25C4DCFC;
            this.searchFill = 0x16C0DFFF;
            this.rowHighlight = 0xF51A2C42;

            this.segmentedThumb = 0xAC364961;
            this.navBarTranslucent = 0xE0101F32;
            this.switchTrackOff = 0x52787880;
            this.grabber = 0xFF97A7BE;

            this.tagBlueBg = 0x2E0A84FF;
            this.tagGreenBg = 0x2E30D158;
            this.tagOrangeBg = 0x2EFF9F0A;
        } else {
            this.systemBlue = 0xFF005EB8;
            this.systemBluePressed = 0xFF0062D1;
            this.systemGreen = 0xFF34C759;
            this.systemOrange = 0xFFFF9500;
            this.systemRed = 0xFFFF3B30;

            this.label = 0xFF10233B;
            this.secondaryLabel = 0xFF49617C;
            this.tertiaryLabel = 0xFF59718B;

            this.systemGroupedBackground = 0xFFF0F5FA;
            this.secondarySystemGroupedBackground = 0xD9FFFFFF;
            this.sheetBackground = 0xE6F4F8FE;
            this.sheetCellBackground = 0xFFFFFFFF;
            this.sheetRowHighlight = 0xFFE5E5EA;

            this.separator = 0x1A1C3969;
            this.searchFill = 0x15284977;
            this.rowHighlight = 0xFFE5E5EA;

            this.segmentedThumb = 0xEAFFFFFF;
            this.navBarTranslucent = 0xE6F4F8FE;
            this.switchTrackOff = 0x29787880;
            this.grabber = 0xFF59718B;

            this.tagBlueBg = 0x1A007AFF;
            this.tagGreenBg = 0x1A34C759;
            this.tagOrangeBg = 0x1AFF9500;
        }
    }

    public static ThemePalette of(Context context) {
        int nightMask = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean dark = (nightMask == Configuration.UI_MODE_NIGHT_YES);
        float density = context.getResources().getDisplayMetrics().density;
        Configuration config = context.getResources().getConfiguration();
        return new ThemePalette(dark, density, Math.min(config.screenWidthDp, config.screenHeightDp));
    }

    // Use a fraction of the portrait width, including in landscape.
    public float type(float percent) { return shortDp * percent / 100f; }
    public int unit(float percent) { return Math.round(type(percent) * density); }

    public int dp(int value) {
        return Math.round(value * density);
    }

    public float dpF(float value) {
        return value * density;
    }

    public int hairlinePx() {
        return Math.max(1, Math.round(0.5f * density));
    }
}
