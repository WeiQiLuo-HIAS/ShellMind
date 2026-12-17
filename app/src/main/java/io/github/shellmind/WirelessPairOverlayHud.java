package io.github.shellmind;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 不抢焦点悬浮同屏配对小卡 (WirelessPairOverlayHud)：
 * 1. 全程使用 WindowManager TYPE_APPLICATION_OVERLAY，严格保持
 *    FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_NOT_TOUCH_MODAL，
 *    绝对不抢系统窗口焦点、绝对不弹出系统软键盘，确保系统 6 位配对码弹窗绝不会被关闭；
 * 2. 四态清晰切换：带路态 (GUIDE) -> 输码态 (INPUT，含 6 格预览槽与 2 行原生迷你按键，
 *    也支持未自动扫到端口时切换 5 位端口输入) -> 配对中态 (PAIRING) -> 成功态 (SUCCESS)；
 * 3. 完整匹配当前 ThemeManager 亮/暗双态色板，圆角 + 细描边，零彩色 emoji。
 */
public final class WirelessPairOverlayHud {

    public enum State {
        GUIDE,
        INPUT,
        PAIRING,
        SUCCESS
    }

    static final int WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WindowManager wm;
    private static LinearLayout rootCard;
    private static WindowManager.LayoutParams windowParams;

    private static Context appContext;
    private static ThemeManager currentTheme;
    private static volatile boolean showing = false;
    private static volatile State currentState = State.GUIDE;

    private static volatile int discoveredPort = 0;
    private static volatile int manualPort = 0;
    private static boolean portInputMode = false;
    private static final StringBuilder codeDigits = new StringBuilder(6);
    private static final StringBuilder portDigits = new StringBuilder(5);
    private static String errorHint = "";
    private static String pairingStageText = "正在完成本机配对并唤醒后台副屏…";
    private static String successTitleText = "后台副屏已就绪";
    private static String successDetailText = "";

    // View references
    private static View guideSection;
    private static View inputSection;
    private static View pairingSection;
    private static View successSection;

    private static View dotInputStatus;
    private static TextView tvInputHeader;
    private static Button btnTogglePortMode;
    private static TextView tvSlotModeTip;
    private static LinearLayout boxCodeSlots;
    private static final TextView[] codeSlotViews = new TextView[6];
    private static LinearLayout boxPortSlots;
    private static final TextView[] portSlotViews = new TextView[5];
    private static Button btnConfirmPort;
    private static TextView tvInputError;
    private static TextView tvPairingStatus;
    private static TextView tvSuccessTitle;
    private static TextView tvSuccessDetail;

    private WirelessPairOverlayHud() {}

    public static boolean isShowing() {
        return showing;
    }

    public static State getCurrentState() {
        return currentState;
    }

    /**
     * 在屏幕最顶部贴出不抢焦点配对悬浮小卡。
     */
    public static void show(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        MAIN.post(() -> {
            if (!WirelessAdbPairer.canDrawOverlays(app)) {
                SelfDiagnostics.log("ADB_PAIR_HUD", "Skip show: overlay permission missing");
                return;
            }
            appContext = app;
            currentTheme = ThemeManager.load(app);
            resetRuntimeState();

            WirelessAdbPairer.DiscoveredEndpoint existing = WirelessAdbPairer.getDiscoveredEndpoint();
            if (existing != null && existing.port > 0) {
                discoveredPort = existing.port;
                currentState = State.INPUT;
                portInputMode = false;
            } else {
                currentState = State.GUIDE;
            }

            mountOrUpdateCard(app);
            renderCurrentState();
        });
    }

    /**
     * 关闭顶部配对悬浮小卡并清理视图。
     */
    public static void dismiss(Context ctx) {
        MAIN.post(() -> {
            removeCardInternal();
            resetRuntimeState();
        });
    }

    /**
     * 供 WirelessAdbPairer NSD 解析到 _adb-tls-pairing._tcp. 端口时实时推进状态。
     */
    public static void onEndpointDiscovered(WirelessAdbPairer.DiscoveredEndpoint ep) {
        if (ep == null || ep.port <= 0) return;
        final int port = ep.port;
        MAIN.post(() -> {
            discoveredPort = port;
            if (!showing || rootCard == null) {
                return;
            }
            if (currentState == State.GUIDE) {
                currentState = State.INPUT;
                portInputMode = false;
                errorHint = "";
                renderCurrentState();
            } else if (currentState == State.INPUT) {
                if (portInputMode && portDigits.length() == 0) {
                    portInputMode = false;
                }
                errorHint = "";
                renderCurrentState();
            }
        });
    }

    /**
     * 当用户通过通知栏 RemoteInput 完成了配对时，同步更新顶部小卡到成功态。
     */
    public static void onExternalPairingSuccess(Context ctx, boolean hubAlive, String summary) {
        MAIN.post(() -> {
            if (!showing || rootCard == null) return;
            currentState = State.SUCCESS;
            successTitleText = hubAlive ? "后台副屏已就绪" : "本机配对已完成";
            successDetailText = summary != null ? summary.trim() : "";
            renderCurrentState();
        });
    }

    // ---- 纯 Java 文案与数字槽辅助（供单元测试验证，零彩色 emoji） ----

    static String formatGuideHint() {
        return "① 往下滑打开「无线调试」并点进去 → 点「使用配对码配对设备」";
    }

    static String formatInputHeader(int activePort, boolean isPortInputMode) {
        if (isPortInputMode) {
            return "② 别关下面弹窗，先点弹窗上显示的 5 位端口号";
        }
        if (activePort > 0) {
            return "② 已锁定配对窗口（端口 " + activePort + "），别关下面弹窗，直接点 6 位数字";
        }
        return "② 暂未自动扫到端口，请先点「填端口」或等待系统广播";
    }

    static int resolveEffectivePort(int manual, int discovered) {
        if (manual > 0 && manual <= 65535) return manual;
        if (discovered > 0 && discovered <= 65535) return discovered;
        return 0;
    }

    private static void resetRuntimeState() {
        currentState = State.GUIDE;
        discoveredPort = 0;
        manualPort = 0;
        portInputMode = false;
        codeDigits.setLength(0);
        portDigits.setLength(0);
        errorHint = "";
        pairingStageText = "正在完成本机配对并唤醒后台副屏…";
        successTitleText = "后台副屏已就绪";
        successDetailText = "";
    }

    private static void mountOrUpdateCard(Context app) {
        removeCardInternal();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;

        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int marginH = dp(app, 12);
        int maxW = dp(app, 404);
        int cardW = Math.min(Math.max(dp(app, 280), dm.widthPixels - marginH * 2), maxW);

        rootCard = buildCardView(app);

        windowParams = new WindowManager.LayoutParams(
                cardW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WINDOW_FLAGS,
                PixelFormat.TRANSLUCENT
        );
        windowParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        windowParams.x = 0;
        windowParams.y = resolveStatusBarHeightPx(app) + dp(app, 6);

        try {
            wm.addView(rootCard, windowParams);
            showing = true;
            SelfDiagnostics.log("ADB_PAIR_HUD", "Overlay pairing card mounted (FLAG_NOT_FOCUSABLE)");
        } catch (Throwable t) {
            SelfDiagnostics.log("ADB_PAIR_HUD", "Failed to add overlay card: " + t.getMessage());
            rootCard = null;
            showing = false;
        }
    }

    private static void removeCardInternal() {
        if (wm != null && rootCard != null) {
            try {
                wm.removeViewImmediate(rootCard);
            } catch (Throwable ignored) {
                try {
                    wm.removeView(rootCard);
                } catch (Throwable ignored2) {}
            }
        }
        rootCard = null;
        windowParams = null;
        showing = false;
    }

    private static LinearLayout buildCardView(Context app) {
        ThemeManager tm = currentTheme != null ? currentTheme : ThemeManager.load(app);
        int bgCol = ThemeManager.parseColorSafe(tm.bg, Color.WHITE);
        int borderCol = ThemeManager.parseColorSafe(tm.borderStrong, Color.LTGRAY);
        int textPrimary = ThemeManager.parseColorSafe(tm.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(tm.textSecondary, Color.DKGRAY);
        int inputBg = ThemeManager.parseColorSafe(tm.inputBg, Color.LTGRAY);
        int subtleBorder = ThemeManager.parseColorSafe(tm.border, Color.LTGRAY);
        int primaryBtnBg = ThemeManager.parseColorSafe(tm.primaryBtnBg, Color.BLACK);
        int primaryBtnFg = ThemeManager.parseColorSafe(tm.primaryBtnFg, Color.WHITE);
        int greenDot = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, 0xFF22A06B);
        int amberDot = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, 0xFFD97706);
        int redText = ThemeManager.parseColorSafe(tm.redTextHex(), 0xFFB91C1C);

        LinearLayout card = new LinearLayout(app);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(app, 12), dp(app, 10), dp(app, 12), dp(app, 10));
        card.setBackground(makeRoundedBg(bgCol, borderCol, dp(app, 1), dp(app, 16)));
        card.setElevation(dp(app, 10));

        // ==================== 1. 带路态 (GUIDE) ====================
        LinearLayout guideRow = new LinearLayout(app);
        guideRow.setOrientation(LinearLayout.HORIZONTAL);
        guideRow.setGravity(Gravity.CENTER_VERTICAL);

        View guideDot = makeDotView(app, amberDot);
        guideRow.addView(guideDot);

        TextView tvGuide = new TextView(app);
        tvGuide.setText(formatGuideHint());
        tvGuide.setTextColor(textPrimary);
        tvGuide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvGuide.setLineSpacing(dp(app, 2), 1.0f);
        tvGuide.setMaxLines(3);
        LinearLayout.LayoutParams guideTextLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        guideTextLp.setMarginStart(dp(app, 8));
        guideTextLp.setMarginEnd(dp(app, 8));
        guideRow.addView(tvGuide, guideTextLp);

        Button btnSawCode = makeCompactButton(app, "已看到码", primaryBtnBg, primaryBtnFg, 0, dp(app, 10), 12f);
        btnSawCode.setOnClickListener(v -> {
            currentState = State.INPUT;
            portInputMode = resolveEffectivePort(manualPort, discoveredPort) <= 0;
            errorHint = "";
            renderCurrentState();
        });
        guideRow.addView(btnSawCode);

        Button btnGuideClose = makeCloseButton(app, inputBg, subtleBorder, textSub);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(app, 30), dp(app, 30));
        closeLp.setMarginStart(dp(app, 6));
        btnGuideClose.setOnClickListener(v -> cancelAndDismiss(app));
        guideRow.addView(btnGuideClose, closeLp);

        guideSection = guideRow;
        card.addView(guideRow);

        // ==================== 2. 输码态 (INPUT) ====================
        LinearLayout inputBox = new LinearLayout(app);
        inputBox.setOrientation(LinearLayout.VERTICAL);

        LinearLayout inputTop = new LinearLayout(app);
        inputTop.setOrientation(LinearLayout.HORIZONTAL);
        inputTop.setGravity(Gravity.CENTER_VERTICAL);

        dotInputStatus = makeDotView(app, greenDot);
        inputTop.addView(dotInputStatus);

        tvInputHeader = new TextView(app);
        tvInputHeader.setTextColor(textPrimary);
        tvInputHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvInputHeader.setTypeface(Typeface.DEFAULT_BOLD);
        tvInputHeader.setLineSpacing(dp(app, 1.5f), 1.0f);
        tvInputHeader.setMaxLines(2);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        hdrLp.setMarginStart(dp(app, 7));
        hdrLp.setMarginEnd(dp(app, 6));
        inputTop.addView(tvInputHeader, hdrLp);

        btnTogglePortMode = makeCompactButton(app, "改端口", inputBg, textSub, subtleBorder, dp(app, 9), 11f);
        btnTogglePortMode.setOnClickListener(v -> {
            portInputMode = !portInputMode;
            errorHint = "";
            renderCurrentState();
        });
        inputTop.addView(btnTogglePortMode);

        Button btnInputClose = makeCloseButton(app, inputBg, subtleBorder, textSub);
        LinearLayout.LayoutParams closeLp2 = new LinearLayout.LayoutParams(dp(app, 28), dp(app, 28));
        closeLp2.setMarginStart(dp(app, 5));
        btnInputClose.setOnClickListener(v -> cancelAndDismiss(app));
        inputTop.addView(btnInputClose, closeLp2);
        inputBox.addView(inputTop);

        tvSlotModeTip = new TextView(app);
        tvSlotModeTip.setTextColor(textSub);
        tvSlotModeTip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(app, 5);
        tvSlotModeTip.setVisibility(View.GONE);
        inputBox.addView(tvSlotModeTip, tipLp);

        // 6 格配对码预览槽
        boxCodeSlots = new LinearLayout(app);
        boxCodeSlots.setOrientation(LinearLayout.HORIZONTAL);
        boxCodeSlots.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slotsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(app, 40));
        slotsLp.topMargin = dp(app, 8);
        for (int i = 0; i < 6; i++) {
            TextView slot = new TextView(app);
            slot.setGravity(Gravity.CENTER);
            slot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            slot.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            slot.setTextColor(textPrimary);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) slp.setMarginStart(dp(app, 6));
            boxCodeSlots.addView(slot, slp);
            codeSlotViews[i] = slot;
        }
        inputBox.addView(boxCodeSlots, slotsLp);

        // 5 格端口输入槽（仅在未扫到端口或切到改端口时显示）
        boxPortSlots = new LinearLayout(app);
        boxPortSlots.setOrientation(LinearLayout.HORIZONTAL);
        boxPortSlots.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams portSlotsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(app, 38));
        portSlotsLp.topMargin = dp(app, 8);
        for (int i = 0; i < 5; i++) {
            TextView slot = new TextView(app);
            slot.setGravity(Gravity.CENTER);
            slot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            slot.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            slot.setTextColor(textPrimary);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) slp.setMarginStart(dp(app, 5));
            boxPortSlots.addView(slot, slp);
            portSlotViews[i] = slot;
        }
        btnConfirmPort = makeCompactButton(app, "确定", primaryBtnBg, primaryBtnFg, 0, dp(app, 9), 12f);
        LinearLayout.LayoutParams cfmLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(app, 36));
        cfmLp.setMarginStart(dp(app, 8));
        btnConfirmPort.setOnClickListener(v -> commitManualPortIfValid());
        boxPortSlots.addView(btnConfirmPort, cfmLp);
        boxPortSlots.setVisibility(View.GONE);
        inputBox.addView(boxPortSlots, portSlotsLp);

        // 错误提示行（失败时显示）
        tvInputError = new TextView(app);
        tvInputError.setTextColor(redText);
        tvInputError.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvInputError.setLineSpacing(dp(app, 1.5f), 1.0f);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(app, 6);
        tvInputError.setVisibility(View.GONE);
        inputBox.addView(tvInputError, errLp);

        // 2 行极简迷你圆角按键：1 2 3 4 5 / 6 7 8 9 0 ⌫
        LinearLayout row1 = buildKeypadRow(app, new String[]{"1", "2", "3", "4", "5"}, inputBg, subtleBorder, textPrimary);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(app, 36));
        r1Lp.topMargin = dp(app, 8);
        inputBox.addView(row1, r1Lp);

        LinearLayout row2 = buildKeypadRow(app, new String[]{"6", "7", "8", "9", "0", "⌫"}, inputBg, subtleBorder, textPrimary);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(app, 36));
        r2Lp.topMargin = dp(app, 6);
        inputBox.addView(row2, r2Lp);

        inputSection = inputBox;
        card.addView(inputBox);

        // ==================== 3. 配对中态 (PAIRING) ====================
        LinearLayout pairingRow = new LinearLayout(app);
        pairingRow.setOrientation(LinearLayout.HORIZONTAL);
        pairingRow.setGravity(Gravity.CENTER_VERTICAL);

        View pairingDot = makeDotView(app, amberDot);
        pairingRow.addView(pairingDot);

        tvPairingStatus = new TextView(app);
        tvPairingStatus.setText(pairingStageText);
        tvPairingStatus.setTextColor(textPrimary);
        tvPairingStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        LinearLayout.LayoutParams pairTextLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pairTextLp.setMarginStart(dp(app, 8));
        pairTextLp.setMarginEnd(dp(app, 8));
        pairingRow.addView(tvPairingStatus, pairTextLp);

        Button btnPairClose = makeCloseButton(app, inputBg, subtleBorder, textSub);
        LinearLayout.LayoutParams closeLp3 = new LinearLayout.LayoutParams(dp(app, 28), dp(app, 28));
        btnPairClose.setOnClickListener(v -> dismiss(app));
        pairingRow.addView(btnPairClose, closeLp3);

        pairingSection = pairingRow;
        card.addView(pairingRow);

        // ==================== 4. 成功态 (SUCCESS) ====================
        LinearLayout successBox = new LinearLayout(app);
        successBox.setOrientation(LinearLayout.HORIZONTAL);
        successBox.setGravity(Gravity.CENTER_VERTICAL);

        View successDot = makeDotView(app, greenDot);
        successBox.addView(successDot);

        LinearLayout successTextCol = new LinearLayout(app);
        successTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams stColLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        stColLp.setMarginStart(dp(app, 8));
        stColLp.setMarginEnd(dp(app, 8));

        tvSuccessTitle = new TextView(app);
        tvSuccessTitle.setTextColor(ThemeManager.parseColorSafe(tm.greenTextHex(), greenDot));
        tvSuccessTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvSuccessTitle.setTypeface(Typeface.DEFAULT_BOLD);
        successTextCol.addView(tvSuccessTitle);

        tvSuccessDetail = new TextView(app);
        tvSuccessDetail.setTextColor(textSub);
        tvSuccessDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvSuccessDetail.setMaxLines(2);
        successTextCol.addView(tvSuccessDetail);
        successBox.addView(successTextCol, stColLp);

        Button btnBackApp = makeCompactButton(app, "回到助理", primaryBtnBg, primaryBtnFg, 0, dp(app, 10), 12.5f);
        btnBackApp.setOnClickListener(v -> returnToAssistantAndDismiss(app));
        successBox.addView(btnBackApp);

        Button btnSuccessClose = makeCloseButton(app, inputBg, subtleBorder, textSub);
        LinearLayout.LayoutParams closeLp4 = new LinearLayout.LayoutParams(dp(app, 28), dp(app, 28));
        closeLp4.setMarginStart(dp(app, 5));
        btnSuccessClose.setOnClickListener(v -> dismiss(app));
        successBox.addView(btnSuccessClose, closeLp4);

        successSection = successBox;
        card.addView(successBox);

        return card;
    }

    private static LinearLayout buildKeypadRow(
            Context app, String[] keys, int bgCol, int borderCol, int textCol) {
        LinearLayout row = new LinearLayout(app);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        for (int i = 0; i < keys.length; i++) {
            final String label = keys[i];
            Button btn = new Button(app);
            btn.setAllCaps(false);
            btn.setText(label);
            btn.setTextColor(textCol);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, "⌫".equals(label) ? 14f : 15f);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(0, 0, 0, 0);
            btn.setMinimumWidth(0);
            btn.setMinimumHeight(0);
            btn.setMinWidth(0);
            btn.setMinHeight(0);
            btn.setStateListAnimator(null);
            btn.setFocusable(false);
            btn.setFocusableInTouchMode(false);
            btn.setBackground(makeRoundedBg(bgCol, borderCol, dp(app, 1), dp(app, 10)));
            btn.setOnClickListener(v -> onKeypadPressed(label));
            if ("⌫".equals(label)) {
                btn.setOnLongClickListener(v -> {
                    onKeypadClearAll();
                    return true;
                });
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.setMarginStart(dp(app, 6));
            row.addView(btn, lp);
        }
        return row;
    }

    private static void onKeypadPressed(String key) {
        if (currentState != State.INPUT) return;
        errorHint = "";
        if ("⌫".equals(key)) {
            if (portInputMode) {
                if (portDigits.length() > 0) {
                    portDigits.deleteCharAt(portDigits.length() - 1);
                }
            } else {
                if (codeDigits.length() > 0) {
                    codeDigits.deleteCharAt(codeDigits.length() - 1);
                }
            }
            renderCurrentState();
            return;
        }

        if (key == null || key.length() != 1 || !Character.isDigit(key.charAt(0))) {
            return;
        }

        if (portInputMode) {
            if (portDigits.length() < 5) {
                portDigits.append(key);
            }
            renderCurrentState();
            if (portDigits.length() == 5) {
                commitManualPortIfValid();
            }
            return;
        }

        if (codeDigits.length() < 6) {
            codeDigits.append(key);
        }
        renderCurrentState();

        if (codeDigits.length() == 6) {
            triggerPairingSubmit();
        }
    }

    private static void onKeypadClearAll() {
        if (currentState != State.INPUT) return;
        if (portInputMode) {
            portDigits.setLength(0);
        } else {
            codeDigits.setLength(0);
        }
        errorHint = "";
        renderCurrentState();
    }

    private static void commitManualPortIfValid() {
        String raw = portDigits.toString().trim();
        if (raw.length() < 4) {
            errorHint = "请输入弹窗上冒号后面的 4 到 5 位端口号。";
            renderCurrentState();
            return;
        }
        try {
            int parsed = Integer.parseInt(raw);
            if (parsed <= 0 || parsed > 65535) {
                errorHint = "端口号超出范围，请核对弹窗上的端口号。";
                portDigits.setLength(0);
                renderCurrentState();
                return;
            }
            manualPort = parsed;
            portInputMode = false;
            errorHint = "";
            renderCurrentState();
        } catch (NumberFormatException ignored) {
            errorHint = "端口号格式无效，请重新点击数字。";
            portDigits.setLength(0);
            renderCurrentState();
        }
    }

    private static void triggerPairingSubmit() {
        if (appContext == null) return;
        final String code = codeDigits.toString();
        final int effectivePort = resolveEffectivePort(manualPort, discoveredPort);
        currentState = State.PAIRING;
        pairingStageText = "正在完成本机配对并唤醒后台副屏…";
        errorHint = "";
        renderCurrentState();

        WirelessAdbPairer.pairWithCodeAsync(appContext, code, effectivePort, new WirelessAdbPairer.PairCallback() {
            @Override
            public void onProgress(String stageText) {
                if (!showing || currentState != State.PAIRING) return;
                if (stageText != null && !stageText.trim().isEmpty()) {
                    pairingStageText = stageText.trim();
                    renderCurrentState();
                }
            }

            @Override
            public void onSuccess(WirelessAdbPairer.PairResult pairResult, boolean hubAlive, int connectPort, String summary) {
                if (!showing) return;
                currentState = State.SUCCESS;
                successTitleText = hubAlive ? "后台副屏已就绪" : "本机配对已完成";
                successDetailText = hubAlive
                        ? "已完成本机授信并唤醒后台副屏，点右侧按钮回到助理。"
                        : (summary != null && !summary.trim().isEmpty() ? summary.trim() : "已完成本机配对，点右侧按钮回到助理。");
                renderCurrentState();
            }

            @Override
            public void onFailure(String humanReason, boolean needManualPort) {
                if (!showing) return;
                codeDigits.setLength(0);
                currentState = State.INPUT;
                if (needManualPort) {
                    portInputMode = true;
                }
                errorHint = (humanReason != null && !humanReason.trim().isEmpty())
                        ? humanReason.trim()
                        : "配对码不对或已过期，请核对屏幕上最新 6 位数字。";
                renderCurrentState();
            }
        });
    }

    private static void renderCurrentState() {
        if (!showing || rootCard == null || appContext == null) return;
        ThemeManager tm = currentTheme != null ? currentTheme : ThemeManager.load(appContext);

        guideSection.setVisibility(currentState == State.GUIDE ? View.VISIBLE : View.GONE);
        inputSection.setVisibility(currentState == State.INPUT ? View.VISIBLE : View.GONE);
        pairingSection.setVisibility(currentState == State.PAIRING ? View.VISIBLE : View.GONE);
        successSection.setVisibility(currentState == State.SUCCESS ? View.VISIBLE : View.GONE);

        if (currentState == State.INPUT) {
            int effPort = resolveEffectivePort(manualPort, discoveredPort);
            int dotCol = (!portInputMode && effPort > 0)
                    ? ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, 0xFF22A06B)
                    : ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, 0xFFD97706);
            dotInputStatus.setBackground(makeCircleBg(dotCol));
            tvInputHeader.setText(formatInputHeader(effPort, portInputMode));
            btnTogglePortMode.setText(portInputMode ? "填配对码" : (effPort > 0 ? "改端口" : "填端口"));

            boxCodeSlots.setVisibility(portInputMode ? View.GONE : View.VISIBLE);
            boxPortSlots.setVisibility(portInputMode ? View.VISIBLE : View.GONE);

            if (portInputMode) {
                tvSlotModeTip.setText("在弹窗「IP 地址和端口」冒号后面能看到 5 位端口号");
                tvSlotModeTip.setVisibility(View.VISIBLE);
                renderDigitSlots(portSlotViews, portDigits, tm);
            } else {
                tvSlotModeTip.setVisibility(View.GONE);
                renderDigitSlots(codeSlotViews, codeDigits, tm);
            }

            if (errorHint != null && !errorHint.trim().isEmpty()) {
                tvInputError.setText(errorHint.trim());
                tvInputError.setVisibility(View.VISIBLE);
            } else {
                tvInputError.setVisibility(View.GONE);
            }
        } else if (currentState == State.PAIRING) {
            tvPairingStatus.setText(pairingStageText);
        } else if (currentState == State.SUCCESS) {
            tvSuccessTitle.setText(successTitleText);
            if (successDetailText != null && !successDetailText.isEmpty()) {
                tvSuccessDetail.setText(successDetailText);
                tvSuccessDetail.setVisibility(View.VISIBLE);
            } else {
                tvSuccessDetail.setVisibility(View.GONE);
            }
        }
    }

    private static void renderDigitSlots(TextView[] slots, StringBuilder digits, ThemeManager tm) {
        if (appContext == null) return;
        int filledBg = ThemeManager.parseColorSafe(tm.surface, Color.LTGRAY);
        int emptyBg = ThemeManager.parseColorSafe(tm.inputBg, Color.LTGRAY);
        int activeStroke = ThemeManager.parseColorSafe(tm.textPrimary, Color.BLACK);
        int normalStroke = ThemeManager.parseColorSafe(tm.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(tm.textPrimary, Color.BLACK);
        int textMuted = ThemeManager.parseColorSafe(tm.textMuted, Color.GRAY);
        int curLen = digits.length();

        for (int i = 0; i < slots.length; i++) {
            TextView tv = slots[i];
            if (tv == null) continue;
            boolean filled = i < curLen;
            boolean active = i == curLen;
            tv.setText(filled ? String.valueOf(digits.charAt(i)) : "–");
            tv.setTextColor(filled ? textPrimary : textMuted);
            tv.setBackground(makeRoundedBg(
                    filled ? filledBg : emptyBg,
                    active ? activeStroke : normalStroke,
                    dp(appContext, active ? 1.5f : 1f),
                    dp(appContext, 10)
            ));
        }
    }

    private static void cancelAndDismiss(Context app) {
        WirelessAdbPairer.stopPairingDiscovery();
        WirelessAdbPairer.cancelPairingNotification(app);
        dismiss(app);
    }

    private static void returnToAssistantAndDismiss(Context app) {
        try {
            Intent main = new Intent(app, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            app.startActivity(main);
        } catch (Throwable ignored) {}
        dismiss(app);
    }

    private static View makeDotView(Context app, int color) {
        View dot = new View(app);
        int size = dp(app, 8);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        dot.setLayoutParams(lp);
        dot.setBackground(makeCircleBg(color));
        return dot;
    }

    private static Button makeCompactButton(
            Context app, String label, int bgCol, int textCol, int strokeCol, int radiusPx, float textSp) {
        Button b = new Button(app);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextColor(textCol);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(app, 10), dp(app, 5), dp(app, 10), dp(app, 5));
        b.setMinimumWidth(0);
        b.setMinimumHeight(dp(app, 30));
        b.setMinWidth(0);
        b.setMinHeight(dp(app, 30));
        b.setStateListAnimator(null);
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        b.setBackground(makeRoundedBg(bgCol, strokeCol, strokeCol != 0 ? dp(app, 1) : 0, radiusPx));
        return b;
    }

    private static Button makeCloseButton(Context app, int bgCol, int borderCol, int textCol) {
        Button b = new Button(app);
        b.setAllCaps(false);
        b.setText("×");
        b.setTextColor(textCol);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, 0, 0, 0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setStateListAnimator(null);
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        b.setBackground(makeRoundedBg(bgCol, borderCol, dp(app, 1), dp(app, 9)));
        return b;
    }

    private static GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int strokePx, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0 && strokeColor != 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    private static GradientDrawable makeCircleBg(int fillColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(fillColor);
        return gd;
    }

    private static int resolveStatusBarHeightPx(Context app) {
        try {
            int resId = app.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                int h = app.getResources().getDimensionPixelSize(resId);
                if (h > 0) return h;
            }
        } catch (Throwable ignored) {}
        return dp(app, 28);
    }

    private static int dp(Context app, float v) {
        float density = 1f;
        if (app != null && app.getResources() != null && app.getResources().getDisplayMetrics() != null) {
            density = app.getResources().getDisplayMetrics().density;
        }
        return Math.max(1, Math.round(v * density));
    }
}
