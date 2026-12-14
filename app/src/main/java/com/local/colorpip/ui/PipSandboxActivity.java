package com.local.colorpip.ui;

import com.local.colorpip.R;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.local.colorpip.core.ConfigSignals;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipDisplay;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PrefsStore;

/**
 * Live interactive Picture-in-Picture test sandbox.
 * Renders animated synthetic video, scrolling danmaku, bottom subtitles, live geometry HUD
 * (window width % / pixel dimensions / seek delta feedback), and exposes an active MediaSession
 * so ColorPiP's custom -Ns / Play-Pause / +Ns controls can be tested in real time.
 */
public final class PipSandboxActivity extends AppearanceActivity {
    private String[] sampleDanmaku;


    private ThemePalette palette;
    private volatile PipConfig liveConfig = PipConfig.defaults();
    private BroadcastReceiver configReceiver;
    private SandboxCanvasView videoView;
    private LinearLayout controlOverlay;
    private TextView hudBadge;

    private MediaSession mediaSession;
    private boolean playing = true;
    private int seekCount;
    private long playbackPositionMs = 45_000L;
    private final long durationMs = 600_000L;
    private long lastTickMs;
    private boolean started, displayReady;

    private void advanceClock() {
        long now = SystemClock.elapsedRealtime();
        if (playing) playbackPositionMs = (playbackPositionMs + Math.max(0, now - lastTickMs)) % durationMs;
        lastTickMs = now;
    }

    private void syncPlayback() {
        handler.removeCallbacks(loopRunnable);
        // ColorOS can keep a dismissed sandbox stopped in Recents. A locked
        // pinned task still owns its session, a dismissed task does not.
        if (started || isInPictureInPictureMode()) {
            if (mediaSession == null) {
                advanceClock();
                initMediaSession();
            }
        } else {
            releaseMediaSession();
        }
        displayReady = started && PipDisplay.isVisible(this);
        if (displayReady) handler.post(loopRunnable);
    }

    private int aspectMode = 0; // 0 = 16:9, 1 = 21:9
    private int targetFps = 30;
    private String transientNote = "";
    private long transientUntilMs = 0L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable loopRunnable = new Runnable() {
        @Override
        public void run() {
            if (!displayReady) return;
            advanceClock();
            if (videoView != null) {
                videoView.drawFrame();
            }
            long delay = Math.max(12L, Math.round(1000f / Math.max(15, targetFps)));
            handler.postDelayed(this, delay);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sampleDanmaku = getResources().getStringArray(R.array.sample_danmaku);
        palette = ThemePalette.of(this);
        liveConfig = prefsStore.getGlobalConfig();
        lastTickMs = SystemClock.elapsedRealtime();

        configReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!PipConstants.ACTION_CONFIG_CHANGED.equals(intent.getAction())) {
                    syncPlayback();
                    return;
                }
                if (ConfigSignals.trusted(this) && prefsStore != null) {
                    liveConfig = prefsStore.getGlobalConfig();
                    if (videoView != null) {
                        videoView.drawFrame();
                    }
                }
            }
        };
        ConfigSignals.register(this, configReceiver, false);
        PipDisplay.register(this, configReceiver, false);

        Window w = getWindow();
        if (w != null && Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        videoView = new SandboxCanvasView();
        root.addView(videoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildControlOverlay(root);
        setContentView(root);
        updatePiPParams();
    }

    private void buildControlOverlay(FrameLayout root) {
        controlOverlay = new LinearLayout(this);
        controlOverlay.setOrientation(LinearLayout.VERTICAL);
        controlOverlay.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x88071326, 0x00071326, 0x99071326}));
        controlOverlay.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            int pad = palette.dp(16);
            view.setPadding(safe.left + pad, safe.top + pad, safe.right + pad, safe.bottom + pad);
            return insets;
        });

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView closeBtn = makePillButton(getString(R.string.back_settings), 0x77345071);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topRow.addView(closeBtn);

        hudBadge = new TextView(this);
        hudBadge.setText(getString(R.string.sandbox_preview));
        hudBadge.setTextColor(0xDDFFFFFF);
        hudBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        hudBadge.setPadding(palette.dp(12), 0, 0, 0);
        topRow.addView(hudBadge);
        controlOverlay.addView(topRow);

        View spacer = new View(this);
        controlOverlay.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout togglesRow = new LinearLayout(this);
        togglesRow.setOrientation(LinearLayout.HORIZONTAL);
        togglesRow.setGravity(Gravity.CENTER);

        final TextView arBtn = makePillButton(getString(R.string.aspect_wide), 0x88345071);
        arBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                aspectMode = (aspectMode + 1) % 2;
                arBtn.setText(aspectMode == 0 ? getString(R.string.aspect_wide) : getString(R.string.aspect_ultra));
                updateBadge();
                updatePiPParams();
            }
        });
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.rightMargin = palette.dp(10);
        togglesRow.addView(arBtn, arLp);

        final TextView fpsBtn = makePillButton(getString(R.string.fps_default), 0x88345071);
        fpsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (targetFps == 30) {
                    targetFps = 60;
                } else if (targetFps == 60) {
                    targetFps = 24;
                } else {
                    targetFps = 30;
                }
                fpsBtn.setText(getString(R.string.rate_prefix) + targetFps + "fps");
                updateBadge();
                applySandboxSurfaceRate();
            }
        });
        togglesRow.addView(fpsBtn);
        controlOverlay.addView(togglesRow);

        TextView enterBtn = new TextView(this);
        enterBtn.setText(getString(R.string.enter_pip));
        enterBtn.setTextColor(Color.WHITE);
        enterBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        enterBtn.setTypeface(palette.fontSemibold);
        enterBtn.setGravity(Gravity.CENTER);
        enterBtn.setBackground(UiDrawables.filledButtonBackground(
                palette.systemBlue, palette.systemBluePressed, palette.dpF(14f)));
        enterBtn.setPadding(0, palette.dp(14), 0, palette.dp(14));
        enterBtn.setClickable(true);
        enterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPipNow();
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = palette.dp(14);
        controlOverlay.addView(enterBtn, btnLp);

        root.addView(controlOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private TextView makePillButton(String text, int bgColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(palette.fontSemibold);
        tv.setBackground(UiDrawables.roundRect(bgColor, palette.dpF(18f), 0x44FFFFFF, palette.dp(1)));
        tv.setPadding(palette.dp(14), palette.dp(8), palette.dp(14), palette.dp(8));
        tv.setClickable(true);
        return tv;
    }

    private void updateBadge() {
        if (hudBadge != null) {
            hudBadge.setText(getString(R.string.preview_prefix) + (aspectMode == 0 ? "16:9" : "21:9") + " · " + targetFps + "fps");
        }
    }

    private void enterPipNow() {
        try {
            enterPictureInPictureMode(buildPiPParams());
        } catch (Throwable ignored) {}
    }

    private PictureInPictureParams buildPiPParams() {
        Rational ar = (aspectMode == 0) ? new Rational(16, 9) : new Rational(21, 9);
        // This canvas changes buffer size with the window. Let Shell bridge the redraw.
        return new PictureInPictureParams.Builder().setAspectRatio(ar)
                .setAutoEnterEnabled(true).setSeamlessResizeEnabled(false).build();
    }

    private void updatePiPParams() {
        try {
            setPictureInPictureParams(buildPiPParams());
        } catch (Throwable ignored) {}
    }

    private void initMediaSession() {
        mediaSession = new MediaSession(this, "ColorPiPSandbox");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                advanceClock();
                playing = true;
                showTransient(getString(R.string.resume));
                publishPlaybackState();
            }

            @Override
            public void onPause() {
                advanceClock();
                playing = false;
                showTransient(getString(R.string.paused));
                publishPlaybackState();
            }

            @Override
            public void onSeekTo(long pos) {
                android.util.Log.i("ColorPiPSandbox", "seek #" + (++seekCount) + " target=" + pos);
                advanceClock();
                long deltaSec = Math.round((pos - playbackPositionMs) / 1000.0);
                playbackPositionMs = Math.max(0L, Math.min(durationMs, pos));
                showTransient((deltaSec >= 0 ? "⏩ +" : "⏪ ") + deltaSec + "s");
                publishPlaybackState();
            }
        });
        mediaSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, getString(R.string.sample_three))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build());
        mediaSession.setActive(true);
        publishPlaybackState();
    }

    private void publishPlaybackState() {
        if (mediaSession == null) {
            return;
        }
        int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SEEK_TO;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, playbackPositionMs, playing ? 1.0f : 0f, SystemClock.elapsedRealtime())
                .build());
    }

    private void showTransient(String text) {
        transientNote = text;
        transientUntilMs = SystemClock.uptimeMillis() + 1400L;
    }

    private void applySandboxSurfaceRate() {
        if (videoView == null) {
            return;
        }
        Surface s = videoView.getHolder().getSurface();
        if (s == null || !s.isValid()) {
            return;
        }
        try {
            if (isInPictureInPictureMode()) {
                s.setFrameRate((float) targetFps,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            } else {
                s.setFrameRate(0f,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!isInPictureInPictureMode()) {
            enterPipNow();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        syncPlayback();
        if (controlOverlay != null) {
            controlOverlay.setVisibility(isInPictureInPictureMode ? View.GONE : View.VISIBLE);
        }
        applySandboxSurfaceRate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefsStore != null) {
            liveConfig = prefsStore.getGlobalConfig();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        syncPlayback();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        syncPlayback();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(loopRunnable);
        if (configReceiver != null) {
            try {
                unregisterReceiver(configReceiver);
            } catch (Throwable ignored) {}
            configReceiver = null;
        }
        releaseMediaSession();
    }

    private void releaseMediaSession() {
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
    }

    private final class SandboxCanvasView extends SurfaceView implements SurfaceHolder.Callback {

        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private volatile boolean holderReady;
        private final String pipLabel = getString(R.string.pip_prefix);
        private final String radiusLabel = getString(R.string.radius_suffix);
        private final String fullscreenLabel = getString(R.string.fullscreen_radius);
        private final String subtitle = getString(R.string.sample_cc);
        private String clockText;
        private long clockSecond = -1;
        private int clockSeeks, clockRate;
        private int drawnWidth, drawnHeight, drawnRadius, displayShort;
        private boolean drawnInPip;
        private String geometryText;

        SandboxCanvasView() {
            super(PipSandboxActivity.this);
            getHolder().addCallback(this);
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            holderReady = true;
            applySandboxSurfaceRate();
            // A pinned activity may get a new surface without being resumed.
            syncPlayback();
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            drawFrame();
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            holderReady = false;
        }

        void drawFrame() {
            if (!displayReady) return;
            if (!holderReady) {
                return;
            }
            SurfaceHolder holder = getHolder();
            Canvas c = null;
            try {
                c = holder.lockHardwareCanvas();
            } catch (Throwable ignored) {}
            if (c == null) {
                return;
            }
            try {
                renderScene(c, c.getWidth(), c.getHeight());
            } finally {
                try {
                    holder.unlockCanvasAndPost(c);
                } catch (Throwable ignored) {}
            }
        }

        private void drawLabel(Canvas canvas, String text, int width, float baseline, float size, int color) {
            textPaint.setColor(color);
            textPaint.setTextSize(size);
            float measured = textPaint.measureText(text);
            float room = width * .94f;
            if (measured > room) textPaint.setTextSize(size * room / measured);
            canvas.drawText(text, width * .5f, baseline, textPaint);
        }

        private void renderScene(Canvas c, int w, int h) {
            if (w <= 0 || h <= 0) {
                return;
            }
            float tSec = playbackPositionMs / 1000f;
            boolean resized = w != drawnWidth || h != drawnHeight;
            if (resized) {
                drawnWidth = w;
                drawnHeight = h;
                android.graphics.Rect display = getWindowManager().getMaximumWindowMetrics().getBounds();
                displayShort = Math.min(display.width(), display.height());
                bgPaint.setShader(new LinearGradient(0f, 0f, w, h,
                        new int[]{0xFF0B132B, 0xFF1C2541, 0xFF3A506B}, null, Shader.TileMode.CLAMP));
            }
            c.drawRect(0f, 0f, w, h, bgPaint);

            // Moving geometric orbs so fps & frame smoothness are clearly visible
            float cx = w * (0.5f + 0.32f * (float) Math.sin(tSec * 1.1));
            float cy = h * (0.48f + 0.18f * (float) Math.cos(tSec * 1.7));
            orbPaint.setColor(0x660A84FF);
            c.drawCircle(cx, cy, Math.min(w, h) * 0.22f, orbPaint);

            orbPaint.setColor(0x555AC8FA);
            float cx2 = w * (0.5f - 0.28f * (float) Math.cos(tSec * 0.9));
            float cy2 = h * (0.52f + 0.20f * (float) Math.sin(tSec * 1.4));
            c.drawCircle(cx2, cy2, Math.min(w, h) * 0.16f, orbPaint);

            // Simulated scrolling danmaku along upper 40%
            float danmakuSize = Math.max(16f, Math.min(w, h) * 0.068f);
            textPaint.setTextSize(danmakuSize);
            textPaint.setTypeface(palette.fontBold);
            textPaint.setShadowLayer(4f, 0f, 1.5f, 0xCC000000);
            for (int i = 0; i < 3; i++) {
                String msg = sampleDanmaku[i];
                float textW = textPaint.measureText(msg);
                float speed = w * 0.22f + i * 28f;
                float x = w - ((tSec * speed + i * w * 0.45f) % (w + textW + 80f));
                float y = h * (0.14f + i * 0.12f);
                textPaint.setColor(i == 0 ? 0xFFFFFFFF : (i == 1 ? 0xFF7AD7FF : 0xFFFFE082));
                c.drawText(msg, x, y, textPaint);
            }

            // Live PiP geometry & timer HUD at center
            boolean inPipMode = isInPictureInPictureMode();
            if (resized || drawnInPip != inPipMode || drawnRadius != liveConfig.cornerRadiusDp) {
                drawnRadius = liveConfig.cornerRadiusDp;
                drawnInPip = inPipMode;
                int percent = Math.round(w * 100f / Math.max(1, displayShort));
                geometryText = (inPipMode ? pipLabel + percent + radiusLabel : fullscreenLabel)
                        + drawnRadius + "dp · " + w + "×" + h;
            }
            long totalSec = playbackPositionMs / 1000L;
            if (totalSec != clockSecond || clockSeeks != seekCount || clockRate != targetFps) {
                clockSecond = totalSec;
                clockSeeks = seekCount;
                clockRate = targetFps;
                clockText = getString(R.string.sandbox_time, totalSec / 60L, totalSec % 60L, seekCount)
                        + " · " + targetFps + "fps";
            }
            textPaint.setTextAlign(Paint.Align.CENTER);
            float base = Math.min(h, w * 9f / 16f);
            drawLabel(c, geometryText, w, h * .52f, base * .085f, 0xFFFFFFFF);
            drawLabel(c, clockText, w, h * .64f, base * .065f, 0xCCFFFFFF);
            if (SystemClock.uptimeMillis() < transientUntilMs && !transientNote.isEmpty()) {
                drawLabel(c, transientNote, w, h * .36f, base * .09f, 0xFF5AC8FA);
            }
            drawLabel(c, subtitle, w, h * .85f, base * .068f, 0xFFF5F5F7);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setShadowLayer(0f, 0f, 0f, 0);

            // Progress bar along bottom edge
            float barH = Math.max(4f, h * 0.015f);
            barPaint.setColor(0x44FFFFFF);
            barRect.set(w * 0.06f, h - barH * 2.2f, w * 0.94f, h - barH * 1.2f);
            c.drawRoundRect(barRect, barH, barH, barPaint);

            float frac = playbackPositionMs / (float) durationMs;
            barFillPaint.setColor(0xFF0A84FF);
            barRect.set(barRect.left, barRect.top,
                    barRect.left + barRect.width() * frac, barRect.bottom);
            c.drawRoundRect(barRect, barH, barH, barFillPaint);
        }
    }
}
