package io.github.shellmind;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.SparseArray;
import android.view.Display;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * 脉冲幽灵语义感知服务：
 * 1. 平时保持关闭（0 驻留），仅在 PrivilegeSeedManager.withAccessibilityPulse 期间瞬时挂载；
 * 2. 10ms 抽取精简语义控件树（坐标/文本/ID/可点击态），并识别收银台/密码键盘触发物理工具收束；
 * 3. 支持节点点击、文本注入、剪贴板粘贴、手势点击/滑动（联动 OverlayHudManager 目标光环）；
 * 4. 监听物理「音量下键」作为自动化执行期硬件急停断路器，并支持 L3 原厂助手闭环监督与回复回读。
 */
public class ShellMindAccessibilityService extends AccessibilityService {

    private static volatile ShellMindAccessibilityService instance;
    private static volatile CountDownLatch connectLatch = new CountDownLatch(1);
    private static volatile String lastForegroundPackage = "";
    private static volatile boolean lastScreenSensitive = false;
    private static volatile String latestAssistantSubtitle = "";

    private final Object gestureThreadLock = new Object();
    private HandlerThread gestureCallbackThread;
    private Handler gestureCallbackHandler;

    private static final Object ASSISTANT_SUPERVISION_LOCK = new Object();
    private static volatile String supervisionTargetPackage = "";
    private static volatile String supervisionSentQuery = "";
    private static volatile String observedAssistantReply = "";
    private static volatile String observedAssistantPackage = "";
    private static volatile long assistantObservationSeq = 0L;

    // ==================== 严格门控的受控自更新安装辅助会话 ====================
    public static final long MAX_SELF_UPDATE_ASSIST_TIMEOUT_MS = 30_000L;
    private static final long SELF_UPDATE_CLICK_COOLDOWN_MS = 850L;
    private static final int MAX_SELF_UPDATE_CLICKS_PER_SESSION = 6;

    public interface SelfUpdateAssistCallback {
        void onAssistStep(String stage, String detail);
        void onAssistEnded(boolean completed, String reason);
    }

    private static final Object SELF_UPDATE_ASSIST_LOCK = new Object();
    private static volatile boolean selfUpdateAssistArmed = false;
    private static volatile String selfUpdateExpectedSha256 = "";
    private static volatile String selfUpdatePairedHostId = "";
    private static volatile long selfUpdateDeadlineMs = 0L;
    private static volatile long selfUpdateLastClickAtMs = 0L;
    private static volatile int selfUpdateClickCount = 0;
    private static volatile SelfUpdateAssistCallback selfUpdateCallback = null;

    private static final String[] SELF_UPDATE_INSTALL_CONFIRM_LABELS = {
            "继续安装", "仍要安装", "了解风险并继续", "确认安装", "立即安装", "允许本次安装",
            "更新", "安装", "Install", "Update"
    };
    private static final String[] SELF_UPDATE_FINISH_OPEN_LABELS = {
            "打开", "启动", "完成", "Open", "Done"
    };

    /** 判断包名是否属于系统安装器（仅允许在系统安装器窗口内响应受控自更新）。 */
    static boolean isSystemPackageInstallerPackage(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return false;
        String p = pkg.trim().toLowerCase(Locale.ROOT);
        if ("io.github.shellmind".equals(p)) return false;
        return p.contains("packageinstaller")
                || p.contains("appinstaller")
                || "com.oplus.appdetail".equals(p)
                || "com.coloros.appdetail".equals(p)
                || "com.heytap.appdetail".equals(p)
                || "com.miui.securitycenter".equals(p);
    }

    /** 硬门控：仅确认当前安装器窗口明确针对 ShellMind (io.github.shellmind) 本身时才放行。 */
    static boolean windowTextTargetsShellMind(String combinedWindowText) {
        if (combinedWindowText == null || combinedWindowText.trim().isEmpty()) return false;
        String lower = combinedWindowText.toLowerCase(Locale.ROOT);
        return lower.contains("shellmind") || lower.contains("io.github.shellmind");
    }

    /** 严格白名单匹配受控自更新动作按钮文案，绝不触碰权限弹窗或支付/无关按钮。 */
    static String matchControlledSelfUpdateButtonAction(String rawLabel) {
        if (rawLabel == null) return "";
        String clean = rawLabel.trim();
        if (clean.isEmpty() || clean.length() > 16) return "";
        if (isPaymentConfirmText(clean) || "payment_blocked".equals(classifyGuardState(false, clean))) {
            return "";
        }
        for (String fin : SELF_UPDATE_FINISH_OPEN_LABELS) {
            if (clean.equalsIgnoreCase(fin)) {
                return "finish_open";
            }
        }
        for (String conf : SELF_UPDATE_INSTALL_CONFIRM_LABELS) {
            if (clean.equalsIgnoreCase(conf)) {
                return "confirm_install";
            }
        }
        return "";
    }

    /**
     * 开启限时受控的 ShellMind 自身覆盖安装辅助会话：
     * 必须同时提供已通过校验的 64 位 SHA-256 与已配对电脑 hostId，最长 30 秒后自动失效退出。
     */
    public static boolean armSelfUpdateInstallAssist(
            String expectedSha256Hex,
            String pairedHostId,
            long timeoutMs,
            SelfUpdateAssistCallback callback
    ) {
        String sha = expectedSha256Hex != null ? expectedSha256Hex.trim().toLowerCase(Locale.ROOT) : "";
        String hostId = pairedHostId != null ? pairedHostId.trim() : "";
        if (!sha.matches("^[0-9a-f]{64}$") || hostId.isEmpty()) {
            return false;
        }
        long clampedTimeout = Math.max(5_000L, Math.min(MAX_SELF_UPDATE_ASSIST_TIMEOUT_MS,
                timeoutMs > 0L ? timeoutMs : MAX_SELF_UPDATE_ASSIST_TIMEOUT_MS));
        synchronized (SELF_UPDATE_ASSIST_LOCK) {
            selfUpdateExpectedSha256 = sha;
            selfUpdatePairedHostId = hostId;
            selfUpdateDeadlineMs = System.currentTimeMillis() + clampedTimeout;
            selfUpdateLastClickAtMs = 0L;
            selfUpdateClickCount = 0;
            selfUpdateCallback = callback;
            selfUpdateAssistArmed = true;
        }
        if (callback != null) {
            try {
                callback.onAssistStep("armed", "已开启 30 秒受控自更新安装辅助（仅针对 ShellMind）");
            } catch (Throwable ignored) {}
        }
        return true;
    }

    public static void disarmSelfUpdateInstallAssist(String reason) {
        SelfUpdateAssistCallback cb;
        boolean wasArmed;
        synchronized (SELF_UPDATE_ASSIST_LOCK) {
            wasArmed = selfUpdateAssistArmed;
            cb = selfUpdateCallback;
            selfUpdateAssistArmed = false;
            selfUpdateExpectedSha256 = "";
            selfUpdatePairedHostId = "";
            selfUpdateDeadlineMs = 0L;
            selfUpdateLastClickAtMs = 0L;
            selfUpdateClickCount = 0;
            selfUpdateCallback = null;
        }
        if (wasArmed && cb != null) {
            boolean done = "completed".equals(reason);
            try {
                cb.onAssistEnded(done, reason != null ? reason : "disarmed");
            } catch (Throwable ignored) {}
        }
    }

    public static boolean isSelfUpdateInstallAssistArmed() {
        if (!selfUpdateAssistArmed) return false;
        if (System.currentTimeMillis() > selfUpdateDeadlineMs) {
            disarmSelfUpdateInstallAssist("timeout");
            return false;
        }
        return true;
    }

    private static final String[] TRANSIENT_ASSISTANT_PROMPTS = {
            "正在听", "请说话", "聆听中", "思考中", "正在思考", "点击说话", "按住说话",
            "正在聆听", "长按说话"
    };

    // Only true PIN/password/biometric/payment-OTP modals block reading UI nodes
    private static final String[] PIN_ENTRY_KEYWORDS = {
            "支付密码", "输入密码", "交易密码", "银行卡密码", "转账密码", "安全键盘",
            "指纹验证", "面容验证", "指纹支付", "面容支付",
            "支付验证码", "付款验证码", "转账验证码", "交易验证码"
    };

    // Benign product / guide / toggle-off phrases that must never trigger a whole-screen payment freeze.
    private static final Pattern BENIGN_PASSWORD_COMPOUND_PATTERN = Pattern.compile(
            "(?:密码锁|密码箱|密码本|密码学|密码器|密码管[理家]|行李箱[^\\r\\n]{0,6}密码|门锁[^\\r\\n]{0,6}密码|"
                    + "(?:关闭|取消|停用|解约|撤销|管理|如何关闭|怎么关闭)免密支付|"
                    + "免密支付(?:设置|管理|说明|协议|规则|教程|关闭))");

    private static final Pattern BENIGN_GUIDE_LINE_PATTERN = Pattern.compile(
            "(?:密码设置说明|支付密码说明|设置说明|使用说明|帮助说明|规则说明|功能说明|操作说明|常见问题|教程|忘记[^\\r\\n]{0,6}密码|如何修改[^\\r\\n]{0,6}密码|怎么修改[^\\r\\n]{0,6}密码)");

    private static final Pattern STRONG_INPUT_PROMPT_PATTERN = Pattern.compile(
            "(?:请输入|请验证|输入\\s*\\d+\\s*位|安全键盘|确认付款|确认支付|确认转账|立即付款|立即支付)");

    // Fuzzy OCR guard: blocks payment/PIN prompts even if JPEG 4:2:0 drops 1–2 chars (e.g. "请输入支密码").
    private static final Pattern FUZZY_PIN_ENTRY_PATTERN =
            Pattern.compile("(?:请)?输入[^\\r\\n]{0,4}密码");

    // Payment / transfer OTP guard (does not freeze plain login sliders or unrelated articles).
    private static final Pattern FUZZY_PAY_OTP_PATTERN = Pattern.compile(
            "(?:(?:支付|付款|转账|交易|扣款|银行卡)[^\\r\\n]{0,10}(?:验证码|校验码)"
                    + "|(?:验证码|校验码)[^\\r\\n]{0,10}(?:支付|付款|转账|交易|扣款))");

    // Narrowed payment+password co-occurrence guard: same-line / tight window only, with action intent.
    private static final Pattern FUZZY_PAY_AND_PWD_PATTERN = Pattern.compile(
            "(?:(?:输入|验证|确认|请)[^\\r\\n]{0,6}密码[^\\r\\n]{0,12}(?:付款|支付|转账|银行卡|交易)"
                    + "|(?:付款|支付|转账|银行卡|交易)[^\\r\\n]{0,12}(?:输入|验证|确认)[^\\r\\n]{0,4}密码"
                    + "|密码(?:验证|确认|输入)[^\\r\\n]{0,12}(?:付款|支付|转账|银行卡|交易|¥|￥)"
                    + "|(?:确认付款|确认支付|确认转账|立即付款|立即支付)[\\s\\S]{0,14}密码"
                    + "|密码[\\s\\S]{0,14}(?:确认付款|确认支付|确认转账|立即付款|立即支付))");

    // Action-level click red-line: blocks clicking confirm/pay/transfer buttons, never blocks reading/scrolling/back
    private static final String[] PAYMENT_CONFIRM_BUTTON_KEYWORDS = {
            "确认付款", "确认支付", "立即付款", "立即支付", "去支付", "确认转账", "立即转账",
            "免密支付", "开通免密", "立即开通并支付"
    };

    private static final String[] NO_PIN_BENIGN_CONTEXT_WORDS = {
            "关闭", "取消", "停用", "解约", "撤销", "管理", "说明", "介绍", "协议", "规则", "教程", "如何关", "怎么关"
    };

    private static final String[] CAPTCHA_OR_LOGIN_KEYWORDS = {
            "拖动滑块", "滑块验证", "人机验证", "安全验证", "图形验证码",
            "请完成验证", "点击验证", "登录过期", "请先登录", "账号密码登录"
    };

    private static final String[] AD_SKIP_TEXT_KEYWORDS = {
            "跳过", "跳过广告", "暂不更新", "以后再说", "残忍拒绝", "关闭广告"
    };

    /** Returns true if text matches any action-level payment/transfer confirmation button keyword. */
    public static boolean isPaymentConfirmText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        for (String kw : PAYMENT_CONFIRM_BUTTON_KEYWORDS) {
            if (!trimmed.contains(kw)) {
                continue;
            }
            if ("免密支付".equals(kw) || "开通免密".equals(kw)) {
                boolean benignManageOrClose = false;
                for (String benign : NO_PIN_BENIGN_CONTEXT_WORDS) {
                    if (trimmed.contains(benign)) {
                        benignManageOrClose = true;
                        break;
                    }
                }
                if (benignManageOrClose && !trimmed.contains("立即开通") && !trimmed.contains("确认开通")) {
                    continue;
                }
            }
            return true;
        }
        return false;
    }

    static boolean isBenignNoPinMention(String text) {
        if (text == null || !text.contains("免密")) return true;
        for (String benign : NO_PIN_BENIGN_CONTEXT_WORDS) {
            if (text.contains(benign)) {
                return !text.contains("立即开通") && !text.contains("确认开通");
            }
        }
        return false;
    }

    static boolean isCaptchaOrLoginText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String ck : CAPTCHA_OR_LOGIN_KEYWORDS) {
            if (text.contains(ck)) {
                return true;
            }
        }
        return false;
    }

    private static String stripBenignGuardNoise(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] lines = raw.split("\\r?\\n");
        StringBuilder sb = new StringBuilder(raw.length());
        for (String line : lines) {
            if (line == null) continue;
            String cleanedLine = BENIGN_PASSWORD_COMPOUND_PATTERN.matcher(line).replaceAll(" ").trim();
            if (cleanedLine.isEmpty()) continue;
            if (BENIGN_GUIDE_LINE_PATTERN.matcher(cleanedLine).find()
                    && !STRONG_INPUT_PROMPT_PATTERN.matcher(cleanedLine).find()) {
                continue;
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(cleanedLine);
        }
        return sb.toString();
    }

    static String classifyGuardState(boolean passwordField, String combinedText) {
        if (passwordField) {
            return "payment_blocked";
        }
        if (combinedText == null || combinedText.isEmpty()) {
            return "normal";
        }
        String sanitized = stripBenignGuardNoise(combinedText);
        if (sanitized.isEmpty()) {
            return "normal";
        }
        for (String kw : PIN_ENTRY_KEYWORDS) {
            if (sanitized.contains(kw)) {
                return "payment_blocked";
            }
        }
        if (FUZZY_PIN_ENTRY_PATTERN.matcher(sanitized).find()
                || FUZZY_PAY_OTP_PATTERN.matcher(sanitized).find()
                || FUZZY_PAY_AND_PWD_PATTERN.matcher(sanitized).find()) {
            return "payment_blocked";
        }
        return "normal";
    }

    /**
     * 纯算法子树敏感/支付确认检查（供真实无障碍树与纯 JVM 单测共同验证父容器防绕过）。
     */
    static boolean isClickableContainerUnsafe(
            boolean containerIsPassword,
            String containerText,
            boolean windowHasActiveNoPin,
            List<String> descendantTexts,
            boolean anyDescendantIsPassword
    ) {
        if (containerIsPassword || anyDescendantIsPassword) {
            return true;
        }
        if (isTextPaymentConfirmOrSensitive(containerText, windowHasActiveNoPin)) {
            return true;
        }
        if (descendantTexts != null) {
            for (String t : descendantTexts) {
                if (isTextPaymentConfirmOrSensitive(t, windowHasActiveNoPin)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isTextPaymentConfirmOrSensitive(String text, boolean windowHasActiveNoPin) {
        if (text == null || text.trim().isEmpty()) return false;
        String clean = text.trim();
        if (isPaymentConfirmText(clean)) return true;
        if ("payment_blocked".equals(classifyGuardState(false, clean))) return true;
        return windowHasActiveNoPin && clean.contains("提交订单");
    }

    @SuppressWarnings("deprecation")
    static void recycleNodeQuietly(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle();
            } catch (Throwable ignored) {}
        }
    }

    private static void recycleNodeListQuietly(List<AccessibilityNodeInfo> nodes, AccessibilityNodeInfo except) {
        if (nodes == null || nodes.isEmpty()) return;
        Set<AccessibilityNodeInfo> recycled = Collections.newSetFromMap(new IdentityHashMap<>());
        if (except != null) recycled.add(except);
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && recycled.add(n)) {
                recycleNodeQuietly(n);
            }
        }
    }

    static boolean shouldAwaitGestureLatchOnCurrentThread(boolean isMainThread) {
        return !isMainThread;
    }

    static boolean isAdSkipCandidate(String text, String desc, String shortId, boolean clickable) {
        String t = text != null ? text.trim() : "";
        String d = desc != null ? desc.trim() : "";
        String lowT = t.toLowerCase(java.util.Locale.ROOT);
        String lowD = d.toLowerCase(java.util.Locale.ROOT);
        for (String kw : AD_SKIP_TEXT_KEYWORDS) {
            if (t.contains(kw) || d.contains(kw)) return true;
        }
        if (lowT.equals("skip") || lowT.startsWith("skip ") || lowD.equals("skip") || lowD.startsWith("skip ")) {
            return true;
        }
        if (clickable && ("×".equals(t) || "✕".equals(t) || "关闭".equals(t) || "关闭".equals(d))) {
            return true;
        }
        if (clickable && shortId != null && !shortId.isEmpty()) {
            String lowId = shortId.toLowerCase(java.util.Locale.ROOT);
            if (lowId.matches(".*(^|[_-])(skip|ad_close|iv_close|btn_close|close_ad)([_-]|$).*")) {
                return true;
            }
        }
        return false;
    }

    public static void prepareConnectLatch() {
        if (instance == null) {
            connectLatch = new CountDownLatch(1);
        }
    }

    public static ShellMindAccessibilityService getActiveInstance() {
        return instance;
    }

    public static void markDisablingAndClearInstance() {
        instance = null;
    }

    public static ShellMindAccessibilityService awaitInstance(long timeoutMs) {
        ShellMindAccessibilityService cur = instance;
        if (cur != null) return cur;
        try {
            connectLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {}
        return instance;
    }

    public static String getLastForegroundPackage() {
        return lastForegroundPackage;
    }

    public static boolean isLastScreenSensitive() {
        return lastScreenSensitive;
    }

    /**
     * 每轮新对话开始时重置过期的敏感窗口标志，防止旧敏感态永久黏滞导致后续普通对话误受限。
     */
    public static void resetLastScreenSensitiveOnNewTurn() {
        ShellMindAccessibilityService svc = instance;
        if (svc == null) {
            lastScreenSensitive = false;
            return;
        }
        try {
            String sensitiveReason = svc.scanSensitiveAcrossAllWindows();
            lastScreenSensitive = (sensitiveReason != null);
        } catch (Throwable ignored) {
            lastScreenSensitive = false;
        }
    }

    static void setLastScreenSensitiveForTest(boolean sensitive) {
        lastScreenSensitive = sensitive;
    }

    public static String getLatestAssistantSubtitle() {
        return latestAssistantSubtitle;
    }

    public static void clearAssistantSubtitle() {
        latestAssistantSubtitle = "";
    }

    public static void resetAssistantSupervision(String targetPackage, String sentQuery) {
        synchronized (ASSISTANT_SUPERVISION_LOCK) {
            supervisionTargetPackage = targetPackage != null ? targetPackage.trim() : "";
            supervisionSentQuery = sentQuery != null ? sentQuery.trim() : "";
            observedAssistantReply = "";
            observedAssistantPackage = "";
            assistantObservationSeq = 0L;
            latestAssistantSubtitle = "";
        }
    }

    public static long getAssistantObservationSeq() {
        synchronized (ASSISTANT_SUPERVISION_LOCK) {
            return assistantObservationSeq;
        }
    }

    public static String getObservedAssistantReply() {
        synchronized (ASSISTANT_SUPERVISION_LOCK) {
            return observedAssistantReply;
        }
    }

    public static String getObservedAssistantPackage() {
        synchronized (ASSISTANT_SUPERVISION_LOCK) {
            return observedAssistantPackage;
        }
    }

    static boolean isTransientAssistantPrompt(String text) {
        if (text == null) return true;
        String clean = text.replaceAll("[\\s\\u00A0]+", " ").trim();
        if (clean.length() < 2) return true;
        String stripped = clean.replaceAll("[。.!！?？~…·•\\s]+$", "").trim();
        if (stripped.length() < 2) return true;
        for (String prompt : TRANSIENT_ASSISTANT_PROMPTS) {
            if (stripped.equals(prompt)) {
                return true;
            }
            if (stripped.length() <= 10 && stripped.contains(prompt)) {
                return true;
            }
        }
        return false;
    }

    static boolean isEchoOfQuery(String candidate, String sentQuery) {
        if (candidate == null || sentQuery == null) return false;
        String normC = normalizeForEchoCheck(candidate);
        String normQ = normalizeForEchoCheck(sentQuery);
        if (normC.isEmpty() || normQ.isEmpty()) return false;
        if (normC.equals(normQ)) return true;
        if (normC.equals("你说" + normQ) || normC.equals("我" + normQ) || normC.equals("问" + normQ)) {
            return true;
        }
        if (normC.length() <= normQ.length() + 6 && (normC.contains(normQ) || normQ.contains(normC))) {
            int minLen = Math.min(normC.length(), normQ.length());
            int maxLen = Math.max(normC.length(), normQ.length());
            return maxLen > 0 && ((double) minLen / maxLen) >= 0.65d;
        }
        return false;
    }

    private static String normalizeForEchoCheck(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\u00A0\"'“”‘’「」『』:：,，。.!！?？~…]+", "")
                .trim();
    }

    static String filterAssistantReplyTexts(List<String> rawCandidates, String sentQuery) {
        if (rawCandidates == null || rawCandidates.isEmpty()) return "";
        Set<String> kept = new LinkedHashSet<>();
        for (String raw : rawCandidates) {
            if (raw == null || raw.isEmpty()) continue;
            for (String piece : raw.split("\\r?\\n")) {
                String clean = piece.replaceAll("[\\s\\u00A0]+", " ").trim();
                if (clean.length() < 2) continue;
                if (clean.matches("^[\\p{Punct}\\s·•×✕…]+$")) continue;
                if (isTransientAssistantPrompt(clean)) continue;
                if (isEchoOfQuery(clean, sentQuery)) continue;
                kept.add(clean);
            }
        }
        if (kept.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String line : kept) {
            if (sb.length() + line.length() + 1 > 1200) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    static String observeAssistantCandidates(String pkg, List<String> rawCandidates) {
        if (rawCandidates == null || rawCandidates.isEmpty()) {
            return getObservedAssistantReply();
        }
        synchronized (ASSISTANT_SUPERVISION_LOCK) {
            String filtered = filterAssistantReplyTexts(rawCandidates, supervisionSentQuery);
            if (!filtered.isEmpty() && !filtered.equals(observedAssistantReply)) {
                observedAssistantReply = filtered;
                observedAssistantPackage = pkg != null ? pkg : "";
                latestAssistantSubtitle = filtered;
                assistantObservationSeq++;
            }
            return observedAssistantReply;
        }
    }

    private boolean isTrackedAssistantPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || "io.github.shellmind".equals(pkg)) {
            return false;
        }
        String target = supervisionTargetPackage;
        if (!target.isEmpty() && target.equals(pkg)) {
            return true;
        }
        return StockAssistantScaffold.isKnownAssistantPackage(this, pkg);
    }

    private static void collectVisibleNodeTexts(AccessibilityNodeInfo node, List<String> out, int[] budget) {
        if (node == null || budget[0] <= 0) return;
        budget[0]--;
        if (!node.isVisibleToUser()) return;
        CharSequence t = node.getText();
        if (t != null && t.length() > 0) {
            out.add(t.toString());
        }
        CharSequence d = node.getContentDescription();
        if (d != null && d.length() > 0) {
            out.add(d.toString());
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                collectVisibleNodeTexts(child, out, budget);
            } finally {
                recycleNodeQuietly(child);
            }
        }
    }

    public String sampleKnownAssistantWindowReply(String targetPkg) {
        String cleanTarget = targetPkg != null ? targetPkg.trim() : "";
        boolean matchedAny = false;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root == null) continue;
                    try {
                        try { root.refresh(); } catch (Throwable ignored) {}
                        String wPkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                        if (wPkg.isEmpty() || "io.github.shellmind".equals(wPkg)) continue;
                        boolean matchesTarget = (!cleanTarget.isEmpty() && cleanTarget.equals(wPkg))
                                || isTrackedAssistantPackage(wPkg);
                        if (!matchesTarget) continue;
                        matchedAny = true;
                        List<String> candidates = new ArrayList<>();
                        collectVisibleNodeTexts(root, candidates, new int[]{400});
                        observeAssistantCandidates(wPkg, candidates);
                    } finally {
                        recycleNodeQuietly(root);
                    }
                }
            }
            if (!matchedAny) {
                AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
                if (activeRoot != null) {
                    try {
                        try { activeRoot.refresh(); } catch (Throwable ignored) {}
                        String aPkg = activeRoot.getPackageName() != null ? activeRoot.getPackageName().toString() : "";
                        if (!aPkg.isEmpty() && !"io.github.shellmind".equals(aPkg)
                                && ((!cleanTarget.isEmpty() && cleanTarget.equals(aPkg)) || isTrackedAssistantPackage(aPkg))) {
                            List<String> candidates = new ArrayList<>();
                            collectVisibleNodeTexts(activeRoot, candidates, new int[]{400});
                            observeAssistantCandidates(aPkg, candidates);
                        }
                    } finally {
                        recycleNodeQuietly(activeRoot);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return getObservedAssistantReply();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        CountDownLatch latch = connectLatch;
        if (latch != null) latch.countDown();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs != null && pkgCs.length() > 0) {
            String pkg = pkgCs.toString();
            if (!"io.github.shellmind".equals(pkg)) {
                String prevPkg = lastForegroundPackage;
                lastForegroundPackage = pkg;
                if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                        && !pkg.equals(prevPkg)) {
                    AutoStealthGuard.onForegroundAppObserved(this, pkg);
                }
            }
            if (isTrackedAssistantPackage(pkg)) {
                List<String> candidates = new ArrayList<>();
                List<CharSequence> texts = event.getText();
                if (texts != null) {
                    for (CharSequence c : texts) {
                        if (c != null && c.length() > 0) {
                            candidates.add(c.toString());
                        }
                    }
                }
                CharSequence desc = event.getContentDescription();
                if (desc != null && desc.length() > 0) {
                    candidates.add(desc.toString());
                }
                AccessibilityNodeInfo source = null;
                try {
                    source = event.getSource();
                    if (source != null) {
                        collectVisibleNodeTexts(source, candidates, new int[]{120});
                    }
                } catch (Throwable ignored) {
                } finally {
                    recycleNodeQuietly(source);
                }
                if (candidates.isEmpty()) {
                    sampleKnownAssistantWindowReply(pkg);
                } else {
                    observeAssistantCandidates(pkg, candidates);
                }
            }
            if (selfUpdateAssistArmed && isSystemPackageInstallerPackage(pkg)) {
                handleControlledSelfUpdateInstallerEvent(pkg);
            }
        }
    }

    private void handleControlledSelfUpdateInstallerEvent(String installerPkg) {
        if (!isSelfUpdateInstallAssistArmed()) return;
        long now = System.currentTimeMillis();
        synchronized (SELF_UPDATE_ASSIST_LOCK) {
            if (!selfUpdateAssistArmed) return;
            if (now > selfUpdateDeadlineMs) {
                // 超时立即退出监控
                disarmSelfUpdateInstallAssist("timeout");
                return;
            }
            if (selfUpdateClickCount >= MAX_SELF_UPDATE_CLICKS_PER_SESSION) {
                disarmSelfUpdateInstallAssist("max_clicks_reached");
                return;
            }
            if (now - selfUpdateLastClickAtMs < SELF_UPDATE_CLICK_COOLDOWN_MS) {
                return;
            }
        }
        // 绝不绕过支付/密码敏感窗口红线
        if (scanSensitiveAcrossAllWindows() != null) {
            disarmSelfUpdateInstallAssist("sensitive_screen_blocked");
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            try { root.refresh(); } catch (Throwable ignored) {}
            String rootPkg = root.getPackageName() != null ? root.getPackageName().toString() : installerPkg;
            if (!isSystemPackageInstallerPackage(rootPkg)) return;

            List<String> allTexts = new ArrayList<>();
            collectVisibleNodeTexts(root, allTexts, new int[]{240});
            StringBuilder joined = new StringBuilder();
            for (String s : allTexts) {
                if (joined.length() > 0) joined.append(' ');
                joined.append(s);
            }
            // 硬门控：仅确认当前安装器界面明确属于 ShellMind 本身
            if (!windowTextTargetsShellMind(joined.toString())) {
                return;
            }

            AccessibilityNodeInfo matchedBtn = findControlledSelfUpdateButtonNode(root, new int[]{260});
            if (matchedBtn == null) return;
            try {
                String label = matchedBtn.getText() != null && matchedBtn.getText().length() > 0
                        ? matchedBtn.getText().toString().trim()
                        : (matchedBtn.getContentDescription() != null
                                ? matchedBtn.getContentDescription().toString().trim() : "");
                String actionKind = matchControlledSelfUpdateButtonAction(label);
                if (actionKind.isEmpty()) return;

                boolean clicked = clickNodeOrClickableParent(matchedBtn);
                if (!clicked) return;

                SelfUpdateAssistCallback cb;
                synchronized (SELF_UPDATE_ASSIST_LOCK) {
                    selfUpdateLastClickAtMs = System.currentTimeMillis();
                    selfUpdateClickCount++;
                    cb = selfUpdateCallback;
                }
                if (cb != null) {
                    try {
                        cb.onAssistStep(actionKind, "已受控确认系统安装器按钮「" + label + "」");
                    } catch (Throwable ignored) {}
                }
                if ("finish_open".equals(actionKind)) {
                    // 安装完成并已点击「打开 / 完成」，立刻自动退出监控
                    disarmSelfUpdateInstallAssist("completed");
                }
            } finally {
                if (matchedBtn != root) {
                    recycleNodeQuietly(matchedBtn);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            recycleNodeQuietly(root);
        }
    }

    private AccessibilityNodeInfo findControlledSelfUpdateButtonNode(AccessibilityNodeInfo node, int[] budget) {
        if (node == null || budget[0] <= 0) return null;
        budget[0]--;
        if (!node.isVisibleToUser() || !node.isEnabled() || node.isPassword()) return null;

        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        String matchedAction = matchControlledSelfUpdateButtonAction(!text.isEmpty() ? text : desc);
        if (!matchedAction.isEmpty()) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo hit = findControlledSelfUpdateButtonNode(child, budget);
            if (hit != null) {
                if (hit != child) recycleNodeQuietly(child);
                return hit;
            }
            recycleNodeQuietly(child);
        }
        return null;
    }

    private boolean clickNodeOrClickableParent(AccessibilityNodeInfo target) {
        if (target == null || target.isPassword()) return false;
        if (target.isClickable() && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true;
        }
        List<AccessibilityNodeInfo> parents = new ArrayList<>();
        try {
            AccessibilityNodeInfo cur = target.getParent();
            int depth = 0;
            while (cur != null && depth < 4) {
                parents.add(cur);
                if (cur.isClickable() && cur.isEnabled() && !cur.isPassword()) {
                    return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                cur = cur.getParent();
                depth++;
            }
            return false;
        } finally {
            recycleNodeListQuietly(parents, null);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event != null
                && event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                && event.getAction() == KeyEvent.ACTION_DOWN
                && CommandCoordinator.isAgentLoopRunning()) {
            CommandCoordinator.requestEmergencyStop(this, "检测到物理音量下键硬件急停");
            return true; // 仅在自动化循环运行中拦截一次用于急停，平时绝不影响正常调音量
        }
        return super.onKeyEvent(event);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        disarmSelfUpdateInstallAssist("service_destroyed");
        if (instance == this) {
            instance = null;
        }
        synchronized (gestureThreadLock) {
            if (gestureCallbackThread != null) {
                try { gestureCallbackThread.quitSafely(); } catch (Throwable ignored) {}
                gestureCallbackThread = null;
            }
            gestureCallbackHandler = null;
        }
        super.onDestroy();
    }

    public static class SemanticDump {
        public final String packageName;
        public final boolean sensitive;
        public final String sensitiveReason;
        public final JSONArray nodes;

        public SemanticDump(String packageName, boolean sensitive, String sensitiveReason, JSONArray nodes) {
            this.packageName = packageName;
            this.sensitive = sensitive;
            this.sensitiveReason = sensitiveReason;
            this.nodes = nodes;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("package", packageName);
                o.put("sensitive", sensitive);
                if (sensitive) {
                    o.put("warning", "触发物理安全收束：" + sensitiveReason + "。已禁止自动化点击，请交由用户本人操作。");
                } else {
                    o.put("nodeCount", nodes.length());
                    o.put("nodes", nodes);
                }
            } catch (Exception ignored) {}
            return o;
        }
    }

    public List<AccessibilityWindowInfo> getWindowsForDisplay(int targetDisplayId) {
        if (targetDisplayId >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                SparseArray<List<AccessibilityWindowInfo>> byDisplay = getWindowsOnAllDisplays();
                if (byDisplay != null) {
                    List<AccessibilityWindowInfo> list = byDisplay.get(targetDisplayId);
                    if (list != null) return list;
                }
            } catch (Throwable ignored) {}
        }
        if (targetDisplayId <= 0) {
            List<AccessibilityWindowInfo> list = getWindows();
            return list != null ? list : new ArrayList<>();
        }
        return new ArrayList<>();
    }

    public String[] evaluateGuardAcrossDisplay(int targetDisplayId) {
        String[] details = evaluateDisplayGuardDetails(targetDisplayId);
        return new String[]{details[0], details[1]};
    }

    static String classifyOwnWindowPasswordField(boolean visibleToUser, boolean isPassword) {
        return (visibleToUser && isPassword) ? "检测到密码输入框 (isPassword=true)" : null;
    }

    private String scanSelfWindowForPassword(AccessibilityNodeInfo node, int[] budget) {
        if (node == null || budget[0] <= 0) return null;
        budget[0]--;
        if (!node.isVisibleToUser()) return null;
        String hit = classifyOwnWindowPasswordField(true, node.isPassword());
        if (hit != null) {
            return hit;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                String childHit = scanSelfWindowForPassword(child, budget);
                if (childHit != null) return childHit;
            } finally {
                recycleNodeQuietly(child);
            }
        }
        return null;
    }

    private String[] evaluateDisplayGuardDetails(int targetDisplayId) {
        List<AccessibilityWindowInfo> windows = getWindowsForDisplay(targetDisplayId);
        boolean[] hints = new boolean[]{false, false}; // [0]=hasLoginOrCaptcha, [1]=hasPaymentButton
        if (windows.isEmpty() && targetDisplayId <= 0) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                try {
                    try { root.refresh(); } catch (Throwable ignored) {}
                    String pkg = root.getPackageName() != null ? root.getPackageName().toString() : lastForegroundPackage;
                    if ("io.github.shellmind".equals(pkg)) {
                        String selfPwd = scanSelfWindowForPassword(root, new int[]{1800});
                        if (selfPwd != null) {
                            return new String[]{"payment_blocked", selfPwd, "false", "false"};
                        }
                        return new String[]{"normal", "", "false", "false"};
                    }
                    if (!pkg.isEmpty() && ConfigManager.isPackageBlacklisted(this, pkg)) {
                        return new String[]{"payment_blocked", "当前应用位于隐私黑名单 (" + pkg + ")", "false", "false"};
                    }
                    int[] budget = new int[]{1800};
                    String[] res = new String[]{"normal", ""};
                    scanNodeForGuard(root, budget, res, hints);
                    return new String[]{res[0], res[1], String.valueOf(hints[0]), String.valueOf(hints[1])};
                } finally {
                    recycleNodeQuietly(root);
                }
            }
            return new String[]{"normal", "", "false", "false"};
        }
        String[] res = new String[]{"normal", ""};
        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            AccessibilityNodeInfo wRoot = win.getRoot();
            if (wRoot == null) continue;
            try {
                try { wRoot.refresh(); } catch (Throwable ignored) {}
                String wPkg = wRoot.getPackageName() != null ? wRoot.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(wPkg)) {
                    String selfPwd = scanSelfWindowForPassword(wRoot, new int[]{1800});
                    if (selfPwd != null) {
                        return new String[]{"payment_blocked", selfPwd, String.valueOf(hints[0]), String.valueOf(hints[1])};
                    }
                    continue;
                }
                if (!wPkg.isEmpty() && ConfigManager.isPackageBlacklisted(this, wPkg)) {
                    return new String[]{"payment_blocked", "当前窗口属于隐私黑名单应用 (" + wPkg + ")",
                            String.valueOf(hints[0]), String.valueOf(hints[1])};
                }
                int[] budget = new int[]{1800};
                scanNodeForGuard(wRoot, budget, res, hints);
                if ("payment_blocked".equals(res[0])) {
                    return new String[]{res[0], res[1], String.valueOf(hints[0]), String.valueOf(hints[1])};
                }
            } finally {
                recycleNodeQuietly(wRoot);
            }
        }
        return new String[]{res[0], res[1], String.valueOf(hints[0]), String.valueOf(hints[1])};
    }

    private void scanNodeForGuard(AccessibilityNodeInfo node, int[] budget, String[] outGuard, boolean[] outHints) {
        if (node == null || budget[0] <= 0) return;
        budget[0]--;
        if (!node.isVisibleToUser()) return;
        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        String combined = (text + " " + desc).trim();
        if (isCaptchaOrLoginText(combined)) {
            outHints[0] = true;
        }
        if (isPaymentConfirmText(text) || isPaymentConfirmText(desc)) {
            outHints[1] = true;
        }
        String cls = classifyGuardState(node.isPassword(), combined);
        if ("payment_blocked".equals(cls)) {
            outGuard[0] = "payment_blocked";
            outGuard[1] = node.isPassword() ? "检测到密码输入框 (isPassword=true)" : ("检测到支付/密码敏感元素: " + combined);
            return;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                scanNodeForGuard(child, budget, outGuard, outHints);
            } finally {
                recycleNodeQuietly(child);
            }
            if ("payment_blocked".equals(outGuard[0])) return;
        }
    }

    public JSONObject dumpDisplaySnapshotJson(int targetDisplayId, String preferPkg, int maxNodes) {
        JSONObject out = new JSONObject();
        List<AccessibilityNodeInfo> targetRoots = new ArrayList<>();
        try {
            out.put("displayId", targetDisplayId);
            String[] guard = evaluateDisplayGuardDetails(targetDisplayId);
            String guardState = guard[0];
            String guardReason = guard[1];
            boolean hasLoginOrCaptcha = Boolean.parseBoolean(guard[2]);
            boolean hasPaymentButton = Boolean.parseBoolean(guard[3]);
            out.put("guardState", guardState);
            out.put("loginOrCaptchaHint", hasLoginOrCaptcha);
            out.put("hasPaymentButton", hasPaymentButton);
            if (!guardReason.isEmpty()) out.put("guardReason", guardReason);

            List<AccessibilityWindowInfo> windows = getWindowsForDisplay(targetDisplayId);
            String activePkg = "";

            for (AccessibilityWindowInfo win : windows) {
                if (win == null) continue;
                AccessibilityNodeInfo r = win.getRoot();
                if (r == null) continue;
                String pkg = r.getPackageName() != null ? r.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(pkg) && windows.size() > 1) {
                    recycleNodeQuietly(r);
                    continue;
                }
                if (preferPkg != null && !preferPkg.isEmpty() && !preferPkg.equals(pkg)) {
                    recycleNodeQuietly(r);
                    continue;
                }
                targetRoots.add(r);
                if (activePkg.isEmpty() && !pkg.isEmpty()) activePkg = pkg;
            }
            if (targetRoots.isEmpty()) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo r = win.getRoot();
                    if (r == null) continue;
                    String pkg = r.getPackageName() != null ? r.getPackageName().toString() : "";
                    if ("io.github.shellmind".equals(pkg) && windows.size() > 1) {
                        recycleNodeQuietly(r);
                        continue;
                    }
                    targetRoots.add(r);
                    if (activePkg.isEmpty() && !pkg.isEmpty()) activePkg = pkg;
                }
            }
            if (targetRoots.isEmpty() && targetDisplayId <= 0) {
                AccessibilityNodeInfo r = getRootInActiveWindow();
                if (r != null) {
                    targetRoots.add(r);
                    if (r.getPackageName() != null) activePkg = r.getPackageName().toString();
                }
            }
            out.put("package", activePkg);

            if ("payment_blocked".equals(guardState)) {
                if (targetDisplayId == Display.DEFAULT_DISPLAY) {
                    lastScreenSensitive = true;
                }
                out.put("adCandidates", new JSONArray());
                out.put("nodeCount", 0);
                out.put("nodes", new JSONArray());
                out.put("warning", "触发支付/密码安全停机：" + guardReason + "，已禁止自动化操作。");
                return out;
            }
            if (targetDisplayId == Display.DEFAULT_DISPLAY) {
                lastScreenSensitive = false;
            }

            List<JSONObject> nodes = new ArrayList<>();
            JSONArray adCandidates = new JSONArray();
            int limit = Math.max(20, Math.min(140, maxNodes));
            int[] visitBudget = new int[]{2000};
            for (AccessibilityNodeInfo r : targetRoots) {
                try { r.refresh(); } catch (Throwable ignored) {}
                traverseDeepNode(r, nodes, adCandidates, limit, visitBudget);
            }
            JSONArray nodesArr = new JSONArray();
            for (JSONObject n : nodes) nodesArr.put(n);
            out.put("adCandidates", adCandidates);
            out.put("nodeCount", nodesArr.length());
            out.put("nodes", nodesArr);
        } catch (Throwable t) {
            try { out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            recycleNodeListQuietly(targetRoots, null);
        }
        return out;
    }

    private void traverseDeepNode(
            AccessibilityNodeInfo node,
            List<JSONObject> out,
            JSONArray adCandidates,
            int limit,
            int[] visitBudget
    ) {
        if (node == null || visitBudget[0] <= 0) return;
        visitBudget[0]--;
        if (!node.isVisibleToUser()) return;

        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        boolean clickable = node.isClickable();
        boolean editable = node.isEditable();
        boolean scrollable = node.isScrollable();
        String viewId = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
        int slash = viewId.indexOf(":id/");
        if (slash > 0) viewId = viewId.substring(slash + 4);

        Rect rect = new Rect();
        node.getBoundsInScreen(rect);

        if ((clickable || editable || !text.isEmpty() || !desc.isEmpty())
                && rect.width() > 2 && rect.height() > 2) {
            try {
                if (adCandidates.length() < 8 && isAdSkipCandidate(text, desc, viewId, clickable)) {
                    JSONObject ad = new JSONObject();
                    if (!text.isEmpty()) ad.put("text", text);
                    if (!desc.isEmpty()) ad.put("desc", desc);
                    if (!viewId.isEmpty()) ad.put("id", viewId);
                    ad.put("cx", rect.centerX());
                    ad.put("cy", rect.centerY());
                    adCandidates.put(ad);
                }
                if (out.size() < limit) {
                    JSONObject item = new JSONObject();
                    if (!text.isEmpty()) item.put("text", text.length() > 60 ? text.substring(0, 60) : text);
                    if (!desc.isEmpty() && !desc.equals(text)) item.put("desc", desc.length() > 40 ? desc.substring(0, 40) : desc);
                    if (!viewId.isEmpty()) item.put("id", viewId);
                    if (clickable) item.put("click", true);
                    if (editable) item.put("edit", true);
                    if (scrollable) item.put("scroll", true);
                    item.put("cx", rect.centerX());
                    item.put("cy", rect.centerY());
                    item.put("bounds", rect.left + "," + rect.top + "," + rect.right + "," + rect.bottom);
                    out.add(item);
                }
            } catch (Exception ignored) {}
        }

        int count = node.getChildCount();
        for (int i = 0; i < count && visitBudget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                traverseDeepNode(child, out, adCandidates, limit, visitBudget);
            } finally {
                recycleNodeQuietly(child);
            }
        }
    }

    /**
     * Action-level click red-line check: returns true if (x, y) on displayId lands on a visible
     * payment confirmation button (or "提交订单" when active "免密" is present in the same window).
     */
    public boolean isPointOnPaymentConfirmButton(int displayId, int x, int y) {
        if (x < 0 || y < 0) return false;
        List<AccessibilityWindowInfo> windows = getWindowsForDisplay(displayId);
        if (windows.isEmpty() && displayId <= 0) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(pkg)) return false;
                boolean hasNoPin = windowContainsActiveNoPin(root, new int[]{1200});
                return nodeAtPointIsPaymentConfirm(root, x, y, hasNoPin, new int[]{1500});
            } finally {
                recycleNodeQuietly(root);
            }
        }
        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            AccessibilityNodeInfo wRoot = win.getRoot();
            if (wRoot == null) continue;
            try {
                String wPkg = wRoot.getPackageName() != null ? wRoot.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(wPkg)) continue;
                boolean hasNoPin = windowContainsActiveNoPin(wRoot, new int[]{1200});
                if (nodeAtPointIsPaymentConfirm(wRoot, x, y, hasNoPin, new int[]{1500})) {
                    return true;
                }
            } finally {
                recycleNodeQuietly(wRoot);
            }
        }
        return false;
    }

    private static boolean windowContainsActiveNoPin(AccessibilityNodeInfo node, int[] budget) {
        if (node == null || budget[0] <= 0) return false;
        budget[0]--;
        if (!node.isVisibleToUser()) return false;
        CharSequence t = node.getText();
        if (t != null) {
            String ts = t.toString();
            if (ts.contains("免密") && !isBenignNoPinMention(ts)) return true;
        }
        CharSequence d = node.getContentDescription();
        if (d != null) {
            String ds = d.toString();
            if (ds.contains("免密") && !isBenignNoPinMention(ds)) return true;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (windowContainsActiveNoPin(child, budget)) return true;
            } finally {
                recycleNodeQuietly(child);
            }
        }
        return false;
    }

    private static boolean isNodePaymentConfirm(AccessibilityNodeInfo node, boolean windowHasNoPin) {
        if (node == null) return false;
        if (node.isPassword()) return true;
        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        String combined = (text + " " + desc).trim();
        if (isPaymentConfirmText(text) || isPaymentConfirmText(desc)) {
            return true;
        }
        if ("payment_blocked".equals(classifyGuardState(false, combined))) {
            return true;
        }
        return windowHasNoPin && (text.contains("提交订单") || desc.contains("提交订单"));
    }

    private static boolean subtreeHasPaymentConfirm(AccessibilityNodeInfo node, boolean windowHasNoPin, int[] budget) {
        if (node == null || budget[0] <= 0 || !node.isVisibleToUser()) return false;
        budget[0]--;
        if (isNodePaymentConfirm(node, windowHasNoPin)) return true;
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (subtreeHasPaymentConfirm(child, windowHasNoPin, budget)) return true;
            } finally {
                recycleNodeQuietly(child);
            }
        }
        return false;
    }

    private static boolean nodeAtPointIsPaymentConfirm(
            AccessibilityNodeInfo node, int x, int y, boolean windowHasNoPin, int[] budget
    ) {
        if (node == null || budget[0] <= 0 || !node.isVisibleToUser()) return false;
        budget[0]--;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.width() > 0 && bounds.height() > 0) {
            Rect hitRect = new Rect(bounds);
            hitRect.inset(-6, -6);
            if (hitRect.contains(x, y)) {
                if (isNodePaymentConfirm(node, windowHasNoPin)) {
                    return true;
                }
                if (node.isClickable() && bounds.height() <= 600
                        && subtreeHasPaymentConfirm(node, windowHasNoPin, new int[]{64})) {
                    return true;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (nodeAtPointIsPaymentConfirm(child, x, y, windowHasNoPin, budget)) {
                    return true;
                }
            } finally {
                recycleNodeQuietly(child);
            }
        }
        return false;
    }

    public boolean clickNodeByTextOnDisplay(int targetDisplayId, String targetText) {
        if (targetText == null || targetText.trim().isEmpty()
                || isPaymentConfirmText(targetText)
                || "payment_blocked".equals(classifyGuardState(false, targetText))) {
            return false;
        }
        String[] guard = evaluateGuardAcrossDisplay(targetDisplayId);
        if (!"normal".equals(guard[0])) return false;

        List<AccessibilityWindowInfo> windows = getWindowsForDisplay(targetDisplayId);
        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            AccessibilityNodeInfo root = win.getRoot();
            if (root == null) continue;
            List<AccessibilityNodeInfo> matches = null;
            try {
                String wPkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(wPkg)) continue;
                boolean hasNoPin = windowContainsActiveNoPin(root, new int[]{1200});
                if (hasNoPin && targetText.contains("提交订单")) continue;
                matches = root.findAccessibilityNodeInfosByText(targetText);
                if (matches == null) continue;
                for (AccessibilityNodeInfo m : matches) {
                    if (m == null || !m.isVisibleToUser() || m.isPassword()) continue;
                    if (isNodePaymentConfirm(m, hasNoPin)
                            || subtreeHasPaymentConfirm(m, hasNoPin, new int[]{64})) {
                        continue;
                    }
                    Rect mRect = new Rect();
                    m.getBoundsInScreen(mRect);
                    if (mRect.width() > 0 && mRect.height() > 0
                            && isPointOnPaymentConfirmButton(targetDisplayId, mRect.centerX(), mRect.centerY())) {
                        continue;
                    }
                    List<AccessibilityNodeInfo> climbedParents = new ArrayList<>();
                    try {
                        AccessibilityNodeInfo clickable = m;
                        int depth = 0;
                        while (clickable != null && !clickable.isClickable() && depth < 5) {
                            AccessibilityNodeInfo parent = clickable.getParent();
                            if (parent != null) climbedParents.add(parent);
                            clickable = parent;
                            depth++;
                        }
                        Rect cRect = new Rect();
                        if (clickable != null) {
                            clickable.getBoundsInScreen(cRect);
                        }
                        // 点击父容器前强制递归检查整个子树是否含支付确认/密码节点，彻底堵死兄弟节点绕过
                        if (clickable != null && clickable.isClickable() && !clickable.isPassword()
                                && !isNodePaymentConfirm(clickable, hasNoPin)
                                && !subtreeHasPaymentConfirm(clickable, hasNoPin, new int[]{64})) {
                            if (cRect.width() > 0 && cRect.height() > 0
                                    && isPointOnPaymentConfirmButton(targetDisplayId, cRect.centerX(), cRect.centerY())) {
                                continue;
                            }
                            if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                        } else if (clickable != null && clickable != m
                                && subtreeHasPaymentConfirm(clickable, hasNoPin, new int[]{64})) {
                            continue;
                        }
                        Rect tapRect = (mRect.width() > 0 && mRect.height() > 0) ? mRect : cRect;
                        if (tapRect.width() > 0 && tapRect.height() > 0
                                && !isPointOnPaymentConfirmButton(targetDisplayId, tapRect.centerX(), tapRect.centerY())) {
                            if (dispatchTapOnDisplay(targetDisplayId, tapRect.centerX(), tapRect.centerY())) {
                                return true;
                            }
                        }
                    } finally {
                        recycleNodeListQuietly(climbedParents, null);
                    }
                }
            } finally {
                recycleNodeListQuietly(matches, null);
                recycleNodeQuietly(root);
            }
        }
        return targetDisplayId <= 0 && clickNodeByText(targetText, "界面操作");
    }

    public boolean inputTextOnDisplay(int targetDisplayId, String text) {
        if (text == null) return false;
        String[] guard = evaluateGuardAcrossDisplay(targetDisplayId);
        if (!"normal".equals(guard[0])) return false;

        List<AccessibilityWindowInfo> windows = getWindowsForDisplay(targetDisplayId);
        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            AccessibilityNodeInfo root = win.getRoot();
            if (root == null) continue;
            AccessibilityNodeInfo target = null;
            try {
                String wPkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if ("io.github.shellmind".equals(wPkg)) continue;
                AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focused != null && focused.isEditable()) {
                    target = focused;
                } else {
                    recycleNodeQuietly(focused);
                    target = findFirstEditable(root);
                }
                if (target != null && !target.isPassword()) {
                    Rect r = new Rect();
                    target.getBoundsInScreen(r);
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                    if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true;
                    if (r.width() > 0 && r.height() > 0
                            && dispatchTapOnDisplay(targetDisplayId, r.centerX(), r.centerY())) {
                        try { Thread.sleep(120); } catch (InterruptedException ignored) {}
                        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true;
                    }
                }
            } finally {
                if (target != null && target != root) recycleNodeQuietly(target);
                recycleNodeQuietly(root);
            }
        }
        return targetDisplayId <= 0 && inputTextIntoEditable(text);
    }

    public String scanSensitiveAcrossAllWindows() {
        String[] guard = evaluateDisplayGuardDetails(Display.DEFAULT_DISPLAY);
        if ("payment_blocked".equals(guard[0])) {
            lastScreenSensitive = true;
            return (guard[1] != null && !guard[1].isEmpty()) ? guard[1] : "检测到支付/密码敏感界面";
        }
        lastScreenSensitive = false;
        return null;
    }

    public SemanticDump dumpSemanticTree(int maxNodes) {
        String sensitiveReason = scanSensitiveAcrossAllWindows();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new SemanticDump(lastForegroundPackage, sensitiveReason != null,
                    sensitiveReason != null ? sensitiveReason : "", new JSONArray());
        }
        try {
            String pkg = root.getPackageName() != null ? root.getPackageName().toString() : lastForegroundPackage;
            lastForegroundPackage = pkg;

            if (sensitiveReason != null) {
                lastScreenSensitive = true;
                return new SemanticDump(pkg, true, sensitiveReason, new JSONArray());
            }

            List<JSONObject> collected = new ArrayList<>();
            traverseNode(root, collected, Math.max(15, Math.min(120, maxNodes)));

            lastScreenSensitive = false;
            JSONArray arr = new JSONArray();
            for (JSONObject item : collected) arr.put(item);
            return new SemanticDump(pkg, false, "", arr);
        } finally {
            recycleNodeQuietly(root);
        }
    }

    private void traverseNode(
            AccessibilityNodeInfo node,
            List<JSONObject> out,
            int limit
    ) {
        if (node == null || out.size() >= limit) return;
        if (!node.isVisibleToUser()) return;

        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        boolean clickable = node.isClickable();
        boolean editable = node.isEditable();
        boolean scrollable = node.isScrollable();
        String viewId = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
        int slash = viewId.indexOf(":id/");
        if (slash > 0) viewId = viewId.substring(slash + 4);

        Rect rect = new Rect();
        node.getBoundsInScreen(rect);

        if ((clickable || editable || !text.isEmpty() || !desc.isEmpty())
                && rect.width() > 2 && rect.height() > 2) {
            try {
                JSONObject item = new JSONObject();
                if (!text.isEmpty()) item.put("text", text.length() > 60 ? text.substring(0, 60) : text);
                if (!desc.isEmpty() && !desc.equals(text)) item.put("desc", desc.length() > 40 ? desc.substring(0, 40) : desc);
                if (!viewId.isEmpty()) item.put("id", viewId);
                if (clickable) item.put("click", true);
                if (editable) item.put("edit", true);
                if (scrollable) item.put("scroll", true);
                item.put("cx", rect.centerX());
                item.put("cy", rect.centerY());
                item.put("bounds", rect.left + "," + rect.top + "," + rect.right + "," + rect.bottom);
                out.add(item);
            } catch (Exception ignored) {}
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                traverseNode(child, out, limit);
            } finally {
                recycleNodeQuietly(child);
            }
            if (out.size() >= limit) return;
        }
    }

    public boolean clickNodeByText(String targetText, String stepLabel) {
        if (targetText == null || targetText.trim().isEmpty()
                || isPaymentConfirmText(targetText)
                || "payment_blocked".equals(classifyGuardState(false, targetText))
                || scanSensitiveAcrossAllWindows() != null) {
            return false;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        List<AccessibilityNodeInfo> matches = null;
        try {
            boolean hasNoPin = windowContainsActiveNoPin(root, new int[]{1200});
            if (hasNoPin && targetText.contains("提交订单")) return false;
            matches = root.findAccessibilityNodeInfosByText(targetText);
            if (matches == null || matches.isEmpty()) return false;

            for (AccessibilityNodeInfo m : matches) {
                if (m == null || !m.isVisibleToUser() || m.isPassword()) continue;
                if (isNodePaymentConfirm(m, hasNoPin)
                        || subtreeHasPaymentConfirm(m, hasNoPin, new int[]{64})) {
                    continue;
                }
                Rect r = new Rect();
                m.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0
                        && isPointOnPaymentConfirmButton(Display.DEFAULT_DISPLAY, r.centerX(), r.centerY())) {
                    continue;
                }
                List<AccessibilityNodeInfo> climbedParents = new ArrayList<>();
                try {
                    AccessibilityNodeInfo clickable = m;
                    int depth = 0;
                    while (clickable != null && !clickable.isClickable() && depth < 5) {
                        AccessibilityNodeInfo parent = clickable.getParent();
                        if (parent != null) climbedParents.add(parent);
                        clickable = parent;
                        depth++;
                    }
                    // 点击父容器前强制递归检查整个子树是否包含支付确认/输入密码节点，彻底堵死父容器绕过
                    if (clickable != null && (clickable.isPassword()
                            || isNodePaymentConfirm(clickable, hasNoPin)
                            || subtreeHasPaymentConfirm(clickable, hasNoPin, new int[]{64}))) {
                        continue;
                    }
                    if (clickable != null && clickable.isClickable() && !clickable.isPassword()) {
                        Rect cRect = new Rect();
                        clickable.getBoundsInScreen(cRect);
                        if (cRect.width() > 0 && cRect.height() > 0
                                && isPointOnPaymentConfirmButton(Display.DEFAULT_DISPLAY, cRect.centerX(), cRect.centerY())) {
                            continue;
                        }
                        OverlayHudManager.showTargetHalo(this, r, "点击「" + targetText + "」", stepLabel);
                        return clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    }
                    if (r.width() > 0 && r.height() > 0) {
                        return dispatchTap(r.centerX(), r.centerY(), r, "点击「" + targetText + "」", stepLabel);
                    }
                } finally {
                    recycleNodeListQuietly(climbedParents, null);
                }
            }
            return false;
        } finally {
            recycleNodeListQuietly(matches, null);
            recycleNodeQuietly(root);
        }
    }

    public boolean inputTextIntoEditable(String text) {
        if (scanSensitiveAcrossAllWindows() != null) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo target = null;
        try {
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused != null && focused.isEditable()) {
                target = focused;
            } else {
                recycleNodeQuietly(focused);
                target = findFirstEditable(root);
            }
            if (target != null && !target.isPassword()) {
                Rect r = new Rect();
                target.getBoundsInScreen(r);
                OverlayHudManager.showTargetHalo(this, r, "填入文本", text.length() > 16 ? text.substring(0, 16) + "…" : text);
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                Bundle args = new Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            }
            return false;
        } finally {
            if (target != null && target != root) recycleNodeQuietly(target);
            recycleNodeQuietly(root);
        }
    }

    public boolean pasteIntoFocusedNode() {
        if (scanSensitiveAcrossAllWindows() != null) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo target = null;
        try {
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused != null && focused.isEditable()) {
                target = focused;
            } else {
                recycleNodeQuietly(focused);
                target = findFirstEditable(root);
            }
            if (target != null && !target.isPassword()) {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                return target.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            }
            return false;
        } finally {
            if (target != null && target != root) recycleNodeQuietly(target);
            recycleNodeQuietly(root);
        }
    }

    private AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node) {
        if (node == null || !node.isVisibleToUser()) return null;
        if (node.isEditable() && !node.isPassword()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo hit = findFirstEditable(child);
            if (hit != null) {
                if (hit != child) recycleNodeQuietly(child);
                return hit;
            }
            recycleNodeQuietly(child);
        }
        return null;
    }

    public enum ImeClickResult {
        CLICKED,
        NO_IME_WINDOW,
        NO_VOICE_BUTTON,
        CANCELLED
    }

    /**
     * 可见输入法窗口矩形边界（纯 Java 数据类，便于 JVM 单测）。
     */
    public static final class ImeBounds {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public ImeBounds(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int width() {
            return right - left;
        }

        public int height() {
            return bottom - top;
        }

        public boolean isValid() {
            return width() >= 100 && height() >= 80 && right > 0 && bottom > 0;
        }

        public boolean containsBounds(int l, int t, int r, int b) {
            if (!isValid() || r <= l || b <= t) return false;
            int cx = (l + r) / 2;
            int cy = (t + b) / 2;
            return cx >= left - 4 && cx <= right + 4 && cy >= top - 4 && cy <= bottom + 4;
        }
    }

    /**
     * 输入法窗口内候选控件快照（纯 Java 数据类，跨讯飞/搜狗/百度/微信/Gboard 通用语义匹配）。
     */
    public static final class ImeNodeCandidate {
        public final String text;
        public final String contentDescription;
        public final String tooltipText;
        public final String viewIdResourceName;
        public final boolean visibleToUser;
        public final boolean clickable;
        public final boolean enabled;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public ImeNodeCandidate(
                String text,
                String contentDescription,
                String tooltipText,
                String viewIdResourceName,
                boolean visibleToUser,
                boolean clickable,
                boolean enabled,
                int left,
                int top,
                int right,
                int bottom
        ) {
            this.text = text != null ? text : "";
            this.contentDescription = contentDescription != null ? contentDescription : "";
            this.tooltipText = tooltipText != null ? tooltipText : "";
            this.viewIdResourceName = viewIdResourceName != null ? viewIdResourceName : "";
            this.visibleToUser = visibleToUser;
            this.clickable = clickable;
            this.enabled = enabled;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int centerX() {
            return (left + right) / 2;
        }

        public int centerY() {
            return (top + bottom) / 2;
        }
    }

    /**
     * 跨主流中文输入法（讯飞 / 搜狗 / 百度 / 微信输入法 / Gboard）安全语义语音键匹配器：
     * - 仅在可见且尺寸有效的 TYPE_INPUT_METHOD 窗口内工作，绝不盲点历史缓存坐标；
     * - 同时核对 contentDescription / text / tooltipText / viewIdResourceName；
     * - 严格排除设置、表情、清除、关闭、收起、语音包、播报等误匹配按钮。
     */
    public static final class ImeVoiceNodeMatcher {
        private static final String[] STRONG_VOICE_PHRASES = {
                "语音输入", "语音转文字", "长按说话", "点击说话", "按住说话",
                "voice input", "voice typing", "speech input", "dictation"
        };
        private static final String[] GENERAL_VOICE_TOKENS = {
                "语音", "麦克风", "话筒", "voice", "speech", "microphone", "mic", "audio", "asr"
        };
        private static final String[] EXCLUDED_TOKENS = {
                "设置", "语音设置", "键盘设置", "皮肤", "主题", "表情", "颜文字", "斗图", "贴纸",
                "清除", "清空", "删除", "退格", "关闭", "收起", "取消", "返回",
                "语音包", "变声", "播报", "朗读", "中/英", "符号", "剪贴板", "商店",
                "settings", "setting", "config", "pref", "emoji", "sticker", "gif",
                "clear", "delete", "backspace", "close", "dismiss", "cancel", "back",
                "tts", "read_aloud", "voice_pack", "voice_setting", "audio_play",
                "clipboard", "symbol", "globe", "theme", "skin"
        };

        public static boolean isExcludedLabel(String combinedLower, String viewIdLower) {
            for (String ex : EXCLUDED_TOKENS) {
                if (combinedLower.contains(ex) || viewIdLower.contains(ex)) {
                    return true;
                }
            }
            return false;
        }

        public static int scoreCandidate(ImeNodeCandidate node, ImeBounds imeWindowBounds) {
            if (node == null || imeWindowBounds == null || !imeWindowBounds.isValid()) return 0;
            if (!node.visibleToUser || !node.enabled) return 0;
            if (!imeWindowBounds.containsBounds(node.left, node.top, node.right, node.bottom)) return 0;

            String descLow = node.contentDescription.trim().toLowerCase(Locale.ROOT);
            String txtLow = node.text.trim().toLowerCase(Locale.ROOT);
            String tipLow = node.tooltipText.trim().toLowerCase(Locale.ROOT);
            String vidLow = node.viewIdResourceName.trim().toLowerCase(Locale.ROOT);
            String combinedLabels = (descLow + " " + txtLow + " " + tipLow).trim();

            if (combinedLabels.isEmpty() && vidLow.isEmpty()) return 0;
            if (isExcludedLabel(combinedLabels, vidLow)) return 0;

            // 过长纯文案（如候选词条或引导长句）不作为语音键点击
            if (txtLow.length() > 14 && descLow.isEmpty() && tipLow.isEmpty()) return 0;

            int score = 0;
            for (String strong : STRONG_VOICE_PHRASES) {
                if (descLow.contains(strong) || tipLow.contains(strong) || txtLow.contains(strong)) {
                    score = Math.max(score, 100);
                    break;
                }
            }
            if (score == 0) {
                for (String tok : GENERAL_VOICE_TOKENS) {
                    if (descLow.contains(tok) || tipLow.contains(tok)
                            || txtLow.equals(tok) || (txtLow.length() <= 6 && txtLow.contains(tok))) {
                        score = Math.max(score, 80);
                        break;
                    }
                }
            }
            if (score == 0 && !vidLow.isEmpty()) {
                int slash = vidLow.lastIndexOf('/');
                String idTail = slash >= 0 ? vidLow.substring(slash + 1) : vidLow;
                if (idTail.contains("voice") || idTail.contains("speech") || idTail.contains("mic")
                        || idTail.contains("audio") || idTail.contains("asr") || idTail.contains("dictat")) {
                    score = 60;
                }
            }
            if (score > 0 && node.clickable) {
                score += 10;
            }
            return score;
        }

        public static int selectBestIndex(List<ImeNodeCandidate> candidates, ImeBounds imeWindowBounds) {
            if (candidates == null || candidates.isEmpty() || imeWindowBounds == null || !imeWindowBounds.isValid()) {
                return -1;
            }
            int bestIdx = -1;
            int bestScore = 0;
            for (int i = 0; i < candidates.size(); i++) {
                int s = scoreCandidate(candidates.get(i), imeWindowBounds);
                if (s > bestScore) {
                    bestScore = s;
                    bestIdx = i;
                }
            }
            return bestIdx;
        }
    }

    /**
     * 跨输入法安全语义触发：
     * - 仅当存在可见且有效的 TYPE_INPUT_METHOD 窗口且请求令牌仍然有效时工作；
     * - 严禁在无可见输入法窗口时盲点历史缓存坐标；
     * - 仅当语义核验命中且真实点击成功才返回 true。
     */
    public boolean autoTriggerImeVoiceButton() {
        return autoTriggerImeVoiceButtonWithStatus(null) == ImeClickResult.CLICKED;
    }

    public ImeClickResult autoTriggerImeVoiceButtonWithStatus(BooleanSupplier stillValid) {
        if (stillValid != null && !stillValid.getAsBoolean()) {
            return ImeClickResult.CANCELLED;
        }
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows == null || windows.isEmpty()) {
            return ImeClickResult.NO_IME_WINDOW;
        }
        boolean foundVisibleImeWindow = false;
        for (AccessibilityWindowInfo win : windows) {
            if (stillValid != null && !stillValid.getAsBoolean()) {
                return ImeClickResult.CANCELLED;
            }
            if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            Rect winRect = new Rect();
            win.getBoundsInScreen(winRect);
            ImeBounds imeBounds = new ImeBounds(winRect.left, winRect.top, winRect.right, winRect.bottom);
            if (!imeBounds.isValid()) continue;

            AccessibilityNodeInfo root = win.getRoot();
            if (root == null) continue;
            foundVisibleImeWindow = true;

            List<AccessibilityNodeInfo> collectedNodes = new ArrayList<>();
            List<ImeNodeCandidate> candidates = new ArrayList<>();
            AccessibilityNodeInfo parent = null;
            try {
                collectImeCandidates(root, collectedNodes, candidates, 0);
                int bestIdx = ImeVoiceNodeMatcher.selectBestIndex(candidates, imeBounds);
                if (bestIdx >= 0 && bestIdx < collectedNodes.size()) {
                    if (stillValid != null && !stillValid.getAsBoolean()) {
                        return ImeClickResult.CANCELLED;
                    }
                    AccessibilityNodeInfo hit = collectedNodes.get(bestIdx);
                    ImeNodeCandidate cand = candidates.get(bestIdx);
                    if (hit.isClickable() && hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return ImeClickResult.CLICKED;
                    }
                    parent = hit.getParent();
                    if (parent != null && parent.isClickable()
                            && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return ImeClickResult.CLICKED;
                    }
                    Rect hitRect = new Rect(cand.left, cand.top, cand.right, cand.bottom);
                    if (hitRect.width() > 0 && hitRect.height() > 0
                            && imeBounds.containsBounds(hitRect.left, hitRect.top, hitRect.right, hitRect.bottom)) {
                        if (stillValid != null && !stillValid.getAsBoolean()) {
                            return ImeClickResult.CANCELLED;
                        }
                        if (dispatchTap(hitRect.centerX(), hitRect.centerY(), hitRect, "开启输入法语音", "")) {
                            return ImeClickResult.CLICKED;
                        }
                    }
                }
            } finally {
                if (parent != null && parent != root) recycleNodeQuietly(parent);
                for (AccessibilityNodeInfo n : collectedNodes) {
                    if (n != null && n != root) recycleNodeQuietly(n);
                }
                recycleNodeQuietly(root);
            }
        }
        return foundVisibleImeWindow ? ImeClickResult.NO_VOICE_BUTTON : ImeClickResult.NO_IME_WINDOW;
    }

    private void collectImeCandidates(
            AccessibilityNodeInfo node,
            List<AccessibilityNodeInfo> outNodes,
            List<ImeNodeCandidate> outCandidates,
            int depth
    ) {
        if (node == null || depth > 14 || outNodes.size() >= 180) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        String txt = node.getText() != null ? node.getText().toString() : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString() : "";
        String tip = "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.getTooltipText() != null) {
            tip = node.getTooltipText().toString();
        }
        String vid = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
        outNodes.add(node);
        outCandidates.add(new ImeNodeCandidate(
                txt, desc, tip, vid,
                node.isVisibleToUser(),
                node.isClickable(),
                node.isEnabled(),
                r.left, r.top, r.right, r.bottom));

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && outNodes.size() < 180; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectImeCandidates(child, outNodes, outCandidates, depth + 1);
            }
        }
    }

    private Handler ensureGestureCallbackHandler() {
        synchronized (gestureThreadLock) {
            if (gestureCallbackThread == null || !gestureCallbackThread.isAlive()) {
                gestureCallbackThread = new HandlerThread("sm-a11y-gesture-cb");
                gestureCallbackThread.start();
                gestureCallbackHandler = new Handler(gestureCallbackThread.getLooper());
            }
            return gestureCallbackHandler;
        }
    }

    /**
     * 安全手势派发：始终将回调绑定到专用后台 HandlerThread，彻底杜绝 handler=null 投递到主线程叠加 latch.await 造成的自锁；
     * 若调用方位于主线程，异步派发直接返回 accepted，不在主线程同步等待防 ANR。
     */
    private boolean dispatchGestureSafely(GestureDescription gesture, long waitTimeoutMs) {
        if (gesture == null) return false;
        Handler cbHandler = ensureGestureCallbackHandler();
        boolean isMainThread = Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper();
        if (!shouldAwaitGestureLatchOnCurrentThread(isMainThread)) {
            return dispatchGesture(gesture, null, cbHandler);
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = new boolean[]{false};
        boolean accepted = dispatchGesture(gesture,
                new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        ok[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        latch.countDown();
                    }
                }, cbHandler);
        if (!accepted) return false;
        try {
            latch.await(Math.max(200L, waitTimeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return ok[0];
    }

    public boolean dispatchTap(int x, int y, Rect targetBounds, String title, String subtitle) {
        if (x <= 0 || y <= 0 || scanSensitiveAcrossAllWindows() != null
                || isPointOnPaymentConfirmButton(Display.DEFAULT_DISPLAY, x, y)) return false;
        Rect haloRect = (targetBounds != null && targetBounds.width() > 0)
                ? targetBounds : new Rect(x - 36, y - 36, x + 36, y + 36);
        OverlayHudManager.showTargetHalo(this, haloRect, title, subtitle);

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 55);
        return dispatchGestureSafely(new GestureDescription.Builder().addStroke(stroke).build(), 800L);
    }

    public boolean dispatchSwipe(int x1, int y1, int x2, int y2, long durationMs) {
        if (scanSensitiveAcrossAllWindows() != null) return false;
        long clampedMs = Math.max(120L, durationMs);
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, clampedMs);
        return dispatchGestureSafely(new GestureDescription.Builder().addStroke(stroke).build(), clampedMs + 600L);
    }

    public boolean dispatchTapOnDisplay(int displayId, int x, int y) {
        if (x < 0 || y < 0) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && displayId > 0) return false;
        String[] guard = evaluateGuardAcrossDisplay(displayId);
        if (!"normal".equals(guard[0])) return false;
        if (isPointOnPaymentConfirmButton(displayId, x, y)) return false;

        if (displayId == Display.DEFAULT_DISPLAY) {
            OverlayHudManager.showTargetHalo(this, new Rect(x - 36, y - 36, x + 36, y + 36), "点击目标", "");
        }

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 55);
        GestureDescription.Builder builder = new GestureDescription.Builder().addStroke(stroke);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && displayId >= 0) {
            builder.setDisplayId(displayId);
        }
        return dispatchGestureSafely(builder.build(), 800L);
    }

    public boolean dispatchSwipeOnDisplay(int displayId, int x1, int y1, int x2, int y2, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && displayId > 0) return false;
        String[] guard = evaluateGuardAcrossDisplay(displayId);
        if (!"normal".equals(guard[0])) return false;

        long clampedMs = Math.max(120L, durationMs);
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, clampedMs);
        GestureDescription.Builder builder = new GestureDescription.Builder().addStroke(stroke);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && displayId >= 0) {
            builder.setDisplayId(displayId);
        }
        return dispatchGestureSafely(builder.build(), clampedMs + 600L);
    }

    /**
     * Android 11+ (API 30+) 无障碍原生主屏截帧兜底：无需 Shizuku 也可获取主屏画面用于本地离线中文 OCR。
     */
    public String takeMainDisplayScreenshotJpegBase64(int maxSide, int quality) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "";
        }
        if (scanSensitiveAcrossAllWindows() != null) {
            return "";
        }
        int clampedSide = maxSide > 128 ? Math.min(1440, maxSide) : LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX;
        int clampedQ = quality >= 30 ? Math.min(95, quality) : 82;
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] resultHolder = new String[]{""};
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, AppExecutors.io(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    android.hardware.HardwareBuffer hb = null;
                    android.graphics.Bitmap hwBmp = null;
                    android.graphics.Bitmap softBmp = null;
                    try {
                        hb = screenshot.getHardwareBuffer();
                        android.graphics.ColorSpace cs = screenshot.getColorSpace();
                        if (hb != null) {
                            hwBmp = android.graphics.Bitmap.wrapHardwareBuffer(hb, cs);
                            if (hwBmp != null) {
                                softBmp = hwBmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                                if (softBmp != null) {
                                    resultHolder[0] = PrivilegeExecutor.encodeScaledBitmapToJpegBase64(
                                            softBmp, clampedSide, clampedQ);
                                    softBmp = null; // recycled inside encodeScaledBitmapToJpegBase64
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (softBmp != null) {
                            try { softBmp.recycle(); } catch (Throwable ignored) {}
                        }
                        if (hwBmp != null) {
                            try { hwBmp.recycle(); } catch (Throwable ignored) {}
                        }
                        if (hb != null) {
                            try { hb.close(); } catch (Throwable ignored) {}
                        }
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    latch.countDown();
                }
            });
            latch.await(2600L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            return "";
        }
        return resultHolder[0] != null ? resultHolder[0] : "";
    }
}
