package io.github.shellmind;

import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 无抢焦三态灵动悬浮交互中枢 (ShellMind 随身外骨骼 v3.2.0)：
 * 1. L0 极简微悬浮球 (38dp × 38dp)：平时静置 2.5s 自动半隐贴边 (52% 透明度)，单击瞬间唤起底部灵动收音舱直接听你说话，双击 0.1s 撤回上步；
 * 2. L1 底部灵动语音收音舱：底部居中悬浮、9 柱实时动态声波、0 弹键盘流式出字并自动执行，同时完整保留 [⌨ 键盘] 文字输入切换；
 * 3. 目标高亮光环与扩散涟漪：仅在跨应用真实点击控件时绘制 750ms，绝不挂假光标。
 */
public class OverlayHudManager {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static final String LABEL_SCREEN_CIRCLE_ASK = "识当前屏 / 圈选即问";
    public static final String LABEL_LIVE_VISION_CAMERA = "边看边问";
    public static final String LABEL_LIVE_OFFLINE_OCR = "实时离线提字";
    public static final String CLOSE_BALL_REOPEN_TOAST =
            "已关闭悬浮球，可在 抽屉 → 设置 → 隐私与隐身 → 屏幕边缘轻滑唤起 重新开启";

    public enum OverlayApprovalOutcome {
        SUCCEEDED,
        EXPIRED,
        FAILED
    }

    /**
     * L1 语音舱及审批浮窗窗口标志：绝不包含 FLAG_SHOW_WHEN_LOCKED，防止锁屏界面穿透展示「允许执行」高危审批按钮。
     */
    static int buildL1WindowFlags(boolean keyboardMode) {
        if (keyboardMode) {
            return WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
        return WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    }

    static boolean isApprovalOverlayAllowedWhenKeyguardLocked(boolean keyguardLocked) {
        return !keyguardLocked;
    }

    static boolean isKeyguardLocked(Context ctx) {
        if (ctx == null) return false;
        try {
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static OverlayApprovalOutcome evaluateOverlayApprovalResult(JSONObject resp, boolean expired) {
        if (expired) {
            return OverlayApprovalOutcome.EXPIRED;
        }
        if (resp != null && resp.optBoolean("ok", false)) {
            return OverlayApprovalOutcome.SUCCEEDED;
        }
        return OverlayApprovalOutcome.FAILED;
    }

    static String extractOverlayApprovalError(JSONObject resp) {
        if (resp == null) return "网络连接失败，未送达电脑";
        String err = resp.optString("error", resp.optString("message", "")).trim();
        return err.isEmpty() ? "发送失败，未送达电脑" : err;
    }

    static boolean isQuestionDecideFailure(String res) {
        if (res == null || res.trim().isEmpty()) return true;
        String s = res.trim();
        return s.contains("失败") || s.contains("错误") || s.contains("无法")
                || s.contains("超时") || s.contains("未连接") || s.contains("离线")
                || s.toLowerCase(java.util.Locale.ROOT).contains("error");
    }

    /**
     * 悬浮球长按快捷盘与 L1 语音舱顶栏视觉快捷动作回调接口：
     * 主界面可按需注册以接管唤起流程；未注册或回调返回 false 时，直接唤起独立 Activity。
     */
    public interface QuickActionCallback {
        boolean onScreenCircleAskRequested(Context ctx);

        boolean onLiveVisionCameraRequested(Context ctx, String initialMode);
    }

    private static volatile QuickActionCallback quickActionCallback;

    public static void setQuickActionCallback(QuickActionCallback callback) {
        quickActionCallback = callback;
    }

    public static QuickActionCallback getQuickActionCallback() {
        return quickActionCallback;
    }

    public static String getCloseBallReopenToast() {
        return CLOSE_BALL_REOPEN_TOAST;
    }

    public static void triggerScreenCircleAsk(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        hideL0QuickTrayInternal();
        try { UniversalVoiceEngine.stopListening(app); } catch (Throwable ignored) {}
        QuickActionCallback cb = quickActionCallback;
        if (cb != null) {
            try {
                if (cb.onScreenCircleAskRequested(app)) {
                    return;
                }
            } catch (Throwable ignored) {}
        }
        ScreenCircleOverlayActivity.launchWithAutoCapture(app);
    }

    public static void triggerLiveVisionCamera(Context ctx, String initialMode) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String safeMode = LiveVisionCameraActivity.normalizeMode(initialMode);
        hideL0QuickTrayInternal();
        try { UniversalVoiceEngine.stopListening(app); } catch (Throwable ignored) {}
        QuickActionCallback cb = quickActionCallback;
        if (cb != null) {
            try {
                if (cb.onLiveVisionCameraRequested(app, safeMode)) {
                    return;
                }
            } catch (Throwable ignored) {}
        }
        LiveVisionCameraActivity.launch(app, safeMode);
    }

    private static WindowManager wm;
    private static FloatingBallView l0Ball;
    private static WindowManager.LayoutParams l0Params;
    private static Runnable l0AutoTuckRunnable;
    private static LinearLayout l0QuickTray;
    private static WindowManager.LayoutParams l0QuickTrayParams;

    private static LinearLayout l1Root;
    private static VoiceWaveView waveView;
    private static TextView tvL1Title;
    private static TextView tvL1Transcript;
    private static LinearLayout boxKeyboardRow;
    private static EditText etL1Input;
    private static TextView btnToggleKeyboard;
    private static TextView btnContinuousToggle;
    private static LinearLayout boxExoApproval;
    private static LinearLayout boxExoQuestion;
    private static volatile String activeOverlayApprovalId = "";
    private static Button btnL1Listen;
    private static Button btnL1Undo;
    private static WindowManager.LayoutParams l1Params;

    private static TargetHaloView haloView;
    private static Runnable hideHaloRunnable;

    private static volatile boolean showingL0 = false;
    private static volatile boolean showingL0QuickTray = false;
    private static volatile boolean showingL1 = false;
    private static volatile boolean keyboardModeActive = false;
    private static volatile int consecutiveSilentErrors = 0;
    private static volatile boolean manualVoiceStop = false;
    private static int savedRestingY = -1;
    private static volatile String currentStatusBadge = "AI 助手待命";
    private static volatile String currentDetailText = "直接开口说话，点右上可切键盘或识屏";
    private static final OverlayDraftController OVERLAY_DRAFT_CONTROLLER = new OverlayDraftController();

    /**
     * 悬浮窗输入草稿与发送安全门控（纯 Java 可单测）：
     * - 任何键盘/输入法听写 EditText 文本变动或停顿（即使超过 1.15s）都绝不自动发送草稿；
     * - 草稿在暂停、切走或键盘折叠后安全留存；
     * - 仅允许显式发送操作（点「发送」/键盘回车）或直连语音识别器的 onFinalTranscript 触发发送。
     */
    static final class OverlayDraftController {
        private String draft = "";

        synchronized void onDraftTextChanged(String text) {
            this.draft = text != null ? text : "";
        }

        synchronized String getDraft() {
            return draft;
        }

        /**
         * 文本停顿计时判定：在手打/输入法编辑模式下，无论停顿多久都恒为 false，绝不自动误发。
         */
        boolean shouldAutoSubmitOnTextPause(long pauseElapsedMs, boolean inKeyboardOrImeMode) {
            return false;
        }

        synchronized String consumeExplicitSend() {
            String trimmed = draft != null ? draft.trim() : "";
            draft = "";
            return trimmed;
        }

        String evaluateDirectRecognizerFinalTranscript(String finalText) {
            return finalText != null ? finalText.trim() : "";
        }

        synchronized void resetForTest() {
            draft = "";
        }
    }

    /**
     * 开启悬浮随叫球时的直观轻引导文案（对标豆包手机随叫体验）。
     */
    public static String buildFloatingOrbEnabledHint() {
        return "已开启 AI 悬浮球：轻点直接说话，长按可识屏或边看边问";
    }

    /**
     * 统一高辨识度「AI 悬浮语音随叫球」矢量图标：
     * 圆形外环 + 中心三柱声波 + 右上角四芒 AI 微星，与贴边悬浮球保持同一套视觉语言，
     * 彻底避免旧版横胶囊图标被误认为「链接/链条」。
     */
    public static Drawable createFloatingOrbIcon(Context ctx, int sizeDp, int color, boolean active) {
        float density = 1f;
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
            density = ctx.getResources().getDisplayMetrics().density;
        }
        int sizePx = Math.max(1, Math.round(sizeDp * density));
        float strokePx = Math.max(1f, 1.55f * density);
        return new FloatingOrbIconDrawable(sizePx, strokePx, color, active);
    }

    public static boolean isShowingAny() {
        return showingL0 || showingL1 || showingL0QuickTray;
    }

    public static boolean isShowingL1() {
        return showingL1;
    }

    private static void runOnMainSafe(Runnable action) {
        if (action == null) return;
        try {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null && Looper.myLooper() == mainLooper) {
                action.run();
                return;
            }
            if (MAIN != null && mainLooper != null) {
                MAIN.post(action);
                return;
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isTrueStealthBlockingHud(Context ctx) {
        if (ctx == null) return false;
        try {
            return AutoStealthGuard.isTrueStealthActive(ctx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void dismissAllOnMainInternal(Context app) {
        if (app != null) {
            try { UniversalVoiceEngine.stopListening(app); } catch (Throwable ignored) {}
        }
        hideL0Internal();
        hideL1Internal();
        removeHaloInternal();
        if (app != null) {
            try { HudForegroundService.stopQuietly(app); } catch (Throwable ignored) {}
        }
    }

    private static int resolveHudAccentColor(ThemeManager theme) {
        int fallback = Color.parseColor("#F59E0B");
        if (theme == null || theme.accent == null) return fallback;
        int c = ThemeManager.parseColorSafe(theme.accent, fallback);
        int lum = Math.round(0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c));
        // 亮色极简主题主色为深黑 (#111214)，在暗黑悬浮收音舱/悬浮球上会黑底黑字，自动切高对比暖琥珀色
        return lum < 110 ? fallback : c;
    }

    private static String resolveHudListenBtnBgHex(ThemeManager theme) {
        if (theme == null || theme.accent == null) return "#D97706";
        int c = ThemeManager.parseColorSafe(theme.accent, Color.parseColor("#D97706"));
        int lum = Math.round(0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c));
        return lum < 110 ? "#D97706" : theme.accent;
    }

    public static void resumeContinuousVoiceIfPodActive(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (!showingL1 || keyboardModeActive || !ConfigManager.isContinuousVoiceMode(app) || manualVoiceStop) {
                return;
            }
            if (!UniversalVoiceEngine.isListening() && !CommandCoordinator.isAgentLoopRunning()) {
                beginVoiceCaptureInPod(app);
            }
        });
    }

    public static void showCapsule(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        if (!ConfigManager.isPartEnabled(app, "overlay-hud")) return;
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (!PrivilegeSeedManager.canDrawOverlays(app)) return;
            UniversalVoiceEngine.stopListening(app);
            HudForegroundService.demoteMicQuietly(app);
            HudForegroundService.ensureStarted(app, false);
            hideL1Internal();
            ensureL0BallMounted(app);
            refreshViews(app);
        });
    }

    /**
     * 当用户显式请求收起展开的底部语音/键盘悬浮舱时，缩回贴边微胶囊（真隐身态下直接彻底隐藏）。
     */
    public static void collapseToCapsuleIfExpanded(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (!showingL1) return;
            if (!ConfigManager.isPartEnabled(app, "overlay-hud") || !PrivilegeSeedManager.canDrawOverlays(app)) {
                UniversalVoiceEngine.stopListening(app);
                hideL1Internal();
                return;
            }
            UniversalVoiceEngine.stopListening(app);
            HudForegroundService.demoteMicQuietly(app);
            HudForegroundService.ensureStarted(app, false);
            hideL1Internal();
            ensureL0BallMounted(app);
            refreshViews(app);
        });
    }

    /**
     * 唤起底部灵动语音收音舱：
     * startListeningImmediately = true 时弹出瞬间立即启动麦克风直听，零键盘遮挡、无需手动点输入法麦克风！
     */
    public static void showInspector(Context ctx, boolean startListeningImmediately) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (!PrivilegeSeedManager.canDrawOverlays(app)) return;
            HudForegroundService.ensureStarted(app, startListeningImmediately);
            hideL0Internal();
            ensureL1PodMounted(app);
            refreshViews(app);
            if (startListeningImmediately) {
                switchKeyboardMode(app, false);
                beginVoiceCaptureInPod(app);
            }
        });
    }

    public static void showInspectorKeyboardTest(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        showInspector(app, false);
        MAIN.postDelayed(() -> {
            if (!isTrueStealthBlockingHud(app)) {
                switchKeyboardMode(app, true);
            }
        }, 140);
    }

    public static void toggleHud(Context ctx) {
        if (ctx != null && isTrueStealthBlockingHud(ctx.getApplicationContext())) {
            dismissAll(ctx);
            return;
        }
        if (showingL0 || showingL1) {
            dismissAll(ctx);
        } else {
            showCapsule(ctx);
        }
    }

    public static void dismissAll(Context ctx) {
        final Context app = ctx != null ? ctx.getApplicationContext() : null;
        runOnMainSafe(() -> dismissAllOnMainInternal(app));
    }

    public static void updateStatus(Context ctx, String badge, String detail) {
        if (badge != null && !badge.isEmpty()) currentStatusBadge = badge;
        if (detail != null && !detail.isEmpty()) {
            currentDetailText = detail.replaceAll("(?m)^#{1,4}\\s*", "").replace("**", "").replace("`", "").trim();
        }
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            refreshViews(app);
        });
    }

    private static void beginVoiceCaptureInPod(Context app) {
        if (!showingL1) return;
        manualVoiceStop = false;
        if (waveView != null) waveView.setActive(true);
        updateStatus(app, "正在准备收音…", "请直接开口说话…");

        UniversalVoiceEngine.startDirectListening(app, new UniversalVoiceEngine.VoiceCallback() {
            @Override
            public void onListeningStarted(String engineBadge) {
                if (keyboardModeActive) switchKeyboardMode(app, false);
                if (waveView != null) waveView.setActive(true);
                if (btnL1Listen != null) btnL1Listen.setText("说完了");
                updateStatus(app, "正在聆听 (" + engineBadge + ")", "请直接说话，停顿即自动执行…");
            }

            @Override
            public void onVolumeLevel(int level0To100) {
                if (waveView != null) waveView.pushAmplitude(level0To100);
            }

            @Override
            public void onPartialTranscript(String partialText) {
                if (tvL1Transcript != null) {
                    tvL1Transcript.setText("“" + partialText + "…”");
                    tvL1Transcript.setTextColor(Color.parseColor("#38BDF8"));
                }
            }

            @Override
            public void onFinalTranscript(String finalText, String engineBadge) {
                consecutiveSilentErrors = 0;
                if (waveView != null) waveView.setActive(false);
                if (btnL1Listen != null) btnL1Listen.setText("继续说");
                if (tvL1Transcript != null) {
                    tvL1Transcript.setText("“" + finalText + "”");
                    tvL1Transcript.setTextColor(Color.WHITE);
                }
                updateStatus(app, "已识别 · 正在执行", "“" + finalText + "”");
                CommandCoordinator.dispatchAsync(app, finalText, true);
            }

            @Override
            public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                consecutiveSilentErrors = 0;
                if (waveView != null) waveView.setActive(false);
                if (btnL1Listen != null) btnL1Listen.setText("继续说");
                if (tvL1Transcript != null) {
                    tvL1Transcript.setText("语音直通一步执行中…");
                    tvL1Transcript.setTextColor(Color.parseColor("#38BDF8"));
                }
                updateStatus(app, "" + engineBadge, "正在一步听取语音并调度工具…");
                CommandCoordinator.dispatchMultimodalAsync(
                        app,
                        "请结合本机资产卡听取这段语音指令，回复首行先用「听取：<你听到的原话>」简短回显，然后直接调用所需工具执行并给出结果。",
                        null,
                        wavBytes,
                        true);
            }

            @Override
            public void onSwitchToImeAutoVoice() {
                // 系统无外部语音服务或未授本应用麦克风权限时：展开输入栏交由输入法键盘听写，绝不按停顿时间自动误发草稿
                if (waveView != null) waveView.setActive(false);
                switchKeyboardMode(app, true);
                updateStatus(app, "键盘输入已就绪", "正在准备输入法语音，说完确认后点「发送」");
            }

            @Override
            public boolean isImeTargetEditTextFocused() {
                return showingL1 && keyboardModeActive && etL1Input != null && etL1Input.isFocused();
            }

            @Override
            public void onImeAutoVoiceResult(UniversalVoiceEngine.ImeVoiceOutcome outcome, String honestHint) {
                if (outcome == UniversalVoiceEngine.ImeVoiceOutcome.CANCELLED) return;
                if (outcome == UniversalVoiceEngine.ImeVoiceOutcome.CLICKED) {
                    updateStatus(app, "输入法语音已打开", "说完确认文字后，点击「发送」执行");
                } else {
                    updateStatus(app, "键盘已打开", "请直接点输入法上的语音键说话，或打字后点「发送」");
                }
            }

            @Override
            public void onVoiceError(String errorMsg) {
                if (waveView != null) waveView.setActive(false);
                if (btnL1Listen != null) btnL1Listen.setText("重说");
                boolean isSilence = errorMsg != null && (errorMsg.contains("未检测到") || errorMsg.contains("未听清"));
                if (isSilence && showingL1 && !keyboardModeActive && !manualVoiceStop
                        && ConfigManager.isContinuousVoiceMode(app)) {
                    consecutiveSilentErrors++;
                    if (consecutiveSilentErrors < 2) {
                        updateStatus(app, "连续对话待命…", "未听到说话，即将继续下一轮聆听（再静默1次自动停止）");
                        MAIN.postDelayed(() -> {
                            if (showingL1 && !keyboardModeActive && !manualVoiceStop
                                    && ConfigManager.isContinuousVoiceMode(app)
                                    && !UniversalVoiceEngine.isListening()
                                    && !CommandCoordinator.isAgentLoopRunning()) {
                                beginVoiceCaptureInPod(app);
                            }
                        }, 350L);
                        return;
                    }
                    consecutiveSilentErrors = 0;
                    updateStatus(app, "连续语音已静默收起", "连续 2 次未检测到说话，点击声波可随时重启");
                    return;
                }
                consecutiveSilentErrors = 0;
                String cleanErr = errorMsg != null ? errorMsg.trim() : "";
                if (cleanErr.contains("RECORD_AUDIO")
                        || cleanErr.contains("麦克风录音权限")
                        || cleanErr.contains("没开启麦克风权限")) {
                    cleanErr = "还没开启麦克风权限，点下方「说话」即可授权";
                    if (btnL1Listen != null) btnL1Listen.setText("说话");
                }
                updateStatus(app, "待命", cleanErr);
            }
        });
    }

    // ==================== L0: 38dp × 38dp 极简贴边半隐微悬浮球 ====================

    private static void ensureL0BallMounted(Context app) {
        if (isTrueStealthBlockingHud(app)) return;
        ensureWindowManager(app);
        if (showingL0 && l0Ball != null) return;

        ThemeManager theme = ThemeManager.load(app);
        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        boolean edgeRight = ConfigManager.prefs(app).getBoolean("hud_edge_right", true);
        float yRatio = ConfigManager.prefs(app).getFloat("hud_y_ratio", 0.42f);
        int ballSize = dp(app, 38);

        int accent = resolveHudAccentColor(theme);
        l0Ball = new FloatingBallView(app, accent);

        l0Params = new WindowManager.LayoutParams(
                ballSize,
                ballSize,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        l0Params.gravity = Gravity.TOP | Gravity.START;
        l0Params.x = edgeRight ? (dm.widthPixels - ballSize - dp(app, 3)) : dp(app, 3);
        l0Params.y = Math.max(dp(app, 72), Math.round(dm.heightPixels * yRatio));

        l0Ball.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startX, startY;
            boolean moved;
            boolean longPressTriggered;
            long lastTapUpTime = 0;
            Runnable singleTapAction;
            Runnable longPressAction;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        untuckL0Ball(app, ballSize);
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        startX = l0Params.x;
                        startY = l0Params.y;
                        moved = false;
                        longPressTriggered = false;
                        if (longPressAction != null) MAIN.removeCallbacks(longPressAction);
                        longPressAction = () -> {
                            if (!moved && showingL0) {
                                longPressTriggered = true;
                                if (singleTapAction != null) MAIN.removeCallbacks(singleTapAction);
                                lastTapUpTime = 0;
                                FeedbackController.pulseListen(app);
                                showL0QuickTrayInternal(app, ballSize);
                            }
                        };
                        MAIN.postDelayed(longPressAction, 420);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (longPressTriggered) {
                            return true;
                        }
                        float dx = ev.getRawX() - downRawX;
                        float dy = ev.getRawY() - downRawY;
                        if (Math.abs(dx) > dp(app, 6) || Math.abs(dy) > dp(app, 6)) {
                            moved = true;
                            if (longPressAction != null) MAIN.removeCallbacks(longPressAction);
                            hideL0QuickTrayInternal();
                            l0Params.x = Math.round(startX + dx);
                            l0Params.y = Math.max(dp(app, 48),
                                    Math.min(dm.heightPixels - dp(app, 72), Math.round(startY + dy)));
                            try { wm.updateViewLayout(l0Ball, l0Params); } catch (Throwable ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (longPressAction != null) MAIN.removeCallbacks(longPressAction);
                        if (!showingL0QuickTray) {
                            scheduleL0AutoTuck(app, ballSize);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (longPressAction != null) MAIN.removeCallbacks(longPressAction);
                        if (longPressTriggered) {
                            longPressTriggered = false;
                            return true;
                        }
                        if (!moved) {
                            if (showingL0QuickTray) {
                                hideL0QuickTrayInternal();
                                scheduleL0AutoTuck(app, ballSize);
                                return true;
                            }
                            long now = System.currentTimeMillis();
                            if (now - lastTapUpTime < 280) {
                                // 双击悬浮球：0.1s 极速撤回上一步操作！
                                if (singleTapAction != null) MAIN.removeCallbacks(singleTapAction);
                                lastTapUpTime = 0;
                                String msg = StateSnapshotManager.undoLast(app);
                                updateStatus(app, "已撤回", msg);
                                scheduleL0AutoTuck(app, ballSize);
                            } else {
                                lastTapUpTime = now;
                                singleTapAction = () -> {
                                    FeedbackController.pulseListen(app);
                                    // 通过 0ms 透明跳板 VoiceTriggerActivity 瞬间赋予 Android 15 顶层麦克风收音权并弹出底部灵动舱！
                                    try {
                                        Intent trig = new Intent(app, VoiceTriggerActivity.class);
                                        trig.setAction("io.github.shellmind.ACTION_VOICE_TRIGGER");
                                        trig.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                                        app.startActivity(trig);
                                    } catch (Throwable t) {
                                        showInspector(app, true);
                                    }
                                };
                                MAIN.postDelayed(singleTapAction, 230);
                            }
                        } else {
                            boolean snapRight = (l0Params.x + ballSize / 2) >= (dm.widthPixels / 2);
                            l0Params.x = snapRight ? (dm.widthPixels - ballSize - dp(app, 3)) : dp(app, 3);
                            try { wm.updateViewLayout(l0Ball, l0Params); } catch (Throwable ignored) {}
                            ConfigManager.prefs(app).edit()
                                    .putBoolean("hud_edge_right", snapRight)
                                    .putFloat("hud_y_ratio", l0Params.y / (float) dm.heightPixels)
                                    .apply();
                            scheduleL0AutoTuck(app, ballSize);
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            wm.addView(l0Ball, l0Params);
            showingL0 = true;
            scheduleL0AutoTuck(app, ballSize);
        } catch (Throwable ignored) {}
    }

    private static void showL0QuickTrayInternal(Context app, int ballSize) {
        if (isTrueStealthBlockingHud(app)) return;
        ensureWindowManager(app);
        hideL0QuickTrayInternal();
        if (wm == null) return;

        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        boolean edgeRight = ConfigManager.prefs(app).getBoolean("hud_edge_right", true);
        int trayW = dp(app, 206);

        l0QuickTray = new LinearLayout(app);
        l0QuickTray.setOrientation(LinearLayout.VERTICAL);
        l0QuickTray.setPadding(dp(app, 10), dp(app, 10), dp(app, 10), dp(app, 10));
        GradientDrawable trayBg = new GradientDrawable();
        trayBg.setColor(Color.parseColor("#F0101614"));
        trayBg.setStroke(dp(app, 1), Color.parseColor("#3BA387"));
        trayBg.setCornerRadius(dp(app, 16));
        l0QuickTray.setBackground(trayBg);

        TextView tvHead = new TextView(app);
        tvHead.setText("长按快捷盘");
        tvHead.setTextColor(Color.parseColor("#7AD4BC"));
        tvHead.setTextSize(11.2f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setPadding(dp(app, 4), 0, dp(app, 4), dp(app, 6));
        l0QuickTray.addView(tvHead);

        Button btnCircle = makePillBtn(app, LABEL_SCREEN_CIRCLE_ASK, "#1F6F5B", "#F7F7F5");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.bottomMargin = dp(app, 6);
        btnCircle.setLayoutParams(lp1);
        btnCircle.setOnClickListener(v -> triggerScreenCircleAsk(app));
        l0QuickTray.addView(btnCircle);

        Button btnLiveCam = makePillBtn(app, LABEL_LIVE_VISION_CAMERA, "#1C352E", "#E5F3EE");
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp2.bottomMargin = dp(app, 6);
        btnLiveCam.setLayoutParams(lp2);
        btnLiveCam.setOnClickListener(v -> triggerLiveVisionCamera(app, LiveVisionCameraActivity.MODE_LOOK_AND_ASK));
        l0QuickTray.addView(btnLiveCam);

        Button btnLiveOcr = makePillBtn(app, LABEL_LIVE_OFFLINE_OCR, "#192421", "#CBD5E1");
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp3.bottomMargin = dp(app, 6);
        btnLiveOcr.setLayoutParams(lp3);
        btnLiveOcr.setOnClickListener(v -> triggerLiveVisionCamera(app, LiveVisionCameraActivity.MODE_LIVE_OCR));
        l0QuickTray.addView(btnLiveOcr);

        LinearLayout footerRow = new LinearLayout(app);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setBaselineAligned(false);

        Button btnVoicePod = makePillBtn(app, "语音舱", "#1E2536", "#F1F5F9");
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        vpLp.setMarginEnd(dp(app, 6));
        btnVoicePod.setLayoutParams(vpLp);
        btnVoicePod.setOnClickListener(v -> {
            hideL0QuickTrayInternal();
            try {
                Intent trig = new Intent(app, VoiceTriggerActivity.class);
                trig.setAction("io.github.shellmind.ACTION_VOICE_TRIGGER");
                trig.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                app.startActivity(trig);
            } catch (Throwable t) {
                showInspector(app, true);
            }
        });
        footerRow.addView(btnVoicePod);

        Button btnDismissTray = makePillBtn(app, "收起", "#262C3F", "#94A3B8");
        btnDismissTray.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f));
        btnDismissTray.setOnClickListener(v -> {
            hideL0QuickTrayInternal();
            scheduleL0AutoTuck(app, ballSize);
        });
        footerRow.addView(btnDismissTray);
        l0QuickTray.addView(footerRow);

        l0QuickTray.setOnTouchListener((v, ev) -> {
            if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                hideL0QuickTrayInternal();
                scheduleL0AutoTuck(app, ballSize);
                return true;
            }
            return false;
        });

        l0QuickTrayParams = new WindowManager.LayoutParams(
                trayW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        l0QuickTrayParams.gravity = Gravity.TOP | Gravity.START;
        int ballY = l0Params != null ? l0Params.y : Math.round(dm.heightPixels * 0.42f);
        int estimatedH = dp(app, 224);
        int clampedY = Math.max(dp(app, 60), Math.min(dm.heightPixels - estimatedH - dp(app, 32), ballY - dp(app, 60)));
        l0QuickTrayParams.y = clampedY;
        l0QuickTrayParams.x = edgeRight
                ? Math.max(dp(app, 8), dm.widthPixels - ballSize - trayW - dp(app, 12))
                : Math.min(dm.widthPixels - trayW - dp(app, 8), ballSize + dp(app, 12));

        try {
            wm.addView(l0QuickTray, l0QuickTrayParams);
            showingL0QuickTray = true;
        } catch (Throwable ignored) {
            l0QuickTray = null;
            showingL0QuickTray = false;
        }
    }

    private static void hideL0QuickTrayInternal() {
        if (l0QuickTray != null && wm != null && showingL0QuickTray) {
            try { wm.removeView(l0QuickTray); } catch (Throwable ignored) {}
        }
        showingL0QuickTray = false;
        l0QuickTray = null;
        l0QuickTrayParams = null;
    }

    private static void untuckL0Ball(Context app, int ballSize) {
        if (l0AutoTuckRunnable != null) MAIN.removeCallbacks(l0AutoTuckRunnable);
        if (!showingL0 || l0Ball == null || l0Params == null || wm == null) return;
        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        boolean edgeRight = ConfigManager.prefs(app).getBoolean("hud_edge_right", true);
        l0Ball.setAlpha(0.92f);
        l0Params.x = edgeRight ? (dm.widthPixels - ballSize - dp(app, 3)) : dp(app, 3);
        try { wm.updateViewLayout(l0Ball, l0Params); } catch (Throwable ignored) {}
    }

    private static void scheduleL0AutoTuck(Context app, int ballSize) {
        if (l0AutoTuckRunnable != null) MAIN.removeCallbacks(l0AutoTuckRunnable);
        l0AutoTuckRunnable = () -> {
            if (!showingL0 || showingL0QuickTray || l0Ball == null || l0Params == null || wm == null) return;
            DisplayMetrics dm = app.getResources().getDisplayMetrics();
            boolean edgeRight = ConfigManager.prefs(app).getBoolean("hud_edge_right", true);
            int tuck = dp(app, 13);
            l0Ball.setAlpha(0.55f);
            l0Params.x = edgeRight ? (dm.widthPixels - ballSize + tuck) : -tuck;
            try { wm.updateViewLayout(l0Ball, l0Params); } catch (Throwable ignored) {}
        };
        MAIN.postDelayed(l0AutoTuckRunnable, 2600);
    }

    private static void hideL0Internal() {
        hideL0QuickTrayInternal();
        if (l0AutoTuckRunnable != null) {
            MAIN.removeCallbacks(l0AutoTuckRunnable);
            l0AutoTuckRunnable = null;
        }
        if (l0Ball != null && wm != null && showingL0) {
            try { wm.removeView(l0Ball); } catch (Throwable ignored) {}
        }
        showingL0 = false;
        l0Ball = null;
    }

    // ==================== L1: 底部灵动语音收音舱 ====================

    private static void ensureL1PodMounted(Context app) {
        if (isTrueStealthBlockingHud(app)) return;
        ensureWindowManager(app);
        if (showingL1 && l1Root != null) return;

        ThemeManager theme = ThemeManager.load(app);
        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int podWidth = Math.min(dp(app, 348), dm.widthPixels - dp(app, 20));
        int accentInt = resolveHudAccentColor(theme);
        String listenBgHex = resolveHudListenBtnBgHex(theme);

        l1Root = new LinearLayout(app);
        l1Root.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(app, 14);
        int padV = dp(app, 12);
        l1Root.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(Color.parseColor("#FF0E121B"));
        bg.setStroke(dp(app, 1), Color.parseColor("#334155"));
        bg.setCornerRadius(dp(app, 20));
        l1Root.setBackground(bg);
        l1Root.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        l1Root.setClipToOutline(true);
        l1Root.setClipChildren(true);
        l1Root.setClipToPadding(true);
        l1Root.setElevation(0f);

        // 顶部灵动头栏：[9柱动态声波] + 状态标题 + [⌨ 键盘] + [↗台面] + [━] + [✕]
        LinearLayout header = new LinearLayout(app);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBaselineAligned(false);
        header.setGravity(Gravity.CENTER_VERTICAL);

        waveView = new VoiceWaveView(app, accentInt);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(dp(app, 42), dp(app, 22));
        wlp.setMarginEnd(dp(app, 8));
        waveView.setLayoutParams(wlp);
        waveView.setOnClickListener(v -> {
            if (UniversalVoiceEngine.isListening()) {
                UniversalVoiceEngine.finishAndCommitNow(app);
            } else {
                switchKeyboardMode(app, false);
                beginVoiceCaptureInPod(app);
            }
        });
        header.addView(waveView);

        tvL1Title = new TextView(app);
        tvL1Title.setText(currentStatusBadge);
        tvL1Title.setTextColor(accentInt);
        tvL1Title.setTextSize(12.5f);
        tvL1Title.setTypeface(null, Typeface.BOLD);
        tvL1Title.setMaxLines(1);
        tvL1Title.setSingleLine(true);
        tvL1Title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginEnd(dp(app, 6));
        tvL1Title.setLayoutParams(titleLp);
        header.addView(tvL1Title);

        btnToggleKeyboard = new TextView(app);
        btnToggleKeyboard.setText("键盘");
        btnToggleKeyboard.setTextColor(Color.parseColor("#CBD5E1"));
        btnToggleKeyboard.setTextSize(11.5f);
        btnToggleKeyboard.setTypeface(null, Typeface.BOLD);
        btnToggleKeyboard.setMaxLines(1);
        btnToggleKeyboard.setSingleLine(true);
        btnToggleKeyboard.setPadding(dp(app, 8), dp(app, 5), dp(app, 8), dp(app, 5));
        GradientDrawable kbChip = new GradientDrawable();
        kbChip.setColor(Color.parseColor("#1E2536"));
        kbChip.setCornerRadius(dp(app, 10));
        btnToggleKeyboard.setBackground(kbChip);
        LinearLayout.LayoutParams kblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kblp.setMarginEnd(dp(app, 6));
        btnToggleKeyboard.setLayoutParams(kblp);
        btnToggleKeyboard.setOnClickListener(v -> {
            if (keyboardModeActive) {
                switchKeyboardMode(app, false);
                beginVoiceCaptureInPod(app);
            } else {
                UniversalVoiceEngine.stopListening(app);
                if (waveView != null) waveView.setActive(false);
                switchKeyboardMode(app, true);
            }
        });
        header.addView(btnToggleKeyboard);

        TextView btnToWorkbench = new TextView(app);
        btnToWorkbench.setText("主界面");
        btnToWorkbench.setTextColor(Color.parseColor("#7AD4BC"));
        btnToWorkbench.setTextSize(11.5f);
        btnToWorkbench.setTypeface(null, Typeface.BOLD);
        btnToWorkbench.setMaxLines(1);
        btnToWorkbench.setSingleLine(true);
        btnToWorkbench.setPadding(dp(app, 8), dp(app, 5), dp(app, 8), dp(app, 5));
        GradientDrawable wbChip = new GradientDrawable();
        wbChip.setColor(Color.parseColor("#162B25"));
        wbChip.setCornerRadius(dp(app, 10));
        btnToWorkbench.setBackground(wbChip);
        LinearLayout.LayoutParams wblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wblp.setMarginEnd(dp(app, 6));
        btnToWorkbench.setLayoutParams(wblp);
        btnToWorkbench.setOnClickListener(v -> {
            UniversalVoiceEngine.stopListening(app);
            switchKeyboardMode(app, false);
            Intent i = new Intent(app, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
            showCapsule(app);
        });
        header.addView(btnToWorkbench);

        // 防误触合并设计：大号独立 [收起 · 长按关] 胶囊（单击=安全缩回悬浮球，长按0.6s=彻底关闭悬浮球）
        TextView btnCollapseOrClose = new TextView(app);
        btnCollapseOrClose.setText("收起 · 长按关");
        btnCollapseOrClose.setTextColor(Color.parseColor("#F1F5F9"));
        btnCollapseOrClose.setTextSize(11.5f);
        btnCollapseOrClose.setTypeface(null, Typeface.BOLD);
        btnCollapseOrClose.setMaxLines(1);
        btnCollapseOrClose.setSingleLine(true);
        btnCollapseOrClose.setPadding(dp(app, 9), dp(app, 5), dp(app, 9), dp(app, 5));
        GradientDrawable colChip = new GradientDrawable();
        colChip.setColor(Color.parseColor("#232A38"));
        colChip.setStroke(1, Color.parseColor("#3E4A5E"));
        colChip.setCornerRadius(dp(app, 10));
        btnCollapseOrClose.setBackground(colChip);
        btnCollapseOrClose.setOnClickListener(v -> showCapsule(app));
        btnCollapseOrClose.setOnLongClickListener(v -> {
            FeedbackController.pulseWarn(app);
            android.widget.Toast.makeText(app, CLOSE_BALL_REOPEN_TOAST, android.widget.Toast.LENGTH_SHORT).show();
            dismissAll(app);
            return true;
        });
        header.addView(btnCollapseOrClose);
        l1Root.addView(header);

        // 顶栏视觉快捷胶囊条：[识当前屏 / 圈选即问] + [边看边问]
        LinearLayout headerVisualBar = new LinearLayout(app);
        headerVisualBar.setOrientation(LinearLayout.HORIZONTAL);
        headerVisualBar.setBaselineAligned(false);
        headerVisualBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hvbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hvbLp.topMargin = dp(app, 8);
        headerVisualBar.setLayoutParams(hvbLp);

        TextView btnHeaderCircleAsk = new TextView(app);
        btnHeaderCircleAsk.setText(LABEL_SCREEN_CIRCLE_ASK);
        btnHeaderCircleAsk.setTextColor(Color.parseColor("#7AD4BC"));
        btnHeaderCircleAsk.setTextSize(11.8f);
        btnHeaderCircleAsk.setTypeface(null, Typeface.BOLD);
        btnHeaderCircleAsk.setGravity(Gravity.CENTER);
        btnHeaderCircleAsk.setSingleLine(true);
        btnHeaderCircleAsk.setEllipsize(TextUtils.TruncateAt.END);
        btnHeaderCircleAsk.setPadding(dp(app, 10), dp(app, 6), dp(app, 10), dp(app, 6));
        GradientDrawable circleChipBg = new GradientDrawable();
        circleChipBg.setColor(Color.parseColor("#16312A"));
        circleChipBg.setStroke(1, Color.parseColor("#2F6F5B"));
        circleChipBg.setCornerRadius(dp(app, 10));
        btnHeaderCircleAsk.setBackground(circleChipBg);
        LinearLayout.LayoutParams hcLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.35f);
        hcLp.setMarginEnd(dp(app, 6));
        btnHeaderCircleAsk.setLayoutParams(hcLp);
        btnHeaderCircleAsk.setOnClickListener(v -> {
            switchKeyboardMode(app, false);
            triggerScreenCircleAsk(app);
        });
        headerVisualBar.addView(btnHeaderCircleAsk);

        TextView btnHeaderLiveVision = new TextView(app);
        btnHeaderLiveVision.setText(LABEL_LIVE_VISION_CAMERA);
        btnHeaderLiveVision.setTextColor(Color.parseColor("#E5F3EE"));
        btnHeaderLiveVision.setTextSize(11.8f);
        btnHeaderLiveVision.setTypeface(null, Typeface.BOLD);
        btnHeaderLiveVision.setGravity(Gravity.CENTER);
        btnHeaderLiveVision.setSingleLine(true);
        btnHeaderLiveVision.setEllipsize(TextUtils.TruncateAt.END);
        btnHeaderLiveVision.setPadding(dp(app, 10), dp(app, 6), dp(app, 10), dp(app, 6));
        GradientDrawable liveChipBg = new GradientDrawable();
        liveChipBg.setColor(Color.parseColor("#1C2D33"));
        liveChipBg.setStroke(1, Color.parseColor("#3BA387"));
        liveChipBg.setCornerRadius(dp(app, 10));
        btnHeaderLiveVision.setBackground(liveChipBg);
        btnHeaderLiveVision.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f));
        btnHeaderLiveVision.setOnClickListener(v -> {
            switchKeyboardMode(app, false);
            triggerLiveVisionCamera(app, LiveVisionCameraActivity.MODE_LOOK_AND_ASK);
        });
        headerVisualBar.addView(btnHeaderLiveVision);

        l1Root.addView(headerVisualBar);

        // 中部流式语音字幕 / 执行结果大字展示区
        tvL1Transcript = new TextView(app);
        tvL1Transcript.setText(currentDetailText);
        tvL1Transcript.setTextColor(Color.parseColor("#F1F5F9"));
        tvL1Transcript.setTextSize(14f);
        tvL1Transcript.setMaxLines(4);
        tvL1Transcript.setPadding(dp(app, 2), dp(app, 10), dp(app, 2), dp(app, 10));
        tvL1Transcript.setOnClickListener(v -> {
            if (!keyboardModeActive && !UniversalVoiceEngine.isListening()) {
                beginVoiceCaptureInPod(app);
            }
        });
        l1Root.addView(tvL1Transcript);

        // 电脑端高危操作一键安全审批卡槽位
        boxExoApproval = new LinearLayout(app);
        boxExoApproval.setOrientation(LinearLayout.VERTICAL);
        boxExoApproval.setPadding(dp(app, 8), dp(app, 6), dp(app, 8), dp(app, 6));
        GradientDrawable aprBg = new GradientDrawable();
        aprBg.setColor(Color.parseColor("#241417"));
        aprBg.setStroke(1, Color.parseColor("#EF4444"));
        aprBg.setCornerRadius(dp(app, 12));
        boxExoApproval.setBackground(aprBg);
        LinearLayout.LayoutParams aprLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aprLp.setMargins(0, 0, 0, dp(app, 6));
        boxExoApproval.setLayoutParams(aprLp);
        boxExoApproval.setVisibility(View.GONE);
        l1Root.addView(boxExoApproval);

        // 桌面端外骨骼 question.opened 决策卡槽位
        boxExoQuestion = new LinearLayout(app);
        boxExoQuestion.setOrientation(LinearLayout.VERTICAL);
        boxExoQuestion.setPadding(dp(app, 8), dp(app, 6), dp(app, 8), dp(app, 6));
        GradientDrawable qBg = new GradientDrawable();
        qBg.setColor(Color.parseColor("#181D2B"));
        qBg.setStroke(1, Color.parseColor("#F59E0B"));
        qBg.setCornerRadius(dp(app, 12));
        boxExoQuestion.setBackground(qBg);
        boxExoQuestion.setVisibility(View.GONE);
        l1Root.addView(boxExoQuestion);

        // 连续语音对话开关条
        btnContinuousToggle = new TextView(app);
        refreshContinuousChipStyle(app);
        btnContinuousToggle.setTextSize(11.5f);
        btnContinuousToggle.setTypeface(null, Typeface.BOLD);
        btnContinuousToggle.setPadding(dp(app, 10), dp(app, 5), dp(app, 10), dp(app, 5));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, dp(app, 7));
        btnContinuousToggle.setLayoutParams(clp);
        btnContinuousToggle.setOnClickListener(v -> {
            boolean next = !ConfigManager.isContinuousVoiceMode(app);
            ConfigManager.setContinuousVoiceMode(app, next);
            consecutiveSilentErrors = 0;
            manualVoiceStop = !next;
            if (!next) {
                CommandCoordinator.cancelPendingContinuousVoiceTurn();
            }
            refreshContinuousChipStyle(app);
            updateStatus(app, next ? "已开启连续语音对话" : "已关闭连续语音对话",
                    next ? "播报回复后将自动等待 350ms 进入下一轮聆听" : "已切回单轮按键说话模式");
        });
        l1Root.addView(btnContinuousToggle);

        // 可选保留的文字输入栏（默认在纯语音直听态隐藏，点 [⌨键盘] 丝滑展开）
        boxKeyboardRow = new LinearLayout(app);
        boxKeyboardRow.setOrientation(LinearLayout.HORIZONTAL);
        boxKeyboardRow.setBaselineAligned(false);
        boxKeyboardRow.setGravity(Gravity.CENTER_VERTICAL);
        boxKeyboardRow.setPadding(0, 0, 0, dp(app, 8));
        boxKeyboardRow.setVisibility(View.GONE);

        etL1Input = new EditText(app);
        etL1Input.setHint("输入文字指令（或用输入法语音）…");
        etL1Input.setTextColor(Color.parseColor("#F8FAFC"));
        etL1Input.setHintTextColor(Color.parseColor("#64748B"));
        etL1Input.setTextSize(13f);
        etL1Input.setSingleLine(true);
        etL1Input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        etL1Input.setPrivateImeOptions("voice_input");
        GradientDrawable inBg = new GradientDrawable();
        inBg.setColor(Color.parseColor("#171B26"));
        inBg.setStroke(1, Color.parseColor("#2E3446"));
        inBg.setCornerRadius(dp(app, 12));
        etL1Input.setBackground(inBg);
        etL1Input.setPadding(dp(app, 11), dp(app, 7), dp(app, 11), dp(app, 7));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        elp.setMarginEnd(dp(app, 6));
        etL1Input.setLayoutParams(elp);

        String savedDraft = OVERLAY_DRAFT_CONTROLLER.getDraft();
        if (!savedDraft.isEmpty()) {
            etL1Input.setText(savedDraft);
            etL1Input.setSelection(savedDraft.length());
        }

        etL1Input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String current = s != null ? s.toString() : "";
                OVERLAY_DRAFT_CONTROLLER.onDraftTextChanged(current);
                if (!current.isEmpty()) {
                    UniversalVoiceEngine.cancelPendingImeVoiceTakeover("overlay_manual_typing");
                }
            }
        });

        etL1Input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                submitFromKeyboardInput(app);
                return true;
            }
            return false;
        });

        Button btnSendText = makePillBtn(app, "发送", listenBgHex, "#FFFFFF");
        btnSendText.setMinWidth(dp(app, 58));
        btnSendText.setMinimumWidth(dp(app, 58));
        btnSendText.setMinHeight(dp(app, 36));
        btnSendText.setMinimumHeight(dp(app, 36));
        btnSendText.setPadding(dp(app, 12), dp(app, 7), dp(app, 12), dp(app, 7));
        btnSendText.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnSendText.setOnClickListener(v -> submitFromKeyboardInput(app));

        boxKeyboardRow.addView(etL1Input);
        boxKeyboardRow.addView(btnSendText);
        l1Root.addView(boxKeyboardRow);

        // 底部灵动快捷操作条：[🎙 直听/说完了] [↩ 撤回] [⏹ 急停] [🛡 净空]
        LinearLayout actionRow = new LinearLayout(app);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setBaselineAligned(false);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnL1Listen = makePillBtn(app, "说话", listenBgHex, "#FFFFFF");
        btnL1Undo = makePillBtn(app, "撤回", "#1E2434", "#FBBF24");
        Button btnStop = makePillBtn(app, "急停", "#2B1820", "#F87171");
        Button btnShield = makePillBtn(app, "隐身", "#162A22", "#4ADE80");

        Button[] rowBtns = {btnL1Listen, btnL1Undo, btnStop, btnShield};
        for (int i = 0; i < rowBtns.length; i++) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, i == 0 ? 1.25f : 1f);
            if (i < rowBtns.length - 1) blp.setMarginEnd(dp(app, 5));
            rowBtns[i].setLayoutParams(blp);
            actionRow.addView(rowBtns[i]);
        }

        btnL1Listen.setOnClickListener(v -> {
            if (UniversalVoiceEngine.isListening()) {
                UniversalVoiceEngine.finishAndCommitNow(app);
            } else {
                switchKeyboardMode(app, false);
                try {
                    Intent trig = new Intent(app, VoiceTriggerActivity.class);
                    trig.setAction("io.github.shellmind.ACTION_VOICE_TRIGGER");
                    trig.putExtra("request_mic_if_missing", true);
                    trig.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    app.startActivity(trig);
                } catch (Throwable t) {
                    beginVoiceCaptureInPod(app);
                }
            }
        });

        btnL1Undo.setOnClickListener(v -> {
            String res = StateSnapshotManager.undoLast(app);
            updateStatus(app, "已撤回", res);
        });

        btnStop.setOnClickListener(v -> {
            manualVoiceStop = true;
            consecutiveSilentErrors = 0;
            CommandCoordinator.cancelPendingContinuousVoiceTurn();
            UniversalVoiceEngine.stopListening(app);
            if (waveView != null) waveView.setActive(false);
            switchKeyboardMode(app, false);
            CommandCoordinator.requestEmergencyStop(app, "用户点击语音小窗 [急停]");
        });

        btnShield.setOnClickListener(v -> {
            UniversalVoiceEngine.stopListening(app);
            switchKeyboardMode(app, false);
            if (AutoStealthGuard.isLevel1ManualStealthActive(app)) {
                String msg = AutoStealthGuard.exitTrueStealth(app);
                if (!AutoStealthGuard.isTrueStealthActive(app)) {
                    updateStatus(app, "退出隐私隐身模式", msg);
                }
                android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_SHORT).show();
            } else {
                String msg = AutoStealthGuard.enterTrueStealth(app);
                dismissAll(app);
                android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_SHORT).show();
            }
        });

        l1Root.addView(actionRow);

        l1Params = new WindowManager.LayoutParams(
                podWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                buildL1WindowFlags(false),
                PixelFormat.TRANSLUCENT
        );
        l1Params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        l1Params.y = dp(app, 32);

        header.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            int startBottomY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downRawY = event.getRawY();
                    startBottomY = l1Params.y;
                    return true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    int delta = Math.round(downRawY - event.getRawY());
                    l1Params.y = Math.max(dp(app, 10), Math.min(dm.heightPixels - dp(app, 240), startBottomY + delta));
                    try { wm.updateViewLayout(l1Root, l1Params); } catch (Throwable ignored) {}
                    return true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    // 支持向下轻扫手势直接收起回悬浮球！
                    if (event.getRawY() - downRawY > dp(app, 52)) {
                        showCapsule(app);
                    }
                    return true;
                }
                return false;
            }
        });

        if (android.os.Build.VERSION.SDK_INT >= 30) {
            l1Root.setOnApplyWindowInsetsListener((v, insets) -> {
                int imeBottom = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                if (keyboardModeActive && showingL1 && l1Params != null && wm != null && imeBottom > dp(app, 80)) {
                    DisplayMetrics dm2 = app.getResources().getDisplayMetrics();
                    int[] loc = new int[2];
                    v.getLocationOnScreen(loc);
                    int podBottom = loc[1] + v.getHeight();
                    int imeTop = dm2.heightPixels - imeBottom;
                    if (podBottom > imeTop - dp(app, 6)) {
                        l1Params.y += (podBottom - imeTop) + dp(app, 10);
                        try { wm.updateViewLayout(l1Root, l1Params); } catch (Throwable ignored) {}
                    }
                }
                return insets;
            });
        }

        try {
            wm.addView(l1Root, l1Params);
            showingL1 = true;
            keyboardModeActive = false;
        } catch (Throwable ignored) {}
    }

    private static void switchKeyboardMode(Context app, boolean enableKeyboard) {
        keyboardModeActive = enableKeyboard;
        if (!showingL1 || l1Root == null || l1Params == null || wm == null) return;
        try {
            if (enableKeyboard) {
                if (savedRestingY < 0) savedRestingY = l1Params.y;
                if (boxKeyboardRow != null) boxKeyboardRow.setVisibility(View.VISIBLE);
                if (btnToggleKeyboard != null) btnToggleKeyboard.setText("语音");
                l1Params.flags = buildL1WindowFlags(true);
                l1Params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE;
                // 摘除 FLAG_LAYOUT_IN_SCREEN 后系统已锚定在软键盘工作区底部，仅留 12dp 呼吸间距即可紧贴键盘正上方
                l1Params.y = dp(app, 12);
                wm.updateViewLayout(l1Root, l1Params);
                Runnable showImeTry = () -> {
                    if (etL1Input != null && keyboardModeActive) {
                        String existingDraft = OVERLAY_DRAFT_CONTROLLER.getDraft();
                        if (!existingDraft.isEmpty() && etL1Input.getText().length() == 0) {
                            etL1Input.setText(existingDraft);
                            etL1Input.setSelection(existingDraft.length());
                        }
                        etL1Input.setFocusableInTouchMode(true);
                        etL1Input.requestFocus();
                        InputMethodManager imm = (InputMethodManager) app.getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(etL1Input, 0);
                    }
                };
                etL1Input.postDelayed(showImeTry, 120);
                etL1Input.postDelayed(showImeTry, 320);
            } else {
                UniversalVoiceEngine.cancelPendingImeVoiceTakeover("overlay_keyboard_hidden");
                if (etL1Input != null) {
                    OVERLAY_DRAFT_CONTROLLER.onDraftTextChanged(etL1Input.getText().toString());
                }
                InputMethodManager imm = (InputMethodManager) app.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && etL1Input != null) {
                    imm.hideSoftInputFromWindow(etL1Input.getWindowToken(), 0);
                }
                if (boxKeyboardRow != null) boxKeyboardRow.setVisibility(View.GONE);
                if (btnToggleKeyboard != null) btnToggleKeyboard.setText("键盘");
                l1Params.flags = buildL1WindowFlags(false);
                if (savedRestingY > 0) {
                    l1Params.y = savedRestingY;
                } else {
                    l1Params.y = dp(app, 24);
                }
                savedRestingY = -1;
                wm.updateViewLayout(l1Root, l1Params);
            }
        } catch (Throwable ignored) {}
    }

    private static void submitFromKeyboardInput(Context app) {
        if (etL1Input == null) return;
        OVERLAY_DRAFT_CONTROLLER.onDraftTextChanged(etL1Input.getText().toString());
        String cmdText = OVERLAY_DRAFT_CONTROLLER.consumeExplicitSend();
        etL1Input.setText("");
        switchKeyboardMode(app, false);
        if (cmdText.isEmpty()) return;
        CommandCoordinator.dispatchAsync(app, cmdText, false);
    }

    private static void hideL1Internal() {
        manualVoiceStop = true;
        consecutiveSilentErrors = 0;
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("overlay_hidden");
        if (etL1Input != null) {
            OVERLAY_DRAFT_CONTROLLER.onDraftTextChanged(etL1Input.getText().toString());
        }
        CommandCoordinator.cancelPendingContinuousVoiceTurn();
        if (waveView != null) {
            waveView.setActive(false);
        }
        if (l1Root != null && wm != null && showingL1) {
            try { wm.removeView(l1Root); } catch (Throwable ignored) {}
        }
        showingL1 = false;
        keyboardModeActive = false;
        l1Root = null;
        waveView = null;
        tvL1Title = null;
        tvL1Transcript = null;
        boxKeyboardRow = null;
        etL1Input = null;
        btnToggleKeyboard = null;
        btnContinuousToggle = null;
        boxExoApproval = null;
        boxExoQuestion = null;
        activeOverlayApprovalId = "";
        btnL1Listen = null;
        btnL1Undo = null;
    }

    private static void refreshContinuousChipStyle(Context app) {
        if (btnContinuousToggle == null || app == null) return;
        boolean on = ConfigManager.isContinuousVoiceMode(app);
        btnContinuousToggle.setText(on ? "连续对话：开" : "连续对话：关");
        btnContinuousToggle.setTextColor(Color.parseColor(on ? "#4ADE80" : "#94A3B8"));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(on ? "#132A20" : "#151926"));
        gd.setStroke(1, Color.parseColor(on ? "#22C55E" : "#2E3446"));
        gd.setCornerRadius(dp(app, 10));
        btnContinuousToggle.setBackground(gd);
    }

    public static void clearExoApproval(Context ctx, String approvalId) {
        final String cleanId = approvalId != null ? approvalId.trim() : "";
        MAIN.post(() -> {
            if (!cleanId.isEmpty() && !activeOverlayApprovalId.isEmpty()
                    && !cleanId.equals(activeOverlayApprovalId)) {
                return;
            }
            activeOverlayApprovalId = "";
            if (boxExoApproval != null) {
                boxExoApproval.removeAllViews();
                boxExoApproval.setVisibility(View.GONE);
            }
        });
    }

    public static void renderExoApproval(Context ctx, JSONObject approvalObj) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (approvalObj == null) {
                activeOverlayApprovalId = "";
                if (boxExoApproval != null) {
                    boxExoApproval.removeAllViews();
                    boxExoApproval.setVisibility(View.GONE);
                }
                return;
            }
            final String aid = approvalObj.optString("approvalId", approvalObj.optString("id", "")).trim();
            if (aid.isEmpty()) return;
            // 锁屏下严禁弹出带「允许执行」按钮的高危审批悬浮窗
            if (!isApprovalOverlayAllowedWhenKeyguardLocked(isKeyguardLocked(app))) {
                SelfDiagnostics.log("OVERLAY_HUD", "Skipped rendering high-risk approval overlay while device is locked: " + aid);
                return;
            }
            if (!showingL1 && PrivilegeSeedManager.canDrawOverlays(app)) {
                HudForegroundService.ensureStarted(app, false);
                hideL0Internal();
                ensureL1PodMounted(app);
                refreshViews(app);
            }
            if (boxExoApproval == null) return;
            boxExoApproval.removeAllViews();
            activeOverlayApprovalId = aid;

            String summary = approvalObj.optString("approvalSummary",
                    approvalObj.optString("summary",
                            approvalObj.optString("command",
                                    approvalObj.optString("humanReason", "电脑端请求执行敏感操作")))).trim();
            String reason = approvalObj.optString("humanReason",
                    approvalObj.optString("reason", "")).trim();
            String risk = approvalObj.optString("riskLevel", approvalObj.optString("risk", "")).trim();
            final String origPrompt = approvalObj.optString("originalPrompt", "").trim();
            String riskLabel = formatHumanRiskTag(risk);

            boxExoApproval.setVisibility(View.VISIBLE);

            TextView tvTitle = new TextView(app);
            tvTitle.setText("电脑端请求安全审批" + (riskLabel.isEmpty() ? "" : "（" + riskLabel + "）"));
            tvTitle.setTextColor(Color.parseColor("#FCA5A5"));
            tvTitle.setTextSize(12f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            boxExoApproval.addView(tvTitle);

            TextView tvDetail = new TextView(app);
            String detailText = summary;
            if (!reason.isEmpty() && !reason.equals(summary)) {
                detailText = summary + "\n" + reason;
            }
            tvDetail.setText(detailText);
            tvDetail.setTextColor(Color.parseColor("#F1F5F9"));
            tvDetail.setTextSize(11.5f);
            tvDetail.setMaxLines(3);
            tvDetail.setPadding(0, dp(app, 3), 0, dp(app, 4));
            boxExoApproval.addView(tvDetail);

            TextView tvErrHint = new TextView(app);
            tvErrHint.setTextColor(Color.parseColor("#FBBF24"));
            tvErrHint.setTextSize(11f);
            tvErrHint.setPadding(0, 0, 0, dp(app, 5));
            tvErrHint.setVisibility(View.GONE);
            boxExoApproval.addView(tvErrHint);

            LinearLayout btnRow = new LinearLayout(app);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setBaselineAligned(false);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            Button btnApprove = makePillBtn(app, "允许本次执行", "#166534", "#FFFFFF");
            LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lpA.setMarginEnd(dp(app, 6));
            btnApprove.setLayoutParams(lpA);

            Button btnReject = makePillBtn(app, "拒绝并拦截", "#7F1D1D", "#FFFFFF");
            btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

            btnApprove.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnApprove.setText("批准中…");
                tvErrHint.setVisibility(View.GONE);
                ExoRemoteClient.approveRemoteActionAsync(app, aid, true, (resp, expired) -> {
                    OverlayApprovalOutcome outcome = evaluateOverlayApprovalResult(resp, expired);
                    if (outcome == OverlayApprovalOutcome.SUCCEEDED || outcome == OverlayApprovalOutcome.EXPIRED) {
                        try { ExoNotificationSync.cancelApprovalNotification(app, aid); } catch (Throwable ignored) {}
                        try { CommandCoordinator.dismissApprovalAlert(app, aid, true); } catch (Throwable ignored) {}
                        MAIN.post(() -> {
                            if (activeOverlayApprovalId.equals(aid)) {
                                activeOverlayApprovalId = "";
                                if (boxExoApproval != null) {
                                    boxExoApproval.removeAllViews();
                                    boxExoApproval.setVisibility(View.GONE);
                                }
                            }
                        });
                        if (outcome == OverlayApprovalOutcome.EXPIRED && !origPrompt.isEmpty()) {
                            CommandCoordinator.dispatchRecoveryToExoAsync(
                                    app, origPrompt, "审批超时自动续跑", false, false, true, false);
                        }
                    } else {
                        String errText = extractOverlayApprovalError(resp);
                        MAIN.post(() -> {
                            if (activeOverlayApprovalId.equals(aid)) {
                                btnApprove.setEnabled(true);
                                btnReject.setEnabled(true);
                                btnApprove.setText("重试允许");
                                btnReject.setText("拒绝并拦截");
                                tvErrHint.setText("发送失败：" + errText + "，卡片已保留请重试");
                                tvErrHint.setVisibility(View.VISIBLE);
                            }
                        });
                    }
                });
            });

            btnReject.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnReject.setText("拦截中…");
                tvErrHint.setVisibility(View.GONE);
                ExoRemoteClient.approveRemoteActionAsync(app, aid, false, (resp, expired) -> {
                    OverlayApprovalOutcome outcome = evaluateOverlayApprovalResult(resp, expired);
                    if (outcome == OverlayApprovalOutcome.SUCCEEDED || outcome == OverlayApprovalOutcome.EXPIRED) {
                        try { ExoNotificationSync.cancelApprovalNotification(app, aid); } catch (Throwable ignored) {}
                        try { CommandCoordinator.dismissApprovalAlert(app, aid, false); } catch (Throwable ignored) {}
                        MAIN.post(() -> {
                            if (activeOverlayApprovalId.equals(aid)) {
                                activeOverlayApprovalId = "";
                                if (boxExoApproval != null) {
                                    boxExoApproval.removeAllViews();
                                    boxExoApproval.setVisibility(View.GONE);
                                }
                            }
                        });
                    } else {
                        String errText = extractOverlayApprovalError(resp);
                        MAIN.post(() -> {
                            if (activeOverlayApprovalId.equals(aid)) {
                                btnApprove.setEnabled(true);
                                btnReject.setEnabled(true);
                                btnApprove.setText("允许本次执行");
                                btnReject.setText("重试拒绝");
                                tvErrHint.setText("发送失败：" + errText + "，卡片已保留请重试");
                                tvErrHint.setVisibility(View.VISIBLE);
                            }
                        });
                    }
                });
            });

            btnRow.addView(btnApprove);
            btnRow.addView(btnReject);
            boxExoApproval.addView(btnRow);
        });
    }

    public static void renderExoQuestion(Context ctx, JSONObject questionObj) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (questionObj != null && !isApprovalOverlayAllowedWhenKeyguardLocked(isKeyguardLocked(app))) {
                SelfDiagnostics.log("OVERLAY_HUD", "Skipped rendering question overlay while device is locked");
                return;
            }
            if (!showingL1 && questionObj != null && PrivilegeSeedManager.canDrawOverlays(app)) {
                HudForegroundService.ensureStarted(app, false);
                hideL0Internal();
                ensureL1PodMounted(app);
                refreshViews(app);
            }
            if (boxExoQuestion == null) return;
            boxExoQuestion.removeAllViews();
            if (questionObj == null) {
                boxExoQuestion.setVisibility(View.GONE);
                return;
            }
            String qid = questionObj.optString("questionId", questionObj.optString("id", ""));
            String prompt = questionObj.optString("question", questionObj.optString("title", "电脑端需要你确认"));
            JSONArray opts = questionObj.optJSONArray("options");
            if (qid.isEmpty() || opts == null || opts.length() == 0) {
                boxExoQuestion.setVisibility(View.GONE);
                return;
            }

            ThemeManager theme = ThemeManager.load(app);
            boxExoQuestion.setVisibility(View.VISIBLE);

            TextView tvQ = new TextView(app);
            tvQ.setText("电脑端待你确认：" + prompt);
            tvQ.setTextColor(Color.parseColor("#FBBF24"));
            tvQ.setTextSize(12f);
            tvQ.setTypeface(null, Typeface.BOLD);
            tvQ.setPadding(0, 0, 0, dp(app, 5));
            boxExoQuestion.addView(tvQ);

            for (int i = 0; i < opts.length(); i++) {
                final int oneBased = i + 1;
                Object rawOpt = opts.opt(i);
                String optLabel = (rawOpt instanceof JSONObject)
                        ? ((JSONObject) rawOpt).optString("label", ((JSONObject) rawOpt).optString("title", "选项 " + oneBased))
                        : String.valueOf(rawOpt);

                Button b = makePillBtn(app, oneBased + ". " + optLabel, "#1E293B", theme.accent);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, dp(app, 4), 0, 0);
                b.setLayoutParams(lp);
                b.setOnClickListener(v -> {
                    b.setEnabled(false);
                    b.setText("正在提交选择…");
                    new Thread(() -> {
                        String res = ExoRemoteClient.decideQuestion(app, qid, oneBased);
                        boolean failed = isQuestionDecideFailure(res);
                        if (failed) {
                            updateStatus(app, "提交失败", res);
                            MAIN.post(() -> {
                                b.setEnabled(true);
                                b.setText("重试 " + oneBased + ". " + optLabel);
                            });
                        } else {
                            try { ExoNotificationSync.cancelApprovalNotification(app, qid); } catch (Throwable ignored) {}
                            try { CommandCoordinator.dismissApprovalAlert(app, qid, true); } catch (Throwable ignored) {}
                            updateStatus(app, "已确认 #" + oneBased, res);
                            MAIN.post(() -> {
                                if (boxExoQuestion != null) {
                                    boxExoQuestion.removeAllViews();
                                    boxExoQuestion.setVisibility(View.GONE);
                                }
                            });
                        }
                    }).start();
                });
                boxExoQuestion.addView(b);
            }
        });
    }

    static String formatHumanRiskTag(String rawRisk) {
        if (rawRisk == null) return "";
        String r = rawRisk.trim().toUpperCase(java.util.Locale.ROOT);
        if (r.isEmpty()) return "";
        if ("CRITICAL".equals(r) || "HIGH".equals(r) || "DANGER".equals(r) || "SEVERE".equals(r)) {
            return "高风险";
        }
        if ("MEDIUM".equals(r) || "MODERATE".equals(r) || "WARN".equals(r) || "WARNING".equals(r) || "LOW".equals(r)) {
            return "需确认";
        }
        return r.matches("[A-Z0-9_\\-]+") ? "需确认" : rawRisk.trim();
    }

    public static void showTargetHalo(Context ctx, Rect targetRect, String line1, String line2) {
        if (ctx == null || targetRect == null || targetRect.width() <= 0 || targetRect.height() <= 0) return;
        if (!ConfigManager.isTargetHaloEnabled(ctx)) return;
        final Context app = ctx.getApplicationContext();
        if (isTrueStealthBlockingHud(app)) {
            dismissAll(app);
            return;
        }
        runOnMainSafe(() -> {
            if (isTrueStealthBlockingHud(app)) {
                dismissAllOnMainInternal(app);
                return;
            }
            if (!PrivilegeSeedManager.canDrawOverlays(app)) return;
            ensureWindowManager(app);
            removeHaloInternal();

            ThemeManager theme = ThemeManager.load(app);
            int accent = ThemeManager.parseColorSafe(theme.accent, Color.parseColor("#F59E0B"));
            haloView = new TargetHaloView(app, new Rect(targetRect), accent,
                    line1 != null ? line1 : "执行动作", line2 != null ? line2 : "");

            WindowManager.LayoutParams hp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            try {
                wm.addView(haloView, hp);
                haloView.startRipple();
                hideHaloRunnable = OverlayHudManager::removeHaloInternal;
                MAIN.postDelayed(hideHaloRunnable, 820);
            } catch (Throwable ignored) {
                haloView = null;
            }
        });
    }

    private static void removeHaloInternal() {
        if (hideHaloRunnable != null) {
            MAIN.removeCallbacks(hideHaloRunnable);
            hideHaloRunnable = null;
        }
        if (haloView != null && wm != null) {
            try { wm.removeView(haloView); } catch (Throwable ignored) {}
            haloView = null;
        }
    }

    private static void ensureWindowManager(Context app) {
        if (wm == null) {
            wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        }
    }

    private static void refreshViews(Context app) {
        boolean undoable = StateSnapshotManager.canUndo();
        if (showingL0 && l0Ball != null) {
            l0Ball.setUndoAvailable(undoable);
        }
        if (showingL1 && tvL1Title != null && tvL1Transcript != null) {
            String titleBadge = currentStatusBadge;
            if ("AI 助手待命".equals(titleBadge) && app != null) {
                try {
                    HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(app);
                    if (meta != null && meta.title != null && !meta.title.isEmpty()) {
                        titleBadge = "" + meta.title;
                    }
                } catch (Throwable ignored) {}
            }
            tvL1Title.setText(titleBadge);
            if (!UniversalVoiceEngine.isListening()) {
                tvL1Transcript.setText(currentDetailText);
                tvL1Transcript.setTextColor(Color.parseColor("#F1F5F9"));
            }
            if (btnL1Undo != null) {
                btnL1Undo.setAlpha(undoable ? 1.0f : 0.45f);
            }
            refreshContinuousChipStyle(app);
        }
    }

    private static Button makePillBtn(Context ctx, String text, String bgHex, String fgHex) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        b.setTextSize(11.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int minH = dp(ctx, 34);
        b.setMinHeight(minH);
        b.setMinimumHeight(minH);
        b.setIncludeFontPadding(false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(ctx, 6), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, Color.parseColor("#1E2434")));
        gd.setCornerRadius(dp(ctx, 10));
        b.setBackground(gd);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        b.setClipToOutline(true);
        return b;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * 顶栏与百宝箱共用的「AI 悬浮语音球」矢量图标：圆环 + 居中三柱声波 + 右上四芒微星。
     */
    private static final class FloatingOrbIconDrawable extends Drawable {
        private final int sizePx;
        private final boolean active;
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        FloatingOrbIconDrawable(int sizePx, float strokePx, int color, boolean active) {
            this.sizePx = sizePx;
            this.active = active;

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeCap(Paint.Cap.ROUND);
            ringPaint.setStrokeJoin(Paint.Join.ROUND);
            ringPaint.setStrokeWidth(strokePx);
            ringPaint.setColor(color);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(color);

            haloPaint.setStyle(Paint.Style.FILL);
            haloPaint.setColor(Color.argb(active ? 34 : 14, Color.red(color), Color.green(color), Color.blue(color)));
        }

        @Override
        public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override
        public int getIntrinsicHeight() {
            return sizePx;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width() > 0 ? b.width() : sizePx;
            float h = b.height() > 0 ? b.height() : sizePx;
            float s = Math.min(w, h) / 24f;
            float ox = b.left + (w - 24f * s) * 0.5f;
            float oy = b.top + (h - 24f * s) * 0.5f;

            canvas.save();
            canvas.translate(ox, oy);

            // 1. 悬浮球外环与柔光底（在右上角四芒星附近留出优雅缺口）
            float cx = 11.4f * s;
            float cy = 12.6f * s;
            float rad = 7.9f * s;
            if (active) {
                canvas.drawCircle(cx, cy, rad, haloPaint);
            }
            RectF arcRect = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
            canvas.drawArc(arcRect, -22f, 304f, false, ringPaint);

            // 2. 中心三柱声波（直观表达语音随叫 AI 球）
            float barW = Math.max(1.6f, 1.75f * s);
            float r = barW * 0.5f;
            float gap = 3.25f * s;
            float hMid = 7.6f * s;
            float hSide = 4.2f * s;
            canvas.drawRoundRect(cx - barW / 2f, cy - hMid / 2f, cx + barW / 2f, cy + hMid / 2f, r, r, fillPaint);
            canvas.drawRoundRect(cx - gap - barW / 2f, cy - hSide / 2f, cx - gap + barW / 2f, cy + hSide / 2f, r, r, fillPaint);
            canvas.drawRoundRect(cx + gap - barW / 2f, cy - hSide / 2f, cx + gap + barW / 2f, cy + hSide / 2f, r, r, fillPaint);

            // 3. 右上角精致四芒 AI 微星
            float sx = 18.6f * s;
            float sy = 5.4f * s;
            float sr = 3.1f * s;
            float ir = 0.72f * s;
            Path star = new Path();
            star.moveTo(sx, sy - sr);
            star.quadTo(sx + ir * 0.5f, sy - ir * 0.5f, sx + sr, sy);
            star.quadTo(sx + ir * 0.5f, sy + ir * 0.5f, sx, sy + sr);
            star.quadTo(sx - ir * 0.5f, sy + ir * 0.5f, sx - sr, sy);
            star.quadTo(sx - ir * 0.5f, sy - ir * 0.5f, sx, sy - sr);
            star.close();
            canvas.drawPath(star, fillPaint);

            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            ringPaint.setAlpha(alpha);
            fillPaint.setAlpha(alpha);
            haloPaint.setAlpha(Math.min(alpha, active ? 34 : 14));
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            ringPaint.setColorFilter(colorFilter);
            fillPaint.setColorFilter(colorFilter);
            haloPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * 38dp × 38dp 极简暗黑玻璃灵动悬浮球（零多余文字，单击直听，双击撤回，长按识屏）
     */
    private static class FloatingBallView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint undoDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean undoAvailable = false;

        FloatingBallView(Context ctx, int accentColor) {
            super(ctx);
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(Color.parseColor("#E610151C"));

            glowPaint.setStyle(Paint.Style.FILL);
            glowPaint.setColor(Color.argb(38, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(Math.max(2f, dp(ctx, 2) * 0.85f));
            ringPaint.setColor(accentColor);

            corePaint.setStyle(Paint.Style.FILL);
            corePaint.setColor(accentColor);

            starPaint.setStyle(Paint.Style.FILL);
            starPaint.setColor(Color.argb(235, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));

            undoDotPaint.setStyle(Paint.Style.FILL);
            undoDotPaint.setColor(Color.parseColor("#4ADE80"));
        }

        void setUndoAvailable(boolean available) {
            this.undoAvailable = available;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float rad = Math.min(cx, cy) - dp(getContext(), 2);

            canvas.drawCircle(cx, cy, rad, bgPaint);
            canvas.drawCircle(cx, cy, rad * 0.78f, glowPaint);
            canvas.drawCircle(cx, cy, rad, ringPaint);

            // 中心精致三柱声波微标（与顶栏 AI 悬浮球图标同源）
            float barW = dp(getContext(), 2);
            float gap = dp(getContext(), 4);
            float hMid = dp(getContext(), 11);
            float hSide = dp(getContext(), 6);
            canvas.drawRoundRect(cx - barW / 2f, cy - hMid / 2f, cx + barW / 2f, cy + hMid / 2f, barW, barW, corePaint);
            canvas.drawRoundRect(cx - gap - barW, cy - hSide / 2f, cx - gap, cy + hSide / 2f, barW, barW, corePaint);
            canvas.drawRoundRect(cx + gap, cy - hSide / 2f, cx + gap + barW, cy + hSide / 2f, barW, barW, corePaint);

            // 右上角精致四芒 AI 微星；若有可双击撤回快照，切为翠绿提醒点
            float sx = cx + rad * 0.62f;
            float sy = cy - rad * 0.62f;
            if (undoAvailable) {
                canvas.drawCircle(sx, sy, dp(getContext(), 3), undoDotPaint);
            } else {
                float sr = dp(getContext(), 3);
                Path star = new Path();
                star.moveTo(sx, sy - sr);
                star.lineTo(sx + sr * 0.35f, sy - sr * 0.35f);
                star.lineTo(sx + sr, sy);
                star.lineTo(sx + sr * 0.35f, sy + sr * 0.35f);
                star.lineTo(sx, sy + sr);
                star.lineTo(sx - sr * 0.35f, sy + sr * 0.35f);
                star.lineTo(sx - sr, sy);
                star.lineTo(sx - sr * 0.35f, sy - sr * 0.35f);
                star.close();
                canvas.drawPath(star, starPaint);
            }
        }
    }

    /**
     * 灵动风格实时动态 9 柱声波律动指示器
     */
    private static class VoiceWaveView extends View {
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] bars = new float[]{0.25f, 0.45f, 0.7f, 0.5f, 0.9f, 0.55f, 0.75f, 0.4f, 0.25f};
        private boolean active = false;
        private float phase = 0f;
        private float targetAmp = 0.25f;

        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!active) return;
                phase += 0.42f;
                for (int i = 0; i < bars.length; i++) {
                    float wave = (float) Math.abs(Math.sin(phase + i * 0.65f));
                    bars[i] = Math.max(0.18f, Math.min(1.0f, 0.20f + targetAmp * 0.80f * wave));
                }
                targetAmp = Math.max(0.22f, targetAmp * 0.88f);
                invalidate();
                postDelayed(this, 45);
            }
        };

        VoiceWaveView(Context ctx, int accentColor) {
            super(ctx);
            barPaint.setStyle(Paint.Style.FILL);
            barPaint.setColor(accentColor);
        }

        void setActive(boolean isActive) {
            this.active = isActive;
            barPaint.setColor(isActive ? Color.parseColor("#38BDF8") : Color.parseColor("#F59E0B"));
            removeCallbacks(tick);
            if (isActive) {
                post(tick);
            } else {
                for (int i = 0; i < bars.length; i++) bars[i] = (i % 2 == 0) ? 0.28f : 0.52f;
                invalidate();
            }
        }

        void pushAmplitude(int level0To100) {
            this.targetAmp = Math.max(0.22f, Math.min(1.0f, level0To100 / 85f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            int n = bars.length;
            float step = w / (n * 1.65f);
            float barW = Math.max(2f, step * 0.85f);
            float totalW = n * barW + (n - 1) * (step - barW * 0.2f);
            float startX = (w - totalW) / 2f;
            for (int i = 0; i < n; i++) {
                float bh = Math.max(dp(getContext(), 4), h * bars[i]);
                float left = startX + i * (totalW / n);
                float top = (h - bh) / 2f;
                canvas.drawRoundRect(left, top, left + barW, top + bh, barW / 2f, barW / 2f, barPaint);
            }
        }
    }

    private static class TargetHaloView extends View {
        private final RectF target;
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text1Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text2Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String line1;
        private final String line2;
        private float progress = 0f;

        TargetHaloView(Context ctx, Rect rect, int accentColor, String l1, String l2) {
            super(ctx);
            float pad = dp(ctx, 4);
            this.target = new RectF(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad);
            this.line1 = l1;
            this.line2 = l2;

            haloPaint.setStyle(Paint.Style.STROKE);
            haloPaint.setStrokeWidth(dp(ctx, 2));
            haloPaint.setColor(accentColor);

            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(dp(ctx, 3));
            ripplePaint.setColor(accentColor);

            badgeBgPaint.setStyle(Paint.Style.FILL);
            badgeBgPaint.setColor(Color.parseColor("#EB0F131D"));

            text1Paint.setColor(Color.WHITE);
            text1Paint.setTextSize(dp(ctx, 12));
            text1Paint.setTypeface(Typeface.DEFAULT_BOLD);

            text2Paint.setColor(Color.parseColor("#94A3B8"));
            text2Paint.setTextSize(dp(ctx, 10));
        }

        void startRipple() {
            ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
            va.setDuration(750);
            va.addUpdateListener(anim -> {
                progress = (float) anim.getAnimatedValue();
                invalidate();
            });
            va.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float r = dp(getContext(), 10);
            haloPaint.setAlpha(Math.round(255 * (1f - progress * 0.45f)));
            canvas.drawRoundRect(target, r, r, haloPaint);

            float cx = target.centerX();
            float cy = target.centerY();
            float maxRad = Math.max(target.width(), target.height()) * 0.65f + dp(getContext(), 28) * progress;
            ripplePaint.setAlpha(Math.round(220 * (1f - progress)));
            canvas.drawCircle(cx, cy, maxRad * Math.max(0.25f, progress), ripplePaint);

            float w1 = text1Paint.measureText(line1);
            float w2 = line2.isEmpty() ? 0 : text2Paint.measureText(line2);
            float boxW = Math.max(w1, w2) + dp(getContext(), 20);
            float boxH = line2.isEmpty() ? dp(getContext(), 28) : dp(getContext(), 42);
            float bx = Math.max(dp(getContext(), 10), Math.min(getWidth() - boxW - dp(getContext(), 10), cx - boxW / 2f));
            float by = target.top > boxH + dp(getContext(), 16)
                    ? (target.top - boxH - dp(getContext(), 8))
                    : (target.bottom + dp(getContext(), 8));

            RectF badge = new RectF(bx, by, bx + boxW, by + boxH);
            canvas.drawRoundRect(badge, dp(getContext(), 8), dp(getContext(), 8), badgeBgPaint);
            canvas.drawRoundRect(badge, dp(getContext(), 8), dp(getContext(), 8), haloPaint);

            canvas.drawText(line1, bx + dp(getContext(), 10), by + dp(getContext(), 17), text1Paint);
            if (!line2.isEmpty()) {
                canvas.drawText(line2, bx + dp(getContext(), 10), by + dp(getContext(), 33), text2Paint);
            }
        }
    }
}
