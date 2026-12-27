package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

/**
 * ShellMind v4.3.5 统一视觉识字与触控底座 (UnifiedScreenEngine) 纯 JVM 单元测试：
 * 覆盖主屏/副屏 0 控件离线中文 OCR 兜底、微信非敏感放行、支付/指纹支付/银行严格拦截、
 * OCR 3 秒坐标缓存与 click_text 像素点击、screen_ocr 去空壳、前台全动作批处理与长文粘贴、
 * 以及副屏开屏卡滞检测与切前台接管引导。
 */
public class UnifiedScreenEngineTest {

    private static final class FakeBridge implements UnifiedScreenEngine.Bridge {
        final AtomicLong clockMs = new AtomicLong(1_700_000_000_000L);
        final AtomicInteger captureCalls = new AtomicInteger(0);
        final AtomicInteger ocrCalls = new AtomicInteger(0);
        final List<String> shellCommands = new ArrayList<>();
        final List<String> pastedTexts = new ArrayList<>();

        int mainW = 1080;
        int mainH = 2400;
        int bgW = 720;
        int bgH = 1600;
        String capturedB64 = "ZmFrZS1qcGVnLWZyYW1l";
        JSONObject a11ySnap = new JSONObject();
        String foregroundPkg = "";
        UnifiedScreenEngine.PackageMeta pkgMeta =
                new UnifiedScreenEngine.PackageMeta("", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        boolean manualStealth = false;
        boolean autoStealth = false;
        Set<String> blacklistedPkgs = new HashSet<>();
        Set<String> customProtected = new HashSet<>();
        boolean ocrAvailable = true;
        LocalOcrEngine.OcrResult nextOcrResult =
                LocalOcrEngine.OcrResult.success("mlkit-chinese-offline", 88L, Collections.emptyList());
        boolean a11yClickResult = false;
        boolean a11yTapResult = false;
        boolean a11ySwipeResult = false;
        boolean a11yInputResult = false;
        boolean pasteKeyEventResult = true;
        String a11ySensitiveReason = null;

        @Override public long nowMs() { return clockMs.get(); }

        @Override public int[] getDisplaySize(Context app, int displayId) {
            return displayId > 0 ? new int[]{bgW, bgH} : new int[]{mainW, mainH};
        }

        @Override public String captureDisplayJpegBase64(Context app, int displayId, int maxSide, int quality) {
            captureCalls.incrementAndGet();
            return capturedB64;
        }

        @Override public JSONObject readAccessibilitySnapshot(Context app, int displayId, String preferPkg, int maxNodes) {
            try {
                return new JSONObject(a11ySnap.toString());
            } catch (Throwable ignored) {
                return new JSONObject();
            }
        }

        @Override public String resolveForegroundPackage(Context app, int displayId, ShellMindAccessibilityService svc) {
            return foregroundPkg;
        }

        @Override public UnifiedScreenEngine.PackageMeta getPackageMeta(Context app, String packageName) {
            return pkgMeta;
        }

        @Override public boolean isManualStealthActive(Context app) { return manualStealth; }
        @Override public boolean isAutoStealthActive() { return autoStealth; }
        @Override public boolean isPackageBlacklisted(Context app, String packageName) {
            return packageName != null && blacklistedPkgs.contains(packageName);
        }
        @Override public Set<String> getCustomProtectedSet(Context app) { return customProtected; }
        @Override public boolean isOcrAvailable(Context app) { return ocrAvailable; }

        @Override public LocalOcrEngine.OcrResult recognizeJpegBase64(
                Context app, String base64Image, int screenW, int screenH, long timeoutMs) {
            ocrCalls.incrementAndGet();
            return nextOcrResult;
        }

        @Override public String checkSensitiveByA11y(ShellMindAccessibilityService svc, int displayId) {
            return a11ySensitiveReason;
        }
        @Override public boolean isPointPaymentConfirmByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y) {
            return false;
        }
        @Override public boolean clickByA11y(ShellMindAccessibilityService svc, int displayId, String targetText, String stepTag) {
            return a11yClickResult;
        }
        @Override public boolean tapByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y, String title, String stepTag) {
            return a11yTapResult;
        }
        @Override public boolean swipeByA11y(ShellMindAccessibilityService svc, int displayId, int x1, int y1, int x2, int y2, int durationMs) {
            return a11ySwipeResult;
        }
        @Override public boolean inputTextByA11y(ShellMindAccessibilityService svc, int displayId, String text) {
            return a11yInputResult;
        }
        @Override public boolean pasteIntoFocusedByA11y(ShellMindAccessibilityService svc, int displayId) {
            return false;
        }
        @Override public boolean globalActionByA11y(ShellMindAccessibilityService svc, int displayId, String keyName) {
            return false;
        }
        @Override public boolean pasteViaClipboardAndKeyEvent(Context app, PrivilegeExecutor.Mode mode, int displayId, String text) {
            pastedTexts.add(text);
            String prefix = displayId > 0 ? ("input -d " + displayId + " ") : "input ";
            shellCommands.add(prefix + "keyevent 279");
            return pasteKeyEventResult;
        }
        @Override public String execShell(PrivilegeExecutor.Mode mode, String cmd) {
            shellCommands.add(cmd);
            return "(执行完成，退出码 0，无输出)";
        }
        @Override public PrivilegeExecutor.Mode resolveExecMode(int displayId) {
            return PrivilegeExecutor.Mode.SHIZUKU;
        }
    }

    private FakeBridge bridge;

    @Before
    public void setUp() {
        UnifiedScreenEngine.resetForTest();
        bridge = new FakeBridge();
        UnifiedScreenEngine.setBridgeForTest(bridge);
    }

    @After
    public void tearDown() {
        UnifiedScreenEngine.resetForTest();
    }

    @Test
    public void wechatZeroControlsTriggersOcrWithExactCoordinatesAndIsNotBlocked() throws Exception {
        // 1. 确认微信本身绝不会被 AutoStealthGuard 误归类为 finance/payment
        AutoStealthGuard.Decision wxDecision = AutoStealthGuard.evaluate(
                "com.tencent.mm",
                AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT,
                "微信",
                Collections.emptySet());
        assertFalse("WeChat package must never be misclassified as stealth/finance", wxDecision.shouldStealth);
        assertEquals("none", wxDecision.category);

        // 2. 模拟微信前台 0 控件无障碍返回
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "com.tencent.mm")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.tencent.mm";
        bridge.pkgMeta = new UnifiedScreenEngine.PackageMeta("微信", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 96L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("发现", 580, 2240, 700, 2320),
                        new LocalOcrEngine.OcrLine("小程序", 120, 1480, 320, 1560),
                        new LocalOcrEngine.OcrLine("人民法院在线服务", 160, 420, 640, 500),
                        new LocalOcrEngine.OcrLine("我要立案", 340, 1180, 740, 1280)
                ));

        UnifiedScreenEngine.ScreenSnapshot snap = UnifiedScreenEngine.readScreen(null, 0, "", 60, false);
        assertTrue(snap.ok);
        assertFalse(snap.sensitive);
        assertTrue(snap.ocrFallbackUsed);
        assertEquals("ocr_fallback", snap.getSource());
        assertEquals(4, snap.getOcrLineCount());
        assertEquals(1, bridge.captureCalls.get());
        assertEquals(1, bridge.ocrCalls.get());

        JSONObject json = snap.toJson();
        assertEquals("com.tencent.mm", json.getString("package"));
        assertEquals("ocr_fallback", json.getString("source"));
        assertTrue(json.getBoolean("ocrFallbackUsed"));
        assertEquals(4, json.getInt("ocrLineCount"));
        assertEquals(1080, json.getInt("screenWidth"));
        assertEquals(2400, json.getInt("screenHeight"));

        String digestStr = json.getJSONArray("pageDigest").toString();
        assertTrue(digestStr.contains("发现 [640,2280]"));
        assertTrue(digestStr.contains("小程序 [220,1520]"));
        assertTrue(digestStr.contains("人民法院在线服务 [400,460]"));
        assertTrue(digestStr.contains("我要立案 [540,1230]"));
        assertEquals(4, json.getJSONObject("ocrNodes").getJSONArray("nodes").length());
    }

    @Test
    public void paymentPasswordFingerprintAndBankScreensAreStrictlyBlocked() throws Exception {
        // 1. 显式加入隐私黑名单的银行 App：截帧前即拦截，0 截帧、0 OCR、0 点击
        bridge.customProtected.add("com.example.mobilebank");
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "com.example.mobilebank")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.example.mobilebank";
        bridge.pkgMeta = new UnifiedScreenEngine.PackageMeta("手机银行", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);

        UnifiedScreenEngine.ScreenSnapshot bankSnap = UnifiedScreenEngine.readScreen(null, 0, "", 60, true);
        assertTrue(bankSnap.sensitive);
        assertEquals("payment_blocked", bankSnap.guardState);
        assertEquals("Blacklisted banking screen must NEVER capture frames", 0, bridge.captureCalls.get());
        assertEquals("Blacklisted banking screen must NEVER run OCR", 0, bridge.ocrCalls.get());

        UnifiedScreenEngine.ActionOutcome bankClick =
                UnifiedScreenEngine.clickText(null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, "转账", "test");
        assertTrue(bankClick.blocked);
        assertFalse(bankClick.ok);
        assertTrue(bridge.shellCommands.isEmpty());

        // 2. 微信内弹出「输入支付密码」自绘屏：OCR 二次复检必须拦截且清缓存
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "com.tencent.mm")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.tencent.mm";
        bridge.pkgMeta = new UnifiedScreenEngine.PackageMeta("微信", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 70L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("请输入支付密码", 260, 500, 820, 580),
                        new LocalOcrEngine.OcrLine("¥ 128.00", 380, 620, 700, 700)));

        UnifiedScreenEngine.ScreenSnapshot pinSnap = UnifiedScreenEngine.readScreen(null, 0, "", 60, false);
        assertTrue(pinSnap.sensitive);
        assertEquals("payment_blocked", pinSnap.guardState);
        assertEquals(0, pinSnap.toJson().getInt("nodeCount"));
        assertNull("Sensitive OCR must NOT be cached",
                UnifiedScreenEngine.findTextPointByOcr(null, 0, "请输入支付密码", false));

        // 3. 微信弹出「指纹支付」：OCR 二次复检必须严格拦截
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 65L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("请验证已有指纹", 260, 1400, 820, 1460),
                        new LocalOcrEngine.OcrLine("指纹支付", 380, 1500, 700, 1560)));
        UnifiedScreenEngine.ScreenSnapshot fpSnap = UnifiedScreenEngine.readScreen(null, 0, "", 60, false);
        assertTrue("Fingerprint payment modal must be blocked", fpSnap.sensitive);
        assertEquals("payment_blocked", fpSnap.guardState);

        // 4. 支付确认按钮硬护栏
        UnifiedScreenEngine.ActionOutcome confirmPay =
                UnifiedScreenEngine.clickText(null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, "确认付款", "test");
        assertTrue(confirmPay.blocked);
        assertFalse(confirmPay.ok);
        assertTrue(bridge.shellCommands.isEmpty());
    }

    @Test
    public void clickTextFallsBackToOcrCacheAndFreshCaptureAndSubTextMatching() throws Exception {
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "com.tencent.mm")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.tencent.mm";
        bridge.pkgMeta = new UnifiedScreenEngine.PackageMeta("微信", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 80L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("点击我要立案提交诉讼材料", 80, 800, 980, 880),
                        new LocalOcrEngine.OcrLine("我要立案", 340, 1180, 740, 1280),
                        new LocalOcrEngine.OcrLine("微信 通讯录 发现 我", 0, 2240, 1080, 2360)));

        // 先看屏一次填充 3 秒 OCR 缓存
        UnifiedScreenEngine.ScreenSnapshot snap = UnifiedScreenEngine.readScreen(null, 0, "", 60, false);
        assertTrue(snap.ocrFallbackUsed);
        assertEquals(1, bridge.captureCalls.get());

        // 匹配优先级校验：精确按钮「我要立案」优先于长句「点击我要立案提交诉讼材料」
        UnifiedScreenEngine.OcrMatch exactMatch =
                UnifiedScreenEngine.findTextPointByOcr(null, 0, "我要立案", false);
        assertNotNull(exactMatch);
        assertTrue(exactMatch.fromCache);
        assertEquals(540, exactMatch.cx);
        assertEquals(1230, exactMatch.cy);

        // 整行子串匹配校验：「发现」在「微信 通讯录 发现 我」右侧区间，不是整行中心 540
        UnifiedScreenEngine.OcrMatch subMatch =
                UnifiedScreenEngine.findTextPointByOcr(null, 0, "发现", false);
        assertNotNull(subMatch);
        assertTrue("Substring X should shift toward '发现' position (> 600), actual=" + subMatch.cx,
                subMatch.cx > 600 && subMatch.cx < 900);

        // 紧接着在 3 秒内点击「我要立案」：零重复截帧直接命中缓存并走 input tap 540 1230
        bridge.clockMs.addAndGet(800L);
        UnifiedScreenEngine.ActionOutcome res1 =
                UnifiedScreenEngine.clickText(null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, "我要立案", "step1");
        assertTrue(res1.ok);
        assertEquals("ocr", res1.via);
        assertEquals(540, res1.x);
        assertEquals(1230, res1.y);
        assertEquals("OK (ocr [540,1230])", res1.formatStepLog());
        assertEquals("Cache hit must avoid re-capturing frame", 1, bridge.captureCalls.get());
        assertEquals(Collections.singletonList("input tap 540 1230"), bridge.shellCommands);

        // 点击后缓存已失效，再次点击自动触发新截帧与新 OCR（模拟进入下一页或缓存过期）
        bridge.clockMs.addAndGet(4000L);
        UnifiedScreenEngine.ActionOutcome res2 =
                UnifiedScreenEngine.clickText(null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, "我要立案", "step2");
        assertTrue(res2.ok);
        assertEquals(2, bridge.captureCalls.get());
        assertEquals(2, bridge.ocrCalls.get());

        // 副屏 displayId=2 点击应带 -d 2
        bridge.shellCommands.clear();
        UnifiedScreenEngine.ActionOutcome bgRes =
                UnifiedScreenEngine.clickText(null, null, PrivilegeExecutor.Mode.SHIZUKU, 2, "我要立案", "bgStep");
        assertTrue(bgRes.ok);
        assertEquals(Collections.singletonList("input -d 2 tap 540 1230"), bridge.shellCommands);
    }

    @Test
    public void invokeOemScreenOcrReturnsRealOcrTextAndCoordinatesInsteadOfEmptyStub() throws Exception {
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "com.tencent.mm")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.tencent.mm";
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 75L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("人民法院在线服务", 180, 260, 720, 340),
                        new LocalOcrEngine.OcrLine("民事一审立案", 220, 960, 680, 1040)));

        String raw = OemPrivilegeDiscovery.invokeByRole(null, OemPrivilegeDiscovery.ROLE_SCREEN_OCR, "");
        assertFalse("Must no longer return empty fallback stub message", raw.contains("未探测到"));
        assertTrue("Must return structured JSON", raw.trim().startsWith("{"));

        JSONObject obj = new JSONObject(raw);
        assertTrue(obj.getBoolean("ok"));
        assertFalse(obj.getBoolean("sensitive"));
        assertEquals("screen_ocr", obj.getString("role"));
        assertEquals("shellmind_unified_screen_ocr", obj.getString("channel"));
        assertEquals("ocr_fallback", obj.getString("source"));
        assertEquals(2, obj.getInt("ocrLineCount"));
        assertTrue(obj.getJSONArray("pageDigest").toString().contains("民事一审立案 [450,1000]"));
    }

    @Test
    public void foregroundUiActionBatchSupportsSwipeScrollPasteLongTextAndEmptyPkgTolerance() throws Exception {
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 0)
                .put("package", "")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        // 模拟微信窗口无障碍返回空包名、dumpsys 也返回空包名：expected_package 不应误判跳变！
        bridge.foregroundPkg = "";
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 60L,
                Collections.singletonList(new LocalOcrEngine.OcrLine("诉讼请求输入框", 100, 600, 900, 700)));

        // 生成 3300 字模拟起诉状正文
        StringBuilder longComplaint = new StringBuilder();
        while (longComplaint.length() < 3300) {
            longComplaint.append("原告请求判令被告依法履行合同义务并承担本案全部诉讼费用。");
        }
        String complaintText = longComplaint.substring(0, 3300);

        JSONArray steps = new JSONArray()
                .put(new JSONObject().put("op", "click_text").put("target", "诉讼请求输入框"))
                .put(new JSONObject().put("op", "paste_text").put("text", complaintText))
                .put(new JSONObject().put("op", "scroll_down"))
                .put(new JSONObject().put("op", "scroll_up"))
                .put(new JSONObject().put("op", "swipe").put("x1", 500).put("y1", 1500).put("x2", 500).put("y2", 700).put("ms", 300))
                .put(new JSONObject().put("op", "enter"));

        JSONObject args = new JSONObject()
                .put("expected_package", "com.tencent.mm")
                .put("steps", steps);

        String log = CommandCoordinator.executeForegroundUiActionBatch(null, args);
        assertFalse("Empty package must not trigger false window-switch abort", log.contains("窗口跳变为"));
        assertTrue(log.contains("Step 1 [click_text]: OK (ocr [500,650])"));
        assertTrue(log.contains("Step 2 [paste_text]: OK (keyevent_paste)"));
        assertTrue(log.contains("Step 3 [scroll_down]: OK (shell)"));
        assertTrue(log.contains("Step 4 [scroll_up]: OK (shell)"));
        assertTrue(log.contains("Step 5 [swipe]: OK (shell)"));
        assertTrue(log.contains("Step 6 [enter]: OK (shell)"));

        assertEquals(1, bridge.pastedTexts.size());
        assertEquals(3300, bridge.pastedTexts.get(0).length());
        assertTrue(bridge.shellCommands.contains("input tap 500 650"));
        assertTrue(bridge.shellCommands.contains("input keyevent 279"));
        assertTrue(bridge.shellCommands.contains("input swipe 500 1500 500 700 300"));
        assertTrue(bridge.shellCommands.contains("input keyevent 66"));

        // 如果真的切到了别的非空包名，应立即中止
        bridge.foregroundPkg = "com.example.otherapp";
        String abortLog = CommandCoordinator.executeForegroundUiActionBatch(
                null,
                new JSONObject()
                        .put("expected_package", "com.tencent.mm")
                        .put("steps", new JSONArray().put(new JSONObject().put("op", "enter"))));
        assertTrue(abortLog.contains("窗口跳变为 com.example.otherapp"));

        // 单步快捷参数解析校验
        JSONArray quickSteps = CommandCoordinator.resolveForegroundUiSteps(
                new JSONObject().put("key_action", "scroll_down"));
        assertEquals(1, quickSteps.length());
        assertEquals("scroll_down", quickSteps.getJSONObject(0).getString("op"));
    }

    @Test
    public void bgDisplayDetectsConsecutiveSplashStuckAndRecommendsForegroundVisualOcr() throws Exception {
        bridge.a11ySnap = new JSONObject()
                .put("displayId", 2)
                .put("package", "com.tencent.mm")
                .put("guardState", "normal")
                .put("nodeCount", 0)
                .put("nodes", new JSONArray());
        bridge.foregroundPkg = "com.tencent.mm";
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 72L,
                Collections.singletonList(new LocalOcrEngine.OcrLine("人民法院在线服务", 180, 620, 540, 680)));

        // 第 1 次读副屏：仅 1 行开屏标题，尚未判定卡滞
        UnifiedScreenEngine.ScreenSnapshot snap1 = UnifiedScreenEngine.readScreen(null, 2, "com.tencent.mm", 60, false);
        assertFalse(snap1.stuckOnSplash);
        assertFalse(snap1.toJson().optBoolean("stuckOnSplash", false));

        // 第 2 次读副屏：仍是 0 控件 + 相同 1 行开屏标题 -> 准确标出 stuckOnSplash=true 与推荐切前台视觉 OCR
        bridge.clockMs.addAndGet(1500L);
        UnifiedScreenEngine.ScreenSnapshot snap2 = UnifiedScreenEngine.readScreen(null, 2, "com.tencent.mm", 60, false);
        assertTrue("Second identical single-line splash read must flag stuckOnSplash", snap2.stuckOnSplash);
        assertEquals(UnifiedScreenEngine.FALLBACK_FOREGROUND_VISUAL_OCR, snap2.recommendedFallback);
        JSONObject j2 = snap2.toJson();
        assertTrue(j2.getBoolean("stuckOnSplash"));
        assertEquals("foreground_visual_ocr", j2.getString("recommendedFallback"));
        assertTrue(j2.getString("fallbackHint").contains("query_ui_tree"));

        // 页面加载完成后（>2 行文字）：卡滞标志自动复位
        bridge.nextOcrResult = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 85L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("人民法院在线服务", 180, 120, 540, 170),
                        new LocalOcrEngine.OcrLine("我要立案", 80, 420, 320, 480),
                        new LocalOcrEngine.OcrLine("我的案件", 400, 420, 640, 480)));
        UnifiedScreenEngine.ScreenSnapshot snap3 = UnifiedScreenEngine.readScreen(null, 2, "com.tencent.mm", 60, false);
        assertFalse(snap3.stuckOnSplash);
    }

    @Test
    public void toolSchemasAndSourceHygieneAndVersion438() throws Exception {
        assertEquals(52, BuildConfig.VERSION_CODE);
        assertEquals("4.3.9", BuildConfig.VERSION_NAME);

        JSONArray decls = AiRouterClient.buildToolDeclarations(null, false, "帮我操作微信小程序");
        JSONObject queryUi = null;
        JSONObject uiBatch = null;
        JSONObject bgSession = null;
        JSONObject oemCap = null;
        for (int i = 0; i < decls.length(); i++) {
            JSONObject d = decls.getJSONObject(i);
            String n = d.getString("name");
            if ("query_ui_tree".equals(n)) queryUi = d;
            else if ("ui_action_batch".equals(n)) uiBatch = d;
            else if ("bg_app_session".equals(n)) bgSession = d;
            else if ("invoke_oem_capability".equals(n)) oemCap = d;
        }
        assertNotNull(queryUi);
        assertNotNull(uiBatch);
        assertNotNull(bgSession);
        assertNotNull(oemCap);

        assertTrue(queryUi.getString("description").contains("OCR"));
        assertTrue(queryUi.getJSONObject("parameters").getJSONObject("properties").has("force_ocr"));
        String batchOps = uiBatch.getJSONObject("parameters").getJSONObject("properties")
                .getJSONObject("steps").getJSONObject("items").getJSONObject("properties")
                .getJSONObject("op").getString("description");
        for (String op : Arrays.asList("click_text", "click_xy", "swipe", "scroll_down", "scroll_up", "paste_text", "enter", "back", "home", "wait")) {
            assertTrue("ui_action_batch schema must declare op: " + op, batchOps.contains(op));
        }
        assertTrue(bgSession.getString("description").contains("stuckOnSplash"));
        assertTrue(oemCap.getString("description").contains("screen_ocr"));
        assertTrue(oemCap.getString("description").contains("OCR"));

        // UnifiedScreenEngine 源码零彩色 emoji、零商业包名硬编码守卫
        File direct = new File("app/src/main/java/io/github/shellmind/UnifiedScreenEngine.java");
        File upOne = new File("../app/src/main/java/io/github/shellmind/UnifiedScreenEngine.java");
        File srcFile = direct.exists() ? direct : upOne;
        assertTrue("UnifiedScreenEngine.java must exist", srcFile.isFile());
        String src = new String(Files.readAllBytes(srcFile.toPath()), StandardCharsets.UTF_8);
        assertFalse("UnifiedScreenEngine.java must have zero color emoji", MonoIcons.containsColorEmoji(src));
        for (String banned : Arrays.asList("C:\\Users\\", "com.taobao", "com.tencent", "com.eg.android.AlipayGphone")) {
            assertFalse("UnifiedScreenEngine.java must not hardcode commercial literal: " + banned, src.contains(banned));
        }
    }
}
