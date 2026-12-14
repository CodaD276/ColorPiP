package com.local.colorpip.core;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import static com.local.colorpip.core.PipConstants.*;

/** Plain JVM. Only SharedPreferences I/O is simulated. */
public final class PipProfileCheck {
    private static void check(boolean success) {
        if (!success) throw new AssertionError();
    }

    public static void main(String[] args) {
        String pkg = "org.example.video";
        Map<String, Object> data = new HashMap<>();
        data.put(appKey(pkg, SUFFIX_DEFAULT_WIDTH_PCT), 70);
        data.put(appKey(pkg, SUFFIX_SEEK_STEP_SEC), 24);
        data.put(appKey(pkg, SUFFIX_FALLBACK_PIP), true);
        SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class}, (obj, m, a) -> {
                    if ("getAll".equals(m.getName())) return new HashMap<>(data);
                    if ("getBoolean".equals(m.getName())) return data.getOrDefault(a[0], a[1]);
                    throw new AssertionError(m);
                });
        for (boolean enabled : new boolean[] {false, true}) {
            data.put(appKey(pkg, SUFFIX_OVERRIDE), enabled);
            for (Boolean layout : new Boolean[] {null, true, false}) {
                for (Boolean playback : new Boolean[] {null, true, false}) {
                    if (layout == null) data.remove(appKey(pkg, PipConfig.LAYOUT));
                    else data.put(appKey(pkg, PipConfig.LAYOUT), layout);
                    if (playback == null) data.remove(appKey(pkg, PipConfig.PLAYBACK));
                    else data.put(appKey(pkg, PipConfig.PLAYBACK), playback);
                    boolean geometry = enabled && !Boolean.FALSE.equals(layout);
                    boolean media = enabled && !Boolean.FALSE.equals(playback);
                    PipConfig effective = PipConfig.resolve(prefs, pkg);
                    check(effective.hasLayoutOverride == geometry && effective.hasPlaybackOverride == media);
                    check(effective.hasAppOverride == (geometry || media));
                    check(effective.defaultWidthPct == (geometry ? 70 : DEFAULT_WIDTH_PCT));
                    check(effective.seekStepSec == (media ? 24 : DEFAULT_SEEK_STEP_SEC));
                    check(effective.fallbackNativePip == media && PipConfig.fallbackEnabled(prefs, pkg) == media);
                    check(!PipConfig.resolve(prefs, "org.example.video.other").hasAppOverride);
                }
            }
        }
        check(PipSizing.scrubTarget(42000, 90000, 50, 300, 2, false, DEFAULT_SCRUB_SEC_PER_100_DP) == 49500);
        check(PipSizing.scrubTarget(42000, 90000, 50, 300, 2, false, 10) == 44500);
        check(PipSizing.scrubTarget(42000, 180000, -100, 800, 4, false, 10) == 39500);
        check(PipSizing.scrubTarget(42000, 90000, -50, 300, 2, true, 1) == 27000);
        check(PipSizing.scrubTarget(80000, 90000, 70, 300, 2, true, 1) == 90000);
        check(PipSizing.scrubTarget(12000, 90000, -200, 300, 2, false, 120) == 0);
        System.out.println("18 legacy/group profiles, cross-app isolation, server parity and relative seeking passed");
    }
}
