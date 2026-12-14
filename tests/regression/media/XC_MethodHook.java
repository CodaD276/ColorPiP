package de.robv.android.xposed;
import java.lang.reflect.Member;
public abstract class XC_MethodHook {
    protected void beforeHookedMethod(MethodHookParam p) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam p) throws Throwable {}
    public void before(MethodHookParam p) throws Throwable { beforeHookedMethod(p); }
    public void after(MethodHookParam p) throws Throwable { afterHookedMethod(p); }
    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        private Object result;
        private final java.util.Map<String,Object> extras = new java.util.HashMap<>();
        public void setObjectExtra(String k, Object v) { extras.put(k,v); }
        public Object getObjectExtra(String k) { return extras.get(k); }
        public Object getResult() { return result; }
        public void setResult(Object o){ result=o; }
        public Throwable getThrowable() { return null; }
    }
    public static class Unhook {}
}
