package com.local.colorpip.ui;

public final class AppEntry {
    public final String packageName;
    public final String label;
    public final boolean supportsPip;
    public final boolean isSystemApp;
    public final boolean isKnownMedia;
    final BiliCompatibility support;

    public AppEntry(String packageName, String label, boolean supportsPip, boolean isSystemApp, boolean isKnownMedia) {
        this(packageName, label, supportsPip, isSystemApp, isKnownMedia, null);
    }

    AppEntry(String packageName, String label, boolean supportsPip, boolean isSystemApp,
            boolean isKnownMedia, BiliCompatibility support) {
        this.support = support;
        this.packageName = packageName;
        this.label = label;
        this.supportsPip = supportsPip;
        this.isSystemApp = isSystemApp;
        this.isKnownMedia = isKnownMedia;
    }
}
