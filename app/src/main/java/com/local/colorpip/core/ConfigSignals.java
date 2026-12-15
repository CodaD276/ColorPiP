package com.local.colorpip.core;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;

/** Only the signed settings app sends control messages. System events use their own filter. */
public final class ConfigSignals {
    private ConfigSignals() {}

    public static void register(Context context, BroadcastReceiver receiver, boolean diagnostics) {
        register(context, receiver, diagnostics ? PipConstants.ACTION_DIAG_PING : null);
    }

    public static void register(Context context, BroadcastReceiver receiver, String probeAction) {
        IntentFilter filter = new IntentFilter(PipConstants.ACTION_CONFIG_CHANGED);
        if (probeAction != null) filter.addAction(probeAction);
        registerProtected(context, receiver, filter);
    }

    static void registerProtected(Context context, BroadcastReceiver receiver, IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, PipConstants.CONFIG_PERMISSION, null, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter, PipConstants.CONFIG_PERMISSION, null);
        }
    }

    public static boolean trusted(BroadcastReceiver receiver) {
        // On API 31–33 Android checks the signature permission at delivery.
        return Build.VERSION.SDK_INT < 34 || PipConstants.MODULE_PACKAGE.equals(receiver.getSentFromPackage());
    }

    static void send(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            context.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        } else {
            context.sendBroadcast(intent);
        }
    }

    public static void ping(Context context, BroadcastReceiver result, Handler handler) {
        Intent ping = new Intent(PipConstants.ACTION_DIAG_PING).setPackage(PipConstants.SYSTEMUI_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY | Intent.FLAG_RECEIVER_FOREGROUND);
        ordered(context, ping, result, handler);
    }

    static void ordered(Context context, Intent ping, BroadcastReceiver result, Handler handler) {
        if (Build.VERSION.SDK_INT >= 34) {
            context.sendOrderedBroadcast(ping, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                    result, handler, Activity.RESULT_CANCELED, null, null);
        } else {
            context.sendOrderedBroadcast(ping, null, result, handler, Activity.RESULT_CANCELED, null, null);
        }
    }
}
