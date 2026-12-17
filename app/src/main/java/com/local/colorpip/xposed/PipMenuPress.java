package com.local.colorpip.xposed;

import android.animation.ValueAnimator;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.ui.IosLiquidGlassDrawable;

import static com.local.colorpip.xposed.SystemUiPipHook.*;

/** Reversible press feedback for Shell-owned views. */
final class PipMenuPress {
    private PipMenuPress() {}

    private static final class Binding {
        final float alpha, scaleX, scaleY, rotation;
        final boolean clipChildren, clipPadding;
        View.OnTouchListener original, installed;
        Drawable background, foreground;

        Binding(View view) {
            alpha = view.getAlpha();
            scaleX = view.getScaleX();
            scaleY = view.getScaleY();
            rotation = view.getRotation();
            clipChildren = view instanceof ViewGroup && ((ViewGroup)view).getClipChildren();
            clipPadding = view instanceof ViewGroup && ((ViewGroup)view).getClipToPadding();
        }
    }

    private static View.OnTouchListener listener(View view) {
        Object info = getFieldValue(view, "mListenerInfo");
        return (View.OnTouchListener)getFieldValue(info, "mOnTouchListener");
    }

    private static Binding remember(View view) {
        Binding saved = (Binding)view.getTag(TAG_SPRING_BOUND);
        if (saved == null) {
            saved = new Binding(view);
            view.setTag(TAG_SPRING_BOUND, saved);
        }
        return saved;
    }

    static void stripRipple(View view, int depth) {
        if (depth > 2) return;
        Binding saved = remember(view);
        if (view.getBackground() instanceof RippleDrawable) {
            saved.background = view.getBackground();
            view.setBackground(null);
        }
        if (view.getForeground() instanceof RippleDrawable) {
            saved.foreground = view.getForeground();
            view.setForeground(null);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            group.setClipChildren(false);
            group.setClipToPadding(false);
            for (int i = 0; i < group.getChildCount(); i++) stripRipple(group.getChildAt(i), depth + 1);
        }
    }

    static void restoreBindings(View view) {
        Binding saved = (Binding)view.getTag(TAG_SPRING_BOUND);
        if (saved != null) {
            clearPressMotion(view);
            if (saved.installed != null && listener(view) == saved.installed) {
                view.setOnTouchListener(saved.original);
                view.animate().cancel();
                view.setScaleX(saved.scaleX);
                view.setScaleY(saved.scaleY);
                view.setRotation(saved.rotation);
                view.setAlpha(saved.alpha);
            }
            if (saved.background != null && view.getBackground() == null) view.setBackground(saved.background);
            if (saved.foreground != null && view.getForeground() == null) view.setForeground(saved.foreground);
            if (view instanceof ViewGroup) {
                ((ViewGroup)view).setClipChildren(saved.clipChildren);
                ((ViewGroup)view).setClipToPadding(saved.clipPadding);
            }
            view.setTag(TAG_SPRING_BOUND, null);
            view.setTag(TAG_SKIP_DIR, null);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) restoreBindings(group.getChildAt(i));
        }
    }

    static void clearPressMotion(View view) {
        PressMotion motion = (PressMotion)view.getTag(TAG_GLASS_PRESS_ANIMATOR);
        if (motion != null) {
            if (motion.running != null) motion.running.cancel();
            motion.apply(1, 0);
            view.setTag(TAG_GLASS_PRESS_ANIMATOR, null);
        }
    }

    static PressMotion pressMotion(View view) {
        PressMotion motion = (PressMotion)view.getTag(TAG_GLASS_PRESS_ANIMATOR);
        if (motion == null) {
            motion = new PressMotion(view);
            view.setTag(TAG_GLASS_PRESS_ANIMATOR, motion);
        }
        return motion;
    }

    static final class PressMotion implements PressSpring.Receiver {
        final View view;
        ValueAnimator running;
        float velocity;

        boolean transport, tapFromRest;
        int skipDirection;
        View arrow;

        final boolean rail;
        PressMotion(View view) {
            this.view = view;
            rail = Boolean.TRUE.equals(view.getTag(TAG_IOS_PROGRESS_TRACK));
        }

        void railTarget(float target, boolean tap) {
            // Even a tap shorter than a display frame gets a small squeeze impulse.
            // Keep position continuous and preserve velocity on all other retargets.
            if (tap && Math.abs(view.getScaleY() - 1f) < .012f && Math.abs(velocity) < 1f)
                velocity = -1.8f;
            springTo(target, target < 1f ? PressSpring.RAIL_DOWN
                    : target > 1f ? PressSpring.RAIL_ARM : PressSpring.RAIL_UP);
        }

        void transportTarget(boolean down, boolean committed, int direction) {
            transport = true;
            if (arrow != null && skipDirection != direction) arrow.setRotation(0);
            skipDirection = direction;
            if (direction != 0 && arrow == null) {
                Object icon = getFieldValue(view, "mImageView");
                if (icon instanceof View) arrow = (View)icon;
            }
            // A sub-frame tap needs an impulse. A second tap on a moving spring already has one.
            if (down) tapFromRest = running == null || !running.isRunning();
            if (committed && (!PipConstants.IOS27_PREVIEW || tapFromRest)
                    && Math.abs(view.getScaleY() - 1f) < .035f)
                velocity = Math.min(velocity, -4.8f);
            springTo(down ? .90f : 1f, down ? PressSpring.TRANSPORT_DOWN : PressSpring.TRANSPORT_UP);
        }

        void target(boolean down) {
            if (getConfig().springPreset == PipConstants.SPRING_PRESET_NATIVE) {
                if (running != null) running.cancel();
                apply(down ? .97f : 1f, 0);
                return;
            }
            springTo(down ? .97f : 1f, down ? PressSpring.CORNER_DOWN : PressSpring.CORNER_UP);
        }

        void springTo(float target, PressSpring profile) {
            if (running != null) running.cancel();
            if (!ValueAnimator.areAnimatorsEnabled()) {
                apply(rail || transport ? 1f : target, 0);
                return;
            }
            float start = view.getScaleY(), speed = velocity;
            running = ValueAnimator.ofFloat(0f, profile.durationMs / 1000f);
            running.setDuration(profile.durationMs);
            running.setInterpolator(new android.view.animation.LinearInterpolator());
            running.addUpdateListener(animation ->
                    profile.at(start, speed, target, (float)animation.getAnimatedValue(), this));
            running.start();
        }

        @Override public void apply(float scale, float speed) {
            velocity = speed;
            view.setScaleY(scale);
            if (rail) {
                // Both ends move mildly in the opposite direction to the height.
                // Limit their travel on a wide PiP and keep the rail's centre fixed.
                float aspect = view.getHeight() / (float)Math.max(1, view.getWidth());
                view.setScaleX(1f - (scale - 1f) * Math.min(.16f, 1.8f * aspect));
                return;
            }
            float compression = 1f - scale;
            view.setScaleX(transport ? 1f + .42f * compression : scale);
            if (arrow != null) {
                float angle = Math.max(-5f, Math.min(24f, compression * 220f));
                arrow.setRotation(skipDirection * angle);
            }
            Drawable bg = view.getBackground();
            if (bg instanceof IosLiquidGlassDrawable) {
                float pressure = Math.max(0f, Math.min(1f, compression / (transport ? .10f : .03f)));
                ((IosLiquidGlassDrawable)bg).setPressFraction(pressure);
                view.setTranslationZ(-pressure * view.getResources().getDisplayMetrics().density);
            }
        }
    }

    static void attachSpringTouch(
            final View v, final float pressScale, final float overshoot, final long upDurationMs) {
        if (v == null) {
            return;
        }
        Binding binding = remember(v);
        View.OnTouchListener existing = listener(v);
        if (binding.installed != null && binding.installed == existing) return;
        binding.original = existing;
        binding.installed = new View.OnTouchListener() {
            private boolean glassPressed;
            private float pressedAlpha = -1f;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                boolean consumed = binding.original != null && binding.original.onTouch(view, event);
                if (consumed && !glassPressed) return true;
                PipConfig cfg = getConfig();
                if (consumed || !cfg.globalEnabled || (glassPressed && (cfg.menuStyle != PipConstants.MENU_STYLE_IOS
                        || (pressedAlpha >= 0f) != (cfg.iosRenderMode == PipConstants.IOS_RENDER_PERFORMANCE)))) {
                    if (glassPressed) {
                        glassPressed = false;
                        if (pressedAlpha >= 0f) view.setAlpha(pressedAlpha);
                        pressedAlpha = -1f;
                        clearPressMotion(view);
                    }
                    return consumed;
                }
                int action = event.getActionMasked();
                if (cfg.menuStyle == PipConstants.MENU_STYLE_IOS) {
                    boolean down = action == MotionEvent.ACTION_DOWN;
                    boolean outside = action == MotionEvent.ACTION_MOVE && (event.getX() < 0 || event.getY() < 0
                            || event.getX() >= view.getWidth() || event.getY() >= view.getHeight());
                    boolean release = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                            || action == MotionEvent.ACTION_OUTSIDE || outside;
                    if (!down && !(glassPressed && release)) return false;
                    glassPressed = down;
                    if (down) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (cfg.iosRenderMode == PipConstants.IOS_RENDER_PERFORMANCE) {
                            pressedAlpha = view.getAlpha();
                            view.setAlpha(pressedAlpha * .84f);
                            return false;
                        }
                    } else if (pressedAlpha >= 0f) {
                        view.setAlpha(pressedAlpha);
                        pressedAlpha = -1f;
                        return false;
                    }
                    if (cfg.iosRenderMode == PipConstants.IOS_RENDER_VISUAL) {
                        PressMotion motion = pressMotion(view);
                        if (view.getTag(TAG_ORIGINAL_ACTION) != null) {
                            Object dir = view.getTag(TAG_SKIP_DIR);
                            motion.transportTarget(down, action == MotionEvent.ACTION_UP, dir instanceof Integer ? (Integer)dir : 0);
                        } else motion.target(down);
                    }
                    return false;
                }

                if (action == MotionEvent.ACTION_DOWN) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    view.animate().cancel();
                    view.animate()
                            .scaleX(pressScale)
                            .scaleY(pressScale)
                            .alpha(0.84f)
                            .setDuration(85L)
                            .setInterpolator(new DecelerateInterpolator(1.6f))
                            .start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    view.animate().cancel();
                    android.view.animation.Interpolator upInterp = (overshoot > 0f)
                            ? new OvershootInterpolator(overshoot)
                            : new DecelerateInterpolator(1.4f);
                    view.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .rotation(0f)
                            .alpha(1f)
                            .setDuration(upDurationMs)
                            .setInterpolator(upInterp)
                            .start();
                }
                return false;
            }
        };
        v.setOnTouchListener(binding.installed);
    }
}
