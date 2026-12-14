package com.local.colorpip.xposed;

/** Identity and delayed-dispatch checks run against the production bridge. */
public final class PipBridgeCheck {
    static final class Live {
        public void start() {}
        public void pause() {}
    }
    static final class Vod {
        public void seekTo(long pos) {}
    }

    public static void main(String[] args) {
        PipBridgeSession<Object> pip = new PipBridgeSession<>();
        Object a = new Object(), b = new Object();
        assert !pip.active() && !pip.current(null);
        pip.enter(a);
        Object first = pip.token();
        pip.enter(a);
        assert pip.current(first);
        assert !pip.exit(b) && pip.owns(a);
        assert pip.exit(a) && !pip.active();
        assert !pip.exit(a);
        pip.enter(a);
        assert !pip.current(first);
        pip.enter(b);
        assert !pip.exit(a) && pip.owns(b);
        assert pip.exit(b);
        Object player = new Object(), session = new Object();
        PipBridgeSession.Pause pause = new PipBridgeSession.Pause(a, player, session, 3, "item");
        assert pause.session(session) && !pause.session(null) && !pause.session(b);
        assert pause.owns(a, player, 3);
        assert !pause.owns(b, player, 3) && !pause.owns(a, b, 3);
        assert !pause.owns(a, player, 4) && !pause.owns(null, null, 3);
        assert !PipBridgeMedia.callable(player, "start");
        assert PipBridgeMedia.callable(new Live(), "start");
        assert !PipBridgeMedia.callable(new Live(), "seekTo", long.class);
        assert PipBridgeMedia.callable(new Vod(), "seekTo", long.class);
        System.out.println("Bridge: ownership, duplicate/stale exits, re-entry, pause generations and capabilities passed");
    }
}
