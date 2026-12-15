package com.local.colorpip.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.ui.ReleaseLookup.Request;
import com.local.colorpip.ui.ReleaseLookup.Result;
import com.local.colorpip.ui.ReleaseLookup.Route;
import com.local.colorpip.ui.ReleaseLookup.Source;

import org.json.JSONException;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.SocketTimeoutException;
import java.util.Date;
import java.util.concurrent.CancellationException;

final class UpdateSheet {
    private static final ReleaseLookup CHECK = new ReleaseLookup(PipConstants.MODULE_VERSION_NAME);

    private UpdateSheet() {}

    static void check(Activity host, ThemePalette palette, Route route) {
        show(host, palette, route, CHECK.begin(new ReleaseHttp.Client(), route));
    }

    static void show(Activity host, ThemePalette palette, Route route, Request request) {
        StudioSheet sheet = new StudioSheet(host, palette, host.getString(R.string.update_check));
        sheet.note(host.getString(R.string.update_checking)).show();
        boolean chinese = "zh".equals(host.getResources().getConfiguration().getLocales().get(0).getLanguage());
        WeakReference<StudioSheet> ref = new WeakReference<>(sheet);
        Handler main = new Handler(Looper.getMainLooper());
        Thread worker = new Thread(() -> {
            Result result = null;
            int error = 0;
            long retry = 0;
            try {
                result = request.fetch(chinese);
            } catch (CancellationException cancelled) {
                // A transport interruption without a dismissal must not leave the sheet spinning.
                if (!request.current()) return;
                error = R.string.update_network;
            } catch (ReleaseHttp.Limited limited) {
                error = R.string.update_limited;
                retry = limited.retryElapsed;
            } catch (ReleaseHttp.Denied denied) {
                error = R.string.update_denied;
            } catch (SocketTimeoutException timeout) {
                error = R.string.update_timeout;
            } catch (IOException | SecurityException unavailable) {
                error = R.string.update_network;
            } catch (JSONException invalid) {
                error = R.string.update_invalid;
            }
            if (Thread.currentThread().isInterrupted()) return;
            Result response = result;
            int message = error;
            long retryElapsed = retry;
            main.post(() -> {
                if (request.current()) render(ref.get(), palette, route, response, message, retryElapsed);
            });
        }, "ColorPiP-Update");
        sheet.setOnDismissListener(dialog -> {
            request.cancel();
            worker.interrupt();
        });
        worker.start();
    }

    private static String deadline(Activity host, long time) {
        Date date = new Date(System.currentTimeMillis() + (time - SystemClock.elapsedRealtime()));
        return DateFormat.getDateFormat(host).format(date) + " " + DateFormat.getTimeFormat(host).format(date);
    }

    private static void render(StudioSheet sheet, ThemePalette palette, Route route,
            Result result, int error, long retryElapsed) {
        if (sheet == null || !sheet.isShowing()) return;
        Activity host = sheet.getOwnerActivity();
        if (host == null || host.isFinishing() || host.isDestroyed()) return;
        sheet.content().removeAllViews();
        boolean mirror = result != null && result.mirror();
        String page = result == null ? GitHubRelease.RELEASES : result.page();
        String apk = result == null ? null : result.download();
        if (result == null) {
            sheet.note(host.getString(error));
            if (retryElapsed > SystemClock.elapsedRealtime()) {
                sheet.note(host.getString(R.string.update_retry, deadline(host, retryElapsed)));
            }
        } else {
            GitHubRelease release = result.release;
            boolean unchecked = result.source == Source.MIRROR_ONLY;
            int status = unchecked ? R.string.update_unconfirmed : release.comparedToInstalled > 0
                    ? R.string.update_available : release.comparedToInstalled == 0
                    ? R.string.update_current : R.string.update_ahead;
            sheet.detail(host.getString(status), host.getString(unchecked ? R.string.update_proxy_versions
                    : R.string.update_versions, PipConstants.MODULE_VERSION_NAME, release.version));
            String source = host.getString(unchecked ? R.string.update_proxy_only : mirror
                    ? R.string.update_proxy_ok : result.source == Source.WEB
                    ? R.string.update_web : R.string.update_official);
            sheet.note(result.cached ? host.getString(R.string.update_cache, source) : source);
            if (result.retryElapsed > SystemClock.elapsedRealtime()) {
                sheet.note(host.getString(R.string.update_web_reset, deadline(host, result.retryElapsed)));
            }
            if (!unchecked) {
                sheet.note(release.summary.isEmpty() ? host.getString(R.string.update_no_summary) : release.summary);
            }
            if (!unchecked && release.comparedToInstalled > 0 && apk == null) sheet.note(host.getString(R.string.update_missing));
        }
        if (apk != null) {
            if (mirror) sheet.note(host.getString(R.string.update_third_party));
            sheet.primary(host.getString(mirror ? R.string.update_download_mirror : R.string.update_download),
                    () -> download(host, palette, apk));
            if (mirror) {
                sheet.option(host.getString(R.string.update_download_official), R.drawable.ic_cp_link, null, false,
                        () -> download(host, palette, result.release.download));
            }
        }
        sheet.option(host.getString(R.string.update_page), R.drawable.ic_cp_link, null, false,
                () -> AboutSheet.openLink(host, palette, page, null));
        sheet.option(host.getString(apk == null ? R.string.update_copy_page : R.string.update_copy_apk),
                0, null, false, () -> AboutSheet.copy(host, apk == null ? page : apk));
        // A manual mirror check may finish on GitHub's web page. Always offer the other route.
        Route next = route == Route.MIRROR || (route == Route.AUTO && mirror) ? Route.GITHUB : Route.MIRROR;
        sheet.option(host.getString(next == Route.GITHUB ? R.string.update_try_official : R.string.update_try_mirror),
                R.drawable.ic_cp_restore, null, false, () -> check(host, palette, next));
    }

    private static void download(Activity host, ThemePalette palette, String apk) {
        Intent browser = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER);
        AboutSheet.openLink(host, palette, apk, browser);
    }
}
