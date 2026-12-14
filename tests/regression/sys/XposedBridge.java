package de.robv.android.xposed;
public final class XposedBridge {
    public static void log(String message){System.out.println("Xposed log: "+message);}
    public static void log(Throwable t){System.out.println("Xposed log: "+t);}
}
