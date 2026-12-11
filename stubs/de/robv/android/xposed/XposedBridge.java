package de.robv.android.xposed;

import java.util.Set;

public final class XposedBridge {
    public static XC_MethodHook.Unhook hookMethod(java.lang.reflect.Member method, XC_MethodHook hook) {
        throw new UnsupportedOperationException("Stub");
    }

    public static void log(String text) {
        throw new UnsupportedOperationException("Stub");
    }

    public static void log(Throwable t) {
        throw new UnsupportedOperationException("Stub");
    }

    public static Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> hookClass, String methodName, XC_MethodHook callback) {
        throw new UnsupportedOperationException("Stub");
    }

    public static Set<XC_MethodHook.Unhook> hookAllConstructors(
            Class<?> hookClass, XC_MethodHook callback) {
        throw new UnsupportedOperationException("Stub");
    }
}
