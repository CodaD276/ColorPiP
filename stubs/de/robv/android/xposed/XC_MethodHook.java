package de.robv.android.xposed;

import java.lang.reflect.Member;

public abstract class XC_MethodHook {
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}

    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;

        public void setObjectExtra(String key, Object value) {
            throw new UnsupportedOperationException("Stub");
        }

        public Object getObjectExtra(String key) {
            throw new UnsupportedOperationException("Stub");
        }

        // Test-only storage. The runtime supplies the actual hook parameter.
        private Object result;

        public Object getResult() { return result; }

        public void setResult(Object result) { this.result = result; }

        public Throwable getThrowable() {
            throw new UnsupportedOperationException("Stub");
        }

        public void setThrowable(Throwable throwable) {
            throw new UnsupportedOperationException("Stub");
        }
    }

    public static class Unhook {
        public Member getHookedMethod() {
            throw new UnsupportedOperationException("Stub");
        }

        public void unhook() {
            throw new UnsupportedOperationException("Stub");
        }
    }
}
