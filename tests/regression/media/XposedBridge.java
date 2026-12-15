package de.robv.android.xposed;
public final class XposedBridge {
    public static java.util.Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> c, String name, XC_MethodHook hook) {
        XposedHelpers.registry.put(c.getSimpleName()+"."+name,hook);return java.util.Set.of();
    }
    public static java.util.Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> c, XC_MethodHook hook) {
        XposedHelpers.registry.put(c.getSimpleName()+".<init>",hook);return java.util.Set.of();
    }
    public static void log(String msg) {}
}
