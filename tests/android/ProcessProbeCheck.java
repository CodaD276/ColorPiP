package com.local.colorpip.core;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static com.local.colorpip.core.ProcessProbe.State.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class ProcessProbeCheck {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<ProcessProbe.Reply> replies = new ArrayList<>();

    private void query(Context app, String target) {
        ProcessProbe.query(app, target, main, result -> {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            replies.add(result);
        });
    }

    private static void idle(int ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    // Robolectric does not propagate sender identity through the options overload.
    // Check those options here and simulate the OS-provided identity on the receiver.
    private static class Host extends ContextWrapper {
        Intent request;
        Bundle options;
        boolean blocked, denied;
        Runnable deliver;
        String permission;
        IntentFilter filter;
        int flags;

        Host() { super(RuntimeEnvironment.getApplication()); }

        @Override public Intent registerReceiver(BroadcastReceiver r, IntentFilter f, String p, Handler h) {
            return registerReceiver(r, f, p, h, 0);
        }

        @Override public Intent registerReceiver(BroadcastReceiver r, IntentFilter f, String p, Handler h, int flags) {
            this.permission = p;
            this.filter = f;
            this.flags = flags;
            return null;
        }

        @Override public void sendOrderedBroadcast(Intent i, String p, Bundle options, BroadcastReceiver r,
                Handler h, int code, String data, Bundle extras) {
            this.options = options;
            sendOrderedBroadcast(i, p, r, h, code, data, extras);
        }

        @Override public void sendOrderedBroadcast(Intent i, String p, BroadcastReceiver r, Handler h,
                int code, String data, Bundle extras) {
            if (denied) throw new SecurityException("denied");
            request = i;
            deliver = () -> super.sendOrderedBroadcast(i, p, r, h, code, data, extras);
            if (!blocked) deliver.run();
        }
    }

    @Test public void registrationUsesSignaturePermissionAndSeparateActions() {
        Host host = new Host();
        ProcessProbe.registerOnly(host, false);
        assertEquals(PipConstants.CONFIG_PERMISSION, host.permission);
        if (Build.VERSION.SDK_INT >= 33) assertEquals(Context.RECEIVER_EXPORTED, host.flags);
        assertTrue(host.filter.hasAction(ProcessProbe.ACTION));
        assertEquals(1, host.filter.countActions());
        ConfigSignals.register(host, null, ProcessProbe.ACTION);
        assertTrue(host.filter.hasAction(ProcessProbe.ACTION));
        assertTrue(host.filter.hasAction(PipConstants.ACTION_CONFIG_CHANGED));
        ConfigSignals.register(host, null, false);
        assertFalse(host.filter.hasAction(ProcessProbe.ACTION));
        ConfigSignals.register(host, null, true);
        assertTrue(host.filter.hasAction(PipConstants.ACTION_DIAG_PING));
        assertFalse(host.filter.hasAction(ProcessProbe.ACTION));
    }

    @Test public void addressedQueryDoesNotStartProcesses() {
        Host host = new Host();
        for (String target : new String[]{"android","com.android.launcher","org.example.player"}) {
            query(host, target);
            assertEquals(target, host.request.getPackage());
            assertEquals(ProcessProbe.ACTION, host.request.getAction());
            assertTrue((host.request.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) != 0);
            assertNull(host.request.getExtras());
            if (Build.VERSION.SDK_INT >= 34)
                assertTrue(BroadcastOptions.fromBundle(host.options).isShareIdentityEnabled());
            else assertNull(host.options);
        }
        idle(10);
        assertEquals(3, replies.size());
        for (ProcessProbe.Reply reply : replies) assertEquals(NO_REPLY, reply.state);
        idle(1300);
        assertEquals(3, replies.size());
    }

    @Test public void respondsReadOnlyAndChecksIdentity() {
        Host host = new Host();
        Context app = host.getBaseContext();
        class Listener extends BroadcastReceiver {
            boolean ready, trusted = true;
            int reloads;
            @Override public String getSentFromPackage() {
                return trusted ? PipConstants.MODULE_PACKAGE : "org.example.unknown";
            }
            @Override public void onReceive(Context c, Intent i) {
                if (ProcessProbe.respond(this, i, ready)) return;
                reloads++;
            }
        }
        Listener listener = new Listener();
        ConfigSignals.register(app, listener, ProcessProbe.ACTION);
        try {
            for (boolean ready : new boolean[]{false, true}) {
                listener.ready = ready;
                query(host, app.getPackageName());
                idle(10);
                ProcessProbe.Reply reply = replies.get(replies.size() - 1);
                assertEquals(REPLIED, reply.state);
                assertEquals(ready, reply.ready);
                assertEquals(PipConstants.MODULE_VERSION_NAME, reply.versionName);
                assertEquals(PipConstants.MODULE_VERSION_CODE, reply.versionCode);
            }
            if (Build.VERSION.SDK_INT >= 34) {
                listener.trusted = false;
                query(host, app.getPackageName());
                idle(10);
                assertEquals(NO_REPLY, replies.get(2).state);
            }
            app.sendBroadcast(new Intent(ProcessProbe.ACTION).setPackage(app.getPackageName()));
            idle(10);
            assertEquals(0, listener.reloads);
            app.sendBroadcast(new Intent(PipConstants.ACTION_CONFIG_CHANGED).setPackage(app.getPackageName()));
            idle(10);
            assertEquals(1, listener.reloads);
        } finally {
            app.unregisterReceiver(listener);
        }
    }

    @Test public void timeoutDropsLateDeliveryAndUnavailableHasNoRetry() {
        Host host = new Host();
        host.blocked = true;
        query(host, "org.example.player");
        idle(1199);
        assertTrue(replies.isEmpty());
        idle(1);
        assertEquals(TIMEOUT, replies.get(0).state);
        host.deliver.run();
        idle(100);
        assertEquals(1, replies.size());
        host.denied = true;
        query(host, "android");
        query(host, "");
        idle(1300);
        assertEquals(3, replies.size());
        assertEquals(UNAVAILABLE, replies.get(1).state);
        assertEquals(UNAVAILABLE, replies.get(2).state);
    }

    @Test public void malformedHostDataIsNeverRenderedAsCurrent() {
        Host host = new Host();
        Context app = host.getBaseContext();
        Bundle data = new Bundle();
        BroadcastReceiver malformed = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                setResult(Activity.RESULT_OK, null, new Bundle(data));
            }
        };
        ConfigSignals.register(app, malformed, ProcessProbe.ACTION);
        try {
            data.putInt("version_code", PipConstants.MODULE_VERSION_CODE);
            data.putBoolean("ready", true);
            for (String version : new String[]{"","1.2\nprivate","1".repeat(256)}) {
                data.putString("version_name", version);
                query(host, app.getPackageName());
                idle(10);
            }
            data.putString("version_name", PipConstants.MODULE_VERSION_NAME);
            data.putString("ready", "true");
            query(host, app.getPackageName());
            idle(10);
            assertEquals(4, replies.size());
            for (ProcessProbe.Reply reply : replies) {
                assertEquals(UNAVAILABLE, reply.state);
                assertEquals("", reply.versionName);
                assertFalse(reply.ready);
            }
        } finally {
            app.unregisterReceiver(malformed);
        }
    }
}
