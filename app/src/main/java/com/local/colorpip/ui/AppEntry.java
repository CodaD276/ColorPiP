package com.local.colorpip.ui;

import android.graphics.drawable.Drawable;

public final class AppEntry {
    public final String packageName;
    public final String label;
    public final boolean supportsPip;
    public final boolean isSystemApp;
    public final boolean isKnownMedia;
    public Drawable icon;

    public AppEntry(String packageName, String label, boolean supportsPip, boolean isSystemApp, boolean isKnownMedia) {
        this.packageName = packageName;
        this.label = label;
        this.supportsPip = supportsPip;
        this.isSystemApp = isSystemApp;
        this.isKnownMedia = isKnownMedia;
    }
}
