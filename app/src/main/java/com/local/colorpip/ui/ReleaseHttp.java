package com.local.colorpip.ui;

import android.os.SystemClock;

import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Public, anonymous requests. Redirects are inspected, never followed by the checker. */
interface ReleaseHttp {
    String get(String url) throws IOException, JSONException;
    String head(String url) throws IOException;
    default void cancel() {}

    String REGION = "https://www.cloudflare.com/cdn-cgi/trace";

    final class Limited extends IOException {
        final long retryElapsed;
        Limited(long retryElapsed) { this.retryElapsed = retryElapsed; }
    }

    final class Denied extends IOException {}

    final class Client implements ReleaseHttp {
        private final long end = SystemClock.elapsedRealtime() + 14_000;
        private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();
        private volatile boolean cancelled;

        @Override public void cancel() {
            cancelled = true;
            HttpURLConnection current = active.getAndSet(null);
            // disconnect() can block on a socket lock. Never wait on the dialog thread.
            if (current != null) CompletableFuture.runAsync(current::disconnect);
        }

        private int remaining(int cap) throws IOException {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            long ms = end - SystemClock.elapsedRealtime();
            if (ms <= 0) throw new SocketTimeoutException();
            return (int) Math.min(ms, cap);
        }

        private void configure(HttpURLConnection connection, int timeout) throws IOException {
            active.set(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(remaining(timeout));
            connection.setReadTimeout(remaining(timeout));
            connection.setRequestProperty("User-Agent", "ColorPiP");
        }

        @Override public String head(String url) throws IOException {
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            try {
                configure(connection, 2000);
                connection.setRequestMethod("HEAD");
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location != null) return location;
                }
                throw failure(connection, status);
            } finally {
                if (active.compareAndSet(connection, null)) connection.disconnect();
            }
        }

        @Override public String get(String url) throws IOException, JSONException {
            return read((HttpURLConnection) new URL(url).openConnection());
        }

        String read(HttpURLConnection connection) throws IOException, JSONException {
            try {
                String url = connection.getURL().toString();
                boolean trace = REGION.equals(url);
                configure(connection, trace ? 1600 : 3200);
                connection.setRequestProperty("Accept", trace ? "text/plain"
                        : url.endsWith(".atom") ? "application/atom+xml" : "application/vnd.github+json");
                int status = connection.getResponseCode();
                if (status != 200) throw failure(connection, status);
                int limit = trace ? 4096 : 512 * 1024;
                try (InputStream in = connection.getInputStream()) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[trace ? 512 : 8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        remaining(1);
                        if (bytes.size() + count > limit) throw new JSONException("Oversized response");
                        bytes.write(buffer, 0, count);
                    }
                    return bytes.toString(StandardCharsets.UTF_8.name());
                }
            } finally {
                if (active.compareAndSet(connection, null)) connection.disconnect();
            }
        }

        private static IOException failure(HttpURLConnection connection, int code) {
            if (code != 403 && code != 429) return new IOException("Release HTTP " + code);
            String retry = connection.getHeaderField("Retry-After");
            boolean exhausted = "0".equals(connection.getHeaderField("X-RateLimit-Remaining"));
            if (code == 403 && !exhausted && retry == null) return new Denied();
            // Delta seconds need no wall clock. For absolute dates prefer the server's own clock.
            long base = httpDate(connection.getHeaderField("Date"), System.currentTimeMillis());
            long delay = 0;
            if (retry != null) {
                delay = retry.matches("[0-9]{1,8}") ? Long.parseLong(retry) * 1000
                        : httpDate(retry, base) - base;
            }
            String reset = connection.getHeaderField("X-RateLimit-Reset");
            if (exhausted && reset != null && reset.matches("[0-9]{1,11}")) {
                delay = Math.max(delay, Long.parseLong(reset) * 1000 - base);
            }
            return new Limited(delay > 0 && delay <= TimeUnit.DAYS.toMillis(1)
                    ? SystemClock.elapsedRealtime() + delay : 0);
        }

        private static long httpDate(String value, long fallback) {
            if (value == null) return fallback;
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli();
            } catch (DateTimeParseException invalid) {
                return fallback;
            }
        }
    }
}
