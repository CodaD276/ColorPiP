package com.local.colorpip.ui;

import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** One foreground check. A region hint selects a route, never a version or a download URL. */
final class ReleaseLookup {
    enum Route { AUTO, GITHUB, MIRROR }
    enum Source { API, WEB, MIRROR, MIRROR_ONLY }

    static final String PROXY = "https://gh-proxy.com/";
    private static final Pattern MAINLAND = Pattern.compile("(?m)^loc=CN\\r?$");
    private static final long REUSE = TimeUnit.MINUTES.toMillis(2);

    static final class Result {
        final GitHubRelease release;
        final Source source;
        final boolean cached;
        final long retryElapsed;

        Result(GitHubRelease release, Source source) { this(release, source, false, 0); }

        private Result(GitHubRelease release, Source source, boolean cached, long retryElapsed) {
            this.release = release;
            this.source = source;
            this.cached = cached;
            this.retryElapsed = retryElapsed;
        }

        boolean mirror() { return source == Source.MIRROR || source == Source.MIRROR_ONLY; }
        String page() {
            return source == Source.MIRROR_ONLY ? GitHubRelease.RELEASES + "/latest" : release.page;
        }

        String download() {
            if (source == Source.MIRROR_ONLY) return null;
            String apk = release.download;
            return mirror() && apk != null ? PROXY + apk : apk;
        }
    }

    private final String installed;
    private long apiRetryAt;
    private long proxyRetryAt;
    private Cache last;
    private volatile Query active;

    ReleaseLookup(String installed) { this.installed = installed; }

    private static final class Cache {
        final long created = SystemClock.elapsedRealtime();
        final boolean chinese;
        final Result result;
        Cache(boolean chinese, Result result) {
            this.chinese = chinese;
            this.result = result;
        }
    }

    interface Request {
        Result fetch(boolean chinese) throws IOException, JSONException;
        default void cancel() {}
        default boolean current() { return true; }
    }

    // Reserve the slot when the user taps, not when the OS eventually schedules the worker.
    synchronized Request begin(ReleaseHttp transport, Route route) {
        if (active != null) active.cancel();
        return active = new Query(transport, route);
    }

    private final class Query implements Request, ReleaseHttp {
        final ReleaseHttp transport;
        final Route route;
        final Cache saved = last;
        long apiRetry = apiRetryAt;
        long proxyRetry = proxyRetryAt;

        Query(ReleaseHttp transport, Route route) {
            this.transport = transport;
            this.route = route;
        }

        @Override public boolean current() { return active == this; }

        @Override public void cancel() {
            synchronized (ReleaseLookup.this) {
                if (!current()) return;
                active = null;
            }
            transport.cancel();
        }

        private void ensureActive() {
            if (!current() || Thread.currentThread().isInterrupted()) throw new CancellationException();
        }

        @Override public String get(String url) throws IOException, JSONException {
            ensureActive();
            try { return transport.get(url); }
            catch (InterruptedIOException e) { throw interrupted(e); }
        }

        @Override public String head(String url) throws IOException {
            ensureActive();
            try { return transport.head(url); }
            catch (InterruptedIOException e) { throw interrupted(e); }
        }

        private IOException interrupted(InterruptedIOException failure) {
            if (failure instanceof SocketTimeoutException) return failure;
            // An interrupted stream may have cleared the thread's interrupt bit.
            throw new CancellationException();
        }

        @Override public Result fetch(boolean chinese) throws IOException, JSONException {
            ensureActive();
            if (route == Route.AUTO && saved != null && saved.chinese == chinese
                    && SystemClock.elapsedRealtime() - saved.created < REUSE) {
                Result r = saved.result;
                return new Result(r.release, r.source, true, r.retryElapsed);
            }
            Result result = null;
            try {
                result = lookup(this, route, chinese);
                return result;
            } finally {
                // Publish cache and rate limits together. A superseded request owns neither.
                synchronized (ReleaseLookup.this) {
                    ensureActive();
                    apiRetryAt = apiRetry;
                    proxyRetryAt = proxyRetry;
                    if (result != null && result.source != Source.MIRROR_ONLY) {
                        last = route == Route.AUTO ? new Cache(chinese, result) : null;
                    }
                }
            }
        }
    }

    private Result lookup(Query http, Route route, boolean chinese) throws IOException, JSONException {
        boolean preferMirror = route == Route.MIRROR || (route == Route.AUTO && mainland(http));
        Result result;
        try {
            result = preferMirror ? mirror(http, chinese, route == Route.AUTO) : official(http, chinese);
        } catch (IOException | JSONException primary) {
            if (route != Route.AUTO || Thread.currentThread().isInterrupted()) throw primary;
            try {
                // An unsuccessful official check already tried both API and web.
                result = preferMirror ? official(http, chinese)
                        : new Result(metadata(http, true, chinese), Source.MIRROR_ONLY);
            } catch (IOException | JSONException fallback) {
                // Errors from a third-party route must not be presented as GitHub's response.
                if (preferMirror) throw fallback;
                throw primary;
            }
        }
        return result;
    }

    private static boolean mainland(ReleaseHttp http) {
        try {
            // Only retain the routing decision. No IP, trace body or device locale is stored.
            return MAINLAND.matcher(http.get(ReleaseHttp.REGION)).find();
        } catch (IOException | JSONException unavailable) {
            return false;
        }
    }

    private GitHubRelease metadata(Query http, boolean proxy, boolean chinese)
            throws IOException, JSONException {
        long retry = proxy ? http.proxyRetry : http.apiRetry;
        if (retry > SystemClock.elapsedRealtime()) throw new ReleaseHttp.Limited(retry);
        try {
            String address = (proxy ? PROXY : "") + GitHubRelease.API;
            return new GitHubRelease(new JSONObject(http.get(address)), installed, chinese);
        } catch (ReleaseHttp.Limited limited) {
            long next = limited.retryElapsed > 0 ? limited.retryElapsed : SystemClock.elapsedRealtime() + 60_000;
            if (proxy) http.proxyRetry = next;
            else http.apiRetry = next;
            throw limited;
        }
    }

    private Result official(Query http, boolean chinese) throws IOException, JSONException {
        try {
            return new Result(metadata(http, false, chinese), Source.API);
        } catch (IOException | JSONException primary) {
            if (Thread.currentThread().isInterrupted()) throw primary;
            try {
                String tag = ReleaseWeb.latest(http);
                GitHubRelease web = ReleaseWeb.read(http, tag, chinese, installed);
                long retry = primary instanceof ReleaseHttp.Limited ? ((ReleaseHttp.Limited) primary).retryElapsed : 0;
                return new Result(web, Source.WEB, false, retry);
            } catch (IOException | JSONException unavailable) {
                throw primary;
            }
        }
    }

    private Result mirror(Query http, boolean chinese, boolean auto) throws IOException, JSONException {
        GitHubRelease copy = metadata(http, true, chinese);
        String tag;
        try {
            tag = ReleaseWeb.latest(http);
        } catch (IOException | JSONException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw unavailable;
            if (auto) {
                // Some networks route github.com and api.github.com differently.
                try {
                    return verified(copy, metadata(http, false, chinese), Source.API);
                } catch (IOException | JSONException unconfirmed) {
                    if (Thread.currentThread().isInterrupted()) throw unconfirmed;
                }
            }
            return new Result(copy, Source.MIRROR_ONLY);
        }
        if (tag.equals("v" + copy.version) && copy.comparedToInstalled <= 0) {
            return new Result(copy, Source.MIRROR);
        }
        // Check the official asset, not just the mirrored tag, before offering a download.
        return verified(copy, ReleaseWeb.read(http, tag, chinese, installed), Source.WEB);
    }

    private static Result verified(GitHubRelease copy, GitHubRelease official, Source source) {
        boolean same = copy.version.equals(official.version) && copy.download != null && official.download != null;
        return new Result(official, same ? Source.MIRROR : source);
    }
}
