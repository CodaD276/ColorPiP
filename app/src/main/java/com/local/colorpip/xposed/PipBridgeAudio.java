package com.local.colorpip.xposed;

import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Share listener identity across the old and new focus APIs, including abandon().
 *  Never suppress focus changes for navigation, calls or an ambiguous pair of players. */
final class PipBridgeAudio {
    private PipBridgeAudio() {}
    private static final WeakHashMap<Object, WeakReference<Guard>> listeners = new WeakHashMap<>();
    private static final WeakHashMap<Guard, Boolean> granted = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> forwardingLoss = new ThreadLocal<>();

    static boolean forwardingLoss() { return Boolean.TRUE.equals(forwardingLoss.get()); }

    private static synchronized Guard find(Object key) {
        if (key instanceof Guard) return (Guard) key;
        WeakReference<Guard> ref = listeners.get(key);
        return ref == null ? null : ref.get();
    }

    static synchronized boolean owns(Object key) {
        Guard listener = find(key);
        return listener != null && granted.size() == 1 && granted.containsKey(listener);
    }

    static void install() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length == 0 || !(p.args[0] instanceof AudioManager.OnAudioFocusChangeListener)) return;
                synchronized (PipBridgeAudio.class) {
                    Guard listener = find(p.args[0]);
                    if (listener == null && !"abandonAudioFocus".equals(p.method.getName())) {
                        listener = new Guard((AudioManager.OnAudioFocusChangeListener) p.args[0]);
                        listeners.put(p.args[0], new WeakReference<>(listener));
                    }
                    if (listener != null) p.args[0] = listener;
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getThrowable() != null) return;
                synchronized (PipBridgeAudio.class) {
                    if (p.thisObject instanceof AudioFocusRequest.Builder) {
                        if (p.args.length > 0 && p.args[0] instanceof Guard) {
                            listeners.put(p.thisObject, new WeakReference<>((Guard)p.args[0]));
                        } else if (p.getResult() instanceof AudioFocusRequest && listeners.containsKey(p.thisObject)) {
                            listeners.put(p.getResult(), listeners.get(p.thisObject));
                        }
                        return;
                    }
                    if (p.args.length == 0 || !Integer.valueOf(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                            .equals(p.getResult())) return;
                    Guard listener = find(p.args[0]);
                    if (listener == null) return;
                    if (p.method.getName().startsWith("abandon")) {
                        granted.remove(listener);
                    } else if (p.args[0] instanceof AudioFocusRequest) {
                        AudioFocusRequest r = (AudioFocusRequest)p.args[0];
                        if (r.getFocusGain() == AudioManager.AUDIOFOCUS_GAIN
                                && r.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA)
                            granted.put(listener, true);
                        else granted.remove(listener);
                    } else if (p.args.length == 3 && Integer.valueOf(AudioManager.STREAM_MUSIC).equals(p.args[1])
                            && Integer.valueOf(AudioManager.AUDIOFOCUS_GAIN).equals(p.args[2])) {
                        granted.put(listener, true);
                    }
                }
            }
        };
        XposedBridge.hookAllMethods(AudioManager.class, "requestAudioFocus", hook);
        XposedBridge.hookAllMethods(AudioManager.class, "abandonAudioFocus", hook);
        XposedBridge.hookAllMethods(AudioManager.class, "abandonAudioFocusRequest", hook);
        XposedBridge.hookAllMethods(AudioFocusRequest.Builder.class, "setOnAudioFocusChangeListener", hook);
        XposedBridge.hookAllMethods(AudioFocusRequest.Builder.class, "build", hook);
    }

    private static final class Guard implements AudioManager.OnAudioFocusChangeListener {
        final AudioManager.OnAudioFocusChangeListener delegate;
        Guard(AudioManager.OnAudioFocusChangeListener delegate) { this.delegate = delegate; }

        @Override public void onAudioFocusChange(int change) {
            if (change < 0 && owns(this) && AppPipHook.protectsVideoAudio()) return;
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                synchronized (PipBridgeAudio.class) { granted.remove(this); }
            }
            // A loss we chose to deliver must also pass through the player's lower-level pause hook.
            if (change >= 0 || forwardingLoss()) {
                delegate.onAudioFocusChange(change);
                return;
            }
            forwardingLoss.set(Boolean.TRUE);
            try {
                delegate.onAudioFocusChange(change);
            } finally {
                forwardingLoss.remove();
            }
        }
    }
}
