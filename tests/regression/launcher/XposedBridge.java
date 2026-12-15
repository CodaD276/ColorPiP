package de.robv.android.xposed;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** Records the real hook callbacks. No Launcher class is loaded from an APK. */
public final class XposedBridge {
    public static final Map<Member, XC_MethodHook> hooks = new HashMap<>();
    public static String reject;

    public static XC_MethodHook.Unhook hookMethod(Member member, XC_MethodHook callback) {
        if (member.getName().equals(reject)) return null;
        if (hooks.put(member, callback) != null) throw new AssertionError("duplicate callback");
        return new XC_MethodHook.Unhook();
    }

    private static XC_MethodHook.MethodHookParam call(Member member, Object target, Object[] args) {
        XC_MethodHook.MethodHookParam call = new XC_MethodHook.MethodHookParam();
        call.method = member;
        call.thisObject = target;
        call.args = args;
        return call;
    }

    public static XC_MethodHook.MethodHookParam before(Member member, Object target, Object... args)
            throws Throwable {
        XC_MethodHook.MethodHookParam call = call(member, target, args);
        hooks.get(member).beforeHookedMethod(call);
        return call;
    }

    /** The SDK stub has no returnEarly bit. A void hook calls setResult(null) to skip the original. */
    public static void invokeVoid(Method method, Object target, Object... args) throws Throwable {
        XC_MethodHook.MethodHookParam call = call(method, target, args);
        Object untouched = new Object();
        call.setResult(untouched);
        hooks.get(method).beforeHookedMethod(call);
        if (call.getResult() == untouched) call.setResult(method.invoke(target, call.args));
        after(call);
    }

    public static void after(XC_MethodHook.MethodHookParam call) throws Throwable {
        hooks.get(call.method).afterHookedMethod(call);
    }

    public static void log(String message) {}
    public static void log(Throwable failure) { throw new AssertionError(failure); }
}
