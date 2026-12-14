package io.github.shellmind;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import java.util.WeakHashMap;

/**
 * 纯原生顶部吊装咔哒落位动画器（零第三方依赖）。
 * 用于 AI 现场装入/切换功能模块时呈现利落干脆的“顶部吊装 → 咔哒落位”反馈，
 * 连续快速切换时自动取消旧动画并强制复位，绝不残留半透明或位移错乱。
 */
public final class ModuleCraneAnimator {

    private static final long DROP_PHASE_MS = 240L;
    private static final long SNAP_PHASE_MS = 100L;
    private static final long SWAP_DROP_MS = 180L;
    private static final long SWAP_SNAP_MS = 80L;

    private static final WeakHashMap<View, ActiveAnimState> ACTIVE = new WeakHashMap<>();

    private static final class ActiveAnimState {
        AnimatorSet mainSet;
        ObjectAnimator flashAnim;
        GradientDrawable flashOverlay;
        Runnable pendingStart;
    }

    private ModuleCraneAnimator() {}

    /**
     * 播放完整“顶部吊装 → 咔哒落位微震”动画（约 340ms）。
     */
    public static void playDropAndSnap(View target, boolean withHaptic) {
        playInternal(target, 68, DROP_PHASE_MS, SNAP_PHASE_MS, withHaptic, true);
    }

    /**
     * 播放轻量切换/装入落位动画（约 260ms），适合高频切换右侧模块面板。
     */
    public static void playSwapDrop(View container) {
        playSwapDrop(container, false);
    }

    public static void playSwapDrop(View container, boolean withHaptic) {
        playInternal(container, 40, SWAP_DROP_MS, SWAP_SNAP_MS, withHaptic, true);
    }

    /**
     * 立即取消目标 View 上任何未完成的吊装动画与瞬闪，并安全复位变换属性。
     */
    public static void cancelAndReset(View target) {
        if (target == null) return;
        ActiveAnimState prev = ACTIVE.remove(target);
        if (prev != null) {
            if (prev.pendingStart != null) {
                target.removeCallbacks(prev.pendingStart);
            }
            if (prev.mainSet != null) {
                try {
                    prev.mainSet.cancel();
                } catch (Throwable ignored) {}
            }
            if (prev.flashAnim != null) {
                try {
                    prev.flashAnim.cancel();
                } catch (Throwable ignored) {}
            }
            if (prev.flashOverlay != null) {
                try {
                    target.getOverlay().remove(prev.flashOverlay);
                } catch (Throwable ignored) {}
            }
        }
        resetViewTransform(target);
    }

    private static void playInternal(
            final View target,
            final int dropDp,
            final long dropMs,
            final long snapMs,
            final boolean withHaptic,
            final boolean withFlash
    ) {
        if (target == null) return;
        cancelAndReset(target);
        if (!areAnimatorsEnabledSafe()) {
            return;
        }

        final float dropPx = dp(target, dropDp);
        final ActiveAnimState state = new ActiveAnimState();
        ACTIVE.put(target, state);

        // 先设首帧状态避免闪烁，若尚未 layout 则下一帧启动并确保可被随时取消
        target.setTranslationY(-dropPx);
        target.setAlpha(0f);
        target.setScaleX(0.96f);
        target.setScaleY(0.96f);

        Runnable startRunner = () -> {
            if (ACTIVE.get(target) != state) {
                return;
            }
            state.pendingStart = null;
            if (!target.isAttachedToWindow()) {
                cancelAndReset(target);
                return;
            }
            if (target.getWidth() > 0 && target.getHeight() > 0) {
                target.setPivotX(target.getWidth() * 0.5f);
                target.setPivotY(target.getHeight() * 0.35f);
            }

            ObjectAnimator ty = ObjectAnimator.ofFloat(target, View.TRANSLATION_Y, -dropPx, 0f);
            ty.setInterpolator(new OvershootInterpolator(1.08f));
            ObjectAnimator alpha = ObjectAnimator.ofFloat(target, View.ALPHA, 0f, 1f);
            alpha.setInterpolator(new DecelerateInterpolator());
            ObjectAnimator sx1 = ObjectAnimator.ofFloat(target, View.SCALE_X, 0.96f, 1.015f);
            sx1.setInterpolator(new DecelerateInterpolator());
            ObjectAnimator sy1 = ObjectAnimator.ofFloat(target, View.SCALE_Y, 0.96f, 1.015f);
            sy1.setInterpolator(new DecelerateInterpolator());

            AnimatorSet phase1 = new AnimatorSet();
            phase1.setDuration(dropMs);
            phase1.playTogether(ty, alpha, sx1, sy1);

            ObjectAnimator sx2 = ObjectAnimator.ofFloat(target, View.SCALE_X, 1.015f, 1.0f);
            ObjectAnimator sy2 = ObjectAnimator.ofFloat(target, View.SCALE_Y, 1.015f, 1.0f);
            AnimatorSet phase2 = new AnimatorSet();
            phase2.setDuration(snapMs);
            phase2.setInterpolator(new DecelerateInterpolator());
            phase2.playTogether(sx2, sy2);
            phase2.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationStart(Animator animation) {
                    if (ACTIVE.get(target) != state) return;
                    if (withHaptic) {
                        try {
                            target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        } catch (Throwable ignored) {}
                    }
                    if (withFlash) {
                        triggerSnapHighlight(target, state);
                    }
                }
            });

            AnimatorSet total = new AnimatorSet();
            total.play(phase1).before(phase2);
            total.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    resetViewTransform(target);
                    if (ACTIVE.get(target) == state && state.flashAnim == null) {
                        ACTIVE.remove(target);
                    }
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    resetViewTransform(target);
                }
            });
            state.mainSet = total;
            total.start();
        };

        state.pendingStart = startRunner;
        if (target.getWidth() > 0 && target.getHeight() > 0) {
            startRunner.run();
        } else {
            target.post(startRunner);
        }
    }

    /**
     * 使用 ViewOverlay 叠加柔和边框瞬闪，不触碰目标 View 原有背景 drawable。
     */
    private static void triggerSnapHighlight(final View target, final ActiveAnimState state) {
        if (target == null || target.getWidth() <= 0 || target.getHeight() <= 0) return;
        try {
            final GradientDrawable border = new GradientDrawable();
            border.setColor(Color.argb(24, 56, 189, 248));
            border.setStroke(Math.max(2, Math.round(dp(target, 1.5f))), Color.argb(180, 56, 189, 248));
            border.setCornerRadius(dp(target, 12));
            border.setBounds(0, 0, target.getWidth(), target.getHeight());
            border.setAlpha(190);
            target.getOverlay().add(border);
            state.flashOverlay = border;

            ObjectAnimator fade = ObjectAnimator.ofInt(border, "alpha", 190, 0);
            fade.setDuration(240L);
            fade.setInterpolator(new DecelerateInterpolator());
            fade.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    try {
                        target.getOverlay().remove(border);
                    } catch (Throwable ignored) {}
                    if (state.flashOverlay == border) {
                        state.flashOverlay = null;
                    }
                    if (state.flashAnim == fade) {
                        state.flashAnim = null;
                    }
                    if (ACTIVE.get(target) == state) {
                        ACTIVE.remove(target);
                    }
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    try {
                        target.getOverlay().remove(border);
                    } catch (Throwable ignored) {}
                }
            });
            state.flashAnim = fade;
            fade.start();
        } catch (Throwable ignored) {}
    }

    private static void resetViewTransform(View target) {
        if (target == null) return;
        target.setTranslationY(0f);
        target.setAlpha(1f);
        target.setScaleX(1f);
        target.setScaleY(1f);
    }

    private static boolean areAnimatorsEnabledSafe() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return ValueAnimator.areAnimatorsEnabled();
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static float dp(View target, float v) {
        float density = target.getResources() != null
                ? target.getResources().getDisplayMetrics().density
                : 1f;
        return v * density;
    }
}
