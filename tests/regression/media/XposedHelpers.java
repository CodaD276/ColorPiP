package de.robv.android.xposed;
import java.lang.reflect.Method;
public final class XposedHelpers {
    public static float getFloatField(Object x,String k){
        try {return x.getClass().getField(k).getFloat(x);}
        catch(ReflectiveOperationException ex){throw new IllegalArgumentException(ex);}
    }
    public static int getIntField(Object x,String k){
        try {return x.getClass().getField(k).getInt(x);}
        catch(ReflectiveOperationException ex){throw new IllegalArgumentException(ex);}
    }
    public static final java.util.Map<String,XC_MethodHook> registry = new java.util.HashMap<>();
    public static Class<?> findClassIfExists(String n,ClassLoader cl) {
        if (n.equals("com.android.wm.shell.pip.phone.PipTouchHandler")
                || n.equals("com.android.wm.shell.pip2.phone.PipTouchHandler")) {
            try { return cl.loadClass("com.local.colorpip.xposed.LegacyTouchProbe$Touch"); }
            catch (ClassNotFoundException e) { throw new IllegalStateException(e); }
        }
        String suffix = n.endsWith(".IjkMediaPlayer") ? "Decoder" : n.endsWith(".AbstractMediaPlayer") ? "AbstractDecoder" :
            n.endsWith("$Stub$Proxy") ? "ProxyDecoder" : null;
        if (suffix==null)return null;
        try { return Class.forName("com.local.colorpip.xposed.MediaOwnershipProbe$"+suffix,true,cl); }
        catch(ClassNotFoundException e){throw new IllegalStateException(e);}
    }
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> c, String name, Object... args){
        registry.put(c.getSimpleName()+"."+name,(XC_MethodHook)args[args.length-1]);return new XC_MethodHook.Unhook();
    }
    public static Object callMethod(Object obj, String name, Object... args) {
        try {
            for (Method m : obj.getClass().getMethods()) {
                if (name.equals(m.getName()) && m.getParameterCount()==args.length) return m.invoke(obj,args);
            }
            throw new UnsupportedOperationException(name);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }
}
