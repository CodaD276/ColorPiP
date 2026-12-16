package com.local.colorpip.ui;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.media.session.PlaybackState;
import com.local.colorpip.core.PipMediaActions;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.local.colorpip.R;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.PipLayout;
import com.local.colorpip.core.PipSizing;

import static com.local.colorpip.core.PipLayout.*;

/** Only the editor's local illustration is played or scrubbed here. */
final class PipCanvas extends View {
    static final int[] SYMBOLS = {R.drawable.ic_cp_window, R.drawable.ic_ios_close, R.drawable.ic_ios_pip_exit,
            R.drawable.ic_ios_back_10, R.drawable.ic_ios_play, R.drawable.ic_ios_fwd_10, R.drawable.ic_cp_track};
    private final PipEditor editor;
    private final ThemePalette p;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path clip = new Path();
    private final Path marks = new Path();
    private final Paint grid = new Paint();
    private PipLayout displayed;
    private final Bitmap lake;
    private LakeScene scene;
    private Bitmap backdrop;
    private final BitmapShader[] shaders = new BitmapShader[7];
    private int flatTint, glassMode;
    private final Matrix matrix = new Matrix();
    private final IosLiquidGlassDrawable[] glass = new IosLiquidGlassDrawable[7];
    private final Drawable[] icons = new Drawable[7];
    private final Drawable pause;
    private final int slop;
    private int w, h;
    private float left, top, travelX, travelY, zoom;
    private boolean moving, scaling, playing, enlarged, seeking;
    private int target;
    private long lastFrame;
    private float seconds = 40, downX, downY, distance;
    private PipLayout start;
    private boolean armed;
    private float holdX, anchorSeconds, latestX;
    private final Runnable armSeek = () -> {
        if (!seeking) return;
        armed = true;
        holdX = latestX;
        anchorSeconds = seconds;
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
    };
    private ControlLayout controls;

    PipCanvas(PipEditor parent) {
        super(parent.getContext());
        editor = parent;
        p = parent.p;
        slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        int gap = p.dp(18);
        Bitmap dot = Bitmap.createBitmap(gap, gap, Bitmap.Config.ARGB_8888);
        paint.setColor(p.dark ? 0x2bc1dbff : 0x2836608c);
        new Canvas(dot).drawCircle(gap / 2f, gap / 2f, p.dpF(.72f), paint);
        grid.setShader(new BitmapShader(dot, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        lake = BitmapFactory.decodeResource(getResources(), R.drawable.cp_lake);
        for (int i = CLOSE; i <= FORWARD; i++) icons[i] = getContext().getDrawable(SYMBOLS[i]);
        pause = getContext().getDrawable(R.drawable.ic_ios_pause);
        setContentDescription(getContext().getString(R.string.preview_description));
    }

    void resetPreview() {
        // The sky, refraction and shadows of an idle preview stay in a
        // single hardware layer across indicator frames. Only trial needs layers.
        if (editor.trying && scene == null) scene = new LakeScene(getResources());
        Bitmap next = editor.trying ? scene.landscape : lake;
        boolean sample = editor.config.menuOpticsEnabled();
        if (!sample) {
            backdrop = null;
            java.util.Arrays.fill(shaders, null);
        } else if (next != backdrop) {
            backdrop = next;
            for (int i = CLOSE; i <= TRACK; i++)
                shaders[i] = new BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
        setLayerType(!editor.trying && sample ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        cancelSeek();
        playing = enlarged = false;
        seconds = 40;
        invalidate();
    }

    void configure(boolean lightMenu) {
        PipConfig config = editor.config;
        resetPreview();
        if (!config.menuGlassEnabled()) java.util.Arrays.fill(glass, null);
        if (!editor.ios()) return;
        switch (config.seekStepSec) {
            case 5: skipIcons(R.drawable.ic_ios_back_5, R.drawable.ic_ios_fwd_5); break;
            case 10: skipIcons(R.drawable.ic_ios_back_10, R.drawable.ic_ios_fwd_10); break;
            case 15: skipIcons(R.drawable.ic_ios_back_15, R.drawable.ic_ios_fwd_15); break;
            case 30: skipIcons(R.drawable.ic_ios_back_30, R.drawable.ic_ios_fwd_30); break;
            default: skipIcons(R.drawable.ic_ios_back, R.drawable.ic_ios_fwd);
        }
        if (!config.menuGlassEnabled()) {
            flatTint = Math.min(255, Math.round(128 * config.glassProfile.tintGain(lightMenu))) << 24;
            return;
        }
        for (int i = CLOSE; i <= TRACK; i++) {
            // Keep the illustration and compiled material across saves and app switches.
            if (glass[i] == null || glassMode != config.iosRenderMode)
                glass[i] = i == TRACK ? IosLiquidGlassDrawable.forPillTrack(config.iosRenderMode, p.density)
                        : IosLiquidGlassDrawable.forCircleButton(config.iosRenderMode, p.density);
            if (glass[i].hasBackdrop() && backdrop == null) glass[i].setBackdropShader(null);
            glass[i].setGlassProfile(config.glassProfile);
            glass[i].setLightAppearance(lightMenu);
        }
        glassMode = config.iosRenderMode;
    }

    private void skipIcons(int back, int forward) {
        icons[BACK] = getContext().getDrawable(back);
        icons[FORWARD] = getContext().getDrawable(forward);
    }

    int readableFloor() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return (int) Math.ceil(100.0 * dimensions(PipSizing.REFERENCE_ASPECT, 0)[0]
                / Math.min(dm.widthPixels, dm.heightPixels));
    }

    private int[] dimensions(float aspect, int percent) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int edge = editor.config.edgePx(dm.widthPixels, dm.heightPixels, p.density);
        Insets cut = editor.insets;
        return PipSizing.dimensions(dm.widthPixels, dm.heightPixels,
                Math.max(1, dm.widthPixels - (edge * 2 + cut.left + cut.right)),
                Math.max(1, dm.heightPixels - (edge * 2 + cut.top + cut.bottom)),
                aspect, percent / 100f, p.density,
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, dm), editor.config.allowTinyPip);
    }

    ControlLayout geometry(PipLayout layout) {
        return geometry(layout, dimensions(editor.aspect(), layout.get(SIZE)));
    }

    private ControlLayout geometry(PipLayout layout, int[] size) {
        IosPipLayoutMetrics metrics = IosPipLayoutMetrics.compute(size[0], size[1], p.density,
                layout.get(RADIUS), (sampleActions() & PipMediaActions.SEEK) != 0 && editor.config.customMenuSeek ? 3 : 1,
                editor.config.iosRenderMode, editor.config.allowTinyPip, null);
        return new ControlLayout(metrics, layout, p.density);
    }

    void sync() { sync(editor.draft); }

    // Number entry may preview a candidate without changing the draft or undo stack.
    void sync(PipLayout draft) {
        displayed = draft;
        int[] size = dimensions(editor.aspect(), draft.get(SIZE));
        w = size[0];
        h = size[1];
        controls = editor.ios() ? geometry(draft, size) : null;
        invalidate();
    }

    boolean hidden(int index) {
        return index > 0 && (controls == null || controls.get(index) == null);
    }

    boolean adapted(int index) { return controls != null && controls.adapted(index); }

    @Override protected void onDraw(Canvas canvas) {
        boolean focused = !editor.trying && editor.focused;
        if (focused) canvas.drawRect(0, 0, getWidth(), getHeight(), grid);

        if (w == 0 || h == 0) return;
        if (playing && !armed) {
            long now = SystemClock.uptimeMillis();
            seconds = Math.min(100, seconds + (now - lastFrame) / 1000f);
            lastFrame = now;
            playing = seconds < 100;
        }
        float pad = p.dp(enlarged ? 0 : 12);
        float fit = Math.min((getWidth() - pad * 2) / w, (getHeight() - pad * 2) / h);
        if (fit <= 0) return;
        zoom = enlarged ? fit : Math.min(1, fit);
        travelX = Math.max(0, getWidth() - w * zoom - pad * 2);
        travelY = Math.max(0, getHeight() - h * zoom - pad * 2);
        left = pad + travelX * PipEditor.editorValue(displayed, PipLayout.X) / 100f;
        top = pad + travelY * PipEditor.editorValue(displayed, PipLayout.Y) / 100f;
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(zoom, zoom);
        float radius = Math.min(p.dp(displayed.get(RADIUS)), Math.min(w, h) * .5f);
        clip.rewind();
        clip.addRoundRect(0, 0, w, h, radius, radius, Path.Direction.CW);
        paint.setColor(0x24052a54);
        paint.setShadowLayer(p.dp(11), 0, p.dp(6), 0x55062750);
        canvas.drawPath(clip, paint);
        paint.clearShadowLayer();
        paint.setAlpha(255);
        canvas.clipPath(clip);
        float scale = Math.max((float) w / lake.getWidth(), (float) h / lake.getHeight());
        float dx = (w - lake.getWidth() * scale) * .5f;
        float dy = (h - lake.getHeight() * scale) * .5f;
        canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale);
        if (editor.trying) scene.draw(canvas, seconds);
        else canvas.drawBitmap(lake, 0, 0, paint);
        canvas.restore();
        if (controls != null) {
            canvas.drawColor(0x18000000);
            for (int i = CLOSE; i <= TRACK; i++) {
                ControlLayout.Box box = controls.get(i);
                if (box != null) drawControl(canvas, i, box, scale, dx, dy);
            }
        }
        canvas.restore();
        if (focused) markSelection(canvas);
        // The 100 s sample advances by at most a few tenths of a dp per tick.
        if (playing && !armed && isShown() && getWindowVisibility() == VISIBLE) postInvalidateDelayed(50);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && playing) {
            lastFrame = SystemClock.uptimeMillis();
            invalidate();
        }
    }

    private void markSelection(Canvas canvas) {
        boolean whole = editor.object == 0;
        ControlLayout.Box box = whole || controls == null ? null : controls.get(editor.object);
        if (!whole && box == null) return;
        float pad = p.dp(5);
        float l = left + (whole ? 0 : box.x * zoom) - pad;
        float t = top + (whole ? 0 : box.y * zoom) - pad;
        float r = l + (whole ? w : box.w) * zoom + 2 * pad;
        float b = t + (whole ? h : box.h) * zoom + 2 * pad;
        float d = Math.min(p.dp(whole ? 14 : 8), Math.min(b - t, r - l) / 3);
        marks.rewind();
        marks.moveTo(l, t+d); marks.lineTo(l, t); marks.lineTo(l+d, t);
        marks.moveTo(r-d, t); marks.lineTo(r, t); marks.lineTo(r, t+d);
        marks.moveTo(r, b-d); marks.lineTo(r, b); marks.lineTo(r-d, b);
        marks.moveTo(l+d, b); marks.lineTo(l, b); marks.lineTo(l, b-d);
        paint.setColor(whole ? p.systemBlue : Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(p.dpF(1.75f));
        canvas.drawPath(marks, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawControl(Canvas canvas, int i, ControlLayout.Box b, float scale, float dx, float dy) {
        canvas.save();
        canvas.translate(b.x, b.y);
        IosLiquidGlassDrawable surface = glass[i];
        if (surface != null) {
            if (shaders[i] != null) {
                matrix.setScale(scale, scale);
                matrix.postTranslate(dx - b.x, dy - b.y);
                shaders[i].setLocalMatrix(matrix);
                surface.setBackdropShader(shaders[i]);
            }
            surface.setBounds(0, 0, b.w, b.h);
            surface.draw(canvas);
        } else {
            paint.setColor(flatTint);
            canvas.drawRoundRect(0, 0, b.w, b.h, b.h, b.h, paint);
        }
        if (i == TRACK) {
            float inset = b.h / 3f;
            paint.setColor(0x66ffffff);
            canvas.drawRoundRect(inset, inset, b.w - inset, b.h - inset, inset, inset, paint);
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(inset, inset, inset + (b.w - 2 * inset) * seconds / 100f,
                    b.h - inset, inset, inset, paint);
        } else {
            Drawable icon = i == PLAY && playing ? pause : icons[i];
            int pad = Math.round(b.w * (i == BACK || i == FORWARD ? .205f : .235f));
            icon.setBounds(pad, pad, b.w - pad, b.h - pad);
            icon.draw(canvas);
        }
        canvas.restore();
    }

    private int hit(float x, float y) {
        if (controls == null) return 0;
        float localX = (x - left) / zoom, localY = (y - top) / zoom;
        for (int i = TRACK; i >= CLOSE; i--) {
            ControlLayout.Box b = controls.get(i);
            if (b != null && localX >= b.x && localX <= b.right() && localY >= b.y && localY <= b.bottom())
                return i;
        }
        return 0;
    }

    private float span(MotionEvent e) {
        return Math.max(1, (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (zoom <= 0) return false;
            target = hit(x, y);
            if (editor.trying) {
                seeking = target == TRACK && (sampleActions() & PipMediaActions.SEEK) != 0;
                if (seeking) {
                    latestX = downX = x;
                    downY = y;
                    postDelayed(armSeek, ViewConfiguration.getLongPressTimeout());
                }
                return true;
            }
            start = editor.draft;
            downX = x;
            downY = y;
            moving = scaling = false;
            editor.beginEdit();
            editor.select(target);
        } else if (editor.trying) {
            if (seeking) {
                latestX = x;
                if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                        || (!armed && Math.hypot(x - downX, y - downY) > slop)) {
                    if (armed) seconds = anchorSeconds;
                    cancelSeek();
                } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                    if (armed) seek(x);
                    if (action == MotionEvent.ACTION_UP) cancelSeek();
                }
            } else if (action == MotionEvent.ACTION_UP && hit(x, y) == target) tryAction(target);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2) {
            scaling = true;
            start = editor.draft;
            distance = span(e);
            // Two fingers on the window resize it unless the first hit the selected component.
            if (target != 0 && hit(e.getX(1), e.getY(1)) != target) target = 0;
            editor.select(target);
        } else if (action == MotionEvent.ACTION_MOVE && start != null) {
            if (scaling) {
                if (e.getPointerCount() == 2) {
                    int index = target == 0 ? SIZE : scale(target);
                    editor.change(index, Math.round(start.get(index) * span(e) / distance));
                }
            } else {
                float dx = x - downX, dy = y - downY;
                if (!moving && Math.hypot(dx, dy) <= slop) return true;
                moving = true;
                PipLayout next = start;
                for (int axis = PipLayout.X; axis <= PipLayout.Y; axis++) {
                    int key = target == 0 ? axis : scale(target) + 1 + axis - PipLayout.X;
                    float range = target == 0 ? (axis == PipLayout.X ? travelX : travelY) : (axis == PipLayout.X ? w : h) * zoom;
                    float delta = axis == PipLayout.X ? dx : dy;
                    if (range < 1 || Math.abs(delta) < 1) continue;
                    int base = PipEditor.editorValue(start, key);
                    // -1 is an explicit "follow system" choice, never a drag coordinate.
                    int value = base + Math.round(100 * delta / range);
                    if (anchor(key)) value = Math.max(low(key), Math.min(high(key), value));
                    next = next.with(key, value, editor.pkg != null);
                }
                editor.accept(next);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            start = null;
            editor.endEdit(action == MotionEvent.ACTION_CANCEL);
        }
        return true;
    }

    // The local clip has a known duration and supports play, pause and seek.
    private int sampleActions() {
        return PipMediaActions.controls(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO,
                playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, 100_000, Math.round(1000 * seconds));
    }

    private void cancelSeek() {
        removeCallbacks(armSeek);
        seeking = armed = false;
        lastFrame = SystemClock.uptimeMillis();
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        cancelSeek();
        super.onDetachedFromWindow();
    }

    private void seek(float x) {
        ControlLayout.Box b = controls == null ? null : controls.get(TRACK);
        if (b == null) { cancelSeek(); return; }
        float dx = Math.abs(x - holdX) > slop ? x - holdX : 0;
        seconds = PipSizing.scrubTarget(Math.round(anchorSeconds * 1000), 100_000, dx,
                (b.w - 2 * b.h / 3f) * zoom, p.density,
                editor.config.proportionalScrub, editor.config.scrubSecondsPer100Dp) / 1000f;
        invalidate();
    }

    private void tryAction(int i) {
        if (i == CLOSE) {
            resetPreview();
            editor.showReplay(true);
        }
        else if (i == EXPAND) enlarged = !enlarged;
        else if (i == PLAY) {
            if (seconds >= 100) seconds = 0;
            playing = !playing;
            lastFrame = SystemClock.uptimeMillis();
        } else if (i == BACK || i == FORWARD) {
            seconds = Math.min(100, Math.max(0, seconds + (i == BACK ? -1 : 1) * editor.config.seekStepSec));
        }
        invalidate();
    }
}
