package de.robv.android.xposed;
public final class XposedHelpers {
    public static Class<?> findClassIfExists(String name,ClassLoader loader) {
        try {
            if (name.endsWith(".PipMenuView")) return loader.loadClass("com.local.colorpip.xposed.ShellProbe$Menu");
            if (name.endsWith(".PhonePipMenuController")) return loader.loadClass("com.local.colorpip.xposed.ShellProbe$Controller");
        } catch(Exception e) {throw new RuntimeException(e);}
        return null;
    }
    public static Object getObjectField(Object obj,String name){
        try {
            java.lang.reflect.Field f=obj.getClass().getDeclaredField(name);
            f.setAccessible(true);return f.get(obj);
        }catch(ReflectiveOperationException failure){throw new RuntimeException(failure);}
    }
    public static Object callMethod(Object obj,String name,Object... args) {
        if ("hideMenu".equals(name)) throw new NoSuchMethodError("hideMenu/4 unavailable on test host");
        if("isActivityTypeStandardOrUndefined".equals(name)) return Boolean.TRUE;
        if ("getRunningTaskInfo".equals(name) || "runOnIdle".equals(name)) {
            try {
                Class<?> type = "runOnIdle".equals(name) ? Runnable.class : int.class;
                var method = obj.getClass().getDeclaredMethod(name, type);
                method.setAccessible(true);
                return method.invoke(obj, args);
            } catch (ReflectiveOperationException failure) {throw new RuntimeException(failure);}
        }
        throw new UnsupportedOperationException(name);
    }
}
