package com.local.colorpip.core;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.function.Consumer;

/** Read-only status from a hook already loaded in the requested package. */
public final class ProcessProbe {
    public static final String ACTION = PipConstants.MODULE_PACKAGE + ".action.PROCESS_PROBE";
    private static final int TIMEOUT_MS = 1200;
    private static final String NAME = "version_name", CODE = "version_code", READY = "ready";

    // Optional, versioned, closed vocabulary. Never return media identifiers or arbitrary app data.
    private static final String VIDEO = "video_evidence_v1";
    public static final int BRIDGE = 1, IN_PIP = 2, DECODER = 4, OUTPUT_COMPATIBLE = 8,
            OPTICS_REQUESTED = 16, TRACK_CONFIG = 32, SUBTITLE_CONFIG = 64,
            SCRIPTS_READY = 128, SCRIPTS_SKIPPED = 256;

    private ProcessProbe() {}

    public enum State { REPLIED, NO_REPLY, TIMEOUT, UNAVAILABLE }

    public static final class Reply {
        public final State state;
        public final String versionName;
        public final int versionCode;
        public final boolean ready;
        public final Boolean configReadable, aspectAttached, aspectUsed;
        private final int video;

        public String videoSummary() {
            if (video < 0) return "";
            return " bridgeEnabled=" + ((video & BRIDGE) != 0)
                    + " bridgePiP=" + ((video & IN_PIP) != 0)
                    + " opticsRequested=" + ((video & OPTICS_REQUESTED) != 0)
                    + " decoderOutputContract=" + ((video & DECODER) == 0 ? "unseen"
                            : (video & OUTPUT_COMPATIBLE) != 0 ? "matched" : "unavailable")
                    + " danmakuConfigSeen=" + ((video & TRACK_CONFIG) != 0)
                    + " subtitleConfigSeen=" + ((video & SUBTITLE_CONFIG) != 0)
                    + " subtitleScriptPair=" + ((video & SCRIPTS_READY) != 0 ? "matched"
                            : (video & SCRIPTS_SKIPPED) != 0 ? "skipped" : "unconfirmed");
        }

        public Reply(State state, String versionName, int versionCode, boolean ready) {
            this(state, versionName, versionCode, ready, null, null, null, -1);
        }

        Reply(State state, String versionName, int versionCode, boolean ready,
                Boolean configReadable, Boolean aspectAttached, Boolean aspectUsed, int video) {
            this.video = video;
            this.configReadable = configReadable;
            this.aspectAttached = aspectAttached;
            this.aspectUsed = aspectUsed;
            this.state = state;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.ready = ready;
        }

        private Reply(State state) { this(state, "", 0, false); }
    }

    /** Launcher has no configuration listener, so only subscribe to this action. */
    public static void registerOnly(Context context, boolean ready) {
        ConfigSignals.registerProtected(context, new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                respond(this, intent, ready);
            }
        }, new IntentFilter(ACTION));
    }

    /** Consume every probe, even an unordered or untrusted one, before config handling. */
    public static boolean respond(BroadcastReceiver receiver, Intent intent, boolean ready) {
        return respond(receiver, intent, ready, null, null, null);
    }

    public static boolean respond(BroadcastReceiver receiver, Intent intent, boolean ready,
            Boolean readable, Boolean aspectAttached, Boolean aspectUsed) {
        return respond(receiver, intent, ready, readable, aspectAttached, aspectUsed, null);
    }

    public static boolean respond(BroadcastReceiver receiver, Intent intent, boolean ready,
            Boolean readable, Boolean aspectAttached, Boolean aspectUsed,
            java.util.function.IntSupplier video) {
        if (!ACTION.equals(intent.getAction())) return false;
        if (receiver.isOrderedBroadcast() && ConfigSignals.trusted(receiver)) {
            Bundle status = new Bundle();
            status.putString(NAME, PipConstants.MODULE_VERSION_NAME);
            status.putInt(CODE, PipConstants.MODULE_VERSION_CODE);
            status.putBoolean(READY, ready && !Boolean.FALSE.equals(readable));
            if (readable != null) status.putBoolean("prefs_readable", readable);
            if (aspectAttached != null) status.putBoolean("aspect_attached", aspectAttached);
            if (aspectUsed != null) status.putBoolean("aspect_used", aspectUsed);
            if (video != null) status.putInt(VIDEO, video.getAsInt());
            receiver.setResult(Activity.RESULT_OK, null, status);
        }
        return true;
    }

    public static void query(Context context, String packageName, Handler handler, Consumer<Reply> callback) {
        Handler main = handler != null && handler.getLooper() == Looper.getMainLooper()
                ? handler : new Handler(Looper.getMainLooper());
        Request request = new Request(main, callback);
        if (context == null || packageName == null || packageName.trim().isEmpty()) {
            main.post(() -> request.finish(new Reply(State.UNAVAILABLE)));
            return;
        }
        Intent ping = new Intent(ACTION).setPackage(packageName)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY | Intent.FLAG_RECEIVER_FOREGROUND);
        main.postAtTime(request, request.deadline);
        try {
            ConfigSignals.ordered(context, ping, request, main);
        } catch (RuntimeException | LinkageError failure) {
            main.post(() -> request.finish(new Reply(State.UNAVAILABLE)));
        }
    }

    // The final ordered receiver and the deadline run on the same main queue.
    private static final class Request extends BroadcastReceiver implements Runnable {
        private final Handler main;
        private final long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        private Consumer<Reply> callback;

        Request(Handler main, Consumer<Reply> callback) {
            this.main = main;
            this.callback = callback;
        }

        @Override public void run() { finish(new Reply(State.TIMEOUT)); }

        void finish(Reply reply) {
            Consumer<Reply> done = callback;
            if (done == null) return;
            callback = null; // a late system delivery must not retain the diagnostics screen
            main.removeCallbacks(this);
            done.accept(reply);
        }

        @Override public void onReceive(Context context, Intent intent) {
            if (callback == null) return;
            if (SystemClock.uptimeMillis() >= deadline) { run(); return; }
            Reply reply;
            try {
                reply = getResultCode() == Activity.RESULT_OK
                        ? decode(getResultExtras(false)) : new Reply(State.NO_REPLY);
            } catch (RuntimeException | LinkageError malformed) {
                reply = new Reply(State.UNAVAILABLE);
            }
            finish(reply);
        }
    }

    @SuppressWarnings("deprecation")
    private static Boolean flag(Bundle data, String key) {
        Object value = data.get(key);
        return value instanceof Boolean ? (Boolean) value : null;
    }

    @SuppressWarnings("deprecation") // Require a boolean, not a default false on a type mismatch.
    private static Reply decode(Bundle data) {
        if (data != null) {
            String version = data.getString(NAME);
            int code = data.getInt(CODE);
            Object ready = data.get(READY);
            if (version != null && version.length() <= 48 && version.matches("[0-9][0-9a-zA-Z.+_-]*")
                    && code > 0 && ready instanceof Boolean)
                return new Reply(State.REPLIED, version, code, (Boolean) ready,
                        flag(data, "prefs_readable"), flag(data, "aspect_attached"), flag(data, "aspect_used"),
                        data.getInt(VIDEO, -1));
        }
        return new Reply(State.UNAVAILABLE);
    }
}
