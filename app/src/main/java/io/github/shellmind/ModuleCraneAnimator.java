package io.github.shellmind;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.WeakHashMap;

/**
 * 纯原生四幕工业机械吊装动画器（零第三方依赖，ViewGroupOverlay + Canvas 绘制）：
 * 1) 空装配槽与四角金属定位角标亮起，顶部铺开水平天车导轨；
 * 2) 双编织钢丝绳 + 机械双瓣夹爪从顶部把 100% 实体模块垂降入槽（带极轻重力微摆，不做淡入）；
 * 3) 触底干脆压沉止挡，四角卡扣向内咔哒咬死变琥珀金并触发机械点按震动；
 * 4) 机械抓爪向外张开 34° 脱扣，钢丝绳高速收卷回顶部导轨消失。
 * 连续快速切换时自动取消旧动画并彻底清理覆盖层，绝不残留偏移或重影。
 */
public final class ModuleCraneAnimator {

    private static final long FULL_CRANE_MS = 1180L;
    private static final long SWAP_CRANE_MS = 740L;

    private static final WeakHashMap<View, ActiveAnimState> ACTIVE = new WeakHashMap<>();

    /**
     * 单帧机械物理状态快照（纯数值模型，便于单元测试精准验证四幕节奏）。
     */
    public static final class PhaseSnapshot {
        public final int act;             // 1..4
        public final float translationRatio; // 1.0 = 在顶边外，0.0 = 落位，小负值 = 触底压沉
        public final float swayDeg;
        public final float scaleY;
        public final float bracketExpandFactor; // 1.0 = 外扩待命，0.0 = 咬死锁紧
        public final float jawOpenDeg;    // 4° 夹紧 -> 38° 张开脱扣
        public final float retractRatio;  // 0.0 = 紧贴模块顶部 -> 1.0 = 收回天车顶
        public final boolean lockedMoment;

        PhaseSnapshot(
                int act,
                float translationRatio,
                float swayDeg,
                float scaleY,
                float bracketExpandFactor,
                float jawOpenDeg,
                float retractRatio,
                boolean lockedMoment
        ) {
            this.act = act;
            this.translationRatio = translationRatio;
            this.swayDeg = swayDeg;
            this.scaleY = scaleY;
            this.bracketExpandFactor = bracketExpandFactor;
            this.jawOpenDeg = jawOpenDeg;
            this.retractRatio = retractRatio;
            this.lockedMoment = lockedMoment;
        }
    }

    private static final class ActiveAnimState {
        ValueAnimator animator;
        ViewGroup overlayHost;
        CraneRigDrawable rigDrawable;
        Runnable pendingStart;
        boolean hapticFired;
    }

    private ModuleCraneAnimator() {}

    /**
     * 播放完整四幕“顶部天车钢索吊装 → 四角咔哒锁死 → 抓爪张开收索”动画（约 1.18s）。
     */
    public static void playDropAndSnap(View target, boolean withHaptic) {
        playInternal(target, FULL_CRANE_MS, true, withHaptic);
    }

    /**
     * 播放利落快捷版机械吊装（约 740ms），适合高频切换右侧模块面板。
     */
    public static void playSwapDrop(View container) {
        playSwapDrop(container, false);
    }

    public static void playSwapDrop(View container, boolean withHaptic) {
        playInternal(container, SWAP_CRANE_MS, false, withHaptic);
    }

    /**
     * 纯数值计算进度 t∈[0,1] 对应的四幕物理快照。
     */
    public static PhaseSnapshot computePhaseSnapshot(float rawT, boolean fullDrop) {
        float t = clamp01(rawT);
        if (t < 0.14f) {
            float p1 = easeOutCubic(t / 0.14f);
            return new PhaseSnapshot(1, 1f, 0f, 1f, 1.25f - 0.25f * p1, 4f, 0f, false);
        } else if (t < 0.56f) {
            float p2 = (t - 0.14f) / 0.42f;
            float eased = easeInOutQuad(p2);
            float ratio = 1f - eased;
            float swayAmp = fullDrop ? 1.8f : 0.9f;
            float sway = (float) (swayAmp * Math.sin(p2 * Math.PI * 1.5) * (1f - p2));
            return new PhaseSnapshot(2, ratio, sway, 1f, 1f, 4f, 0f, false);
        } else if (t < 0.72f) {
            float p3 = (t - 0.56f) / 0.16f;
            float dip = p3 < 0.40f ? (p3 / 0.40f) : (1f - (p3 - 0.40f) / 0.60f);
            float scaleY = 1f - 0.014f * dip;
            float lockExpand = 1f - easeOutCubic(Math.min(1f, p3 * 1.8f));
            return new PhaseSnapshot(3, -0.025f * dip, 0f, scaleY, lockExpand, 4f, 0f, true);
        } else {
            float p4 = (t - 0.72f) / 0.28f;
            float openPhase = clamp01(p4 / 0.30f);
            float retractPhase = clamp01((p4 - 0.24f) / 0.76f);
            float jawOpen = 4f + 34f * easeOutCubic(openPhase);
            float retract = easeInCubic(retractPhase);
            return new PhaseSnapshot(4, 0f, 0f, 1f, 0f, jawOpen, retract, false);
        }
    }

    /**
     * 立即取消目标 View 上任何未完成的吊装动画与覆盖层，并安全复位所有变换属性。
     */
    public static void cancelAndReset(View target) {
        if (target == null) return;
        ActiveAnimState prev = ACTIVE.remove(target);
        if (prev != null) {
            if (prev.pendingStart != null) {
                target.removeCallbacks(prev.pendingStart);
            }
            if (prev.animator != null) {
                try {
                    prev.animator.cancel();
                } catch (Throwable ignored) {}
            }
            detachRigOverlay(prev);
        }
        resetViewTransform(target);
    }

    private static void detachRigOverlay(ActiveAnimState state) {
        if (state == null) return;
        if (state.overlayHost != null && state.rigDrawable != null) {
            try {
                state.overlayHost.getOverlay().remove(state.rigDrawable);
            } catch (Throwable ignored) {}
        }
        state.overlayHost = null;
        state.rigDrawable = null;
    }

    private static void playInternal(
            final View target,
            final long durationMs,
            final boolean fullDrop,
            final boolean withHaptic
    ) {
        if (target == null) return;
        cancelAndReset(target);
        if (!areAnimatorsEnabledSafe()) {
            return;
        }

        final ActiveAnimState state = new ActiveAnimState();
        ACTIVE.put(target, state);

        Runnable startRunner = () -> {
            if (ACTIVE.get(target) != state) {
                return;
            }
            state.pendingStart = null;
            if (!target.isAttachedToWindow() || target.getWidth() <= 0 || target.getHeight() <= 0) {
                cancelAndReset(target);
                return;
            }

            final ViewGroup host = resolveOverlayHost(target);
            if (host == null) {
                cancelAndReset(target);
                return;
            }

            final Rect slotInHost = computeRectInAncestor(target, host);
            final float startOffsetPx = -(slotInHost.top + Math.min(slotInHost.height(), Math.round(dp(target, 220f))) + dp(target, 24f));

            target.setPivotX(target.getWidth() * 0.5f);
            target.setPivotY(0f);
            target.setAlpha(1f); // 实体垂降，绝不做半透明淡入
            target.setTranslationY(startOffsetPx);

            final CraneRigDrawable rig = new CraneRigDrawable(target, host.getWidth(), host.getHeight(), slotInHost, fullDrop);
            rig.setBounds(0, 0, host.getWidth(), host.getHeight());
            try {
                host.getOverlay().add(rig);
                state.overlayHost = host;
                state.rigDrawable = rig;
            } catch (Throwable ignored) {}

            final float seatDipPx = dp(target, fullDrop ? 4.2f : 2.6f);
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(durationMs);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(va -> {
                if (ACTIVE.get(target) != state) return;
                float t = (Float) va.getAnimatedValue();
                PhaseSnapshot snap = computePhaseSnapshot(t, fullDrop);

                float curTy;
                if (snap.act == 1 || snap.act == 2) {
                    curTy = startOffsetPx * snap.translationRatio;
                } else if (snap.act == 3) {
                    float p3 = (t - 0.56f) / 0.16f;
                    float dip = p3 < 0.40f ? (p3 / 0.40f) : (1f - (p3 - 0.40f) / 0.60f);
                    curTy = seatDipPx * dip;
                } else {
                    curTy = 0f;
                }

                target.setTranslationY(curTy);
                target.setRotation(snap.swayDeg);
                target.setScaleY(snap.scaleY);

                if (snap.lockedMoment && !state.hapticFired) {
                    state.hapticFired = true;
                    if (withHaptic) {
                        try {
                            target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        } catch (Throwable ignored) {}
                    }
                }

                if (state.rigDrawable != null) {
                    state.rigDrawable.update(t, snap, curTy);
                }
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    detachRigOverlay(state);
                    resetViewTransform(target);
                    if (ACTIVE.get(target) == state) {
                        ACTIVE.remove(target);
                    }
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    detachRigOverlay(state);
                    resetViewTransform(target);
                }
            });
            state.animator = anim;
            anim.start();
        };

        state.pendingStart = startRunner;
        if (target.getWidth() > 0 && target.getHeight() > 0) {
            startRunner.run();
        } else {
            target.post(startRunner);
        }
    }

    /**
     * 向上找 1~2 层父容器作为天车覆盖舞台，以获得足够长的垂直金属钢丝绳行程。
     */
    @Nullable
    private static ViewGroup resolveOverlayHost(View target) {
        ViewGroup direct = null;
        ViewGroup preferred = null;
        ViewParent p = target.getParent();
        int depth = 0;
        while (p instanceof ViewGroup && depth < 3) {
            ViewGroup vg = (ViewGroup) p;
            if (direct == null) direct = vg;
            if (vg.getWidth() > 0 && vg.getHeight() > 0) {
                preferred = vg;
                if (vg.getHeight() - target.getHeight() >= dp(target, 64f)) {
                    break;
                }
            }
            p = vg.getParent();
            depth++;
        }
        return preferred != null ? preferred : direct;
    }

    private static Rect computeRectInAncestor(View child, ViewGroup ancestor) {
        int left = 0;
        int top = 0;
        View cur = child;
        while (cur != null && cur != ancestor) {
            left += cur.getLeft() - cur.getScrollX();
            top += cur.getTop() - cur.getScrollY();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) break;
            cur = (View) p;
        }
        return new Rect(left, top, left + child.getWidth(), top + child.getHeight());
    }

    /**
     * 纯原生 Canvas 机械吊装绘制层：天车横梁 + 滑车 + 双编织钢索 + 可张合双瓣抓爪 + 四角锁扣。
     */
    private static final class CraneRigDrawable extends Drawable {
        private final float density;
        private final int hostW;
        private final Rect slot;
        private final boolean fullDrop;

        private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint railStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint railDashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cableDarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cableLightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint clawBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint clawJawPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rivetPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint slotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint slotDashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scanLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private float progress = 0f;
        private float currentTy = 0f;
        private PhaseSnapshot snap = computePhaseSnapshot(0f, true);

        CraneRigDrawable(View ref, int hostW, int hostH, Rect slot, boolean fullDrop) {
            this.density = ref.getResources() != null ? ref.getResources().getDisplayMetrics().density : 1f;
            this.hostW = Math.max(1, hostW);
            this.slot = new Rect(slot);
            this.fullDrop = fullDrop;

            railPaint.setStyle(Paint.Style.FILL);
            railPaint.setColor(Color.rgb(15, 23, 42));
            railStrokePaint.setStyle(Paint.Style.STROKE);
            railStrokePaint.setStrokeWidth(1.2f * density);
            railStrokePaint.setColor(Color.rgb(100, 116, 139));
            railDashPaint.setStyle(Paint.Style.STROKE);
            railDashPaint.setStrokeWidth(1.1f * density);
            railDashPaint.setColor(Color.argb(185, 245, 158, 11));
            railDashPaint.setPathEffect(new DashPathEffect(new float[]{7f * density, 7f * density}, 0f));

            cableDarkPaint.setStyle(Paint.Style.STROKE);
            cableDarkPaint.setStrokeWidth(2.6f * density);
            cableDarkPaint.setColor(Color.rgb(71, 85, 105));
            cableLightPaint.setStyle(Paint.Style.STROKE);
            cableLightPaint.setStrokeWidth(1.1f * density);
            cableLightPaint.setColor(Color.rgb(226, 232, 240));
            cableLightPaint.setPathEffect(new DashPathEffect(new float[]{4f * density, 2.5f * density}, 0f));

            clawBodyPaint.setStyle(Paint.Style.FILL);
            clawBodyPaint.setColor(Color.rgb(51, 65, 85));
            clawJawPaint.setStyle(Paint.Style.STROKE);
            clawJawPaint.setStrokeWidth(2.2f * density);
            clawJawPaint.setStrokeCap(Paint.Cap.ROUND);
            clawJawPaint.setStrokeJoin(Paint.Join.ROUND);
            clawJawPaint.setColor(Color.rgb(248, 250, 252));

            rivetPaint.setStyle(Paint.Style.FILL);
            rivetPaint.setColor(Color.rgb(245, 158, 11));

            slotFillPaint.setStyle(Paint.Style.FILL);
            slotFillPaint.setColor(Color.argb(72, 15, 23, 42));
            slotDashPaint.setStyle(Paint.Style.STROKE);
            slotDashPaint.setStrokeWidth(1.2f * density);
            slotDashPaint.setColor(Color.argb(120, 148, 163, 184));
            slotDashPaint.setPathEffect(new DashPathEffect(new float[]{6f * density, 4f * density}, 0f));

            bracketPaint.setStyle(Paint.Style.STROKE);
            bracketPaint.setStrokeWidth(2.4f * density);
            bracketPaint.setStrokeCap(Paint.Cap.SQUARE);

            scanLinePaint.setStyle(Paint.Style.STROKE);
            scanLinePaint.setStrokeWidth(2.2f * density);
            scanLinePaint.setColor(Color.rgb(245, 158, 11));
        }

        void update(float t, PhaseSnapshot snapshot, float curTy) {
            this.progress = t;
            this.snap = snapshot;
            this.currentTy = curTy;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            float d = density;
            float railY = 6f * d;
            float beamAlpha = progress < 0.10f
                    ? clamp01(progress / 0.10f)
                    : (progress > 0.86f ? clamp01((1f - progress) / 0.14f) : 1f);

            // 1. 顶部水平天车导轨
            int ba = Math.round(255f * beamAlpha);
            if (ba > 2) {
                float rl = Math.max(4f * d, slot.left - 4f * d);
                float rr = Math.min(hostW - 4f * d, slot.right + 4f * d);
                RectF railRect = new RectF(rl, railY - 3.5f * d, rr, railY + 3.5f * d);
                railPaint.setAlpha(ba);
                railStrokePaint.setAlpha(ba);
                railDashPaint.setAlpha(Math.round(185f * beamAlpha));
                canvas.drawRoundRect(railRect, 2.5f * d, 2.5f * d, railPaint);
                canvas.drawRoundRect(railRect, 2.5f * d, 2.5f * d, railStrokePaint);
                canvas.drawLine(rl + 5f * d, railY, rr - 5f * d, railY, railDashPaint);
            }

            // 2. 目标空装配槽与四角动态锁扣
            float expandPx = (9f * d) * snap.bracketExpandFactor - (snap.act >= 3 ? 1f * d : 0f);
            boolean showBay = snap.act == 1 || (snap.act == 2 && progress < 0.44f);
            float bracketAlpha = snap.act == 1
                    ? (0.25f + 0.75f * clamp01(progress / 0.14f))
                    : (snap.act == 4 ? clamp01(1f - ((progress - 0.72f) / 0.28f) * 1.45f) : 1f);
            int bracketColor = snap.act == 3
                    ? Color.rgb(245, 158, 11)
                    : (snap.act == 4 ? Color.rgb(56, 189, 248) : Color.rgb(148, 163, 184));
            if (bracketAlpha > 0.02f) {
                if (showBay) {
                    RectF bay = new RectF(slot.left, slot.top, slot.right, slot.bottom);
                    slotFillPaint.setAlpha(Math.round(72f * bracketAlpha));
                    slotDashPaint.setAlpha(Math.round(125f * bracketAlpha));
                    canvas.drawRoundRect(bay, 10f * d, 10f * d, slotFillPaint);
                    canvas.drawRoundRect(bay, 10f * d, 10f * d, slotDashPaint);
                }
                drawCornerBrackets(canvas, expandPx, bracketColor, Math.round(255f * bracketAlpha));
            }

            // 3. 触底瞬间顶部锁合金属扫描光
            if (snap.act == 3) {
                float p3 = clamp01((progress - 0.56f) / 0.16f);
                scanLinePaint.setAlpha(Math.round(255f * (1f - p3)));
                canvas.drawLine(slot.left + 8f * d, slot.top + d, slot.right - 8f * d, slot.top + d, scanLinePaint);
            }

            // 4. 双钢丝绳 + 可张合机械夹爪
            float leftHookX = slot.left + Math.max(20f * d, slot.width() * 0.22f);
            float rightHookX = slot.left + Math.min(slot.width() - 20f * d, slot.width() * 0.78f);
            float hookY;
            float rigAlpha = 1f;
            if (snap.act == 1) {
                return;
            } else if (snap.act == 2 || snap.act == 3) {
                hookY = slot.top + currentTy - d;
            } else {
                float travel = Math.max(48f * d, slot.top - railY + 10f * d);
                hookY = (slot.top - d) - 8f * d * clamp01((progress - 0.72f) / 0.09f) - travel * snap.retractRatio;
                rigAlpha = clamp01(1f - Math.max(0f, (snap.retractRatio - 0.70f) / 0.30f));
            }

            if (hookY > railY + 2f * d && rigAlpha > 0.02f) {
                drawHoistClaw(canvas, leftHookX, hookY, railY, snap.jawOpenDeg, rigAlpha);
                drawHoistClaw(canvas, rightHookX, hookY, railY, snap.jawOpenDeg, rigAlpha);
            }
        }

        private void drawCornerBrackets(Canvas canvas, float expandPx, int rgb, int alpha) {
            float arm = (fullDrop ? 15f : 12f) * density;
            float x1 = slot.left - expandPx;
            float y1 = slot.top - expandPx;
            float x2 = slot.right + expandPx;
            float y2 = slot.bottom + expandPx;
            bracketPaint.setColor(rgb);
            bracketPaint.setAlpha(alpha);
            // TL
            canvas.drawLine(x1, y1 + arm, x1, y1, bracketPaint);
            canvas.drawLine(x1, y1, x1 + arm, y1, bracketPaint);
            // TR
            canvas.drawLine(x2 - arm, y1, x2, y1, bracketPaint);
            canvas.drawLine(x2, y1, x2, y1 + arm, bracketPaint);
            // BL
            canvas.drawLine(x1, y2 - arm, x1, y2, bracketPaint);
            canvas.drawLine(x1, y2, x1 + arm, y2, bracketPaint);
            // BR
            canvas.drawLine(x2 - arm, y2, x2, y2, bracketPaint);
            canvas.drawLine(x2, y2, x2, y2 - arm, bracketPaint);
        }

        private void drawHoistClaw(Canvas canvas, float hx, float hy, float railY, float jawOpenDeg, float alpha) {
            float d = density;
            int a = Math.round(255f * alpha);
            float clampedHy = Math.max(railY + 8f * d, hy);

            // 天车滑车
            railPaint.setAlpha(a);
            railStrokePaint.setAlpha(a);
            rivetPaint.setAlpha(a);
            RectF trolley = new RectF(hx - 8f * d, railY - 3.5f * d, hx + 8f * d, railY + 3.5f * d);
            canvas.drawRoundRect(trolley, 2f * d, 2f * d, railPaint);
            canvas.drawRoundRect(trolley, 2f * d, 2f * d, railStrokePaint);
            canvas.drawCircle(hx, railY + 3f * d, 1.8f * d, rivetPaint);

            // 双层编织钢丝绳
            cableDarkPaint.setAlpha(a);
            cableLightPaint.setAlpha(a);
            canvas.drawLine(hx, railY + 4f * d, hx, clampedHy - 7f * d, cableDarkPaint);
            canvas.drawLine(hx, railY + 4f * d, hx, clampedHy - 7f * d, cableLightPaint);

            // 机械抓头壳体
            clawBodyPaint.setAlpha(a);
            clawJawPaint.setAlpha(a);
            RectF head = new RectF(hx - 6f * d, clampedHy - 8f * d, hx + 6f * d, clampedHy - 2f * d);
            canvas.drawRoundRect(head, 1.8f * d, 1.8f * d, clawBodyPaint);
            canvas.drawRoundRect(head, 1.8f * d, 1.8f * d, railStrokePaint);
            canvas.drawCircle(hx, clampedHy - 5f * d, 1.7f * d, rivetPaint);

            // 左机械夹爪
            canvas.save();
            canvas.translate(hx - 3.5f * d, clampedHy - 2f * d);
            canvas.rotate(-jawOpenDeg);
            Path leftJaw = new Path();
            leftJaw.moveTo(0f, 0f);
            leftJaw.lineTo(-5.5f * d, 6f * d);
            leftJaw.lineTo(-2.5f * d, 10.5f * d);
            leftJaw.lineTo(1f * d, 7.5f * d);
            canvas.drawPath(leftJaw, clawJawPaint);
            canvas.restore();

            // 右机械夹爪
            canvas.save();
            canvas.translate(hx + 3.5f * d, clampedHy - 2f * d);
            canvas.rotate(jawOpenDeg);
            Path rightJaw = new Path();
            rightJaw.moveTo(0f, 0f);
            rightJaw.lineTo(5.5f * d, 6f * d);
            rightJaw.lineTo(2.5f * d, 10.5f * d);
            rightJaw.lineTo(-1f * d, 7.5f * d);
            canvas.drawPath(rightJaw, clawJawPaint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static void resetViewTransform(View target) {
        if (target == null) return;
        target.setTranslationY(0f);
        target.setRotation(0f);
        target.setAlpha(1f);
        target.setScaleX(1f);
        target.setScaleY(1f);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float easeOutCubic(float p) {
        float inv = 1f - clamp01(p);
        return 1f - inv * inv * inv;
    }

    private static float easeInCubic(float p) {
        float c = clamp01(p);
        return c * c * c;
    }

    private static float easeInOutQuad(float p) {
        float c = clamp01(p);
        return c < 0.5f ? (2f * c * c) : (1f - (float) Math.pow(-2f * c + 2f, 2) / 2f);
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
