package com.local.colorpip.xposed;

import com.local.colorpip.core.PipConfig;

final class HookPreferences {
    static PipConfig config = PipConfig.defaults();
    static PipConfig read(String pkg) { return config; }
}
