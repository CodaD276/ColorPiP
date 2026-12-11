package com.local.colorpip.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;

public final class ThemePalette {

    public static final float TEXT_LARGE_TITLE = 34f;
    public static final float TEXT_HEADLINE = 17f;
    public static final float TEXT_BODY = 17f;
    public static final float TEXT_SUBHEAD = 15f;
    public static final float TEXT_FOOTNOTE = 13f;
    public static final float TEXT_CAPTION = 12f;

    public final boolean dark;
    public final float density;

    public final Typeface fontRegular;
    public final Typeface fontSemibold;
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

    private ThemePalette(boolean dark, float density) {
        this.dark = dark;
        this.density = density;

        this.fontRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        this.fontSemibold = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        this.fontBold = Typeface.create("sans-serif", Typeface.BOLD);

        if (dark) {
            this.systemBlue = 0xFF0A84FF;
            this.systemBluePressed = 0xFF006AE0;
            this.systemGreen = 0xFF30D158;
            this.systemOrange = 0xFFFF9F0A;
            this.systemRed = 0xFFFF453A;

            this.label = 0xFFFFFFFF;
            this.secondaryLabel = 0x99EBEBF5;
            this.tertiaryLabel = 0x4DEBEBF5;

            this.systemGroupedBackground = 0xFF000000;
            this.secondarySystemGroupedBackground = 0xFF1C1C1E;
            this.sheetBackground = 0xFF1C1C1E;
            this.sheetCellBackground = 0xFF2C2C2E;
            this.sheetRowHighlight = 0xFF3A3A3C;

            this.separator = 0x99545458;
            this.searchFill = 0x3D767680;
            this.rowHighlight = 0xFF2C2C2E;

            this.segmentedThumb = 0xFF636366;
            this.navBarTranslucent = 0xEB000000;
            this.switchTrackOff = 0x52787880;
            this.grabber = 0x4DEBEBF5;

            this.tagBlueBg = 0x2E0A84FF;
            this.tagGreenBg = 0x2E30D158;
            this.tagOrangeBg = 0x2EFF9F0A;
        } else {
            this.systemBlue = 0xFF007AFF;
            this.systemBluePressed = 0xFF0062D1;
            this.systemGreen = 0xFF34C759;
            this.systemOrange = 0xFFFF9500;
            this.systemRed = 0xFFFF3B30;

            this.label = 0xFF000000;
            this.secondaryLabel = 0x993C3C43;
            this.tertiaryLabel = 0x4D3C3C43;

            this.systemGroupedBackground = 0xFFF2F2F7;
            this.secondarySystemGroupedBackground = 0xFFFFFFFF;
            this.sheetBackground = 0xFFF2F2F7;
            this.sheetCellBackground = 0xFFFFFFFF;
            this.sheetRowHighlight = 0xFFE5E5EA;

            this.separator = 0x4A3C3C43;
            this.searchFill = 0x1F767680;
            this.rowHighlight = 0xFFE5E5EA;

            this.segmentedThumb = 0xFFFFFFFF;
            this.navBarTranslucent = 0xEEF2F2F7;
            this.switchTrackOff = 0x29787880;
            this.grabber = 0x4D3C3C43;

            this.tagBlueBg = 0x1A007AFF;
            this.tagGreenBg = 0x1A34C759;
            this.tagOrangeBg = 0x1AFF9500;
        }
    }

    public static ThemePalette of(Context context) {
        int nightMask = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean dark = (nightMask == Configuration.UI_MODE_NIGHT_YES);
        float density = context.getResources().getDisplayMetrics().density;
        return new ThemePalette(dark, density);
    }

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
