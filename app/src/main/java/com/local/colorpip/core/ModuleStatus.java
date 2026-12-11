package com.local.colorpip.core;

/**
 * Runtime self-check status. ColorPiPHook intercepts isSelfHookActive() inside the
 * module's own process to confirm LSPosed is active.
 */
public final class ModuleStatus {

    private ModuleStatus() {}

    public static boolean isSelfHookActive() {
        return false;
    }
}
