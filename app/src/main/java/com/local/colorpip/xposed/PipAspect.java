package com.local.colorpip.xposed;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.util.Rational;

import com.local.colorpip.core.PipConstants;

/** Optional extension. An ordinary PiP request must also work without the system hook. */
final class PipAspect {
    private static final String ACTION = PipConstants.MODULE_PACKAGE + ".ASPECT_CAPABILITY.V1";
    private static volatile boolean available;

    private PipAspect() {}

    // This read-only endpoint returns a constant only. Never accept configuration,
    // player identifiers, or parameters from an unprivileged process here.
    static void advertise(Context system) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (isOrderedBroadcast() && ACTION.equals(i.getAction()))
                    setResultCode(Activity.RESULT_OK);
            }
        };
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33)
            system.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else system.registerReceiver(receiver, filter);
    }

    // One asynchronous check at application creation. The system process and
    // its hooks live for the whole lifetime of the app. No polling or disk cache.
    static void query(Context app) {
        if (Build.VERSION.SDK_INT < 33 || !PipConstants.isBiliFamilyPackage(app.getPackageName())) return;
        Intent ping = new Intent(ACTION).setPackage("android").addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY);
        try {
            app.sendOrderedBroadcast(ping, "android.permission.MANAGE_ACTIVITY_TASKS", new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    available = getResultCode() == Activity.RESULT_OK;
                }
            }, null, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException unsupported) {
            available = false;
        }
    }

    // An OEM may inline the validator even when its signature is present.
    static Rational rejected(Rational ratio) {
        if (ratio == null || !extended(ratio.floatValue())) return null;
        available = false;
        return measured(ratio.getNumerator(), ratio.getDenominator(), false);
    }

    static boolean extended(float value) {
        return value >= .25f && value <= 4f && (value < 1f / 2.39f || value > 2.39f);
    }

    static Rational measured(int w, int h, boolean extend) {
        float value = (float) w / h;
        if (extend && available) {
            if (value < .25f) return new Rational(1, 4);
            if (value > 4f) return new Rational(4, 1);
        } else {
            if (value < .42f) return new Rational(42, 100);
            if (value > 2.38f) return new Rational(238, 100);
        }
        return new Rational(w, h);
    }
}
