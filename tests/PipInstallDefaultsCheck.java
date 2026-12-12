import android.content.SharedPreferences;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public final class PipInstallDefaultsCheck {
    private static void check(Map<String, Object> values, boolean expected) {
        SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "contains": return values.containsKey(args[0]);
                        case "getAll": return values;
                        default: return values.getOrDefault(args[0], args[1]);
                    }
                });
        if (PipConfig.resolve(prefs, null).closeOnCompletion != expected
                || PipConfig.resolve(prefs, PipConstants.BILI_PACKAGE).closeOnCompletion != expected)
            throw new AssertionError(values.toString());
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        Map<String, Object> saved = new HashMap<>();
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, values) -> {
                    saved.put((String) values[0], values[1]);
                    return proxy;
                });
        var writer = com.local.colorpip.core.PrefsStore.class.getDeclaredMethod(
                "writeGlobalDefaults", SharedPreferences.Editor.class);
        writer.setAccessible(true);
        writer.invoke(null, editor);
        if (!Boolean.TRUE.equals(saved.get(PipConstants.KEY_CLOSE_ON_COMPLETION))) {
            throw new AssertionError("first-run writer omitted the enabled switch");
        }
        check(saved, true);
        if (!PipConfig.defaults().closeOnCompletion) throw new AssertionError("uninitialized defaults");
        check(Map.of(), true);
        check(Map.of(PipConstants.KEY_GLOBAL_ENABLED, true), false);
        check(Map.of(PipConstants.KEY_CLOSE_ON_COMPLETION, false), false);
        check(Map.of(PipConstants.KEY_CLOSE_ON_COMPLETION, true), true);
        for (String pkg : new String[]{"org.example.mobility", "org.example.accessibility", "org.example.video"}) {
            if (PipConstants.defaultFallbackPip(pkg)) throw new AssertionError(pkg);
        }
        for (String pkg : new String[]{"tv.danmaku.bili", "com.bilibili.app.in", "tv.danmaku.bilibilihd"}) {
            if (!PipConstants.defaultFallbackPip(pkg)) throw new AssertionError(pkg);
        }
        System.out.println("Fresh install, legacy implicit off, explicit off/on, global and app resolution passed.");
    }
}
