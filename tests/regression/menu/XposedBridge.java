package de.robv.android.xposed;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

/** Track attachment and real rollback requests from PhonePipMenu.bind. */
public final class XposedBridge {
    public static final Map<Member, XC_MethodHook> hooks = new HashMap<>();
    public static Member refused;
    public static boolean throwing;
    public static int calls;

    public static XC_MethodHook.Unhook hookMethod(Member member, XC_MethodHook callback) {
        calls++;
        if (member.equals(refused)) {
            if (throwing) throw new IllegalStateException("bridge failed");
            return null;
        }
        if (hooks.put(member, callback) != null) throw new AssertionError("duplicate hook");
        return new XC_MethodHook.Unhook() {
            @Override public void unhook() {
                if (!hooks.remove(member, callback)) throw new AssertionError("incorrect rollback");
            }
        };
    }
}
