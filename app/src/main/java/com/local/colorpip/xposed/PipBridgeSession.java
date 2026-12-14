package com.local.colorpip.xposed;

import java.lang.ref.WeakReference;

/** Main-thread transitions. Object identity also separates re-entry by the same Activity. */
final class PipBridgeSession<T> {
    private volatile WeakReference<T> entry;

    boolean active() { return entry != null; }
    T owner() {
        WeakReference<T> ref = entry;
        return ref == null ? null : ref.get();
    }
    Object token() { return entry; }
    boolean current(Object token) { return token != null && token == entry; }
    boolean owns(T page) { return page != null && page == owner(); }

    void enter(T page) {
        if (page != null && !owns(page)) entry = new WeakReference<>(page);
    }

    boolean exit(T page) {
        if (!owns(page)) return false;
        entry = null;
        return true;
    }

    /** A close can outlive the PiP window, never the playing content. */
    static final class Pause {
        private final WeakReference<Object> page, player, session;
        private final long generation;
        final String item;

        Pause(Object page, Object player, Object session, long generation, String item) {
            this.page = new WeakReference<>(page);
            this.player = new WeakReference<>(player);
            this.session = new WeakReference<>(session);
            this.generation = generation;
            this.item = item;
        }

        boolean page(Object activity) { return activity != null && page.get() == activity; }
        boolean session(Object media) { return media != null && session.get() == media; }
        boolean owns(Object activity, Object ijk, long content) {
            return page(activity) && ijk != null && player.get() == ijk && generation == content;
        }
    }
}
