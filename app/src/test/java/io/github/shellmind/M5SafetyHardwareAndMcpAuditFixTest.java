package io.github.shellmind;

import android.content.Context;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * 包 M5 专项回归单测（纯 JVM）：
 * 1. 动作层支付/密码/验证码/转账真红线防绕过（含父容器子树检查、无障碍关+OCR过期禁盲点）与防误杀（「行李箱密码锁 ¥199」「关闭免密支付」「密码设置说明」）；
 * 2. 悬浮窗高危审批移除 FLAG_SHOW_WHEN_LOCKED、去除商业输入法包名、审批失败保留卡片不假成功；
 * 3. 无障碍主线程手势防自锁策略、Camera2 互斥锁防多放/有限超时、Bitmap 引用计数防跨线程 UAF、首次授权限防二次开相机竞态；
 * 4. WirelessAdbPairer SPAKE2 点/单位元/低阶点/规范编码强校验与 NSD 硬超时自动释放；
 * 5. BgVirtualDisplayManager Shell 空输出/非零退出码/全 MISS 不再假报 ok: true；
 * 6. MobileCompanionServer `/mcp` 声明 mobile_status、统一返回消除 Base64 3 份膨胀、方向 A 批准返新 token、中继超时清 pendingOutbox 防幽灵重放、动态端口自描述；
 * 7. RemoteRelayCommandPoller 并发原子去重消灭 WS/轮询切换双执行、隐身立即中止阻塞读与锁屏 Doze 省电休眠。
 */
public class M5SafetyHardwareAndMcpAuditFixTest {

    @Before
    public void setUp() {
        UnifiedScreenEngine.resetForTest();
    }

    @After
    public void tearDown() {
        UnifiedScreenEngine.resetForTest();
        WirelessAdbPairer.stopPairingDiscovery();
    }

    // ==================== 1. 动作层真红线防绕过 + 防误杀 ====================

    @Test
    public void paymentGuardBlocksTruePaymentAndDoesNotFalsePositiveBenignBrowsing() {
        // 1) 真支付/密码/模糊缺字/支付验证码/转账必须拦截
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(true, "普通文案"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "请输入支付密码"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "安全风控\n请输入支密码\n确认付款 299.00元"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "订单金额 ¥199，请输入付密码"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "输入6位密码完成支付"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "密码验证\n确认转账 ¥500"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "请输入短信验证码以完成付款"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "输入转账验证码"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "指纹支付"));
        assertEquals("payment_blocked", ShellMindAccessibilityService.classifyGuardState(false, "安全键盘"));

        // 2) 动作级确认按钮词（含转账与开通免密）拦截
        assertTrue(ShellMindAccessibilityService.isPaymentConfirmText("确认付款"));
        assertTrue(ShellMindAccessibilityService.isPaymentConfirmText("立即支付 ¥199"));
        assertTrue(ShellMindAccessibilityService.isPaymentConfirmText("确认转账"));
        assertTrue(ShellMindAccessibilityService.isPaymentConfirmText("免密支付"));
        assertTrue(ShellMindAccessibilityService.isPaymentConfirmText("立即开通并支付"));

        // 3) 普通商品浏览与说明文案绝不误杀整屏或按钮
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "行李箱密码锁 ¥199"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "20寸万向轮行李箱密码锁\n限时特价 ¥199.00"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "智能门锁指纹密码锁 支付立减¥50"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "关闭免密支付"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "密码设置说明：支持6位数字支付密码，可在安全中心修改"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "忘记支付密码怎么办"));
        assertEquals("normal", ShellMindAccessibilityService.classifyGuardState(false, "如何在论文里说明系统安全性与密码学哈希原理"));

        assertFalse("Closing no-PIN payment must not be blocked as pay button",
                ShellMindAccessibilityService.isPaymentConfirmText("关闭免密支付"));
        assertFalse("Cancelling no-PIN payment must not be blocked as pay button",
                ShellMindAccessibilityService.isPaymentConfirmText("取消免密支付"));
        assertFalse("Managing no-PIN payment must not be blocked as pay button",
                ShellMindAccessibilityService.isPaymentConfirmText("管理免密支付"));
        assertFalse("No-PIN payment guide must not be blocked as pay button",
                ShellMindAccessibilityService.isPaymentConfirmText("免密支付说明"));

        // 4) 父容器子树防绕过（点击 ¥199 兄弟节点不可绕过同容器内的确认付款/密码节点）
        assertTrue("Container with sibling 确认付款 child must be blocked",
                ShellMindAccessibilityService.isClickableContainerUnsafe(
                        false, "", false, Arrays.asList("¥199", "确认付款"), false));
        assertTrue("Container with hidden password child must be blocked",
                ShellMindAccessibilityService.isClickableContainerUnsafe(
                        false, "下一步", false, Collections.singletonList("下一步"), true));
        assertTrue("Container with 提交订单 under active no-PIN window must be blocked",
                ShellMindAccessibilityService.isClickableContainerUnsafe(
                        false, "", true, Arrays.asList("应付 ¥88", "提交订单"), false));
        assertFalse("Ordinary product card container must be allowed",
                ShellMindAccessibilityService.isClickableContainerUnsafe(
                        false, "", false, Arrays.asList("行李箱密码锁", "¥199", "加入购物车"), false));

        // 5) 手势派发在主线程绝不同步 await 防自锁，在后台线程正常同步等待
        assertFalse(ShellMindAccessibilityService.shouldAwaitGestureLatchOnCurrentThread(true));
        assertTrue(ShellMindAccessibilityService.shouldAwaitGestureLatchOnCurrentThread(false));
    }

    @Test
    public void tapXyBlocksStaleOcrCacheBlindTapAndRefreshesCheckWhenA11yDisabled() {
        final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        final AtomicInteger captureCount = new AtomicInteger(0);
        final List<String> shellCalls = new ArrayList<>();
        final AtomicReference<String> capturedB64 = new AtomicReference<>("ZmFrZS1qcGc=");
        final AtomicBoolean ocrAvail = new AtomicBoolean(true);
        final AtomicReference<LocalOcrEngine.OcrResult> nextOcr = new AtomicReference<>(
                LocalOcrEngine.OcrResult.success("mlkit", 50L,
                        Collections.singletonList(new LocalOcrEngine.OcrLine("普通按钮", 100, 100, 300, 180))));

        UnifiedScreenEngine.setBridgeForTest(new MinimalTestBridge() {
            @Override public long nowMs() { return clock.get(); }
            @Override public String captureDisplayJpegBase64(Context app, int displayId, int maxSide, int quality) {
                captureCount.incrementAndGet();
                return capturedB64.get();
            }
            @Override public boolean isOcrAvailable(Context app) { return ocrAvail.get(); }
            @Override public LocalOcrEngine.OcrResult recognizeJpegBase64(
                    Context app, String base64Image, int screenW, int screenH, long timeoutMs) {
                return nextOcr.get();
            }
            @Override public String execShell(PrivilegeExecutor.Mode mode, String cmd) {
                shellCalls.add(cmd);
                return "(执行完成，退出码 0，无输出)";
            }
        });

        // 1) 先看屏写入一次普通页缓存
        UnifiedScreenEngine.readScreen(null, 0, "", 40, true);
        assertEquals(1, captureCount.get());

        // 2) 时间推进 4 秒（> 3 秒缓存过期），新画面变成「确认付款」在 [200, 140]
        clock.addAndGet(4_000L);
        nextOcr.set(LocalOcrEngine.OcrResult.success("mlkit", 55L,
                Collections.singletonList(new LocalOcrEngine.OcrLine("确认付款", 100, 100, 300, 180))));

        UnifiedScreenEngine.ActionOutcome payTap = UnifiedScreenEngine.tapXy(
                null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, 200, 140, "盲点", "test");
        assertTrue("Expired OCR cache must refresh and block pay confirm button", payTap.blocked);
        assertFalse(payTap.ok);
        assertEquals("Expired cache must trigger refresh capture", 2, captureCount.get());
        assertTrue("Blocked tap must not execute shell input", shellCalls.isEmpty());

        // 3) 再过 4 秒，如果刷新截屏为空（无法确认画面安全），必须拒绝高危盲点
        clock.addAndGet(4_000L);
        capturedB64.set("");
        UnifiedScreenEngine.ActionOutcome blindTap = UnifiedScreenEngine.tapXy(
                null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, 500, 500, "盲点", "test");
        assertTrue("Must refuse blind tap when a11y is off and fresh capture fails", blindTap.blocked);
        assertFalse(blindTap.ok);
        assertTrue(shellCalls.isEmpty());

        // 4) 如果离线 OCR 不可用，也必须拒绝高危盲点
        ocrAvail.set(false);
        UnifiedScreenEngine.ActionOutcome noOcrTap = UnifiedScreenEngine.tapXy(
                null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, 500, 500, "盲点", "test");
        assertTrue("Must refuse blind tap when both a11y and OCR are unavailable", noOcrTap.blocked);
        assertTrue(shellCalls.isEmpty());

        // 5) 恢复 OCR 且刷新后为普通安全页，点击安全坐标应放行
        ocrAvail.set(true);
        capturedB64.set("ZmFrZS1qcGc=");
        nextOcr.set(LocalOcrEngine.OcrResult.success("mlkit", 40L,
                Collections.singletonList(new LocalOcrEngine.OcrLine("查看物流", 100, 100, 300, 180))));
        UnifiedScreenEngine.ActionOutcome safeTap = UnifiedScreenEngine.tapXy(
                null, null, PrivilegeExecutor.Mode.SHIZUKU, 0, 200, 140, "查看物流", "test");
        assertTrue("Safe refreshed tap should succeed", safeTap.ok);
        assertFalse(safeTap.blocked);
        assertEquals(Collections.singletonList("input tap 200 140"), shellCalls);
    }

    // ==================== 2. 悬浮窗锁屏安全、去商业包名与审批失败保留卡片 ====================

    @Test
    @SuppressWarnings("deprecation")
    public void overlayHudRemovesLockscreenFlagCommercialImeAndKeepsFailedApprovalCard() throws Exception {
        int normalFlags = OverlayHudManager.buildL1WindowFlags(false);
        int keyboardFlags = OverlayHudManager.buildL1WindowFlags(true);
        assertEquals("L1 normal flags must NOT contain FLAG_SHOW_WHEN_LOCKED",
                0, normalFlags & WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        assertEquals("L1 keyboard flags must NOT contain FLAG_SHOW_WHEN_LOCKED",
                0, keyboardFlags & WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);

        assertFalse(OverlayHudManager.isApprovalOverlayAllowedWhenKeyguardLocked(true));
        assertTrue(OverlayHudManager.isApprovalOverlayAllowedWhenKeyguardLocked(false));

        assertEquals(OverlayHudManager.OverlayApprovalOutcome.FAILED,
                OverlayHudManager.evaluateOverlayApprovalResult(null, false));
        assertEquals(OverlayHudManager.OverlayApprovalOutcome.FAILED,
                OverlayHudManager.evaluateOverlayApprovalResult(new JSONObject().put("ok", false).put("error", "timeout"), false));
        assertEquals(OverlayHudManager.OverlayApprovalOutcome.SUCCEEDED,
                OverlayHudManager.evaluateOverlayApprovalResult(new JSONObject().put("ok", true), false));
        assertEquals(OverlayHudManager.OverlayApprovalOutcome.EXPIRED,
                OverlayHudManager.evaluateOverlayApprovalResult(new JSONObject().put("ok", false), true));
        assertTrue(OverlayHudManager.isQuestionDecideFailure("请求超时失败"));
        assertFalse(OverlayHudManager.isQuestionDecideFailure("已成功回传选择 #1"));

        // 源码静态核验：OverlayHudManager 零 FLAG_SHOW_WHEN_LOCKED 使用、零搜狗/百度输入法包名硬编码
        File srcFile = locateProdSource("OverlayHudManager.java");
        String src = new String(Files.readAllBytes(srcFile.toPath()), StandardCharsets.UTF_8);
        assertFalse("OverlayHudManager must not hardcode Sogou IME package", src.contains("com.sohu.inputmethod.sogou"));
        assertFalse("OverlayHudManager must not hardcode Baidu IME package", src.contains("com.baidu.input"));
        assertFalse("OverlayHudManager must not use WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED",
                src.contains("WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED"));
    }

    // ==================== 3. LiveVisionCameraActivity 资源防泄漏/死锁/UAF/竞态 ====================

    @Test
    public void liveVisionCameraGuardsSemaphoreBitmapUafAndPermissionResumeRace() throws Exception {
        // 1) CameraLockGuard：异常未 acquire 时 releaseIfHeld 绝不把 permits 击穿成 2；已占用时有限超时不死锁
        LiveVisionCameraActivity.CameraLockGuard guard = new LiveVisionCameraActivity.CameraLockGuard();
        assertEquals(1, guard.availablePermits());
        guard.releaseIfHeld();
        guard.releaseIfHeld();
        assertEquals("Unheld release must never inflate Semaphore permits", 1, guard.availablePermits());

        assertTrue(guard.tryAcquire(200L));
        assertEquals(0, guard.availablePermits());
        long t0 = System.currentTimeMillis();
        assertFalse("Second acquire while held must time out instead of ANR deadlock", guard.tryAcquire(60L));
        long elapsed = System.currentTimeMillis() - t0;
        assertTrue("Bounded tryAcquire should return promptly (< 1000ms), elapsed=" + elapsed, elapsed < 1000L);
        guard.releaseIfHeld();
        guard.releaseIfHeld();
        assertEquals("Repeated release must still cap permits at 1", 1, guard.availablePermits());

        // 2) SafeBitmapRef：后台 OCR 线程 retain 期间主线程替换/释放旧帧绝不提前 recycle（防 UAF）
        AtomicInteger recycleCalls = new AtomicInteger(0);
        LiveVisionCameraActivity.SafeBitmapRef ref = new LiveVisionCameraActivity.SafeBitmapRef(
                null, bmp -> recycleCalls.incrementAndGet());
        assertEquals(1, ref.getRefCount());
        assertTrue("Background OCR retain should succeed", ref.retain());
        assertEquals(2, ref.getRefCount());
        // 主线程替换旧帧并释放主线程持有引用
        ref.release();
        assertEquals(1, ref.getRefCount());
        assertFalse("Bitmap must NOT be recycled while background thread holds reference", ref.isRecycledFlag());
        assertEquals(0, recycleCalls.get());
        // 后台线程完成并 release
        ref.release();
        assertEquals(0, ref.getRefCount());
        assertTrue(ref.isRecycledFlag());
        // 重复 release 无副作用，retain 返回 false
        ref.release();
        assertFalse(ref.retain());

        // 3) 首次授权与 onResume 二次开相机竞态守卫
        assertFalse("Must not open camera before activity reaches resumed state",
                LiveVisionCameraActivity.shouldOpenCameraNow(true, false, true, false, false));
        assertFalse("Must not open camera a second time while already opening",
                LiveVisionCameraActivity.shouldOpenCameraNow(true, true, true, false, true));
        assertFalse("Must not open camera when device already opened",
                LiveVisionCameraActivity.shouldOpenCameraNow(true, true, true, true, false));
        assertTrue(LiveVisionCameraActivity.shouldOpenCameraNow(true, true, true, false, false));
    }

    // ==================== 4. WirelessAdbPairer SPAKE2 校验与 NSD 硬超时释放 ====================

    @Test
    public void wirelessAdbPairerRejectsInvalidSpake2PointsAndAutoStopsDiscoveryOnTimeout() throws Exception {
        byte[] password = "123456-test-export-material".getBytes(StandardCharsets.UTF_8);

        // 1) 拒绝单位元点
        byte[] identityBytes = WirelessAdbPairer.ExtendedPoint.IDENTITY.encode();
        WirelessAdbPairer.Spake2Session s1 =
                WirelessAdbPairer.Spake2Session.forAdbPairing(WirelessAdbPairer.Role.CLIENT, password);
        try {
            s1.processPeerMessage(identityBytes);
            fail("SPAKE2 must reject identity point");
        } catch (IllegalArgumentException expected) {
            // expected
        }

        // 2) 拒绝使 q = qStar - peersMask 坍缩为单位元的攻击点（peersMask 本身）
        byte[] rawHash = java.security.MessageDigest.getInstance("SHA-512").digest(password);
        java.math.BigInteger pwScalar = WirelessAdbPairer.fromLittleEndian(rawHash).mod(WirelessAdbPairer.GROUP_L);
        if (pwScalar.testBit(0)) pwScalar = pwScalar.add(WirelessAdbPairer.GROUP_L);
        if (pwScalar.testBit(1)) pwScalar = pwScalar.add(WirelessAdbPairer.GROUP_L.shiftLeft(1));
        if (pwScalar.testBit(2)) pwScalar = pwScalar.add(WirelessAdbPairer.GROUP_L.shiftLeft(2));
        byte[] peersMaskEncoded = WirelessAdbPairer.SPAKE_N.scalarMult(pwScalar).encode();
        WirelessAdbPairer.Spake2Session s2 =
                WirelessAdbPairer.Spake2Session.forAdbPairing(WirelessAdbPairer.Role.CLIENT, password);
        try {
            s2.processPeerMessage(peersMaskEncoded);
            fail("SPAKE2 must reject point whose unmasked value collapses to identity");
        } catch (IllegalArgumentException expected) {
            // expected
        }

        // 3) 拒绝非规范 y >= p 编码
        byte[] nonCanonicalY = new byte[32];
        Arrays.fill(nonCanonicalY, (byte) 0xFF);
        nonCanonicalY[31] = 0x7F;
        try {
            WirelessAdbPairer.ExtendedPoint.decode(nonCanonicalY);
            fail("Ed25519 decode must reject non-canonical y >= p");
        } catch (IllegalArgumentException expected) {
            // expected
        }

        // 4) 正常双方 SPAKE2 交换仍 100% 派生一致共享密钥
        WirelessAdbPairer.Spake2Session client =
                WirelessAdbPairer.Spake2Session.forAdbPairing(WirelessAdbPairer.Role.CLIENT, password);
        WirelessAdbPairer.Spake2Session server =
                WirelessAdbPairer.Spake2Session.forAdbPairing(WirelessAdbPairer.Role.SERVER, password);
        byte[] kClient = client.processPeerMessage(server.getMyMessage());
        byte[] kServer = server.processPeerMessage(client.getMyMessage());
        assertArrayEquals("Valid SPAKE2 peers must derive identical key", kClient, kServer);

        // 5) NSD/MulticastLock 硬超时自动释放
        CountDownLatch releasedLatch = new CountDownLatch(1);
        WirelessAdbPairer.armDiscoverySessionForTimeoutTest(60L, releasedLatch::countDown);
        assertTrue(WirelessAdbPairer.isDiscoveryActive());
        assertTrue("Discovery must auto-release on hard timeout", releasedLatch.await(1500L, TimeUnit.MILLISECONDS));
        assertFalse("Discovery must be inactive after hard timeout", WirelessAdbPairer.isDiscoveryActive());
    }

    // ==================== 5. BgVirtualDisplayManager Shell 判据与全 MISS ====================

    @Test
    public void bgVirtualDisplayShellAndBatchActionRejectEmptyAndAllMiss() {
        assertFalse(UnifiedScreenEngine.isShellInputSuccess(null));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess(""));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess("   "));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess("(执行结束，退出码 1，无输出)"));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess("(执行结束，退出码 255，无输出)"));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess("Permission denied"));
        assertFalse(UnifiedScreenEngine.isShellInputSuccess("命令执行超过 45 秒已自动终止"));
        assertTrue(UnifiedScreenEngine.isShellInputSuccess("(执行完成，退出码 0，无输出)"));

        assertFalse(BgVirtualDisplayManager.isShellLaunchSuccess(""));
        assertFalse(BgVirtualDisplayManager.isShellLaunchSuccess("(执行结束，退出码 1，无输出)"));
        assertFalse(BgVirtualDisplayManager.isShellLaunchSuccess("Error type 3\nActivity class {a/b} does not exist."));
        assertTrue(BgVirtualDisplayManager.isShellLaunchSuccess("Starting: Intent { cmp=com.example.app/.MainActivity }"));

        assertFalse("Empty batch must not report ok=true", BgVirtualDisplayManager.evaluateBatchActionOk(0, 0, 0));
        assertFalse("All-MISS batch must not report ok=true", BgVirtualDisplayManager.evaluateBatchActionOk(3, 0, 3));
        assertTrue("Batch with >=1 succeeded step reports ok=true", BgVirtualDisplayManager.evaluateBatchActionOk(3, 1, 2));
    }

    // ==================== 6. MobileCompanionServer MCP / 方向 A Token / 中继清队 / 单图去重 ====================

    @Test
    public void mobileCompanionServerFixesMcpStatusSingleImageDirectionATokenAndOutboxExpiry() throws Exception {
        final AtomicReference<String> storedToken = new AtomicReference<>("");
        final String sampleB64 = "ZmFrZS1zaW5nbGUtc2NyZWVuc2hvdC1iNjQ=";

        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "654321"; }
            @Override public String getHubToken() { return storedToken.get(); }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {
                storedToken.set(hubToken != null ? hubToken : "");
            }
            @Override public String getDeviceId() { return "dev-m5-test"; }
            @Override public String getDeviceName() { return "Pixel-M5"; }
            @Override public JSONArray getCapabilities() { return new JSONArray().put("mcp_streamable_http"); }
            @Override public boolean isVirtualDisplayReady() { return true; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) {
                JSONObject res = new JSONObject();
                try {
                    res.put("ok", true);
                    res.put("op", op);
                    res.put("packageName", "com.example.demo");
                    // 故意模拟旧代码重复塞 3 份 Base64，验证 /companion/exec 归一化去重
                    res.put("imageJpegB64", sampleB64);
                    res.put("screenshotJpegB64", sampleB64);
                    res.put("jpegBase64", sampleB64);
                } catch (Throwable ignored) {}
                return res;
            }
        };

        // 使用动态端口 0（绝不假定 8953）
        MobileCompanionServer server = new MobileCompanionServer(0, false, 0, bridge);
        server.start();
        try {
            int dynamicPort = server.getPort();
            assertTrue(dynamicPort > 0);
            String base = "http://127.0.0.1:" + dynamicPort;

            // 1) 方向 A 配对未预传 hubToken：批准后 /pair/status 必须返回新颁发的 token 供通用 MCP 客户端保存
            JSONObject pairReq = new JSONObject()
                    .put("requestId", "req-m5-no-token")
                    .put("desktopName", "GenericMcpClient");
            HttpResp reqResp = httpCall("POST", base + "/companion/pair/request", null, pairReq.toString());
            assertEquals(200, reqResp.code);
            assertTrue(server.approvePairRequest("req-m5-no-token"));

            HttpResp statusResp = httpCall("GET", base + "/companion/pair/status?requestId=req-m5-no-token", null, null);
            assertEquals(200, statusResp.code);
            JSONObject statusJson = new JSONObject(statusResp.body);
            assertEquals("approved", statusJson.getString("status"));
            String issuedToken = statusJson.optString("token", "");
            assertFalse("Direction-A approval without pre-supplied token must return newly issued token", issuedToken.isEmpty());
            assertEquals(issuedToken, statusJson.optString("hubToken", ""));
            assertEquals(dynamicPort, statusJson.getInt("port"));

            // 二次轮询不可重放泄露 token
            HttpResp replayResp = httpCall("GET", base + "/companion/pair/status?requestId=req-m5-no-token", null, null);
            JSONObject replayJson = new JSONObject(replayResp.body);
            assertEquals("expired", replayJson.getString("status"));
            assertFalse(replayJson.has("token"));

            // 2) 用刚拿到的 token 调用 POST /mcp tools/list -> 必须包含 mobile_status（不再 401！）
            HttpResp listResp = httpCall("POST", base + "/mcp", issuedToken, new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 1)
                    .put("method", "tools/list")
                    .toString());
            assertEquals(200, listResp.code);
            JSONArray tools = new JSONObject(listResp.body).getJSONObject("result").getJSONArray("tools");
            boolean hasMobileStatus = false;
            for (int i = 0; i < tools.length(); i++) {
                if ("mobile_status".equals(tools.getJSONObject(i).getString("name"))) {
                    hasMobileStatus = true;
                    break;
                }
            }
            assertTrue("MCP tools/list must declare mobile_status", hasMobileStatus);

            // 3) /mcp tools/call mobile_status & /companion/exec op=mobile_status 均自描述当前动态端口
            HttpResp mcpStatusResp = httpCall("POST", base + "/mcp", issuedToken, new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 2)
                    .put("method", "tools/call")
                    .put("params", new JSONObject().put("name", "mobile_status").put("arguments", new JSONObject()))
                    .toString());
            assertEquals(200, mcpStatusResp.code);
            JSONObject mcpStatusText = new JSONObject(new JSONObject(mcpStatusResp.body)
                    .getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"));
            assertEquals(dynamicPort, mcpStatusText.getInt("port"));

            HttpResp execStatusResp = httpCall("POST", base + "/companion/exec", issuedToken, new JSONObject()
                    .put("op", "mobile_status")
                    .toString());
            assertEquals(200, execStatusResp.code);
            JSONObject execStatusJson = new JSONObject(execStatusResp.body);
            assertTrue(execStatusJson.getBoolean("ok"));
            assertEquals(dynamicPort, execStatusJson.getInt("port"));

            // 4) /companion/exec 单张截图 Base64 严禁重复塞 3 份膨胀
            HttpResp execSnapResp = httpCall("POST", base + "/companion/exec", issuedToken, new JSONObject()
                    .put("op", "bg_snapshot")
                    .put("params", new JSONObject().put("includeImage", true))
                    .toString());
            assertEquals(200, execSnapResp.code);
            JSONObject execSnapJson = new JSONObject(execSnapResp.body);
            assertEquals(sampleB64, execSnapJson.getString("imageJpegB64"));
            assertFalse("Duplicate screenshotJpegB64 must be stripped", execSnapJson.has("screenshotJpegB64"));
            assertFalse("Duplicate jpegBase64 must be stripped", execSnapJson.has("jpegBase64"));
            assertEquals("Single screenshot base64 must appear exactly once in response body",
                    1, countOccurrences(execSnapResp.body, sampleB64));

            // 5) 反向中继超时命令必须从 pendingOutbox 彻底删除，杜绝幽灵重放
            JSONObject revRes = server.enqueueAndAwaitReverse(new JSONObject().put("action", "stale_op"), 120L);
            assertNull("Unpolled reverse command should time out to null", revRes);
            assertEquals("Timed-out reverse command must be removed from pendingOutbox",
                    0, server.getPendingOutboxSizeForTest());

            HttpResp outboxResp = httpCall("GET", base + "/companion/outbox", issuedToken, null);
            assertEquals(200, outboxResp.code);
            assertEquals("Timed-out command must never be replayed on later outbox poll",
                    0, new JSONObject(outboxResp.body).getJSONArray("requests").length());
        } finally {
            server.stop();
        }
    }

    // ==================== 7. RemoteRelayCommandPoller 原子去重 + 隐身/Doze 退让 ====================

    @Test
    public void remoteRelayCommandPollerPreventsConcurrentDoubleExecutionAndAbortsOnStealthAndDoze() throws Exception {
        // 1) 16 线程同时投递同一 commandId（模拟 WS 与 HTTP 长轮询切换瞬间竞态）-> 严格只执行 1 次！
        RemoteRelayCommandPoller.InMemoryCommandJournalStore journal =
                new RemoteRelayCommandPoller.InMemoryCommandJournalStore();
        AtomicInteger execCount = new AtomicInteger(0);
        AtomicInteger resultCount = new AtomicInteger(0);
        AtomicReference<RemoteRelayCommandPoller.ExecutionOutcome> lastOutcome = new AtomicReference<>();

        RemoteRelayCommandPoller.CommandExecutor slowExecutor = cmd -> {
            execCount.incrementAndGet();
            try { Thread.sleep(80L); } catch (InterruptedException ignored) {}
            return RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject());
        };
        RemoteRelayCommandPoller.ResultSender resultSender = (devId, cmdId, outcome) -> {
            resultCount.incrementAndGet();
            lastOutcome.set(outcome);
            return true;
        };

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);
        RemoteRelayCommandPoller.RelayCommand dupCmd =
                new RemoteRelayCommandPoller.RelayCommand("cmd-race-001", "mobile_action", new JSONObject(), "2026-12-28T10:00:00Z");
        for (int i = 0; i < threads; i++) {
            pool.execute(() -> {
                try {
                    startGate.await(2, TimeUnit.SECONDS);
                    RemoteRelayCommandPoller.executeRelayCommandWithJournal(
                            "dev-race", dupCmd, journal, slowExecutor, null, resultSender);
                } catch (Throwable ignored) {
                } finally {
                    doneGate.countDown();
                }
            });
        }
        startGate.countDown();
        assertTrue(doneGate.await(5, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals("Concurrent WS/poll delivery must execute mobile_action strictly ONCE", 1, execCount.get());
        assertNotNull(lastOutcome.get());
        assertTrue("Winner execution must succeed, never falsely marked unknown_interrupted", lastOutcome.get().ok);
        assertEquals("", lastOutcome.get().status);
        assertTrue(resultCount.get() >= 1);

        // 2) 开启隐身模式 + stop() 立即中止在途阻塞读，不再后台卡 33 秒偷跑
        AtomicBoolean pairedAndEnabled = new AtomicBoolean(true);
        AtomicBoolean inDoze = new AtomicBoolean(false);
        CountDownLatch enteredPull = new CountDownLatch(1);
        CountDownLatch abortCalled = new CountDownLatch(1);
        AtomicInteger pullExecutions = new AtomicInteger(0);

        RemoteRelayCommandPoller.RuntimeConditionProvider cond = new RemoteRelayCommandPoller.RuntimeConditionProvider() {
            @Override public boolean isPairedAndEnabled() { return pairedAndEnabled.get(); }
            @Override public boolean isNetworkAvailable() { return true; }
            @Override public String getDeviceId() { return "dev-power"; }
            @Override public boolean isDeviceInDozeOrIdle() { return inDoze.get(); }
        };
        RemoteRelayCommandPoller.RelayTransport blockingTransport = new RemoteRelayCommandPoller.RelayTransport() {
            @Override public void abortInFlight() { abortCalled.countDown(); }
            @Override public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                pullExecutions.incrementAndGet();
                enteredPull.countDown();
                try { abortCalled.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "aborted");
            }
            @Override public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "NONE", "", true, "");
            }
        };

        RemoteRelayCommandPoller stealthPoller = new RemoteRelayCommandPoller(
                cond, blockingTransport, cmd -> RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject()),
                ms -> {}, 25_000);
        stealthPoller.start();
        assertTrue("Poller should enter blocking pull", enteredPull.await(2, TimeUnit.SECONDS));
        pairedAndEnabled.set(false);
        stealthPoller.stop();
        assertTrue("Stopping poller on stealth must immediately abort in-flight blocking read",
                abortCalled.await(1, TimeUnit.SECONDS));
        long waitEnd = System.currentTimeMillis() + 1500L;
        while (stealthPoller.isRunning() && System.currentTimeMillis() < waitEnd) {
            Thread.sleep(20L);
        }
        assertFalse("Poller must exit promptly after stealth stop", stealthPoller.isRunning());

        // 3) 锁屏 Doze 休眠期间不发起任何拉取请求，退出 Doze 唤醒后立刻恢复
        pairedAndEnabled.set(true);
        inDoze.set(true);
        CountDownLatch resumedPullLatch = new CountDownLatch(1);
        AtomicInteger dozePullCount = new AtomicInteger(0);
        RemoteRelayCommandPoller.RelayTransport dozeTransport = new RemoteRelayCommandPoller.RelayTransport() {
            @Override public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                dozePullCount.incrementAndGet();
                resumedPullLatch.countDown();
                return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "NONE", "", true, "");
            }
            @Override public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "NONE", "", true, "");
            }
        };
        RemoteRelayCommandPoller dozePoller = new RemoteRelayCommandPoller(
                cond, dozeTransport, cmd -> RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject()),
                ms -> Thread.sleep(20L), 5_000);
        dozePoller.start();
        try {
            long deadline = System.currentTimeMillis() + 1500L;
            while (!dozePoller.isWaitingForDoze() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15L);
            }
            assertTrue("Poller must park in waitingForDoze when device enters Doze", dozePoller.isWaitingForDoze());
            Thread.sleep(120L);
            assertEquals("Zero pull requests allowed while in Doze mode", 0, dozePullCount.get());

            // 退出 Doze 并唤醒后恢复拉取
            inDoze.set(false);
            dozePoller.notifyNetworkAvailable();
            assertTrue("Poller should resume pull promptly after leaving Doze",
                    resumedPullLatch.await(2, TimeUnit.SECONDS));
        } finally {
            dozePoller.stop();
        }
    }

    // ==================== 辅助方法 ====================

    private static int countOccurrences(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) return 0;
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static File locateProdSource(String fileName) {
        File direct = new File("app/src/main/java/io/github/shellmind/" + fileName);
        if (direct.isFile()) return direct;
        File upOne = new File("../app/src/main/java/io/github/shellmind/" + fileName);
        if (upOne.isFile()) return upOne;
        fail("Cannot locate production source: " + fileName);
        return direct;
    }

    private static final class HttpResp {
        final int code;
        final String body;
        HttpResp(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResp httpCall(String method, String urlStr, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (bearerToken != null && !bearerToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = "";
        if (is != null) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            is.close();
            body = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        return new HttpResp(code, body);
    }

    private abstract static class MinimalTestBridge implements UnifiedScreenEngine.Bridge {
        @Override public int[] getDisplaySize(Context app, int displayId) { return new int[]{1080, 2400}; }
        @Override public JSONObject readAccessibilitySnapshot(Context app, int displayId, String preferPkg, int maxNodes) {
            return new JSONObject();
        }
        @Override public String resolveForegroundPackage(Context app, int displayId, ShellMindAccessibilityService svc) {
            return "com.example.shop";
        }
        @Override public UnifiedScreenEngine.PackageMeta getPackageMeta(Context app, String packageName) {
            return new UnifiedScreenEngine.PackageMeta("Shop", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT);
        }
        @Override public boolean isManualStealthActive(Context app) { return false; }
        @Override public boolean isAutoStealthActive() { return false; }
        @Override public boolean isPackageBlacklisted(Context app, String packageName) { return false; }
        @Override public Set<String> getCustomProtectedSet(Context app) { return Collections.emptySet(); }
        @Override public String checkSensitiveByA11y(ShellMindAccessibilityService svc, int displayId) { return null; }
        @Override public boolean isPointPaymentConfirmByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y) { return false; }
        @Override public boolean clickByA11y(ShellMindAccessibilityService svc, int displayId, String targetText, String stepTag) { return false; }
        @Override public boolean tapByA11y(ShellMindAccessibilityService svc, int displayId, int x, int y, String title, String stepTag) { return false; }
        @Override public boolean swipeByA11y(ShellMindAccessibilityService svc, int displayId, int x1, int y1, int x2, int y2, int durationMs) { return false; }
        @Override public boolean inputTextByA11y(ShellMindAccessibilityService svc, int displayId, String text) { return false; }
        @Override public boolean pasteIntoFocusedByA11y(ShellMindAccessibilityService svc, int displayId) { return false; }
        @Override public boolean globalActionByA11y(ShellMindAccessibilityService svc, int displayId, String keyName) { return false; }
        @Override public boolean pasteViaClipboardAndKeyEvent(Context app, PrivilegeExecutor.Mode mode, int displayId, String text) { return false; }
        @Override public PrivilegeExecutor.Mode resolveExecMode(int displayId) { return PrivilegeExecutor.Mode.SHIZUKU; }
    }
}
