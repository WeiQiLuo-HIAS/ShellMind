package io.github.shellmind;

import android.accessibilityservice.AccessibilityService;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.view.WindowMetrics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 统一视觉识字与触控底座 (UnifiedScreenEngine)：
 * 单一真值同时服务前台主屏 (displayId == 0) 与后台虚拟副屏 (displayId > 0)：
 * 1. 统一截帧：副屏走 ImageReader / Shizuku，主屏优先走 Shizuku UserService / Root 内存管道 screencap，
 *    回退 Android 11+ 无障碍 takeScreenshot 与临时文件截屏（读回即删）；
 * 2. 统一看屏：无障碍语义树优先，遇到 0 控件或稀疏节点且非敏感画面时自动启用离线中文 LocalOcrEngine 补齐文字与 [cx, cy] 坐标，
 *    缓存 3 秒同屏 OCR 结果供紧随其后的 click_text 零延迟命中，并对后台副屏连续开屏卡滞自动标出切前台视觉接管建议；
 * 3. 统一触控与粘贴：clickText（无障碍优先 -> OCR 像素坐标自动接管）、tapXy、swipe、scroll、pasteText（支持 KEYCODE_PASTE 279 粘贴长文）、keyEvent
 *    主副屏共用一套实现与支付/密码敏感红线。
 */
public final class UnifiedScreenEngine {

    public static final int OCR_FALLBACK_MIN_TEXT_NODES = 4;
    public static final int OCR_FALLBACK_MIN_TOTAL_CHARS = 24;
    public static final long OCR_CACHE_TTL_MS = 3000L;
    public static final int SPLASH_STUCK_MAX_OCR_LINES = 2;
    public static final int SPLASH_STUCK_CONSECUTIVE_THRESHOLD = 2;
    public static final long SPLASH_STUCK_WINDOW_MS = 60_000L;
    public static final String FALLBACK_FOREGROUND_VISUAL_OCR = "foreground_visual_ocr";

    public static final String PAYMENT_BLOCKED_MSG =
            "已拦截最终付款扣款点击（价格与页面信息可正常读取），如需付款请交由机主本人确认";

    private static final Pattern NON_ZERO_EXIT_CODE_PATTERN =
            Pattern.compile("(?:退出码\\s*[1-9]\\d*|exit\\s*code\\s*[:=]?\\s*[1-9]\\d*)", Pattern.CASE_INSENSITIVE);

    public interface OptionalA11yTask<T> {
        T run(ShellMindAccessibilityService svc) throws Exception;
    }

    public static final class PackageMeta {
        public final String label;
        public final int category;

        public PackageMeta(String label, int category) {
            this.label = label != null ? label.trim() : "";
            this.category = category;
        }
    }

    public static final class OcrMatch {
        public final int cx;
        public final int cy;
        public final String matchedText;
        public final boolean fromCache;

        public OcrMatch(int cx, int cy, String matchedText, boolean fromCache) {
            this.cx = cx;
            this.cy = cy;
            this.matchedText = matchedText != null ? matchedText : "";
            this.fromCache = fromCache;
        }
    }

    public static final class ActionOutcome {
        public final boolean ok;
        public final boolean blocked;
        public final String via;
        public final String detail;
        public final int x;
        public final int y;

        public ActionOutcome(boolean ok, boolean blocked, String via, String detail, int x, int y) {
            this.ok = ok;
            this.blocked = blocked;
            this.via = via != null ? via : "";
            this.detail = detail != null ? detail : "";
            this.x = x;
            this.y = y;
        }

        public static ActionOutcome success(String via, String detail, int x, int y) {
            return new ActionOutcome(true, false, via, detail, x, y);
        }

        public static ActionOutcome success(String via) {
            return new ActionOutcome(true, false, via, "", -1, -1);
        }

        public static ActionOutcome miss(String detail) {
            return new ActionOutcome(false, false, "miss", detail, -1, -1);
        }

        public static ActionOutcome blocked(String detail) {
            return new ActionOutcome(false, true, "blocked", detail, -1, -1);
        }

        public String formatStepLog() {
            if (blocked) {
                return "BLOCKED" + (detail.isEmpty() ? "" : (" (" + detail + ")"));
            }
            if (!ok) {
                return "MISS" + (detail.isEmpty() ? "" : (" (" + detail + ")"));
            }
            if ("ocr".equals(via) && x >= 0 && y >= 0) {
                return "OK (ocr [" + x + "," + y + "])";
            }
            if (!via.isEmpty() && !"a11y".equals(via)) {
                if (x >= 0 && y >= 0) {
                    return "OK (" + via + " [" + x + "," + y + "])";
                }
                return "OK (" + via + ")";
            }
            return "OK";
        }
    }

    public static final class ScreenSnapshot {
        public final boolean ok;
        public final int displayId;
        public final String packageName;
        public final boolean sensitive;
        public final String guardState;
        public final String guardReason;
        public final int screenWidth;
        public final int screenHeight;
        public final int a11yNodeCount;
        public final boolean ocrFallbackUsed;
        public final LocalOcrEngine.OcrResult ocrResult;
        public final JSONObject treeJson;
        public final String capturedJpegB64;
        public final boolean stuckOnSplash;
        public final String recommendedFallback;
        public final String fallbackHint;
        public final boolean mainScreenOn;
        public final String ocrCaptureError;

        public ScreenSnapshot(
                boolean ok,
                int displayId,
                String packageName,
                boolean sensitive,
                String guardState,
                String guardReason,
                int screenWidth,
                int screenHeight,
                int a11yNodeCount,
                boolean ocrFallbackUsed,
                LocalOcrEngine.OcrResult ocrResult,
                JSONObject treeJson,
                String capturedJpegB64,
                boolean stuckOnSplash,
                String recommendedFallback,
                String fallbackHint
        ) {
            this(ok, displayId, packageName, sensitive, guardState, guardReason, screenWidth, screenHeight,
                    a11yNodeCount, ocrFallbackUsed, ocrResult, treeJson, capturedJpegB64,
                    stuckOnSplash, recommendedFallback, fallbackHint, true, "");
        }

        public ScreenSnapshot(
                boolean ok,
                int displayId,
                String packageName,
                boolean sensitive,
                String guardState,
                String guardReason,
                int screenWidth,
                int screenHeight,
                int a11yNodeCount,
                boolean ocrFallbackUsed,
                LocalOcrEngine.OcrResult ocrResult,
                JSONObject treeJson,
                String capturedJpegB64,
                boolean stuckOnSplash,
                String recommendedFallback,
                String fallbackHint,
                boolean mainScreenOn,
                String ocrCaptureError
        ) {
            this.ok = ok;
            this.displayId = displayId;
            this.packageName = packageName != null ? packageName : "";
            this.sensitive = sensitive;
            this.guardState = (guardState != null && !guardState.isEmpty()) ? guardState : "normal";
            this.guardReason = guardReason != null ? guardReason : "";
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.a11yNodeCount = Math.max(0, a11yNodeCount);
            this.ocrFallbackUsed = ocrFallbackUsed;
            this.ocrResult = ocrResult;
            this.treeJson = treeJson != null ? treeJson : new JSONObject();
            this.capturedJpegB64 = capturedJpegB64 != null ? capturedJpegB64 : "";
            this.stuckOnSplash = stuckOnSplash;
            this.recommendedFallback = recommendedFallback != null ? recommendedFallback : "";
            this.fallbackHint = fallbackHint != null ? fallbackHint : "";
            this.mainScreenOn = mainScreenOn;
            this.ocrCaptureError = ocrCaptureError != null ? ocrCaptureError : "";
        }

        public int getOcrLineCount() {
            return (ocrResult != null && ocrResult.ok) ? ocrResult.lineCount() : 0;
        }

        public String getSource() {
            return ocrFallbackUsed ? "ocr_fallback" : "accessibility";
        }

        public JSONObject toJson() {
            JSONObject out = new JSONObject();
            try {
                out.put("ok", ok);
                out.put("displayId", displayId);
                out.put("mainScreenOn", mainScreenOn);
                out.put("package", packageName);
                out.put("packageName", packageName);
                out.put("sensitive", sensitive);
                out.put("guardState", guardState);
                if (!guardReason.isEmpty()) {
                    out.put("guardReason", guardReason);
                }
                out.put("screenWidth", screenWidth);
                out.put("screenHeight", screenHeight);
                out.put("a11yNodeCount", a11yNodeCount);
                out.put("source", getSource());
                out.put("ocrFallbackUsed", ocrFallbackUsed);
                out.put("ocrLineCount", getOcrLineCount());

                if (sensitive) {
                    out.put("warning", "触发物理安全收束："
                            + (guardReason.isEmpty() ? "检测到支付或密码敏感界面" : guardReason)
                            + "。已禁止自动化识别与点击，请交由机主本人操作。");
                    out.put("nodeCount", 0);
                    out.put("nodes", new JSONArray());
                    out.put("pageDigest", new JSONArray());
                    return out;
                }

                if (treeJson.has("loginOrCaptchaHint")) {
                    out.put("loginOrCaptchaHint", treeJson.optBoolean("loginOrCaptchaHint", false));
                }
                if (treeJson.has("hasPaymentButton")) {
                    out.put("hasPaymentButton", treeJson.optBoolean("hasPaymentButton", false));
                }

                JSONArray digest = buildCompactPageDigest(treeJson);
                JSONArray conciseNodes = buildConciseNodes(treeJson, 80);
                out.put("nodeCount", conciseNodes.length());
                out.put("nodes", conciseNodes);
                out.put("pageDigest", digest);

                if (ocrFallbackUsed && ocrResult != null) {
                    out.put("ocrEngine", ocrResult.engineName);
                    out.put("ocrElapsedMs", ocrResult.elapsedMs);
                    out.put("ocrText", ocrResult.compactText);
                    out.put("ocrNodes", LocalOcrEngine.toCompactNodesJson(ocrResult));
                }
                if (stuckOnSplash) {
                    out.put("stuckOnSplash", true);
                    out.put("recommendedFallback", recommendedFallback);
                    if (!fallbackHint.isEmpty()) {
                        out.put("fallbackHint", fallbackHint);
                    }
                }
                if (!ocrCaptureError.isEmpty()) {
                    out.put("ocrCaptureError", ocrCaptureError);
                }
            } catch (Throwable ignored) {}
            return out;
        }
    }

    /**
     * 平台桥接接口：默认连接真实 Android/Shizuku/无障碍/LocalOcrEngine，单测可注入纯 JVM 替身实现 100% 确定性覆盖。
     */
    public interface Bridge {
        long nowMs();

        int[] getDisplaySize(Context app, int displayId);

        String captureDisplayJpegBase64(Context app, int displayId, int maxSide, int quality);

        JSONObject readAccessibilitySnapshot(Context app, int displayId, String preferPkg, int maxNodes);

        String resolveForegroundPackage(Context app, int displayId, ShellMindAccessibilityService svc);

        PackageMeta getPackageMeta(Context app, String packageName);

        boolean isManualStealthActive(Context app);

        boolean isAutoStealthActive();

        boolean isPackageBlacklisted(Context app, String packageName);

        Set<String> getCustomProtectedSet(Context app);

        boolean isOcrAvailable(Context app);

        LocalOcrEngine.OcrResult recognizeJpegBase64(
                Context app, String base64Image, int screenW, int screenH, long timeoutMs);

        String checkSensitiveByA11y(ShellMindAccessibilityService svc, int displayId);

        boolean isPointPaymentConfirmByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y);

        boolean clickByA11y(ShellMindAccessibilityService svc, int displayId, String targetText, String stepTag);

        boolean tapByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y, String title, String stepTag);

        boolean swipeByA11y(ShellMindAccessibilityService svc, int displayId, int x1, int y1, int x2, int y2, int durationMs);

        boolean inputTextByA11y(ShellMindAccessibilityService svc, int displayId, String text);

        boolean pasteIntoFocusedByA11y(ShellMindAccessibilityService svc, int displayId);

        boolean globalActionByA11y(ShellMindAccessibilityService svc, int displayId, String keyName);

        boolean pasteViaClipboardAndKeyEvent(Context app, PrivilegeExecutor.Mode mode, int displayId, String text);

        String execShell(PrivilegeExecutor.Mode mode, String cmd);

        PrivilegeExecutor.Mode resolveExecMode(int displayId);
    }

    private static final class CachedOcrEntry {
        final LocalOcrEngine.OcrResult result;
        final long capturedAtMs;
        final int screenW;
        final int screenH;
        final String packageName;

        CachedOcrEntry(LocalOcrEngine.OcrResult result, long capturedAtMs, int screenW, int screenH, String packageName) {
            this.result = result;
            this.capturedAtMs = capturedAtMs;
            this.screenW = screenW;
            this.screenH = screenH;
            this.packageName = packageName != null ? packageName : "";
        }
    }

    private static final class SplashStuckState {
        String lastFingerprint = "";
        int consecutiveCount = 0;
        long lastSeenMs = 0L;
    }

    private static final ConcurrentHashMap<Integer, CachedOcrEntry> OCR_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, SplashStuckState> SPLASH_TRACKER = new ConcurrentHashMap<>();

    private static final Bridge DEFAULT_BRIDGE = new DefaultAndroidBridge();
    private static volatile Bridge activeBridge = DEFAULT_BRIDGE;

    private UnifiedScreenEngine() {}

    public static void setBridgeForTest(Bridge customBridge) {
        activeBridge = customBridge != null ? customBridge : DEFAULT_BRIDGE;
    }

    public static void resetForTest() {
        activeBridge = DEFAULT_BRIDGE;
        OCR_CACHE.clear();
        SPLASH_TRACKER.clear();
    }

    public static void clearDisplayState(int displayId) {
        OCR_CACHE.remove(displayId);
        SPLASH_TRACKER.remove(displayId);
    }

    public static void invalidateOcrCache(int displayId) {
        OCR_CACHE.remove(displayId);
    }

    /**
     * 可选无障碍脉冲执行器：无障碍已在线直接复用，有 WRITE_SECURE_SETTINGS 权限时按需脉冲挂载，
     * 若无障碍未开启且不可脉冲则安全传入 null，确保纯视觉 OCR + Shizuku 触控通道照常工作不中断。
     */
    public static <T> T withOptionalAccessibility(Context app, long waitMs, OptionalA11yTask<T> task) throws Exception {
        if (task == null) return null;
        ShellMindAccessibilityService active = ShellMindAccessibilityService.getActiveInstance();
        if (active != null) {
            return task.run(active);
        }
        if (app != null && PrivilegeSeedManager.hasWriteSecureSettings(app)) {
            try {
                return PrivilegeSeedManager.withAccessibilityPulse(app, waitMs, task::run);
            } catch (Throwable pulseErr) {
                SelfDiagnostics.log("UNIFIED_SCREEN", "Optional a11y pulse unavailable, continuing with visual/shell: "
                        + pulseErr.getMessage());
            }
        }
        return task.run(null);
    }

    public static int[] getDisplaySize(Context app, int displayId) {
        int[] dims = activeBridge.getDisplaySize(app, displayId);
        if (dims != null && dims.length >= 2 && dims[0] > 0 && dims[1] > 0) {
            return dims;
        }
        return displayId > 0 ? new int[]{720, 1600} : new int[]{1080, 2400};
    }

    public static String captureDisplayJpegBase64(Context app, int displayId, int maxSide, int quality) {
        int clampedSide = maxSide > 128 ? Math.min(1440, maxSide) : LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX;
        int clampedQ = quality >= 30 ? Math.min(95, quality) : 82;
        String b64 = activeBridge.captureDisplayJpegBase64(app, displayId, clampedSide, clampedQ);
        return b64 != null ? b64.trim() : "";
    }

    /**
     * 统一看屏入口（主屏 displayId == 0 与副屏 displayId > 0 同一套实现）：
     * 无障碍树优先 -> 前置敏感门控 -> 稀疏节点或 forceOcr 自动截帧离线中文 OCR ->
     * OCR 后置敏感复检 -> 3 秒同屏缓存 -> 副屏开屏卡滞识别。
     */
    public static ScreenSnapshot readScreen(
            Context app,
            int displayId,
            String preferPkg,
            int maxNodes,
            boolean forceOcr
    ) {
        int limit = Math.max(15, Math.min(140, maxNodes > 0 ? maxNodes : 60));
        String cleanPrefer = preferPkg != null ? preferPkg.trim() : "";
        JSONObject tree = activeBridge.readAccessibilitySnapshot(app, displayId, cleanPrefer, limit);
        return readScreenWithExistingA11y(app, displayId, cleanPrefer, tree, forceOcr);
    }

    /**
     * 在已采集到无障碍快照的基础上复用统一敏感门控、稀疏离线中文 OCR 补齐、3 秒坐标缓存与副屏开屏卡滞追踪。
     */
    public static ScreenSnapshot readScreenWithExistingA11y(
            Context app,
            int displayId,
            String preferPkg,
            JSONObject existingA11ySnap,
            boolean forceOcr
    ) {
        Bridge bridge = activeBridge;
        String cleanPrefer = preferPkg != null ? preferPkg.trim() : "";
        JSONObject tree = existingA11ySnap != null ? existingA11ySnap : new JSONObject();

        String guardState = tree.optString("guardState", "normal");
        String guardReason = tree.optString("guardReason", tree.optString("sensitiveReason", "")).trim();
        boolean treeSensitive = tree.optBoolean("sensitive", false) || "payment_blocked".equals(guardState);

        String snapPkg = tree.optString("package", "").trim();
        String effectivePkg = !snapPkg.isEmpty() ? snapPkg : cleanPrefer;
        if (effectivePkg.isEmpty()) {
            String resolved = bridge.resolveForegroundPackage(app, displayId, ShellMindAccessibilityService.getActiveInstance());
            if (resolved != null && !resolved.trim().isEmpty()) {
                effectivePkg = resolved.trim();
            }
        }
        try {
            if (!effectivePkg.isEmpty()) {
                tree.put("package", effectivePkg);
            }
        } catch (Throwable ignored) {}

        int[] dims = getDisplaySize(app, displayId);
        int screenW = dims[0];
        int screenH = dims[1];

        JSONArray rawNodes = tree.optJSONArray("nodes");
        int a11yNodeCount = rawNodes != null ? rawNodes.length() : tree.optInt("nodeCount", 0);
        List<String> a11yLines = extractReadableLinesFromSnapshot(tree);

        boolean sensitive = treeSensitive || isSensitiveForOcr(app, tree, effectivePkg, a11yLines);
        if (sensitive) {
            invalidateOcrCache(displayId);
            resetSplashStuckState(displayId);
            String reason = !guardReason.isEmpty() ? guardReason : resolveSensitiveReason(app, effectivePkg, a11yLines);
            try {
                tree.put("guardState", "payment_blocked");
                tree.put("guardReason", reason);
                tree.put("sensitive", true);
                tree.put("nodeCount", 0);
                tree.put("nodes", new JSONArray());
            } catch (Throwable ignored) {}
            return new ScreenSnapshot(
                    true, displayId, effectivePkg, true, "payment_blocked", reason,
                    screenW, screenH, 0, false, null, tree, "", false, "", "");
        }

        String capturedB64 = "";
        LocalOcrEngine.OcrResult ocrResult = null;
        boolean ocrFallbackUsed = false;
        boolean ocrAttempted = false;
        boolean mainScreenOn = isMainScreenInteractive(app);
        String ocrCaptureError = "";

        if ((forceOcr || isTextTooSparseForAccessibilityOnly(a11yLines)) && bridge.isOcrAvailable(app)) {
            capturedB64 = captureDisplayJpegBase64(app, displayId, LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 82);
            if (!capturedB64.isEmpty()) {
                ocrAttempted = true;
                ocrResult = bridge.recognizeJpegBase64(
                        app, capturedB64, screenW, screenH, LocalOcrEngine.recommendedFallbackTimeoutMs());
                if (isOcrResultSensitive(ocrResult)) {
                    invalidateOcrCache(displayId);
                    resetSplashStuckState(displayId);
                    String reason = "离线识字检测到支付/密码敏感画面，已安全中止";
                    try {
                        tree.put("guardState", "payment_blocked");
                        tree.put("guardReason", reason);
                        tree.put("sensitive", true);
                        tree.put("nodeCount", 0);
                        tree.put("nodes", new JSONArray());
                    } catch (Throwable ignored) {}
                    return new ScreenSnapshot(
                            true, displayId, effectivePkg, true, "payment_blocked", reason,
                            screenW, screenH, 0, false, null, tree, "", false, "", "",
                            mainScreenOn, "");
                }
                if (ocrResult != null && ocrResult.hasReadableText()) {
                    OCR_CACHE.put(displayId, new CachedOcrEntry(
                            ocrResult, bridge.nowMs(), screenW, screenH, effectivePkg));
                    tree = mergeOcrResultIntoSnapshot(tree, ocrResult);
                    ocrFallbackUsed = true;
                } else if (ocrResult != null && !ocrResult.ok) {
                    ocrCaptureError = "ocr_engine_error:" + (ocrResult.error != null ? ocrResult.error : "unknown");
                }
            } else {
                ocrCaptureError = "capture_empty_display_" + displayId;
            }
        }

        boolean stuckOnSplash = false;
        String recommendedFallback = "";
        String fallbackHint = "";
        if (displayId > 0) {
            int ocrLines = (ocrResult != null && ocrResult.ok) ? ocrResult.lineCount() : 0;
            String splashText = (ocrResult != null && ocrResult.ok) ? ocrResult.compactText : "";
            boolean splashLike = a11yNodeCount == 0 && (ocrAttempted || !ocrFallbackUsed) && ocrLines <= SPLASH_STUCK_MAX_OCR_LINES;
            stuckOnSplash = updateSplashStuckState(displayId, splashLike, splashText, bridge.nowMs());
            if (stuckOnSplash) {
                recommendedFallback = FALLBACK_FOREGROUND_VISUAL_OCR;
                fallbackHint = "后台副屏连续检测到开屏/加载页停滞（无障碍 0 控件且仅 "
                        + ocrLines + " 行文字无变化），建议直接切前台主屏调用 query_ui_tree 与 ui_action_batch（内置离线中文 OCR 与触控）完成操作。";
            }
        }

        return new ScreenSnapshot(
                true, displayId, effectivePkg, false, "normal", "",
                screenW, screenH, a11yNodeCount, ocrFallbackUsed, ocrResult, tree, capturedB64,
                stuckOnSplash, recommendedFallback, fallbackHint, mainScreenOn, ocrCaptureError);
    }

    public static boolean isMainScreenInteractive(Context app) {
        if (app == null) return true;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * 统一按文字查找 OCR 中心坐标：
     * 优先查 3 秒同屏 OCR 缓存，未命中且 allowFreshCapture=true 时自动现截现识一次。
     */
    public static OcrMatch findTextPointByOcr(
            Context app,
            int displayId,
            String targetText,
            boolean allowFreshCapture
    ) {
        if (targetText == null || targetText.trim().isEmpty()) return null;
        if (ShellMindAccessibilityService.isPaymentConfirmText(targetText)) return null;

        Bridge bridge = activeBridge;
        long now = bridge.nowMs();
        CachedOcrEntry cached = OCR_CACHE.get(displayId);
        if (cached != null && cached.result != null && (now - cached.capturedAtMs) <= OCR_CACHE_TTL_MS) {
            OcrMatch hit = matchTargetInOcrLines(cached.result.lines, targetText, true);
            if (hit != null) {
                return hit;
            }
        }

        if (!allowFreshCapture || !bridge.isOcrAvailable(app)) {
            return null;
        }

        String fgPkg = bridge.resolveForegroundPackage(app, displayId, ShellMindAccessibilityService.getActiveInstance());
        if (isSensitiveForOcr(app, null, fgPkg, Collections.emptyList())) {
            invalidateOcrCache(displayId);
            return null;
        }

        String b64 = captureDisplayJpegBase64(app, displayId, LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 82);
        if (b64.isEmpty()) {
            return null;
        }
        int[] dims = getDisplaySize(app, displayId);
        LocalOcrEngine.OcrResult fresh = bridge.recognizeJpegBase64(
                app, b64, dims[0], dims[1], LocalOcrEngine.recommendedFallbackTimeoutMs());
        if (isOcrResultSensitive(fresh)) {
            invalidateOcrCache(displayId);
            return null;
        }
        if (fresh != null && fresh.hasReadableText()) {
            OCR_CACHE.put(displayId, new CachedOcrEntry(fresh, bridge.nowMs(), dims[0], dims[1], fgPkg));
            return matchTargetInOcrLines(fresh.lines, targetText, false);
        }
        return null;
    }

    /**
     * 匹配优先级：精确匹配 > 忽略空白精确匹配 > 子串包含匹配 > 忽略空白子串包含匹配。
     * 多候选优先长度最贴合目标文字的按钮；当目标文字位于整行子串内时按字符区间估算子串中心 X。
     */
    static OcrMatch matchTargetInOcrLines(List<LocalOcrEngine.OcrLine> lines, String targetText, boolean fromCache) {
        if (lines == null || lines.isEmpty() || targetText == null) return null;
        String normTarget = targetText.trim();
        if (normTarget.isEmpty()) return null;
        String lowTarget = normTarget.toLowerCase(Locale.ROOT);
        String compactTarget = stripWhitespace(lowTarget);
        if (compactTarget.isEmpty()) return null;

        LocalOcrEngine.OcrLine bestLine = null;
        int bestTier = Integer.MAX_VALUE;
        int bestLenDiff = Integer.MAX_VALUE;
        int bestSubStart = -1;
        int bestSubLen = 0;

        for (LocalOcrEngine.OcrLine line : lines) {
            if (line == null || line.text == null || line.text.isEmpty() || !line.hasValidBounds()) {
                continue;
            }
            String lineText = line.text.trim();
            String lowLine = lineText.toLowerCase(Locale.ROOT);
            String compactLine = stripWhitespace(lowLine);

            int tier = Integer.MAX_VALUE;
            int subStart = -1;
            int subLen = 0;

            if (lowLine.equals(lowTarget)) {
                tier = 1;
            } else if (compactLine.equals(compactTarget)) {
                tier = 2;
            } else {
                int idx = lowLine.indexOf(lowTarget);
                if (idx >= 0) {
                    tier = 3;
                    subStart = idx;
                    subLen = lowTarget.length();
                } else {
                    int cIdx = compactLine.indexOf(compactTarget);
                    if (cIdx >= 0) {
                        tier = 4;
                        subStart = cIdx;
                        subLen = compactTarget.length();
                    }
                }
            }

            if (tier == Integer.MAX_VALUE) continue;
            int lenDiff = Math.abs(lineText.length() - normTarget.length());
            if (tier < bestTier || (tier == bestTier && lenDiff < bestLenDiff)) {
                bestTier = tier;
                bestLenDiff = lenDiff;
                bestLine = line;
                bestSubStart = subStart;
                bestSubLen = subLen;
            }
        }

        if (bestLine == null) return null;
        int cx = bestLine.centerX();
        int cy = bestLine.centerY();
        if (bestTier == 3 && bestSubStart >= 0 && bestSubLen > 0 && bestLine.text.length() > bestSubLen) {
            double ratio = (bestSubStart + bestSubLen * 0.5d) / (double) bestLine.text.length();
            cx = bestLine.left + (int) Math.round(bestLine.width() * ratio);
            cx = Math.max(bestLine.left + 1, Math.min(bestLine.right - 1, cx));
        } else if (bestTier == 4 && bestSubStart >= 0 && bestSubLen > 0) {
            String compactLine = stripWhitespace(bestLine.text);
            if (compactLine.length() > bestSubLen) {
                double ratio = (bestSubStart + bestSubLen * 0.5d) / (double) compactLine.length();
                cx = bestLine.left + (int) Math.round(bestLine.width() * ratio);
                cx = Math.max(bestLine.left + 1, Math.min(bestLine.right - 1, cx));
            }
        }
        return new OcrMatch(cx, cy, bestLine.text, fromCache);
    }

    /**
     * 统一按文字点击：支付确认词硬护栏 -> 无障碍节点优先 -> 失败自动 OCR 文字定位 -> 统一 tapXy。
     */
    public static ActionOutcome clickText(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            String targetText,
            String stepTag
    ) {
        String cleanTarget = targetText != null ? targetText.trim() : "";
        if (cleanTarget.isEmpty()) {
            return ActionOutcome.miss("目标文字为空");
        }
        if (ShellMindAccessibilityService.isPaymentConfirmText(cleanTarget)) {
            return ActionOutcome.blocked(PAYMENT_BLOCKED_MSG);
        }
        String sensitiveReason = checkSensitiveBeforeAction(app, svc, displayId);
        if (sensitiveReason != null) {
            return ActionOutcome.blocked(sensitiveReason);
        }

        Bridge bridge = activeBridge;
        if (svc != null && bridge.clickByA11y(svc, displayId, cleanTarget, stepTag)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("a11y");
        }

        OcrMatch match = findTextPointByOcr(app, displayId, cleanTarget, true);
        if (match == null) {
            return ActionOutcome.miss("未找到「" + cleanTarget + "」");
        }
        if (ShellMindAccessibilityService.isPaymentConfirmText(match.matchedText)) {
            return ActionOutcome.blocked(PAYMENT_BLOCKED_MSG);
        }

        ActionOutcome tapRes = tapXy(
                app, svc, mode, displayId, match.cx, match.cy, "点击「" + cleanTarget + "」", stepTag);
        if (tapRes.blocked) {
            return tapRes;
        }
        if (tapRes.ok) {
            return ActionOutcome.success("ocr", match.matchedText, match.cx, match.cy);
        }
        return ActionOutcome.miss("OCR 已定位 [" + match.cx + "," + match.cy + "] 但点击失败");
    }

    /**
     * 统一坐标点击：支付红线检查（无障碍关闭且 OCR 缓存过期时强制刷新检测，检测不可用则拒绝高危盲点）
     * -> 无障碍手势优先 -> 自动回退 Shizuku/Shell input [-d id] tap x y。
     */
    public static ActionOutcome tapXy(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            int x,
            int y,
            String title,
            String stepTag
    ) {
        if (x < 0 || y < 0) {
            return ActionOutcome.miss("坐标无效");
        }
        String sensitiveReason = checkSensitiveBeforeAction(app, svc, displayId);
        if (sensitiveReason != null) {
            return ActionOutcome.blocked(sensitiveReason);
        }
        Bridge bridge = activeBridge;
        if (svc != null && bridge.isPointPaymentConfirmByA11y(svc, displayId, x, y)) {
            return ActionOutcome.blocked(PAYMENT_BLOCKED_MSG);
        }
        if (svc != null) {
            if (isPointOnCachedOcrPaymentConfirm(displayId, x, y, bridge.nowMs())) {
                return ActionOutcome.blocked(PAYMENT_BLOCKED_MSG);
            }
        } else {
            String blindGuardReason = verifyPointSafetyWhenAccessibilityUnavailable(app, displayId, x, y);
            if (blindGuardReason != null) {
                return ActionOutcome.blocked(blindGuardReason);
            }
        }

        if (svc != null && bridge.tapByA11y(svc, displayId, x, y, title, stepTag)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("a11y", "", x, y);
        }

        PrivilegeExecutor.Mode execMode = mode != null ? mode : bridge.resolveExecMode(displayId);
        String cmd = buildInputPrefix(displayId) + "tap " + x + " " + y;
        String r = bridge.execShell(execMode, cmd);
        if (isShellInputSuccess(r)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("shell", "", x, y);
        }
        return ActionOutcome.miss(r);
    }

    /**
     * 统一滑动：无障碍手势优先 -> 自动回退 Shizuku/Shell input [-d id] swipe x1 y1 x2 y2 ms。
     */
    public static ActionOutcome swipe(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            int x1,
            int y1,
            int x2,
            int y2,
            int durationMs
    ) {
        String sensitiveReason = checkSensitiveBeforeAction(app, svc, displayId);
        if (sensitiveReason != null) {
            return ActionOutcome.blocked(sensitiveReason);
        }
        int clampedMs = Math.min(1800, Math.max(120, durationMs > 0 ? durationMs : 340));
        Bridge bridge = activeBridge;
        if (svc != null && bridge.swipeByA11y(svc, displayId, x1, y1, x2, y2, clampedMs)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("a11y");
        }
        PrivilegeExecutor.Mode execMode = mode != null ? mode : bridge.resolveExecMode(displayId);
        String cmd = buildInputPrefix(displayId) + "swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + clampedMs;
        String r = bridge.execShell(execMode, cmd);
        if (isShellInputSuccess(r)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("shell");
        }
        return ActionOutcome.miss(r);
    }

    /**
     * 统一按屏尺寸自适应上下翻页。
     */
    public static ActionOutcome scroll(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            boolean scrollUp,
            int durationMs
    ) {
        int[] dims = getDisplaySize(app, displayId);
        int x = Math.max(100, dims[0] / 2);
        int lowY = (int) Math.round(dims[1] * 0.75);
        int highY = (int) Math.round(dims[1] * 0.26);
        int y1 = scrollUp ? highY : lowY;
        int y2 = scrollUp ? lowY : highY;
        return swipe(app, svc, mode, displayId, x, y1, x, y2, durationMs > 0 ? durationMs : 350);
    }

    /**
     * 统一文本填入/粘贴：
     * 优先无障碍输入；失败（微信/小程序/WebView/长文输入框）自动写剪贴板并发送 KEYCODE_PASTE (279)。
     */
    public static ActionOutcome pasteText(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            String text
    ) {
        if (text == null) {
            return ActionOutcome.miss("输入文本为空");
        }
        String sensitiveReason = checkSensitiveBeforeAction(app, svc, displayId);
        if (sensitiveReason != null) {
            return ActionOutcome.blocked(sensitiveReason);
        }
        Bridge bridge = activeBridge;
        if (svc != null && bridge.inputTextByA11y(svc, displayId, text)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("a11y");
        }
        PrivilegeExecutor.Mode execMode = mode != null ? mode : bridge.resolveExecMode(displayId);
        if (bridge.pasteViaClipboardAndKeyEvent(app, execMode, displayId, text)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("keyevent_paste");
        }
        return ActionOutcome.miss("文本填入与剪贴板粘贴均未成功");
    }

    /**
     * 统一按键：支持 back / home / enter。
     */
    public static ActionOutcome keyEvent(
            Context app,
            ShellMindAccessibilityService svc,
            PrivilegeExecutor.Mode mode,
            int displayId,
            String keyName
    ) {
        String norm = keyName != null ? keyName.trim().toLowerCase(Locale.ROOT) : "";
        int keycode;
        if ("back".equals(norm)) {
            keycode = 4;
        } else if ("home".equals(norm)) {
            keycode = 3;
        } else if ("enter".equals(norm)) {
            keycode = 66;
        } else {
            return ActionOutcome.miss("不支持的按键: " + keyName);
        }

        // 返回键始终允许（即便页面敏感也可安全退回）；其他键做敏感检查
        if (!"back".equals(norm)) {
            String sensitiveReason = checkSensitiveBeforeAction(app, svc, displayId);
            if (sensitiveReason != null) {
                return ActionOutcome.blocked(sensitiveReason);
            }
        }

        Bridge bridge = activeBridge;
        if (displayId <= 0 && svc != null && ("back".equals(norm) || "home".equals(norm))) {
            if (bridge.globalActionByA11y(svc, displayId, norm)) {
                invalidateOcrCache(displayId);
                return ActionOutcome.success("a11y");
            }
        }

        PrivilegeExecutor.Mode execMode = mode != null ? mode : bridge.resolveExecMode(displayId);
        String cmd = buildInputPrefix(displayId) + "keyevent " + keycode;
        String r = bridge.execShell(execMode, cmd);
        if (isShellInputSuccess(r)) {
            invalidateOcrCache(displayId);
            return ActionOutcome.success("shell");
        }
        return ActionOutcome.miss(r);
    }

    public static String resolveForegroundPackage(Context app, int displayId, ShellMindAccessibilityService svc) {
        String pkg = activeBridge.resolveForegroundPackage(app, displayId, svc);
        return pkg != null ? pkg.trim() : "";
    }

    // ==================== 稀疏判断 / 敏感门控 / 快照融合（单一真值） ====================

    public static boolean isTextTooSparseForAccessibilityOnly(List<String> lines) {
        if (lines == null || lines.isEmpty()) return true;
        int validCount = 0;
        int totalChars = 0;
        for (String raw : lines) {
            String clean = normalizeCollectLine(raw);
            if (!clean.isEmpty()) {
                validCount++;
                totalChars += clean.length();
            }
        }
        return validCount < OCR_FALLBACK_MIN_TEXT_NODES || totalChars < OCR_FALLBACK_MIN_TOTAL_CHARS;
    }

    public static boolean isSensitivePackageOrScreenForOcr(
            String guardState,
            String packageName,
            String appLabel,
            int appCategory,
            Set<String> customProtectedSet,
            boolean manualStealthActive,
            boolean autoStealthActive,
            List<String> a11yLines
    ) {
        if ("payment_blocked".equals(guardState)) return true;
        if (manualStealthActive || autoStealthActive) return true;
        if (a11yLines != null) {
            for (String line : a11yLines) {
                if (line == null || line.trim().isEmpty()) continue;
                if ("payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, line))) {
                    return true;
                }
            }
        }
        String pkg = packageName != null ? packageName.trim() : "";
        if (!pkg.isEmpty()) {
            AutoStealthGuard.Decision d = AutoStealthGuard.evaluate(pkg, appCategory, appLabel, customProtectedSet);
            if (d.shouldStealth && ("finance".equals(d.category) || "custom".equals(d.category))) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldTriggerOcrFallback(
            String guardState,
            String packageName,
            String appLabel,
            int appCategory,
            Set<String> customProtectedSet,
            boolean manualStealthActive,
            boolean autoStealthActive,
            List<String> a11yLines
    ) {
        if (isSensitivePackageOrScreenForOcr(guardState, packageName, appLabel, appCategory,
                customProtectedSet, manualStealthActive, autoStealthActive, a11yLines)) {
            return false;
        }
        return isTextTooSparseForAccessibilityOnly(a11yLines);
    }

    public static boolean isSensitiveForOcr(Context app, JSONObject snap, String pkg, List<String> a11yLines) {
        String guardState = snap != null ? snap.optString("guardState", "normal") : "normal";
        if ("payment_blocked".equals(guardState) || (snap != null && snap.optBoolean("sensitive", false))) {
            return true;
        }
        String cleanPkg = pkg != null ? pkg.trim() : "";
        if (cleanPkg.isEmpty() && snap != null) {
            cleanPkg = snap.optString("package", "").trim();
        }
        Bridge bridge = activeBridge;
        boolean manualStealth = bridge.isManualStealthActive(app);
        boolean autoStealth = bridge.isAutoStealthActive();
        if (manualStealth || autoStealth) return true;
        if (!cleanPkg.isEmpty() && bridge.isPackageBlacklisted(app, cleanPkg)) {
            return true;
        }

        PackageMeta meta = !cleanPkg.isEmpty() ? bridge.getPackageMeta(app, cleanPkg) : null;
        String appLabel = meta != null ? meta.label : "";
        int appCategory = meta != null ? meta.category : AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT;
        Set<String> customSet = bridge.getCustomProtectedSet(app);
        return isSensitivePackageOrScreenForOcr(
                guardState, cleanPkg, appLabel, appCategory, customSet, manualStealth, autoStealth, a11yLines);
    }

    public static boolean isOcrResultSensitive(LocalOcrEngine.OcrResult ocrResult) {
        if (ocrResult == null || !ocrResult.ok) return false;
        if (!ocrResult.compactText.isEmpty()
                && "payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, ocrResult.compactText))) {
            return true;
        }
        for (LocalOcrEngine.OcrLine line : ocrResult.lines) {
            if (line == null || line.text == null || line.text.isEmpty()) continue;
            if ("payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, line.text))) {
                return true;
            }
        }
        return false;
    }

    public static JSONObject mergeOcrResultIntoSnapshot(JSONObject baseSnap, LocalOcrEngine.OcrResult ocrResult) {
        JSONObject merged = new JSONObject();
        try {
            if (baseSnap != null) {
                Iterator<String> keys = baseSnap.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    merged.put(k, baseSnap.opt(k));
                }
            }
            JSONArray outNodes = new JSONArray();
            Set<String> seenFp = new LinkedHashSet<>();
            JSONArray existing = baseSnap != null ? baseSnap.optJSONArray("nodes") : null;
            if (existing != null) {
                for (int i = 0; i < existing.length(); i++) {
                    JSONObject n = existing.optJSONObject(i);
                    if (n == null) continue;
                    outNodes.put(n);
                    String fpT = computeCollectFingerprint(n.optString("text", ""));
                    String fpD = computeCollectFingerprint(n.optString("desc", ""));
                    if (!fpT.isEmpty()) seenFp.add(fpT);
                    if (!fpD.isEmpty()) seenFp.add(fpD);
                }
            }
            int addedOcrNodes = 0;
            if (ocrResult != null && ocrResult.ok) {
                JSONObject compact = LocalOcrEngine.toCompactNodesJson(ocrResult);
                JSONArray ocrNodes = compact.optJSONArray("nodes");
                if (ocrNodes != null) {
                    for (int i = 0; i < ocrNodes.length(); i++) {
                        JSONObject on = ocrNodes.optJSONObject(i);
                        if (on == null) continue;
                        String text = normalizeCollectLine(on.optString("text", ""));
                        String fp = computeCollectFingerprint(text);
                        if (fp.isEmpty() || !seenFp.add(fp)) continue;
                        outNodes.put(on);
                        addedOcrNodes++;
                    }
                }
                merged.put("ocrEngine", ocrResult.engineName);
                merged.put("ocrLineCount", ocrResult.lineCount());
                merged.put("ocrElapsedMs", ocrResult.elapsedMs);
            }
            merged.put("nodes", outNodes);
            merged.put("nodeCount", outNodes.length());
            if (addedOcrNodes > 0 || (ocrResult != null && ocrResult.hasReadableText())) {
                merged.put("source", "ocr_fallback");
                merged.put("ocrFallbackUsed", true);
            }
        } catch (Throwable ignored) {}
        return merged;
    }

    public static List<String> extractReadableLinesFromSnapshot(JSONObject snap) {
        List<String> out = new ArrayList<>();
        if (snap == null) return out;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = normalizeCollectLine(n.optString("text", ""));
            String desc = normalizeCollectLine(n.optString("desc", ""));
            if (!text.isEmpty()) {
                String fp = computeCollectFingerprint(text);
                if (!fp.isEmpty() && seen.add(fp)) out.add(text);
            }
            if (!desc.isEmpty() && !desc.equals(text)) {
                String fp = computeCollectFingerprint(desc);
                if (!fp.isEmpty() && seen.add(fp)) out.add(desc);
            }
        }
        return out;
    }

    public static JSONArray buildCompactPageDigest(JSONObject snap) {
        JSONArray digest = new JSONArray();
        if (snap == null) return digest;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null || nodes.length() == 0) return digest;

        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length() && digest.length() < 60; i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            String id = n.optString("id", "").trim();
            boolean click = n.optBoolean("click", false);
            boolean edit = n.optBoolean("edit", false);
            int cx = n.optInt("cx", -1);
            int cy = n.optInt("cy", -1);

            String label = !text.isEmpty() ? text : desc;
            if (label.isEmpty() && edit) {
                label = !id.isEmpty() ? ("输入框(" + id + ")") : "输入框";
            } else if (!text.isEmpty() && !desc.isEmpty() && !desc.equals(text) && desc.length() <= 24) {
                label = text + "/" + desc;
            }
            if (label.isEmpty()) continue;

            String dedupKey = label + "|" + click + "|" + edit;
            if (!seen.add(dedupKey)) continue;

            StringBuilder sb = new StringBuilder(label);
            if (edit) sb.append(" [输入]");
            else if (click) sb.append(" [可点]");
            if (cx >= 0 && cy >= 0) {
                sb.append(" [").append(cx).append(",").append(cy).append("]");
            }
            digest.put(sb.toString());
        }
        return digest;
    }

    public static JSONArray buildConciseNodes(JSONObject snap, int maxCount) {
        JSONArray out = new JSONArray();
        if (snap == null) return out;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null) return out;
        int limit = Math.min(maxCount, nodes.length());
        for (int i = 0; i < limit; i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            try {
                JSONObject c = new JSONObject();
                String text = n.optString("text", "").trim();
                String desc = n.optString("desc", "").trim();
                String id = n.optString("id", "").trim();
                String src = n.optString("source", "").trim();
                if (!text.isEmpty()) c.put("text", text);
                if (!desc.isEmpty()) c.put("desc", desc);
                if (!id.isEmpty()) c.put("id", id);
                if (!src.isEmpty()) c.put("source", src);
                if (n.optBoolean("click", false)) c.put("click", true);
                if (n.optBoolean("edit", false)) c.put("edit", true);
                if (n.optBoolean("scroll", false)) c.put("scroll", true);
                c.put("cx", n.optInt("cx", -1));
                c.put("cy", n.optInt("cy", -1));
                out.put(c);
            } catch (Throwable ignored) {}
        }
        return out;
    }

    static String normalizeCollectLine(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\r\\n\\t\\u00A0]+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        if (cleaned.isEmpty()) return "";
        if (cleaned.length() > 180) {
            cleaned = cleaned.substring(0, 180).trim();
        }
        return cleaned;
    }

    static String computeCollectFingerprint(String line) {
        String norm = normalizeCollectLine(line);
        if (norm.isEmpty()) return "";
        return norm.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·•—–]+", "");
    }

    static boolean isShellInputSuccess(String r) {
        if (r == null) return false;
        String trimmed = r.trim();
        if (trimmed.isEmpty()) return false;
        if (NON_ZERO_EXIT_CODE_PATTERN.matcher(trimmed).find()) {
            return false;
        }
        String low = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.contains("失败")
                || trimmed.contains("已拦截")
                || trimmed.contains("已跳过")
                || trimmed.contains("已自动终止")
                || low.contains("error")
                || low.contains("exception")
                || low.contains("permission denied")
                || low.contains("not found")
                || low.contains("unable to")
                || low.contains("failed")
                || low.contains("killed")
                || low.contains("aborted")
                || low.contains("unknown command")
                || low.contains("invalid argument")) {
            return false;
        }
        return true;
    }

    private static String buildInputPrefix(int displayId) {
        return displayId > 0 ? ("input -d " + displayId + " ") : "input ";
    }

    private static String stripWhitespace(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\u00A0]+", "");
    }

    private static String checkSensitiveBeforeAction(Context app, ShellMindAccessibilityService svc, int displayId) {
        Bridge bridge = activeBridge;
        if (svc != null) {
            String a11ySensitive = bridge.checkSensitiveByA11y(svc, displayId);
            if (a11ySensitive != null && !a11ySensitive.trim().isEmpty()) {
                return a11ySensitive.trim();
            }
        }
        String fgPkg = bridge.resolveForegroundPackage(app, displayId, svc);
        if (isSensitiveForOcr(app, null, fgPkg, Collections.emptyList())) {
            return resolveSensitiveReason(app, fgPkg, Collections.emptyList());
        }
        return null;
    }

    private static String resolveSensitiveReason(Context app, String pkg, List<String> a11yLines) {
        Bridge bridge = activeBridge;
        if (bridge.isManualStealthActive(app) || bridge.isAutoStealthActive()) {
            return "当前处于隐私隐身保护模式";
        }
        if (pkg != null && !pkg.isEmpty() && bridge.isPackageBlacklisted(app, pkg)) {
            return "当前应用位于隐私黑名单 (" + pkg + ")";
        }
        if (a11yLines != null) {
            for (String line : a11yLines) {
                if (line != null && "payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, line))) {
                    return "检测到支付/密码敏感元素";
                }
            }
        }
        if (pkg != null && !pkg.isEmpty()) {
            PackageMeta meta = bridge.getPackageMeta(app, pkg);
            AutoStealthGuard.Decision d = AutoStealthGuard.evaluate(
                    pkg,
                    meta != null ? meta.category : AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT,
                    meta != null ? meta.label : "",
                    bridge.getCustomProtectedSet(app));
            if (d.shouldStealth && !d.reason.isEmpty()) {
                return d.reason;
            }
        }
        return "检测到支付或密码敏感界面";
    }

    private static boolean isOcrResultPointPaymentConfirm(LocalOcrEngine.OcrResult ocrResult, int x, int y) {
        if (ocrResult == null || !ocrResult.ok || ocrResult.lines == null) {
            return false;
        }
        boolean hasActiveNoPin = false;
        for (LocalOcrEngine.OcrLine line : ocrResult.lines) {
            if (line == null || line.text == null) continue;
            if (line.text.contains("免密") && !ShellMindAccessibilityService.isBenignNoPinMention(line.text)) {
                hasActiveNoPin = true;
                break;
            }
        }
        for (LocalOcrEngine.OcrLine line : ocrResult.lines) {
            if (line == null || !line.hasValidBounds() || line.text == null) continue;
            boolean lineIsPayBtn = ShellMindAccessibilityService.isPaymentConfirmText(line.text)
                    || (hasActiveNoPin && line.text.contains("提交订单"));
            if (!lineIsPayBtn) continue;
            if (x >= line.left - 8 && x <= line.right + 8 && y >= line.top - 8 && y <= line.bottom + 8) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPointOnCachedOcrPaymentConfirm(int displayId, int x, int y, long nowMs) {
        CachedOcrEntry entry = OCR_CACHE.get(displayId);
        if (entry == null || entry.result == null || (nowMs - entry.capturedAtMs) > OCR_CACHE_TTL_MS) {
            return false;
        }
        return isOcrResultPointPaymentConfirm(entry.result, x, y);
    }

    /**
     * 无障碍关闭时的坐标点击红线守卫：
     * 1. 若 3 秒内存在有效 OCR 缓存，直接用缓存复核整屏敏感态及目标点是否落在支付确认按钮；
     * 2. 若缓存不存在或已超过 3 秒过期，强制现截现识刷新检测；
     * 3. 若离线 OCR 不可用、截屏为空或识别失败，一律拒绝高危盲点，彻底堵死缓存过期裸点绕过。
     */
    private static String verifyPointSafetyWhenAccessibilityUnavailable(
            Context app, int displayId, int x, int y) {
        Bridge bridge = activeBridge;
        long now = bridge.nowMs();
        CachedOcrEntry entry = OCR_CACHE.get(displayId);
        if (entry != null && entry.result != null && (now - entry.capturedAtMs) <= OCR_CACHE_TTL_MS) {
            if (isOcrResultSensitive(entry.result)) {
                invalidateOcrCache(displayId);
                return "离线识字检测到支付/密码敏感画面，已安全中止点击";
            }
            if (isOcrResultPointPaymentConfirm(entry.result, x, y)) {
                return PAYMENT_BLOCKED_MSG;
            }
            return null;
        }

        // 缓存缺失或已过 3 秒：必须先刷新视觉检测，绝不允许盲点绕过支付红线
        invalidateOcrCache(displayId);
        if (!bridge.isOcrAvailable(app)) {
            return "无障碍未开启且离线识字不可用，为保障支付安全已拒绝高危盲点坐标";
        }
        String b64 = captureDisplayJpegBase64(app, displayId, LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 82);
        if (b64.isEmpty()) {
            return "无障碍未开启且刷新截屏失败，为保障支付安全已拒绝高危盲点坐标";
        }
        int[] dims = getDisplaySize(app, displayId);
        LocalOcrEngine.OcrResult fresh = bridge.recognizeJpegBase64(
                app, b64, dims[0], dims[1], LocalOcrEngine.recommendedFallbackTimeoutMs());
        if (fresh == null || !fresh.ok) {
            return "无障碍未开启且刷新视觉检测失败，为保障支付安全已拒绝高危盲点坐标";
        }
        if (isOcrResultSensitive(fresh)) {
            invalidateOcrCache(displayId);
            return "刷新离线识字检测到支付/密码敏感画面，已拦截坐标点击";
        }
        String fgPkg = bridge.resolveForegroundPackage(app, displayId, null);
        OCR_CACHE.put(displayId, new CachedOcrEntry(fresh, bridge.nowMs(), dims[0], dims[1], fgPkg));
        if (isOcrResultPointPaymentConfirm(fresh, x, y)) {
            return PAYMENT_BLOCKED_MSG;
        }
        return null;
    }

    private static boolean updateSplashStuckState(int displayId, boolean splashLike, String splashText, long nowMs) {
        SplashStuckState st = SPLASH_TRACKER.computeIfAbsent(displayId, k -> new SplashStuckState());
        synchronized (st) {
            if (!splashLike) {
                st.lastFingerprint = "";
                st.consecutiveCount = 0;
                st.lastSeenMs = 0L;
                return false;
            }
            String fp = computeCollectFingerprint(splashText);
            if (st.lastSeenMs > 0L && (nowMs - st.lastSeenMs) <= SPLASH_STUCK_WINDOW_MS
                    && fp.equals(st.lastFingerprint)) {
                st.consecutiveCount++;
            } else {
                st.lastFingerprint = fp;
                st.consecutiveCount = 1;
            }
            st.lastSeenMs = nowMs;
            return st.consecutiveCount >= SPLASH_STUCK_CONSECUTIVE_THRESHOLD;
        }
    }

    private static void resetSplashStuckState(int displayId) {
        SPLASH_TRACKER.remove(displayId);
    }

    /**
     * 默认 Android 运行时桥接实现。
     */
    private static final class DefaultAndroidBridge implements Bridge {

        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override
        public int[] getDisplaySize(Context app, int displayId) {
            if (displayId > 0) {
                int w = PrivilegeExecutor.getBgDisplayWidth();
                int h = PrivilegeExecutor.getBgDisplayHeight();
                return new int[]{w > 0 ? w : 720, h > 0 ? h : 1600};
            }
            if (app != null) {
                try {
                    WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            WindowMetrics metrics = wm.getMaximumWindowMetrics();
                            if (metrics != null) {
                                Rect b = metrics.getBounds();
                                if (b.width() > 0 && b.height() > 0) {
                                    return new int[]{b.width(), b.height()};
                                }
                            }
                        }
                        Display display = wm.getDefaultDisplay();
                        if (display != null) {
                            DisplayMetrics dm = new DisplayMetrics();
                            display.getRealMetrics(dm);
                            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                                return new int[]{dm.widthPixels, dm.heightPixels};
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                try {
                    DisplayMetrics dm = app.getResources().getDisplayMetrics();
                    if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                        return new int[]{dm.widthPixels, dm.heightPixels};
                    }
                } catch (Throwable ignored) {}
            }
            return new int[]{1080, 2400};
        }

        @Override
        public String captureDisplayJpegBase64(Context app, int displayId, int maxSide, int quality) {
            if (displayId > 0) {
                return PrivilegeExecutor.captureBgDisplayJpegBase64(maxSide, quality);
            }
            // 1. 优先 Shizuku/Root 直接 screencap -p 写入 App 自身外部缓存目录（shell 与 App 双方均有原生读写权限，无 SELinux /data/local/tmp 阻断，无 Binder 1MB 上限）
            PrivilegeExecutor.Mode mode = PrivilegeExecutor.detectBestMode();
            if (app != null && (mode == PrivilegeExecutor.Mode.SHIZUKU || mode == PrivilegeExecutor.Mode.ROOT)) {
                File extCache = null;
                try {
                    extCache = app.getExternalCacheDir();
                    if (extCache != null && !extCache.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        extCache.mkdirs();
                    }
                } catch (Throwable ignored) {}
                if (extCache != null && extCache.isDirectory()) {
                    File capFile = new File(extCache, "sm_cap_0_" + System.currentTimeMillis() + ".png");
                    String capPath = capFile.getAbsolutePath();
                    try {
                        String out = PrivilegeExecutor.execute(mode, "/system/bin/screencap -p " + PrivilegeExecutor.shQuote(capPath));
                        if (capFile.exists() && capFile.length() > 100) {
                            Bitmap bmp = decodeSampledFile(capPath, maxSide);
                            if (bmp != null) {
                                String b64 = PrivilegeExecutor.encodeScaledBitmapToJpegBase64(bmp, maxSide, quality);
                                if (!b64.isEmpty()) return b64;
                            }
                        } else {
                            SelfDiagnostics.log("UNIFIED_SCREEN", "extCache screencap empty: " + out);
                        }
                    } catch (Throwable t) {
                        SelfDiagnostics.log("UNIFIED_SCREEN", "extCache screencap err: " + t.getMessage());
                    } finally {
                        try {
                            if (capFile.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                capFile.delete();
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
            // 2. 次选 Shizuku UserService / Root 内存管道 screencap -p
            String privB64 = PrivilegeExecutor.captureDisplayJpegBase64(0, maxSide, quality);
            if (!privB64.isEmpty()) {
                return privB64;
            }
            // 3. Android 11+ 无障碍在线时直接截屏
            ShellMindAccessibilityService active = ShellMindAccessibilityService.getActiveInstance();
            if (active != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                String a11yB64 = active.takeMainDisplayScreenshotJpegBase64(maxSide, quality);
                if (!a11yB64.isEmpty()) {
                    return a11yB64;
                }
            }
            // 4. 若无障碍未常驻但持有 WRITE_SECURE_SETTINGS 且 Android 11+，脉冲挂载一次截屏
            if (active == null && app != null
                    && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    && PrivilegeSeedManager.hasWriteSecureSettings(app)) {
                try {
                    String pulsed = PrivilegeSeedManager.withAccessibilityPulse(app, 900,
                            svc -> svc.takeMainDisplayScreenshotJpegBase64(maxSide, quality));
                    if (pulsed != null && !pulsed.isEmpty()) {
                        return pulsed;
                    }
                } catch (Throwable ignored) {}
            }
            return "";
        }

        private static Bitmap decodeSampledFile(String path, int maxSide) {
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, bounds);
                int longest = Math.max(bounds.outWidth, bounds.outHeight);
                int sample = 1;
                int limit = maxSide > 128 ? maxSide : LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX;
                while (longest > limit * 2 && sample < 8) {
                    sample *= 2;
                    longest /= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                return BitmapFactory.decodeFile(path, opts);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public JSONObject readAccessibilitySnapshot(Context app, int displayId, String preferPkg, int maxNodes) {
            try {
                return withOptionalAccessibility(app, displayId > 0 ? 1200 : 850, svc -> {
                    if (svc == null) {
                        JSONObject empty = new JSONObject();
                        empty.put("displayId", displayId);
                        empty.put("guardState", "normal");
                        empty.put("package", displayId <= 0 ? ShellMindAccessibilityService.getLastForegroundPackage() : "");
                        empty.put("nodeCount", 0);
                        empty.put("nodes", new JSONArray());
                        return empty;
                    }
                    if (displayId > 0) {
                        return svc.dumpDisplaySnapshotJson(displayId, preferPkg, maxNodes);
                    }
                    ShellMindAccessibilityService.SemanticDump dump = svc.dumpSemanticTree(maxNodes);
                    JSONObject obj = new JSONObject();
                    obj.put("displayId", 0);
                    obj.put("package", dump.packageName != null ? dump.packageName : "");
                    obj.put("sensitive", dump.sensitive);
                    obj.put("guardState", dump.sensitive ? "payment_blocked" : "normal");
                    if (dump.sensitive && dump.sensitiveReason != null && !dump.sensitiveReason.isEmpty()) {
                        obj.put("guardReason", dump.sensitiveReason);
                    }
                    obj.put("nodeCount", dump.nodes != null ? dump.nodes.length() : 0);
                    obj.put("nodes", dump.nodes != null ? dump.nodes : new JSONArray());
                    return obj;
                });
            } catch (Throwable ignored) {
                return new JSONObject();
            }
        }

        @Override
        public String resolveForegroundPackage(Context app, int displayId, ShellMindAccessibilityService svc) {
            if (svc != null) {
                try {
                    if (displayId <= 0) {
                        ShellMindAccessibilityService.SemanticDump dump = svc.dumpSemanticTree(8);
                        if (dump != null && dump.packageName != null && !dump.packageName.trim().isEmpty()) {
                            return dump.packageName.trim();
                        }
                    } else {
                        JSONObject snap = svc.dumpDisplaySnapshotJson(displayId, "", 8);
                        String sp = snap != null ? snap.optString("package", "").trim() : "";
                        if (!sp.isEmpty()) return sp;
                    }
                } catch (Throwable ignored) {}
            }
            PrivilegeExecutor.Mode mode = resolveExecMode(displayId);
            if (mode == PrivilegeExecutor.Mode.SHIZUKU || mode == PrivilegeExecutor.Mode.ROOT
                    || (app != null && PrivilegeSeedManager.hasDump(app))) {
                try {
                    String dump = PrivilegeExecutor.execute(mode, "dumpsys activity activities");
                    String parsed = displayId > 0
                            ? BgVirtualDisplayManager.parseDisplayTopPackageFromDumpsys(dump, displayId)
                            : BgVirtualDisplayManager.parseForegroundPackageFromDumpsys(dump);
                    if (parsed != null && !parsed.trim().isEmpty()) {
                        return parsed.trim();
                    }
                } catch (Throwable ignored) {}
            }
            if (displayId <= 0) {
                String last = ShellMindAccessibilityService.getLastForegroundPackage();
                return last != null ? last.trim() : "";
            }
            return "";
        }

        @Override
        public PackageMeta getPackageMeta(Context app, String packageName) {
            if (app == null || packageName == null || packageName.trim().isEmpty()) {
                return new PackageMeta("", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
            }
            try {
                PackageManager pm = app.getPackageManager();
                if (pm != null) {
                    ApplicationInfo ai = pm.getApplicationInfo(packageName.trim(), 0);
                    if (ai != null) {
                        int cat = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                                ? ai.category : AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT;
                        CharSequence cs = pm.getApplicationLabel(ai);
                        String lbl = cs != null ? cs.toString().trim() : "";
                        return new PackageMeta(lbl, cat);
                    }
                }
            } catch (Throwable ignored) {}
            return new PackageMeta("", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        }

        @Override
        public boolean isManualStealthActive(Context app) {
            return app != null && AutoStealthGuard.isLevel1ManualStealthActive(app);
        }

        @Override
        public boolean isAutoStealthActive() {
            return AutoStealthGuard.isAutoStealthCurrentlyActive();
        }

        @Override
        public boolean isPackageBlacklisted(Context app, String packageName) {
            return app != null && packageName != null && !packageName.isEmpty()
                    && ConfigManager.isPackageBlacklisted(app, packageName);
        }

        @Override
        public Set<String> getCustomProtectedSet(Context app) {
            if (app == null) return Collections.emptySet();
            return AutoStealthGuard.parseCustomProtectedSet(ConfigManager.getPrivacyBlacklist(app));
        }

        @Override
        public boolean isOcrAvailable(Context app) {
            return LocalOcrEngine.isAvailable(app);
        }

        @Override
        public LocalOcrEngine.OcrResult recognizeJpegBase64(
                Context app, String base64Image, int screenW, int screenH, long timeoutMs) {
            return LocalOcrEngine.recognizeJpegBase64Sync(app, base64Image, screenW, screenH, timeoutMs);
        }

        @Override
        public String checkSensitiveByA11y(ShellMindAccessibilityService svc, int displayId) {
            if (svc == null) return null;
            if (displayId > 0) {
                String[] guard = svc.evaluateGuardAcrossDisplay(displayId);
                if (guard != null && guard.length >= 2 && "payment_blocked".equals(guard[0])) {
                    return !guard[1].isEmpty() ? guard[1] : "支付/密码界面安全冻结";
                }
                return null;
            }
            return svc.scanSensitiveAcrossAllWindows();
        }

        @Override
        public boolean isPointPaymentConfirmByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y) {
            return svc != null && svc.isPointOnPaymentConfirmButton(displayId, x, y);
        }

        @Override
        public boolean clickByA11y(ShellMindAccessibilityService svc, int displayId, String targetText, String stepTag) {
            if (svc == null) return false;
            return displayId > 0
                    ? svc.clickNodeByTextOnDisplay(displayId, targetText)
                    : svc.clickNodeByText(targetText, stepTag);
        }

        @Override
        public boolean tapByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y, String title, String stepTag) {
            if (svc == null) return false;
            return displayId > 0
                    ? svc.dispatchTapOnDisplay(displayId, x, y)
                    : svc.dispatchTap(x, y, null, title, stepTag);
        }

        @Override
        public boolean swipeByA11y(ShellMindAccessibilityService svc, int displayId, int x1, int y1, int x2, int y2, int durationMs) {
            if (svc == null) return false;
            return displayId > 0
                    ? svc.dispatchSwipeOnDisplay(displayId, x1, y1, x2, y2, durationMs)
                    : svc.dispatchSwipe(x1, y1, x2, y2, durationMs);
        }

        @Override
        public boolean inputTextByA11y(ShellMindAccessibilityService svc, int displayId, String text) {
            if (svc == null) return false;
            return displayId > 0
                    ? svc.inputTextOnDisplay(displayId, text)
                    : svc.inputTextIntoEditable(text);
        }

        @Override
        public boolean pasteIntoFocusedByA11y(ShellMindAccessibilityService svc, int displayId) {
            return svc != null && displayId <= 0 && svc.pasteIntoFocusedNode();
        }

        @Override
        public boolean globalActionByA11y(ShellMindAccessibilityService svc, int displayId, String keyName) {
            if (svc == null || displayId > 0) return false;
            if ("back".equals(keyName)) {
                return svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            }
            if ("home".equals(keyName)) {
                return svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            }
            return false;
        }

        @Override
        public boolean pasteViaClipboardAndKeyEvent(Context app, PrivilegeExecutor.Mode mode, int displayId, String text) {
            if (app == null || text == null) return false;
            try {
                final ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) return false;
                ClipData oldClip = null;
                try {
                    if (cm.hasPrimaryClip()) oldClip = cm.getPrimaryClip();
                } catch (Throwable ignored) {}
                final ClipData snapshot = oldClip;
                cm.setPrimaryClip(ClipData.newPlainText("sm_unified_paste", text));

                boolean pasted = false;
                if (displayId <= 0) {
                    ShellMindAccessibilityService active = ShellMindAccessibilityService.getActiveInstance();
                    if (active != null) {
                        try {
                            pasted = active.pasteIntoFocusedNode();
                        } catch (Throwable ignored) {}
                    }
                }
                if (!pasted) {
                    String cmd = buildInputPrefix(displayId) + "keyevent 279";
                    pasted = isShellInputSuccess(PrivilegeExecutor.execute(mode, cmd));
                }

                long restoreDelayMs = text.length() > 200 ? 600L : 320L;
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        if (snapshot != null) {
                            cm.setPrimaryClip(snapshot);
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            cm.clearPrimaryClip();
                        }
                    } catch (Throwable ignored) {}
                }, restoreDelayMs);
                return pasted;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public String execShell(PrivilegeExecutor.Mode mode, String cmd) {
            return PrivilegeExecutor.execute(mode, cmd);
        }

        @Override
        public PrivilegeExecutor.Mode resolveExecMode(int displayId) {
            if (PrivilegeExecutor.isShizukuGranted()) {
                return PrivilegeExecutor.Mode.SHIZUKU;
            }
            return PrivilegeExecutor.detectBestMode();
        }
    }
}
