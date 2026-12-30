package io.github.shellmind;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind v4.1.0 底座重构纯 JVM 单元测试：
 * 1. ConnectionStateEngine 单一物理真值与「可见但防误触」能力门控引擎；
 * 2. ConfigManager 连接码提前静默预计算与电脑名单一真值持久化；
 * 3. ExoRemoteClient 一次连接/USB 整包自动灌入与非法远程地址安全拦截；
 * 4. WirelessAdbPairer 分屏优先防丢码与 NSD 实时端点监听回调。
 */
public class ShellMindV410FoundationTest {

    // 1. 4G 无 Wi-Fi 纯裸机：局域网灰显锁禁、远程抬主位、无线调试锁第 1 关、诚实顶栏与输入栏提示
    @Test
    public void bareCellularStateLocksLanAndPrefersRemotePrimaryWithHonestHints() {
        ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(false)
                        .usbTunnelReady(false)
                        .desktopPaired(false)
                        .desktopOnline(false)
                        .remoteChannelConfigured(false)
                        .localModelConfigured(false)
                        .bgDisplayReady(false)
                        .overlayPermGranted(false)
                        .notifPermGranted(false)
                        .devOptionsEnabled(false)
                        .build()
        );

        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, snap.lanDirectGate.status);
        assertTrue(snap.lanDirectGate.isLocked());
        assertEquals("当前未连 Wi-Fi，连上 Wi-Fi 后自动亮起", snap.lanDirectGate.reason);
        assertEquals("去连 Wi-Fi", snap.lanDirectGate.unlockActionLabel);

        assertTrue(snap.preferRemotePrimary);
        assertEquals(ConnectionStateEngine.GateStatus.READY, snap.remoteChannelGate.status);
        assertEquals("贴入官方远程地址，4G 出门免服务器直连", snap.remoteChannelGate.reason);

        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, snap.wirelessPairLaunchGate.status);
        assertEquals(ConnectionStateEngine.WirelessPairBlocker.WIFI, snap.wirelessPairBlocker);
        assertEquals("先连任意 Wi-Fi 后自动亮起", snap.wirelessPairLaunchGate.reason);
        assertEquals("去连 Wi-Fi", snap.wirelessPairLaunchGate.unlockActionLabel);
        assertEquals(0, snap.wirelessPairReadyStepsCount());

        assertFalse(snap.hasAnyBrain);
        assertEquals("离线可用 · 点此连电脑", snap.topPillText);
        assertEquals("记取件码、整理文字或开开关（点顶部连电脑可问答）", snap.inputHintText);
        assertNotNull(snap.precomputedPairCode);
        assertTrue("Precomputed pair code must always be 6 digits",
                snap.precomputedPairCode.matches("^\\d{6}$"));

        for (String copy : Arrays.asList(
                snap.lanDirectGate.reason,
                snap.lanDirectGate.unlockActionLabel,
                snap.remoteChannelGate.reason,
                snap.bgRelayGate.reason,
                snap.overlayBallGate.reason,
                snap.wirelessPairLaunchGate.reason,
                snap.topPillText,
                snap.inputHintText
        )) {
            assertFalse("User-facing copy must contain zero color emoji: " + copy,
                    MonoIcons.containsColorEmoji(copy));
        }
    }

    // 2. 连上 Wi-Fi 但未开开发者选项：局域网亮绿、非远程主位、无线调试精准锁在第 2 关（及第 3 关通知）
    @Test
    public void wifiWithoutDevOptionsUnlocksLanAndLocksWirelessPairAtStep2AndStep3() {
        ConnectionStateEngine.Snapshot step2 = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .devOptionsEnabled(false)
                        .notifPermGranted(false)
                        .build()
        );

        assertEquals(ConnectionStateEngine.GateStatus.READY, step2.lanDirectGate.status);
        assertEquals("已就绪", step2.lanDirectGate.reason);
        assertFalse(step2.preferRemotePrimary);

        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, step2.wirelessPairLaunchGate.status);
        assertEquals(ConnectionStateEngine.WirelessPairBlocker.DEV_OPTIONS, step2.wirelessPairBlocker);
        assertEquals("先在关于手机连点 7 次版本号开启开发者选项", step2.wirelessPairLaunchGate.reason);
        assertEquals("打开关于手机", step2.wirelessPairLaunchGate.unlockActionLabel);
        assertEquals(1, step2.wirelessPairReadyStepsCount());

        // 开启开发者选项后，缺少通知权限则精准推进到第 3 关
        ConnectionStateEngine.Snapshot step3 = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .devOptionsEnabled(true)
                        .notifPermGranted(false)
                        .build()
        );
        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, step3.wirelessPairLaunchGate.status);
        assertEquals(ConnectionStateEngine.WirelessPairBlocker.NOTIFICATION, step3.wirelessPairBlocker);
        assertEquals("先允许通知权限后自动亮起", step3.wirelessPairLaunchGate.reason);
        assertEquals("允许通知权限", step3.wirelessPairLaunchGate.unlockActionLabel);
        assertEquals(2, step3.wirelessPairReadyStepsCount());
    }

    // 3. Wi-Fi + 开发者选项 + 通知权限全绿：无线调试配对门控亮起 READY
    @Test
    public void allThreeWirelessPairPrerequisitesReadyUnlocksLaunchGate() {
        ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .devOptionsEnabled(true)
                        .notifPermGranted(true)
                        .precomputedPairCode("618293")
                        .build()
        );

        assertEquals(ConnectionStateEngine.GateStatus.READY, snap.wirelessPairLaunchGate.status);
        assertTrue(snap.wirelessPairLaunchGate.isReady());
        assertEquals(ConnectionStateEngine.WirelessPairBlocker.NONE, snap.wirelessPairBlocker);
        assertEquals("3 关前置全部就绪，可前往点出 6 位配对码", snap.wirelessPairLaunchGate.reason);
        assertEquals("", snap.wirelessPairLaunchGate.unlockActionLabel);
        assertEquals(3, snap.wirelessPairReadyStepsCount());
        assertEquals("618293", snap.precomputedPairCode);
    }

    // 4. 副屏未激活 vs 已激活：bgRelayGate 严格切换 LOCKED_VISIBLE <-> READY
    @Test
    public void bgRelayGateStrictlyReflectsBgDisplayReadiness() {
        ConnectionStateEngine.Snapshot locked = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .bgDisplayReady(false)
                        .build()
        );
        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, locked.bgRelayGate.status);
        assertEquals("激活后台副屏后解锁", locked.bgRelayGate.reason);
        assertEquals("去激活", locked.bgRelayGate.unlockActionLabel);

        ConnectionStateEngine.Snapshot ready = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .bgDisplayReady(true)
                        .build()
        );
        assertEquals(ConnectionStateEngine.GateStatus.READY, ready.bgRelayGate.status);
        assertEquals("后台副屏已就绪，允许家里电脑安全回呼", ready.bgRelayGate.reason);
        assertEquals("", ready.bgRelayGate.unlockActionLabel);
    }

    // 5. 悬浮窗未授权 vs 已授权：overlayBallGate 严格切换 LOCKED_VISIBLE <-> READY
    @Test
    public void overlayBallGateStrictlyReflectsOverlayPermission() {
        ConnectionStateEngine.Snapshot locked = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .overlayPermGranted(false)
                        .build()
        );
        assertEquals(ConnectionStateEngine.GateStatus.LOCKED_VISIBLE, locked.overlayBallGate.status);
        assertEquals("允许「显示在其他应用上层」后启用", locked.overlayBallGate.reason);
        assertEquals("去开启", locked.overlayBallGate.unlockActionLabel);

        ConnectionStateEngine.Snapshot ready = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .overlayPermGranted(true)
                        .build()
        );
        assertEquals(ConnectionStateEngine.GateStatus.READY, ready.overlayBallGate.status);
        assertEquals("", ready.overlayBallGate.unlockActionLabel);
    }

    // 6. 顶栏状态与大脑感知优先级：发现同网电脑 / 4G 远程通道 / 有线在线 / 局域网在线 / 本地模型
    @Test
    public void topPillAndBrainDetectionFollowStrictSingleTruthPriority() {
        // 6a. 发现同网电脑（在 Wi-Fi 下且尚未在线）
        ConnectionStateEngine.Snapshot discovered = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopOnline(false)
                        .discoveredLanUrl("http://192.168.1.8:8952/api/workbench-v2")
                        .build()
        );
        assertEquals("已发现同网电脑", discovered.lanDirectGate.reason);
        assertEquals("发现电脑 · 点此连接", discovered.topPillText);
        assertFalse(discovered.hasAnyBrain);

        // 6b. 4G 出门已配远程通道：顶栏直接显示远程通道，且 hasAnyBrain=true
        ConnectionStateEngine.Snapshot remoteOn4g = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(false)
                        .usbTunnelReady(false)
                        .desktopOnline(false)
                        .remoteChannelConfigured(true)
                        .remoteChannelLabel("书房电脑")
                        .build()
        );
        assertTrue(remoteOn4g.preferRemotePrimary);
        assertTrue(remoteOn4g.hasAnyBrain);
        assertEquals("远程通道 · 书房电脑", remoteOn4g.topPillText);
        assertEquals("已就绪，4G 在外可直接免密打开", remoteOn4g.remoteChannelGate.reason);
        assertEquals("说点什么，或发张图…", remoteOn4g.inputHintText);

        // 6c. 有线在线优先级最高
        ConnectionStateEngine.Snapshot usbOnline = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .usbTunnelReady(true)
                        .desktopOnline(true)
                        .desktopName("Lab-PC")
                        .remoteChannelConfigured(true)
                        .build()
        );
        assertEquals("已连电脑 · 有线", usbOnline.topPillText);
        assertTrue(usbOnline.hasAnyBrain);
        assertTrue(usbOnline.lanDirectGate.isReady());

        // 6d. 局域网在线（含电脑名 vs 无电脑名）
        ConnectionStateEngine.Snapshot lanNamed = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopOnline(true)
                        .desktopName("实验室主机")
                        .build()
        );
        assertEquals("已连电脑 · 实验室主机", lanNamed.topPillText);

        ConnectionStateEngine.Snapshot lanUnnamed = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopOnline(true)
                        .build()
        );
        assertEquals("已连电脑 · 局域网", lanUnnamed.topPillText);

        // 6e. 仅配置本地模型
        ConnectionStateEngine.Snapshot localOnly = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .localModelConfigured(true)
                        .build()
        );
        assertTrue(localOnly.hasAnyBrain);
        assertEquals("随身助理", localOnly.topPillText);
        assertEquals("说点什么，或发张图…", localOnly.inputHintText);
    }

    // 7. ConfigManager.ensurePrecomputedPairCode 始终立即返回非空 6 位数字且有效期内稳定、过期静默刷新
    @Test
    public void precomputedPairCodeIsAlwaysReadyStableWithinTtlAndRotatesOnExpiry() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_paircode").toFile();
        try {
            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);

            long t0 = 1_700_000_000_000L;
            String code1 = ConfigManager.ensurePrecomputedPairCode(ctx, t0);
            assertNotNull(code1);
            assertTrue("First precomputed code must be 6 digits: " + code1,
                    code1.matches("^[1-9]\\d{5}$"));

            // 多次读取（未过 5 分钟）必须稳定返回同一个连接码
            String code2 = ConfigManager.ensurePrecomputedPairCode(ctx, t0 + 60_000L);
            String code3 = ConfigManager.ensurePrecomputedPairCode(ctx, t0 + ConfigManager.PAIR_CODE_TTL_MS - 1_000L);
            assertEquals(code1, code2);
            assertEquals(code1, code3);

            // 过期后无需人工点按钮，下次读取自动静默刷新
            String rotated = ConfigManager.ensurePrecomputedPairCode(ctx, t0 + ConfigManager.PAIR_CODE_TTL_MS + 1_000L);
            assertTrue("Rotated code must be 6 digits: " + rotated, rotated.matches("^[1-9]\\d{5}$"));
            assertNotEquals(code1, rotated);

            // 即使无 Context 兜底也绝不返回空串
            String nullCtxCode = ConfigManager.ensurePrecomputedPairCode(null);
            assertTrue(nullCtxCode.matches("^[1-9]\\d{5}$"));

            // saveDesktopName / getDesktopName 共享单一真值
            ConfigManager.saveDesktopName(ctx, "  书房工作站  ");
            assertEquals("书房工作站", ConfigManager.getDesktopName(ctx));
            assertEquals("书房工作站", ConfigManager.getHubDesktopName(ctx));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 8. ExoRemoteClient.applyBootstrapBundle 一次灌入整包配置并严格拦截非法 javascript: 远程地址
    @Test
    public void applyBootstrapBundlePopulatesAllFieldsAndBlocksUnsafeRemoteUrls() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_bootstrap").toFile();
        try {
            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);

            // 8a. 嵌套 bootstrapBundle 一次性灌入 lanUrl + apiToken + hostName + 合法 https:// remoteWebUrl
            JSONObject bundleResp = new JSONObject()
                    .put("ok", true)
                    .put("bootstrapBundle", new JSONObject()
                            .put("lanUrl", "http://192.168.31.18:8952")
                            .put("apiToken", "exo_long_lived_token_abcdef123456")
                            .put("hostName", "书房主力电脑")
                            .put("remoteWebUrl", "https://remote.example.org/workspace/home")
                            .put("hubUrls", new JSONArray()
                                    .put("http://127.0.0.1:8952/api/workbench-v2")
                                    .put("http://192.168.31.18:8952/api/workbench-v2")));

            ExoRemoteClient.BootstrapBundleResult res = ExoRemoteClient.applyBootstrapBundle(ctx, bundleResp);
            assertTrue(res.applied);
            assertEquals("http://192.168.31.18:8952/api/workbench-v2", res.lanUrl);
            assertTrue(res.tokenUpdated);
            assertEquals("书房主力电脑", res.desktopName);
            assertEquals("https://remote.example.org/workspace/home", res.remoteWebUrl);
            assertFalse(res.remoteWebUrlRejected);

            assertEquals("http://192.168.31.18:8952/api/workbench-v2", ConfigManager.getHubUrl(ctx));
            assertEquals("exo_long_lived_token_abcdef123456", ConfigManager.getHubToken(ctx));
            assertEquals("书房主力电脑", ConfigManager.getDesktopName(ctx));

            RemoteWebChannelManager.Config remoteCfg = RemoteWebChannelManager.loadConfig(ctx);
            assertTrue(remoteCfg.hasValidUrl());
            assertEquals("https://remote.example.org/workspace/home", remoteCfg.url);
            assertEquals("书房主力电脑", remoteCfg.effectiveLabel());

            // 8b. 默认不覆盖用户已有的自定义远程地址
            JSONObject secondHttps = new JSONObject()
                    .put("remoteWebUrl", "https://other.example.org/should-not-overwrite");
            ExoRemoteClient.BootstrapBundleResult keepRes = ExoRemoteClient.applyBootstrapBundle(ctx, secondHttps);
            assertEquals("", keepRes.remoteWebUrl);
            assertFalse(keepRes.remoteWebUrlRejected);
            assertEquals("https://remote.example.org/workspace/home",
                    RemoteWebChannelManager.loadConfig(ctx).url);

            // 8c. 严格拦截非法 javascript: 与非 https 远程地址，且不破坏已有合法地址
            for (String unsafeUrl : Arrays.asList(
                    "javascript:alert(document.cookie)",
                    "file:///etc/passwd",
                    "http://public.example.org/plain",
                    "http://192.168.31.18:8952/local-only",
                    "intent://scan/#Intent;end")) {
                JSONObject bad = new JSONObject()
                        .put("remoteWebUrl", unsafeUrl)
                        .put("forceRemoteWebUrlUpdate", true)
                        .put("apiToken", "123456"); // 6 位临时码也必须拦截不覆盖长期 Token
                ExoRemoteClient.BootstrapBundleResult badRes = ExoRemoteClient.applyBootstrapBundle(ctx, bad);
                assertTrue("Unsafe remoteWebUrl must be rejected: " + unsafeUrl, badRes.remoteWebUrlRejected);
                assertEquals("", badRes.remoteWebUrl);
                assertFalse("6-digit pair code must not overwrite long-lived apiToken", badRes.tokenUpdated);
            }
            assertEquals("https://remote.example.org/workspace/home",
                    RemoteWebChannelManager.loadConfig(ctx).url);
            assertEquals("exo_long_lived_token_abcdef123456", ConfigManager.getHubToken(ctx));

            // 8d. 显式 forceRemoteWebUrlUpdate=true + 合法 https:// 时允许更新
            JSONObject forceUpdate = new JSONObject()
                    .put("remoteWebUrl", "https://new-remote.example.org/portal")
                    .put("remoteWebLabel", "实验室远程")
                    .put("forceRemoteWebUrlUpdate", true);
            ExoRemoteClient.BootstrapBundleResult updatedRes = ExoRemoteClient.applyBootstrapBundle(ctx, forceUpdate);
            assertTrue(updatedRes.applied);
            assertEquals("https://new-remote.example.org/portal", updatedRes.remoteWebUrl);
            assertEquals("https://new-remote.example.org/portal", RemoteWebChannelManager.loadConfig(ctx).url);
            assertEquals("实验室远程", RemoteWebChannelManager.loadConfig(ctx).effectiveLabel());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 9. GET /api/workbench-v2/mobile/bootstrap-bundle 本地回环拉取并自动灌入（同步 + 异步）
    @Test
    public void fetchAndApplyBootstrapBundleAsyncSyncsFromUsbLoopbackEndpoint() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_fetch_bundle").toFile();
        final AtomicReference<String> observedPath = new AtomicReference<>("");
        final AtomicReference<String> observedAuth = new AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread server = new Thread(() -> {
                try (Socket sock = ss.accept()) {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                    String reqLine = br.readLine();
                    if (reqLine != null) {
                        String[] parts = reqLine.split(" ");
                        if (parts.length >= 2) observedPath.set(parts[1]);
                    }
                    String line;
                    while ((line = br.readLine()) != null && !line.isEmpty()) {
                        if (line.toLowerCase().startsWith("authorization:")) {
                            observedAuth.set(line.substring("authorization:".length()).trim());
                        }
                    }
                    String body = new JSONObject()
                            .put("ok", true)
                            .put("lanUrl", "http://192.168.50.22:8952/api/workbench-v2")
                            .put("apiToken", "bundle_synced_secret_token_999")
                            .put("hostName", "课题组工作站")
                            .put("remoteWebUrl", "https://tunnel.example.org/lab")
                            .toString();
                    byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
                    String resp = "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/json; charset=UTF-8\r\n"
                            + "Content-Length: " + bodyBytes.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    OutputStream os = sock.getOutputStream();
                    os.write(resp.getBytes(StandardCharsets.US_ASCII));
                    os.write(bodyBytes);
                    os.flush();
                } catch (Throwable ignored) {}
            });
            server.setDaemon(true);
            server.start();

            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<ExoRemoteClient.BootstrapBundleResult> asyncResult = new AtomicReference<>();

            ExoRemoteClient.fetchAndApplyBootstrapBundleAsync(
                    ctx,
                    "http://127.0.0.1:" + port + "/api/workbench-v2",
                    "initial_usb_token",
                    res -> {
                        asyncResult.set(res);
                        latch.countDown();
                    });

            assertTrue("Async bootstrap bundle fetch timed out", latch.await(5, TimeUnit.SECONDS));
            ExoRemoteClient.BootstrapBundleResult res = asyncResult.get();
            assertNotNull(res);
            assertTrue(res.applied);
            assertEquals(200, res.httpCode);
            assertEquals("/api/workbench-v2/mobile/bootstrap-bundle", observedPath.get());
            assertEquals("Bearer initial_usb_token", observedAuth.get());
            assertEquals("http://192.168.50.22:8952/api/workbench-v2", ConfigManager.getHubUrl(ctx));
            assertEquals("bundle_synced_secret_token_999", ConfigManager.getHubToken(ctx));
            assertEquals("课题组工作站", ConfigManager.getDesktopName(ctx));
            assertEquals("https://tunnel.example.org/lab", RemoteWebChannelManager.loadConfig(ctx).url);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 10. WirelessAdbPairer 分屏优先防丢码、严密前置拦截与 NSD 端点实时监听
    @Test
    public void wirelessAdbPairerSupportsSplitAdjacentFlagsPreFlightAndEndpointListeners() throws Exception {
        // 10a. 严密 4 级前置拦截顺序
        assertEquals(WirelessAdbPairer.PairingLaunchStatus.BLOCKED_ANDROID_VERSION,
                WirelessAdbPairer.evaluateSplitPreFlight(29, true, true, true));
        assertEquals(WirelessAdbPairer.PairingLaunchStatus.BLOCKED_NO_WIFI,
                WirelessAdbPairer.evaluateSplitPreFlight(34, false, true, true));
        assertEquals(WirelessAdbPairer.PairingLaunchStatus.BLOCKED_NO_DEV_OPTIONS,
                WirelessAdbPairer.evaluateSplitPreFlight(34, true, false, true));
        assertEquals(WirelessAdbPairer.PairingLaunchStatus.BLOCKED_NO_NOTIF_PERMISSION,
                WirelessAdbPairer.evaluateSplitPreFlight(34, true, true, false));
        assertNull("All prerequisites met should pass pre-flight",
                WirelessAdbPairer.evaluateSplitPreFlight(34, true, true, true));

        // 10b. API >= 24 分屏并排 Intent 标志与大屏检测、诚实文案（零彩色 emoji）
        int splitFlags = WirelessAdbPairer.computeWirelessDebugIntentFlags(34, true);
        assertTrue((splitFlags & Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0);
        assertTrue((splitFlags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        int normalFlags = WirelessAdbPairer.computeWirelessDebugIntentFlags(34, false);
        assertEquals(0, normalFlags & Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        assertTrue((normalFlags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        assertTrue(WirelessAdbPairer.isLargeScreenConfig(true, 360, 360));
        assertTrue(WirelessAdbPairer.isLargeScreenConfig(false, 600, 600));
        assertTrue(WirelessAdbPairer.isLargeScreenConfig(false, 390, 720));
        assertFalse(WirelessAdbPairer.isLargeScreenConfig(false, 360, 390));

        String splitGuide = WirelessAdbPairer.buildSplitPairingGuidanceText(true);
        String phoneGuide = WirelessAdbPairer.buildSplitPairingGuidanceText(false);
        assertTrue(splitGuide.contains("分屏/大屏"));
        assertTrue(splitGuide.contains("6 位码"));
        assertTrue(phoneGuide.contains("通知横幅"));
        assertFalse(MonoIcons.containsColorEmoji(splitGuide));
        assertFalse(MonoIcons.containsColorEmoji(phoneGuide));

        // 10c. NSD EndpointListener 实时订阅与注销
        WirelessAdbPairer.setDiscoveredEndpointForTest(null);
        List<Integer> observedPorts = new ArrayList<>();
        WirelessAdbPairer.EndpointListener listener = ep -> observedPorts.add(ep != null ? ep.port : -1);
        try {
            WirelessAdbPairer.addEndpointListener(listener);
            InetAddress lo = InetAddress.getByName("127.0.0.1");
            WirelessAdbPairer.setDiscoveredEndpointForTest(new WirelessAdbPairer.DiscoveredEndpoint(lo, 39123));
            WirelessAdbPairer.setDiscoveredEndpointForTest(new WirelessAdbPairer.DiscoveredEndpoint(lo, 41899));
            assertEquals(Arrays.asList(39123, 41899), observedPorts);

            // 新注册的监听器应立即收到当前已缓存的在线端口
            AtomicReference<Integer> latePort = new AtomicReference<>(-1);
            WirelessAdbPairer.EndpointListener lateListener = ep -> latePort.set(ep != null ? ep.port : -1);
            WirelessAdbPairer.addEndpointListener(lateListener);
            assertEquals(Integer.valueOf(41899), latePort.get());
            WirelessAdbPairer.removeEndpointListener(lateListener);

            // 注销后不再收到通知
            WirelessAdbPairer.removeEndpointListener(listener);
            WirelessAdbPairer.setDiscoveredEndpointForTest(new WirelessAdbPairer.DiscoveredEndpoint(lo, 45001));
            assertEquals(Arrays.asList(39123, 41899), observedPorts);
        } finally {
            WirelessAdbPairer.removeEndpointListener(listener);
            WirelessAdbPairer.setDiscoveredEndpointForTest(null);
        }
    }

    // ==================== 第二棒：主界面清场与零错误空间封口单测 ====================

    // 11. detectProviderIdFromApiKey 精准识别 AIza / sk-or- / sk- 且不误改已匹配的同类 OpenAI 厂商
    @Test
    public void detectProviderIdFromApiKeyMatchesPrefixesWithoutOverwritingSameFamilyOpenAi() {
        // 单参直接识别
        assertEquals("gemini", MainActivity.detectProviderIdFromApiKey("AIzaSyDummyKey1234567890"));
        assertEquals("openrouter", MainActivity.detectProviderIdFromApiKey("sk-or-v1-abcdef1234567890"));
        assertEquals("deepseek", MainActivity.detectProviderIdFromApiKey("sk-1234567890abcdef"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey(""));
        assertEquals("", MainActivity.detectProviderIdFromApiKey(null));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("short"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("random_token_without_prefix"));

        // 双参带当前厂商保护：
        // 1) 当前停在 Gemini 或未选，贴 sk-... 自动切到 DeepSeek
        assertEquals("deepseek", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "gemini"));
        assertEquals("deepseek", MainActivity.detectProviderIdFromApiKey("sk-998877665544", ""));
        // 2) 当前已是同类 OpenAI 兼容厂商（硅基流动 / 通义 / 豆包 / DeepSeek / 自定义 / OpenRouter），贴 sk-... 绝不误改
        assertEquals("", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "siliconflow"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "qwen"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "doubao"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "deepseek"));
        assertEquals("", MainActivity.detectProviderIdFromApiKey("sk-998877665544", "custom"));
        // 3) 强特征前缀 AIza... 与 sk-or-... 无论当前是什么都精准识别
        assertEquals("gemini", MainActivity.detectProviderIdFromApiKey("AIzaSyStrongFeature999", "deepseek"));
        assertEquals("openrouter", MainActivity.detectProviderIdFromApiKey("sk-or-v1-strongfeature999", "deepseek"));
    }

    // 12. isValidBackupClipboardText 精准放行合法脱敏备份并拒绝普通文字/空串/无关 JSON
    @Test
    public void isValidBackupClipboardTextAcceptsSanitizedExportAndRejectsOrdinaryText() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_backup_check").toFile();
        try {
            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);

            // ConfigManager 导出的标准备份必须放行
            String exported = ConfigManager.exportSanitizedJson(ctx).toString();
            assertTrue("Standard exported backup must be accepted",
                    MainActivity.isValidBackupClipboardText(exported));
            assertTrue("Exported backup with surrounding whitespace must be accepted",
                    MainActivity.isValidBackupClipboardText("  \n" + exported + "\n  "));

            // 兼容旧结构（含 active_profile + parts/theme）
            String legacyCompatible = new JSONObject()
                    .put("active_profile", ConfigManager.PROFILE_SILENT)
                    .put("parts", new JSONObject().put("exo-remote", true))
                    .toString();
            assertTrue(MainActivity.isValidBackupClipboardText(legacyCompatible));

            // 拒绝普通聊天文字、空串、网址、空 JSON 与无关 JSON
            for (String invalid : Arrays.asList(
                    null,
                    "",
                    "   ",
                    "帮我记个取件码：4-2-1088",
                    "https://remote.example.org/session",
                    "{}",
                    "{\"hello\":\"world\"}",
                    "{\"schema\":\"other-app-v1\"}",
                    "{broken json")) {
                assertFalse("Invalid clipboard text must be rejected: " + invalid,
                        MainActivity.isValidBackupClipboardText(invalid));
            }
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 13. 验证 BuildConfig.VERSION_NAME == "4.7.2" (versionCode 60) 与文档/Demo/远程剪贴板别名
    @Test
    public void v410VersionAndClipboardExtractorAligned() throws Exception {
        assertEquals("4.7.2", BuildConfig.VERSION_NAME);
        assertEquals(61, BuildConfig.VERSION_CODE);
        assertEquals("https://remote.example.org/desk",
                RemoteWebChannelManager.extractUrlFromClipboardText("电脑远程链接：https://remote.example.org/desk，复制即用"));
        assertEquals("", RemoteWebChannelManager.extractUrlFromClipboardText("没有链接的普通消息"));

        String changelog = readRepoFile("CHANGELOG.md");
        String demoHtml = readRepoFile("docs/demo/index.html");
        assertTrue(changelog.contains("## v4.7.0") || changelog.contains("## [4.7.0]"));
        assertTrue(changelog.contains("## v4.6.3") || changelog.contains("## [4.6.3]"));
        assertTrue(changelog.contains("## v4.6.2") || changelog.contains("## [4.6.2]"));
        assertTrue(changelog.contains("## v4.6.1") || changelog.contains("## [4.6.1]"));
        assertTrue(changelog.contains("## v4.6.0") || changelog.contains("## [4.6.0]"));
        assertTrue(changelog.contains("## v4.5.0") || changelog.contains("## [4.5.0]"));
        assertTrue(changelog.contains("## v4.4.0") || changelog.contains("## [4.4.0]"));
        assertTrue(changelog.contains("## v4.3.9") || changelog.contains("## [4.3.9]"));
        assertTrue(changelog.contains("## v4.3.8") || changelog.contains("## [4.3.8]"));
        assertTrue(changelog.contains("## [4.3.7]"));
        assertTrue(changelog.contains("## [4.3.5]"));
        assertTrue(changelog.contains("## [4.3.4]"));
        assertTrue(changelog.contains("## [4.3.3]"));
        assertTrue(changelog.contains("## [4.3.2]"));
        assertTrue(changelog.contains("## [4.3.1]"));
        assertTrue(changelog.contains("## [4.3.0]"));
        assertTrue(changelog.contains("## [4.2.7]"));
        assertTrue(changelog.contains("## [4.1.0]"));
        assertTrue(demoHtml.contains("ShellMind v4.6.1"));
        assertFalse("Demo HTML must remain zero color emoji", MonoIcons.containsColorEmoji(demoHtml));
    }

    // 14. 静态检查 MainActivity 设置进阶选项已彻底清场 3.x 旧全屏 Tab 切换并完成 6 项错误空间封口
    @Test
    public void v410SettingsDialogRemovesLegacy3xTabsAndSealsAllSixErrorSpaces() throws Exception {
        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");

        int startIdx = mainSrc.indexOf("private void showSettingsDialog()");
        assertTrue("showSettingsDialog must exist", startIdx > 0);
        int endIdx = mainSrc.indexOf("private void showDeviceHealthDialog()", startIdx);
        assertTrue("showDeviceHealthDialog must follow showSettingsDialog", endIdx > startIdx);
        String settingsBody = mainSrc.substring(startIdx, endIdx);

        // 彻底移除 3.x 旧双轨 switchTab 调用与 5 条旧入口
        assertFalse("showSettingsDialog must not call legacy switchTab(...)",
                settingsBody.contains("switchTab("));
        for (String legacyEntry : Arrays.asList(
                "电脑高级联动与算力档位",
                "快捷操作与后台权限",
                "应用直达与配方",
                "设备体检与 12 项零件开关",
                "备忘与长期偏好原稿")) {
            assertFalse("Legacy 3.x settings entry must be removed: " + legacyEntry,
                    settingsBody.contains(legacyEntry));
        }

        // 统一为 4 张干净的 4.1 主题圆角弹窗入口
        assertTrue(settingsBody.contains("\"手机独立模型与密钥\""));
        assertTrue(settingsBody.contains("\"后台副屏与无线调试\""));
        assertTrue(settingsBody.contains("\"设备状态体检\""));
        assertTrue(settingsBody.contains("\"运行诊断日志\""));
        assertTrue(settingsBody.contains("showModelAndApiDialog()"));
        assertTrue(settingsBody.contains("showWirelessPairingStepWizard()"));
        assertTrue(settingsBody.contains("showDeviceHealthDialog()"));
        assertTrue(settingsBody.contains("showAuditLogs()"));

        // 彻底消灭两层套娃弹窗
        assertFalse("Nested showCustomModelSwitcherDialog must be merged and removed",
                mainSrc.contains("showCustomModelSwitcherDialog"));

        // 验证核心能力门禁与统一快照接入（拍照/选相册在零密钥下解锁离线中文 OCR，电脑文件连电脑后亮起）
        String uiAllSrc = mainSrc + "\n"
                + readMainFile("java/io/github/shellmind/PairConnectDialogController.java") + "\n"
                + readMainFile("java/io/github/shellmind/WirelessPairingWizardDialog.java");
        assertTrue(uiAllSrc.contains("captureCurrentConnectionSnapshot()"));
        assertTrue(uiAllSrc.contains("\"开启语音\""));
        assertTrue(uiAllSrc.contains("CAMERA_MODE_OFFLINE_OCR"));
        assertTrue(uiAllSrc.contains("\"拍照识图\""));
        assertTrue(uiAllSrc.contains("当前未连 Wi-Fi 或个人热点 · 连上后自动亮起"));
        assertTrue(uiAllSrc.contains("\"完成上面 3 关后自动点亮\""));
        assertTrue(uiAllSrc.contains("\"先在旧手机点「导出脱敏备份」复制到剪贴板，这里会自动亮起\""));
        assertTrue(uiAllSrc.contains("\"让 AI 处理\""));
        assertTrue(uiAllSrc.contains("\"连电脑、配远程页或填手机模型后解锁\""));
        assertTrue(uiAllSrc.contains("WirelessAdbPairer.addEndpointListener("));
        assertTrue(uiAllSrc.contains("WirelessAdbPairer.removeEndpointListener("));
    }

    // 15. 离线取件码「能存就能查」闭环：零网络、零密钥先存后查，取件码相关记录置顶，空库温柔引导
    @Test
    public void v410OfflinePickupCodeSaveAndRecallZeroNetwork() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_pocket_recall").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new HashMap<>());

            // 空库查询温柔回复
            FastNluEngine.FastResult emptyRes = FastNluEngine.tryExecuteLocal(ctx, "我的取件码是多少？");
            assertTrue("Empty pickup query must be handled offline before BYPASS_CUES", emptyRes.matched);
            assertTrue("Empty reply must gently guide saving",
                    emptyRes.summary.contains("临时备忘里目前是空的"));

            // 先记普通待办，再记取件码（零网络、零密钥）
            FastNluEngine.FastResult todoSave = FastNluEngine.tryExecuteLocal(ctx, "记一下：明天下午三点买牛奶");
            assertTrue(todoSave.matched);
            Thread.sleep(10);
            FastNluEngine.FastResult codeSave = FastNluEngine.tryExecuteLocal(ctx, "帮我记个取件码：菜鸟驿站 4-2-1088");
            assertTrue(codeSave.matched);

            // 各种自然问法均零网络离线秒答，且问取件码时取件码条目置顶
            for (String q : Arrays.asList("我的取件码是多少", "我的取件码是多少？", "查取件码", "取件码")) {
                FastNluEngine.FastResult r = FastNluEngine.tryExecuteLocal(ctx, q);
                assertTrue("Pickup query must match offline: " + q, r.matched);
                assertTrue("Must return saved pickup code for: " + q, r.summary.contains("菜鸟驿站 4-2-1088"));
                int codePos = r.summary.indexOf("菜鸟驿站 4-2-1088");
                int todoPos = r.summary.indexOf("买牛奶");
                assertTrue("Pickup code must appear before general todo", codePos >= 0 && (todoPos < 0 || codePos < todoPos));
            }

            for (String q : Arrays.asList("我刚才记了什么", "查一下临时备忘", "查一下随手暂存", "我记了哪些待办")) {
                FastNluEngine.FastResult r = FastNluEngine.tryExecuteLocal(ctx, q);
                assertTrue("Pocket query must match offline: " + q, r.matched);
                assertTrue("Must contain pickup code: " + q, r.summary.contains("菜鸟驿站 4-2-1088"));
                assertTrue("Must contain general todo: " + q, r.summary.contains("买牛奶"));
            }

            // 教程类提问不被误劫持为查询
            assertEquals(FastNluEngine.PocketQueryKind.NONE,
                    FastNluEngine.matchOfflinePocketQuery("怎么查取件码？"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 16. DualMemoryVault 标过时后 getFrozenUserMarkdown 真正过滤掉过时条目 + 远程卡片轻缓存 + 上行同步 /propose + canon confirmed
    @Test
    public void v410StaleMemoryFilteredFromFrozenPromptAndProposeSync() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_mem_stale").toFile();
        final AtomicReference<String> proposedPath = new AtomicReference<>("");
        final AtomicReference<String> proposedAuth = new AtomicReference<>("");
        final AtomicReference<String> proposedBody = new AtomicReference<>("");
        ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        Thread srvThread = new Thread(() -> {
            try (Socket s = server.accept()) {
                java.io.InputStream in = s.getInputStream();
                java.io.ByteArrayOutputStream headerBuf = new java.io.ByteArrayOutputStream();
                int prev4 = 0;
                int b;
                while ((b = in.read()) != -1) {
                    headerBuf.write(b);
                    prev4 = ((prev4 << 8) | (b & 0xFF));
                    if (prev4 == 0x0D0A0D0A) break;
                }
                String headerStr = new String(headerBuf.toByteArray(), StandardCharsets.ISO_8859_1);
                String[] lines = headerStr.split("\\r\\n");
                if (lines.length > 0) {
                    String[] parts = lines[0].split(" ");
                    if (parts.length >= 2) proposedPath.set(parts[1]);
                }
                int contentLen = 0;
                for (int i = 1; i < lines.length; i++) {
                    String line = lines[i];
                    String low = line.toLowerCase(java.util.Locale.ROOT);
                    if (low.startsWith("authorization:")) {
                        proposedAuth.set(line.substring(line.indexOf(':') + 1).trim());
                    } else if (low.startsWith("content-length:")) {
                        contentLen = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    }
                }
                if (contentLen > 0) {
                    byte[] bodyBytes = new byte[contentLen];
                    int read = 0;
                    while (read < contentLen) {
                        int n = in.read(bodyBytes, read, contentLen - read);
                        if (n < 0) break;
                        read += n;
                    }
                    proposedBody.set(new String(bodyBytes, 0, read, StandardCharsets.UTF_8));
                }
                byte[] resp = "{\"ok\":true,\"status\":\"proposed\"}".getBytes(StandardCharsets.UTF_8);
                OutputStream os = s.getOutputStream();
                os.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + resp.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                os.write(resp);
                os.flush();
            } catch (Throwable ignored) {}
        });
        srvThread.setDaemon(true);
        srvThread.start();
        try {
            Context ctx = createInMemoryContext(tmpDir, new HashMap<>());
            DualMemoryVault.resetFrozenSessionCache();
            String md = "# 个人偏好与习惯\n"
                    + "- [饮食] 推荐餐厅避开太辣的菜\n"
                    + "- [出行] 优先坐高铁不坐红眼航班\n";
            DualMemoryVault.writeUserMarkdown(ctx, md);

            String before = DualMemoryVault.getFrozenUserMarkdown(ctx);
            assertTrue(before.contains("避开太辣的菜"));
            assertTrue(before.contains("优先坐高铁"));

            // 标第一条为过时后，frozen prompt 必须真正滤除该条目
            List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.loadHumanMemoryCards(ctx);
            assertEquals(2, cards.size());
            assertTrue(DualMemoryVault.markMemoryCardStale(ctx, cards.get(0).id, cards.get(0).text, true));

            String after = DualMemoryVault.getFrozenUserMarkdown(ctx);
            assertFalse("Stale entry must be filtered out of frozen USER.md", after.contains("避开太辣的菜"));
            assertTrue("Active entry must remain in frozen USER.md", after.contains("优先坐高铁"));

            // 全部标过时则返回空串，不残留空标题
            assertTrue(DualMemoryVault.markMemoryCardStale(ctx, cards.get(1).id, cards.get(1).text, true));
            assertEquals("", DualMemoryVault.getFrozenUserMarkdown(ctx));

            // 活跃暂存摘要注入检查
            DualMemoryVault.addPocketItem(ctx, "errand", "丰巢 8-1-204", "南门快递柜", 24);
            String pocketSummary = DualMemoryVault.buildActivePocketPromptSummary(ctx, 8);
            assertTrue(pocketSummary.contains("丰巢 8-1-204"));
            assertTrue(pocketSummary.contains("南门快递柜"));

            // 远程记忆卡片持久化缓存不丢失
            List<DualMemoryVault.MemoryCard> remoteList = Collections.singletonList(
                    new DualMemoryVault.MemoryCard("cortex/canon/style.md", "回答务必先给结论", "核心原则",
                            "desktop", false, 1700000000000L, "cortex/canon/style.md"));
            DualMemoryVault.saveCachedRemoteMemoryCards(ctx, remoteList);
            List<DualMemoryVault.MemoryCard> reloaded = DualMemoryVault.loadCachedRemoteMemoryCards(ctx);
            assertEquals(1, reloaded.size());
            assertEquals("cortex/canon/style.md", reloaded.get(0).remotePath);
            assertEquals("回答务必先给结论", reloaded.get(0).text);

            // mark-stale 对 canon 卡片携带 confirmed=true 与 actor=human
            JSONObject canonPayload = ExoRemoteClient.buildMemoryMarkStalePayload(
                    "cortex/canon/style.md", "cortex/canon/style.md", "回答务必先给结论", true, true, "human");
            assertTrue(canonPayload.optBoolean("confirmed", false));
            assertEquals("human", canonPayload.optString("actor"));

            // 手机新记忆上行同步 /api/exoskeleton/memory/propose
            String hubUrl = "http://127.0.0.1:" + server.getLocalPort() + "/api/workbench-v2";
            ExoRemoteClient.MemoryProposeResult pr = ExoRemoteClient.proposeMemoryCardToDesktopUrl(
                    ctx, hubUrl, "tok_propose_9", "mobile-preferences", "出行偏好", "优先选靠窗座位");
            assertTrue("Propose sync must succeed", pr.synced);
            assertEquals("/api/exoskeleton/memory/propose", proposedPath.get());
            assertEquals("Bearer tok_propose_9", proposedAuth.get());
            JSONObject sent = new JSONObject(proposedBody.get());
            assertEquals("mobile-preferences", sent.optString("domain"));
            assertEquals("出行偏好", sent.optString("title"));
            assertEquals("优先选靠窗座位", sent.optString("content"));
            assertEquals("human", sent.optString("actor"));
        } finally {
            try { server.close(); } catch (Throwable ignored) {}
            deleteRecursively(tmpDir);
        }
    }

    // 17. AutoStealthGuard 两级门控（PACKAGE_USAGE_STATS 权限门控 + ConnectionStateEngine autoStealthGate）
    @Test
    public void v410AutoStealthTwoTierGateAndManifestPermission() throws Exception {
        assertFalse("Null context must safely report no usage stats permission",
                AutoStealthGuard.hasUsageStatsPermission(null));
        assertFalse("Level 2 must stay off without usage stats permission",
                AutoStealthGuard.canActivateLevel2AutoStealth(true, false));
        assertFalse("Level 2 must stay off when user switch is disabled",
                AutoStealthGuard.canActivateLevel2AutoStealth(false, true));
        assertTrue("Level 2 activates only when both switch and usage stats permission are granted",
                AutoStealthGuard.canActivateLevel2AutoStealth(true, true));

        ConnectionStateEngine.Snapshot lockedSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .usageStatsPermGranted(false)
                        .build());
        assertTrue("autoStealthGate must be LOCKED_VISIBLE when usage stats missing",
                lockedSnap.autoStealthGate.isLocked());
        assertTrue(lockedSnap.autoStealthGate.reason.contains("使用情况访问"));
        assertTrue(lockedSnap.autoStealthGate.reason.contains("手动一键隐身"));
        assertEquals("去开启", lockedSnap.autoStealthGate.unlockActionLabel);

        ConnectionStateEngine.Snapshot readySnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .usageStatsPermGranted(true)
                        .build());
        assertTrue("autoStealthGate must be READY when usage stats granted",
                readySnap.autoStealthGate.isReady());

        String manifest = readMainFile("AndroidManifest.xml");
        assertTrue("AndroidManifest must declare PACKAGE_USAGE_STATS",
                manifest.contains("android.permission.PACKAGE_USAGE_STATS"));
    }

    // 18. 反向配对（/companion/pair 与 /companion/pair/request）不丢失 bootstrapBundle 与 remoteWebUrl
    @Test
    public void v410ReversePairingPreservesBootstrapBundleAndRemoteWebUrl() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_rev_pair").toFile();
        final Context ctx = createInMemoryContext(tmpDir, new HashMap<>());
        final AtomicReference<JSONObject> appliedBootstrap = new AtomicReference<>();

        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "654321"; }
            @Override public String getHubToken() { return ""; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "dev-test-1"; }
            @Override public String getDeviceName() { return "TestPhone"; }
            @Override public JSONArray getCapabilities() { return new JSONArray(); }
            @Override public boolean isVirtualDisplayReady() { return false; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
            @Override
            public void applyBootstrapPayload(JSONObject payload) {
                appliedBootstrap.set(payload);
                ExoRemoteClient.applyBootstrapBundle(ctx, payload);
            }
        };

        MobileCompanionServer srv = new MobileCompanionServer(0, false, bridge);
        srv.start();
        assertTrue("Server must start on ephemeral port", srv.getPort() > 0);
        try {
            int port = srv.getPort();

            // 场景 A: POST /companion/pair 携带 bootstrapBundle 与 remoteWebUrl
            JSONObject pairBody = new JSONObject()
                    .put("pairingCode", "654321")
                    .put("desktopName", "书房台式机")
                    .put("hubUrl", "http://192.168.1.99:8952/api/workbench-v2")
                    .put("hubToken", "tok_rev_pair_a")
                    .put("bootstrapBundle", new JSONObject()
                            .put("lanUrl", "http://192.168.1.99:8952/api/workbench-v2")
                            .put("apiToken", "tok_rev_pair_a")
                            .put("desktopName", "书房台式机")
                            .put("remoteWebUrl", "https://remote.example.org/reverse-a"));

            String respA = postLocalJson("http://127.0.0.1:" + port + "/companion/pair", pairBody.toString());
            JSONObject respAJson = new JSONObject(respA);
            assertTrue(respAJson.optBoolean("ok", false));
            assertTrue(respAJson.optBoolean("bootstrapApplied", false));
            assertNotNull("applyBootstrapPayload must be invoked on /companion/pair", appliedBootstrap.get());
            assertEquals("https://remote.example.org/reverse-a",
                    RemoteWebChannelManager.loadConfig(ctx).url);

            // 场景 B: POST /companion/pair/request + approvePairRequest 保留并应用 remoteWebUrl（干净新机状态）
            appliedBootstrap.set(null);
            RemoteWebChannelManager.clearConfig(ctx);
            JSONObject reqBody = new JSONObject()
                    .put("requestId", "req_rev_b_1")
                    .put("desktopName", "实验室主机")
                    .put("hubUrl", "http://192.168.1.88:8952/api/workbench-v2")
                    .put("hubToken", "tok_rev_pair_b")
                    .put("remoteWebUrl", "https://remote.example.org/reverse-b");

            String respB = postLocalJson("http://127.0.0.1:" + port + "/companion/pair/request", reqBody.toString());
            JSONObject respBJson = new JSONObject(respB);
            assertTrue(respBJson.optBoolean("ok", false));
            assertEquals("pending", respBJson.optString("status"));

            MobileCompanionServer.IncomingPairRequest pending = srv.getPendingPairRequest("req_rev_b_1");
            assertNotNull(pending);
            assertEquals("https://remote.example.org/reverse-b", pending.remoteWebUrl);
            assertTrue(srv.approvePairRequest("req_rev_b_1"));
            assertNotNull("applyBootstrapPayload must be invoked on approvePairRequest", appliedBootstrap.get());
            assertEquals("https://remote.example.org/reverse-b",
                    RemoteWebChannelManager.loadConfig(ctx).url);
        } finally {
            srv.stop();
            deleteRecursively(tmpDir);
        }
    }

    // 19. SelfExplainGuide / FastNluEngine / PrivilegeSeedManager / CommandCoordinator 0 命中旧 3.x 菜单名
    @Test
    public void v410ZeroLegacy3xMenuHintsAcrossSources() throws Exception {
        List<String> legacyPhrases = Arrays.asList(
                "快捷操作与后台权限",
                "设备体检与 12 项零件开关",
                "模型与端点配置",
                "右上 [⌨键盘]",
                "网络拥塞导致转写为空"
        );
        List<String> filesToCheck = Arrays.asList(
                "java/io/github/shellmind/SelfExplainGuide.java",
                "java/io/github/shellmind/FastNluEngine.java",
                "java/io/github/shellmind/PrivilegeSeedManager.java",
                "java/io/github/shellmind/CommandCoordinator.java",
                "java/io/github/shellmind/UniversalVoiceEngine.java"
        );
        for (String rel : filesToCheck) {
            String src = readMainFile(rel);
            for (String legacy : legacyPhrases) {
                assertFalse(rel + " must not contain legacy 3.x hint: " + legacy, src.contains(legacy));
            }
        }
        String guideBlock = SelfExplainGuide.buildSystemPromptGuideBlock();
        assertTrue(guideBlock.contains("后台副屏与无线调试"));
        assertTrue(guideBlock.contains("设备状态体检"));
        assertTrue(guideBlock.contains("手机独立模型与密钥"));
    }

    // 20. DeepSeek 等纯文本端点绝不向 /audio/transcriptions 发起 404 请求
    @Test
    public void v410DeepSeekEndpointNeverHitsWhisper404() throws Exception {
        assertTrue(ModelProfileManager.isKnownTextOnlyOrNoWhisperEndpoint(
                "https://api.deepseek.com/v1", "deepseek-chat", "unknown", ""));
        assertFalse(ModelProfileManager.supportsWhisperTranscriptionEndpoint(
                "https://api.deepseek.com/v1", "deepseek-chat", ModelProfileManager.PROTO_OPENAI, "unknown", ""));
        assertFalse(UniversalVoiceEngine.shouldAttemptOpenAiWhisper(
                "https://api.deepseek.com/v1", "deepseek-chat", ModelProfileManager.PROTO_OPENAI, "unknown", ""));
        assertFalse(UniversalVoiceEngine.shouldAttemptOpenAiWhisper(
                "https://custom.example.org/v1", "custom-text", ModelProfileManager.PROTO_OPENAI, "unsupported", ""));
        assertTrue(UniversalVoiceEngine.shouldAttemptOpenAiWhisper(
                "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-VL-72B-Instruct",
                ModelProfileManager.PROTO_OPENAI, "unknown", ""));

        // 端到端验证：配置为 deepseek-chat 指向本地监听服务，确认 0 次 /audio/transcriptions 请求
        File tmpDir = Files.createTempDirectory("sm_v410_deepseek_voice").toFile();
        ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final AtomicInteger asrHits = new AtomicInteger(0);
        Thread srvThread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    asrHits.incrementAndGet();
                    OutputStream os = s.getOutputStream();
                    os.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    os.flush();
                } catch (Throwable ignored) {
                    break;
                }
            }
        });
        srvThread.setDaemon(true);
        srvThread.start();
        try {
            Context ctx = createInMemoryContext(tmpDir, new HashMap<>());
            ModelProfileManager.resetCacheForTest();
            String localBase = "http://127.0.0.1:" + server.getLocalPort() + "/v1";
            ModelProfileManager.saveCredentialsAndEndpoint(
                    ctx, "primary", "DeepSeek", localBase,
                    ModelProfileManager.PROTO_OPENAI, "deepseek-chat", "sk-test-deepseek-key");

            assertEquals("unsupported", ModelProfileManager.getEffectiveAudioMode(ctx));
            byte[] wav = UniversalVoiceEngine.buildSilenceWavBytes(120);
            String transcript = UniversalVoiceEngine.transcribeWavBytesBestEffort(ctx, wav);
            assertEquals("", transcript);
            assertEquals("DeepSeek text-only endpoint must make ZERO /audio/transcriptions calls", 0, asrHits.get());
        } finally {
            try { server.close(); } catch (Throwable ignored) {}
            ModelProfileManager.resetCacheForTest();
            deleteRecursively(tmpDir);
        }
    }

    // 21. 诚实 UI 与副屏隐私边界：撤下假按钮/未稳开关，后台副屏严禁调用抓主屏 Display 0 的 uiautomator dump
    @Test
    public void v410HonestUiAndBgDisplayMainScreenGuard() throws Exception {
        assertFalse("Virtual display (displayId > 0) must never run main-screen uiautomator dump",
                BgVirtualDisplayManager.isUiAutomatorDumpAllowedForDisplay(2));
        assertTrue("Main display (displayId == 0) may use uiautomator dump",
                BgVirtualDisplayManager.isUiAutomatorDumpAllowedForDisplay(0));

        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        assertFalse("MainActivity must not render fake bigram memory footprint",
                mainSrc.contains("参考了 \" + "));
        assertFalse("MainActivity must not expose unstable bg browser relay switch in formal UI",
                mainSrc.contains("在后台小屏接管对话"));
        assertFalse("MainActivity must not contain fake 满意定稿 button",
                mainSrc.contains("满意定稿"));
        assertFalse("MainActivity must not contain fake snapshot claim",
                mainSrc.contains("已在电脑保留改前快照"));
        assertTrue("MainActivity must bind real OnTouchListener for press-and-hold voice",
                mainSrc.contains("handleVoiceSendTouch"));
        assertTrue("MainActivity must expose Level 1 manual stealth action",
                mainSrc.contains("立即一键隐身"));
        assertTrue("MainActivity must gate Level 2 auto stealth on autoStealthGate",
                mainSrc.contains("snap.autoStealthGate.isReady()"));
        assertTrue("Tablet preview pane must keep real Copy Full Text and Close Preview buttons",
                mainSrc.contains("\"复制全文\"") && mainSrc.contains("\"关闭预览\""));
    }

    // ==================== 精密磁吸按需装配（Magnetic Snap-In Organ Deck）回归单测 ====================

    // 22. 装配、固定、卸下、新建对话只清未固定项并完整保留固定项
    @Test
    public void dynamicSurfaceAssemblerAssemblePinDismissAndNewSessionCleanup() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_deck_lifecycle").toFile();
        try {
            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);

            assertTrue("Initial deck must be empty (0px placeholder)",
                    DynamicSurfaceAssembler.getActiveModules(ctx).isEmpty());

            // 装入 3 枚模块（含中文别名兼容与去重）
            DynamicSurfaceAssembler.SurfaceChange added = DynamicSurfaceAssembler.assemble(
                    ctx,
                    Arrays.asList("remote", "stealth", "随手暂存", "remote"),
                    "出门前准备"
            );
            assertEquals(Arrays.asList("remote", "stealth", "pocket"), added.addedIds);
            assertEquals(3, DynamicSurfaceAssembler.getActiveModules(ctx).size());

            // 手动固定 remote，卸下 pocket
            assertTrue("Pinning remote must return true",
                    DynamicSurfaceAssembler.togglePin(ctx, DynamicSurfaceAssembler.MODULE_REMOTE));
            assertTrue(DynamicSurfaceAssembler.getPinnedModuleIds(ctx)
                    .contains(DynamicSurfaceAssembler.MODULE_REMOTE));

            DynamicSurfaceAssembler.SurfaceChange dismissed = DynamicSurfaceAssembler.dismiss(
                    ctx, Collections.singletonList(DynamicSurfaceAssembler.MODULE_POCKET));
            assertEquals(Collections.singletonList("pocket"), dismissed.dismissedIds);
            assertEquals(2, DynamicSurfaceAssembler.getActiveModules(ctx).size());

            // 新建对话自动清掉未固定的 stealth，完整保留已固定的 remote
            List<String> cleared = DynamicSurfaceAssembler.clearEphemeralOnNewSession(ctx);
            assertEquals(Collections.singletonList("stealth"), cleared);

            List<DynamicSurfaceAssembler.ActiveModule> afterNew = DynamicSurfaceAssembler.getActiveModules(ctx);
            assertEquals(1, afterNew.size());
            assertEquals(DynamicSurfaceAssembler.MODULE_REMOTE, afterNew.get(0).id);
            assertTrue(afterNew.get(0).pinned);

            // 取消固定 remote 后再新建对话，主幕恢复 0 占位
            assertFalse("Unpinning remote must return false",
                    DynamicSurfaceAssembler.togglePin(ctx, DynamicSurfaceAssembler.MODULE_REMOTE));
            List<String> cleared2 = DynamicSurfaceAssembler.clearEphemeralOnNewSession(ctx);
            assertEquals(Collections.singletonList("remote"), cleared2);
            assertTrue(DynamicSurfaceAssembler.getActiveModules(ctx).isEmpty());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 23. 装配台全景目录严格遵守物理门控：4G 锁灰 connect，无使用情况权限诚实标明 stealth 2 级
    @Test
    public void dynamicSurfaceAssemblerRespectsPhysicalGatesInCatalog() {
        ConnectionStateEngine.Snapshot cellularLockedSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(false)
                        .usbTunnelReady(false)
                        .usageStatsPermGranted(false)
                        .bgDisplayReady(false)
                        .remoteChannelConfigured(false)
                        .precomputedPairCode("731842")
                        .build()
        );

        List<DynamicSurfaceAssembler.CatalogEntry> lockedCatalog =
                DynamicSurfaceAssembler.listAllCatalog(cellularLockedSnap);
        assertEquals(6, lockedCatalog.size());

        Map<String, DynamicSurfaceAssembler.CatalogEntry> byId = new HashMap<>();
        for (DynamicSurfaceAssembler.CatalogEntry entry : lockedCatalog) {
            byId.put(entry.id, entry);
            assertFalse("Catalog title must have zero color emoji: " + entry.title,
                    MonoIcons.containsColorEmoji(entry.title));
            assertFalse("Catalog status must have zero color emoji: " + entry.statusSummary,
                    MonoIcons.containsColorEmoji(entry.statusSummary));
            assertFalse("Catalog secondary status must have zero color emoji: " + entry.secondarySummary,
                    MonoIcons.containsColorEmoji(entry.secondarySummary));
        }

        // 4G 下 connect 槽位必须物理置灰锁禁，明确写明连上 Wi-Fi 自动亮起
        DynamicSurfaceAssembler.CatalogEntry connectLocked = byId.get(DynamicSurfaceAssembler.MODULE_CONNECT);
        assertNotNull(connectLocked);
        assertTrue("connect must be LOCKED_VISIBLE on cellular without Wi-Fi", connectLocked.isLocked());
        assertTrue(connectLocked.gate.reason.contains("Wi-Fi"));
        assertEquals("去连 Wi-Fi", connectLocked.gate.unlockActionLabel);

        // 未授使用情况权限下 stealth 主能力（1 级）可用，2 级自动隐身必须诚实标明未授权与「去开启」
        DynamicSurfaceAssembler.CatalogEntry stealthLocked = byId.get(DynamicSurfaceAssembler.MODULE_STEALTH);
        assertNotNull(stealthLocked);
        assertTrue("stealth Level 1 manual shield is always READY", stealthLocked.isReady());
        assertNotNull("stealth must expose Level 2 secondaryGate", stealthLocked.secondaryGate);
        assertTrue("stealth Level 2 auto gate must be LOCKED_VISIBLE without usage stats",
                stealthLocked.secondaryGate.isLocked());
        assertTrue(stealthLocked.secondarySummary.contains("使用情况访问"));
        assertEquals("去开启", stealthLocked.secondaryGate.unlockActionLabel);

        // 后台副屏未激活时必须锁灰并提示「去激活」
        DynamicSurfaceAssembler.CatalogEntry bgLocked = byId.get(DynamicSurfaceAssembler.MODULE_BG_DISPLAY);
        assertNotNull(bgLocked);
        assertTrue(bgLocked.isLocked());
        assertEquals("去激活", bgLocked.gate.unlockActionLabel);

        // 切回 Wi-Fi 且授予使用情况权限 + 激活后台副屏后，对应槽位全部亮起 READY
        ConnectionStateEngine.Snapshot wifiReadySnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .usageStatsPermGranted(true)
                        .bgDisplayReady(true)
                        .desktopName("书房工作站")
                        .precomputedPairCode("731842")
                        .build()
        );
        List<DynamicSurfaceAssembler.CatalogEntry> readyCatalog =
                DynamicSurfaceAssembler.listAllCatalog(wifiReadySnap);
        Map<String, DynamicSurfaceAssembler.CatalogEntry> readyById = new HashMap<>();
        for (DynamicSurfaceAssembler.CatalogEntry entry : readyCatalog) {
            readyById.put(entry.id, entry);
        }
        assertTrue(readyById.get(DynamicSurfaceAssembler.MODULE_CONNECT).isReady());
        assertTrue(readyById.get(DynamicSurfaceAssembler.MODULE_CONNECT).statusSummary.contains("731842"));
        assertTrue(readyById.get(DynamicSurfaceAssembler.MODULE_STEALTH).secondaryGate.isReady());
        assertTrue(readyById.get(DynamicSurfaceAssembler.MODULE_BG_DISPLAY).isReady());
    }

    // 24. 离线自然语言意图感应：触发远程/隐身/装配台识别与 FastNluEngine 零密钥直通
    @Test
    public void dynamicSurfaceAssemblerLocalIntentInference() throws Exception {
        DynamicSurfaceAssembler.LocalSurfaceIntent openDeck =
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("打开装配台");
        assertTrue(openDeck.matched);
        assertTrue(openDeck.openDeckDialog);
        assertFalse(MonoIcons.containsColorEmoji(openDeck.replySummary));

        DynamicSurfaceAssembler.LocalSurfaceIntent combo =
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("把隐身和远程摆出来");
        assertTrue(combo.matched);
        assertFalse(combo.openDeckDialog);
        assertTrue(combo.assembleIds.contains(DynamicSurfaceAssembler.MODULE_REMOTE));
        assertTrue(combo.assembleIds.contains(DynamicSurfaceAssembler.MODULE_STEALTH));

        DynamicSurfaceAssembler.LocalSurfaceIntent outbound =
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("我要出门用远程");
        assertTrue(outbound.matched);
        assertEquals(Collections.singletonList(DynamicSurfaceAssembler.MODULE_REMOTE), outbound.assembleIds);

        DynamicSurfaceAssembler.LocalSurfaceIntent bankStealth =
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("我要进银行打开隐身");
        assertTrue(bankStealth.matched);
        assertEquals(Collections.singletonList(DynamicSurfaceAssembler.MODULE_STEALTH), bankStealth.assembleIds);

        DynamicSurfaceAssembler.LocalSurfaceIntent dismissAll =
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("把装配面板收起来");
        assertTrue(dismissAll.matched);
        assertEquals(6, dismissAll.dismissIds.size());

        // 疑问与原理询问绝不误劫持
        assertFalse(DynamicSurfaceAssembler.inferLocalSurfaceRequest("隐身模式是什么原理？").matched);
        assertFalse(DynamicSurfaceAssembler.inferLocalSurfaceRequest("怎么配置远程通道？").matched);

        // 端到端通过 FastNluEngine 零网络零密钥直通落盘
        File tmpDir = Files.createTempDirectory("sm_v410_fast_deck").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new HashMap<>());
            FastNluEngine.FastResult res = FastNluEngine.tryExecuteLocal(ctx, "把远程和隐身装出来");
            assertTrue("FastNluEngine must handle offline surface assembly", res.matched);
            assertTrue(res.surfaceAddedIds.contains(DynamicSurfaceAssembler.MODULE_REMOTE));
            assertTrue(res.surfaceAddedIds.contains(DynamicSurfaceAssembler.MODULE_STEALTH));
            assertFalse(MonoIcons.containsColorEmoji(res.summary));
            assertEquals(2, DynamicSurfaceAssembler.getActiveModules(ctx).size());

            // 端到端通过 FastNluEngine 零网络零密钥直通落盘（新大白话 + 旧关键词均灵敏命中）
            FastNluEngine.FastResult deckResPlain = FastNluEngine.tryExecuteLocal(ctx, "打开功能面板");
            assertTrue(deckResPlain.matched);
            assertTrue(deckResPlain.openSurfaceDeck);

            FastNluEngine.FastResult deckRes = FastNluEngine.tryExecuteLocal(ctx, "打开装配台");
            assertTrue(deckRes.matched);
            assertTrue(deckRes.openSurfaceDeck);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 25. AiRouterClient 工具集正式注册 assemble_surface，且 CommandCoordinator 回调 UiSink.onSurfaceAssembled
    @Test
    public void aiRouterIncludesAssembleSurfaceToolSchema() throws Exception {
        JSONArray tools = AiRouterClient.buildToolDeclarations(null, false);
        JSONObject assembleTool = null;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t != null && "assemble_surface".equals(t.optString("name"))) {
                assembleTool = t;
                break;
            }
        }
        assertNotNull("assemble_surface tool must be registered in AiRouterClient", assembleTool);
        JSONObject params = assembleTool.getJSONObject("parameters");
        JSONObject props = params.getJSONObject("properties");
        assertTrue("assemble_surface must declare modules parameter", props.has("modules"));
        assertTrue("assemble_surface must declare dismiss parameter", props.has("dismiss"));
        assertTrue("assemble_surface must declare reason parameter", props.has("reason"));

        JSONArray moduleEnum = props.getJSONObject("modules").getJSONObject("items").getJSONArray("enum");
        List<String> enumVals = new ArrayList<>();
        for (int i = 0; i < moduleEnum.length(); i++) {
            enumVals.add(moduleEnum.getString(i));
        }
        assertEquals(DynamicSurfaceAssembler.ALL_MODULE_IDS, enumVals);

        // 同步验证 CommandCoordinator.executeAssembleSurface 落盘并通知 UiSink
        File tmpDir = Files.createTempDirectory("sm_v410_coord_deck").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new HashMap<>());
            final AtomicReference<List<String>> sinkAdded = new AtomicReference<>();
            final AtomicReference<List<String>> sinkDismissed = new AtomicReference<>();
            final AtomicReference<String> sinkReason = new AtomicReference<>("");
            CommandCoordinator.UiSink spySink = new CommandCoordinator.UiSink() {
                @Override public void onUserTurn(String text) {}
                @Override public void onFastReflexHit(FastNluEngine.FastResult result) {}
                @Override public void onSystemNote(String note) {}
                @Override public void onThought(String thought) {}
                @Override public void onAssistantMessage(String markdown, String modelTag) {}
                @Override public void onToolAudit(boolean approved, String title, String detail) {}
                @Override public void onThemeUpdated() {}
                @Override public void onConfigUpdated() {}
                @Override public boolean requestHighRiskApproval(String p, String c, String e) { return false; }
                @Override public void onBusyStateChanged(boolean busy) {}
                @Override
                public void onSurfaceAssembled(List<String> addedIds, List<String> dismissedIds, String reason) {
                    sinkAdded.set(addedIds);
                    sinkDismissed.set(dismissedIds);
                    sinkReason.set(reason);
                }
            };

            JSONObject args = new JSONObject()
                    .put("modules", new JSONArray().put("remote").put("stealth"))
                    .put("reason", "准备出门使用远程并开启隐身");
            JSONObject toolRes = CommandCoordinator.executeAssembleSurface(ctx, args, spySink);
            assertTrue(toolRes.optBoolean("ok", false));
            assertEquals(Arrays.asList("remote", "stealth"), sinkAdded.get());
            assertTrue(sinkDismissed.get().isEmpty());
            assertEquals("准备出门使用远程并开启隐身", sinkReason.get());
            assertEquals(2, DynamicSurfaceAssembler.getActiveModules(ctx).size());

            // 测试通过工具 dismiss 收起其中 1 枚
            JSONObject dismissArgs = new JSONObject()
                    .put("dismiss", new JSONArray().put("remote"))
                    .put("reason", "已回到家不再需要远程");
            JSONObject dismissRes = CommandCoordinator.executeAssembleSurface(ctx, dismissArgs, spySink);
            assertTrue(dismissRes.optBoolean("ok", false));
            assertEquals(Collections.singletonList("remote"), sinkDismissed.get());
            assertEquals(1, DynamicSurfaceAssembler.getActiveModules(ctx).size());
            assertEquals("stealth", DynamicSurfaceAssembler.getActiveModules(ctx).get(0).id);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 26. BUG #1 回归：纯裸机 dev=0 未手动开隐身时 isLevel1ManualStealthActive 必为 false，进入→退出往返准确翻转，全处单一真值
    @Test
    public void bug1Level1StealthBareDeviceFalseAndEnterExitRoundtrip() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v410_bug1_stealth").toFile();
        Map<String, Object> store = new ConcurrentHashMap<>();
        Context ctx = createInMemoryContext(tmpDir, store);
        try {

            // 纯裸机出厂态（dev=0、未手动开启隐身）：必须诚实返回 false，绝不误判已开启
            assertFalse("Bare device (dev=0) must NOT report manual stealth active by default",
                    AutoStealthGuard.isLevel1ManualStealthActive(ctx));

            // 进入 1 级真隐身 -> 立刻翻转为 true
            String enterMsg = AutoStealthGuard.enterTrueStealth(ctx);
            assertNotNull(enterMsg);
            assertFalse(enterMsg.trim().isEmpty());
            assertTrue("isLevel1ManualStealthActive must flip to true after enterTrueStealth",
                    AutoStealthGuard.isLevel1ManualStealthActive(ctx));

            // 退出 1 级真隐身 -> 准确翻回 false，形成完整往返闭环
            String exitMsg = AutoStealthGuard.exitTrueStealth(ctx);
            assertNotNull(exitMsg);
            assertFalse(exitMsg.trim().isEmpty());
            assertFalse("isLevel1ManualStealthActive must flip back to false after exitTrueStealth",
                    AutoStealthGuard.isLevel1ManualStealthActive(ctx));

            // 源码守卫：AutoStealthGuard 绝不再 OR PrivilegeSeedManager.isDeveloperOptionsHidden，
            // 且 CleanShieldTileService / MainActivity 统一走 AutoStealthGuard.isLevel1ManualStealthActive
            String guardSrc = readMainFile("java/io/github/shellmind/AutoStealthGuard.java");
            assertFalse("AutoStealthGuard must not infer stealth from isDeveloperOptionsHidden",
                    guardSrc.contains("isDeveloperOptionsHidden"));
            String tileSrc = readMainFile("java/io/github/shellmind/CleanShieldTileService.java");
            assertTrue("CleanShieldTileService must use AutoStealthGuard.isLevel1ManualStealthActive",
                    tileSrc.contains("AutoStealthGuard.isLevel1ManualStealthActive"));
            assertFalse("CleanShieldTileService must not infer active tile from adbEnabled == 0",
                    tileSrc.contains("adbEnabled == 0"));
            String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
            assertFalse("MainActivity must unify all stealth checks via AutoStealthGuard.isLevel1ManualStealthActive",
                    mainSrc.contains("ConfigManager.isCleanShieldStealthActive("));
        } finally {
            MobileCompanionServer.stopQuietly();
            ExoRemoteClient.stopBackgroundNetworkActivity(ctx);
            deleteRecursively(tmpDir);
        }
    }

    // 27. BUG #2 + BUG #3 + 去自造词回归：暗色重绘分享卡、无重复词顶栏摘要与新建对话清理、Wi-Fi 返回重排连接弹窗、零 AI 自造词
    @Test
    public void bug2Bug3AndPlainWordsRegressionGuard() throws Exception {
        // 6 个功能卡片使用直白人话名称，零自造词
        assertEquals("远程连接电脑", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_REMOTE));
        assertEquals("银行与游戏隐身", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_STEALTH));
        assertEquals("临时备忘", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_POCKET));
        assertEquals("电脑直连", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_CONNECT));
        assertEquals("后台副屏", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_BG_DISPLAY));
        assertEquals("我的记忆", DynamicSurfaceAssembler.getTitle(DynamicSurfaceAssembler.MODULE_MEMORY));

        // 源码守卫：BUG #2 分享卡记录数据并在 applyTheme 重绘；BUG #3 顶栏「当前显示：」与连接弹窗 Wi-Fi 返回重开
        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        assertTrue("MainActivity must preserve share card fields and re-render in applyTheme",
                mainSrc.contains("activeShareCardTitle") && mainSrc.contains("clearShareIntakeCard()"));
        assertFalse("MainActivity must remove legacy magnetic deck dead code",
                mainSrc.contains("buildMagneticModuleCard"));
        assertFalse("MainActivity must not concatenate duplicate 已按需装入",
                mainSrc.contains("已按需装入"));
        String pairCtrlSrc = readMainFile("java/io/github/shellmind/PairConnectDialogController.java");
        assertTrue("PairConnectDialogController must track activePairConnectDialogRef and reopen onResume after Wi-Fi jump",
                pairCtrlSrc.contains("activePairConnectDialogRef")
                        && pairCtrlSrc.contains("pairConnectDialogShouldReopenOnResume")
                        && mainSrc.contains("refreshPairConnectDialogIfNeeded(true)"));

        // 用户面关键文件零 AI 自造词守卫（不包括输入兼容别名）
        String connSrc = readMainFile("java/io/github/shellmind/ConnectionStateEngine.java");
        assertTrue(connSrc.contains("\"离线可用 · 点此连电脑\""));
        assertFalse(connSrc.contains("未连大脑"));

        String aiSrc = readMainFile("java/io/github/shellmind/AiRouterClient.java");
        for (String banned : Arrays.asList("磁吸", "装配台", "随手暂存", "外置记忆", "出门远程通道", "两级隐身护盾")) {
            assertFalse("AiRouterClient must not expose jargon to model: " + banned, aiSrc.contains(banned));
        }

        String demoHtml = readRepoFile("docs/demo/index.html");
        assertTrue(demoHtml.contains("离线可用 · 点此连电脑"));
        assertTrue(demoHtml.contains("功能面板"));
        for (String banned : Arrays.asList("未连大脑", "随手暂存", "两级隐身护盾", "外置记忆", "出门远程通道", "已按需装入")) {
            assertFalse("Demo HTML must not contain banned jargon: " + banned, demoHtml.contains(banned));
        }
    }

    // 28. AutoStealthGuard.hasUsageStatsPermission 严格拒绝未授权态（MODE_DEFAULT/IGNORED/ERRORED 绝不假绿）
    @Test
    public void v410UsageStatsPermissionStrictlyRejectsUnauthorizedModes() throws Exception {
        assertTrue("MODE_ALLOWED must be granted",
                AutoStealthGuard.isUsageStatsGrantedFromMode(
                        AppOpsManager.MODE_ALLOWED, PackageManager.PERMISSION_DENIED));
        assertFalse("MODE_DEFAULT without PACKAGE_USAGE_STATS must NEVER false-green",
                AutoStealthGuard.isUsageStatsGrantedFromMode(
                        AppOpsManager.MODE_DEFAULT, PackageManager.PERMISSION_DENIED));
        assertTrue("MODE_DEFAULT with explicit PERMISSION_GRANTED may pass",
                AutoStealthGuard.isUsageStatsGrantedFromMode(
                        AppOpsManager.MODE_DEFAULT, PackageManager.PERMISSION_GRANTED));
        assertFalse("MODE_IGNORED must always be denied",
                AutoStealthGuard.isUsageStatsGrantedFromMode(
                        AppOpsManager.MODE_IGNORED, PackageManager.PERMISSION_GRANTED));
        assertFalse("MODE_ERRORED must always be denied",
                AutoStealthGuard.isUsageStatsGrantedFromMode(
                        AppOpsManager.MODE_ERRORED, PackageManager.PERMISSION_GRANTED));

        File tmpDir = Files.createTempDirectory("sm_v410_usage_perm").toFile();
        try {
            Context bareCtx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            assertFalse("Null context must return false", AutoStealthGuard.hasUsageStatsPermission(null));
            assertFalse("Bare ungranted context must return false",
                    AutoStealthGuard.hasUsageStatsPermission(bareCtx));
            assertFalse("Bare context must not report notification access enabled",
                    ShellMindNotificationService.isNotificationAccessEnabled(bareCtx));
        } finally {
            deleteRecursively(tmpDir);
        }

        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        assertTrue("MainActivity settings row must gate level 2 on autoStealthGate && AutoStealthGuard.isAutoStealthEnabled",
                mainSrc.contains("snap.autoStealthGate.isReady() && AutoStealthGuard.isAutoStealthEnabled(this)"));
    }

    // 29. 智能体私人顾问：buildDeviceCapabilitiesBrief 完整 6 项真实大白话能力与状态、零自造词、首次顾问开场白落盘交替历史
    @Test
    public void v410DeviceCapabilitiesBriefAndFirstAiConsultantGreeting() throws Exception {
        // 29a. 裸机离线未授权态简报
        ConnectionStateEngine.Snapshot bareSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .desktopOnline(false)
                        .remoteChannelConfigured(false)
                        .bgDisplayReady(false)
                        .usageStatsPermGranted(false)
                        .build());
        String bareBrief = AiRouterClient.buildDeviceCapabilitiesBrief(bareSnap, false, false, true);
        for (String expected : Arrays.asList(
                "临时备忘与快递通知自动收取件码",
                "隐私与隐身",
                "我的电脑与电脑文件",
                "出门 4G/5G 加密远程直连电脑",
                "后台副屏替你查软件",
                "我的记忆",
                "待开启通知读取权限",
                "待开启使用情况访问权限",
                "不背功能菜单",
                "不主动摆冗余功能卡片"
        )) {
            assertTrue("Bare capabilities brief missing expected phrase: " + expected,
                    bareBrief.contains(expected));
        }
        assertFalse("Capabilities brief must have zero color emoji", MonoIcons.containsColorEmoji(bareBrief));
        for (String banned : Arrays.asList(
                "磁吸", "装配台", "随手暂存", "外置记忆", "出门远程通道", "两级隐身护盾", "未连大脑")) {
            assertFalse("Capabilities brief must have zero AI jargon: " + banned, bareBrief.contains(banned));
        }

        // 29b. 全就绪在线态简报
        ConnectionStateEngine.Snapshot readySnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopPaired(true)
                        .desktopOnline(true)
                        .desktopName("实验室主力机")
                        .remoteChannelConfigured(true)
                        .remoteChannelLabel("实验室远程")
                        .bgDisplayReady(true)
                        .usageStatsPermGranted(true)
                        .build());
        String readyBrief = AiRouterClient.buildDeviceCapabilitiesBrief(readySnap, true, false, true);
        assertTrue(readyBrief.contains("快递通知自动收取件码已开启"));
        assertTrue(readyBrief.contains("自动隐身已开启"));
        assertTrue(readyBrief.contains("已连上 实验室主力机"));
        assertTrue(readyBrief.contains("已就绪（实验室远程）"));
        assertTrue(readyBrief.contains("本地与电脑记忆已共享"));

        // 29c. null Context 安全回退且在有效 Context 下已注入 buildFrozenSystemInstruction
        String nullBrief = AiRouterClient.buildDeviceCapabilitiesBrief((Context) null);
        assertTrue(nullBrief.contains("临时备忘与快递通知自动收取件码"));
        assertTrue(nullBrief.contains("我的记忆"));

        // 29d. CommandCoordinator.appendConsultantGreetingToActiveSession 写入时间轴并保持 user->model 合法交替
        File tmpDir = Files.createTempDirectory("sm_v410_consultant_greet").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            String sysPrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "NONE", "", false);
            assertTrue("System prompt must include live device capabilities brief",
                    sysPrompt.contains("本机实时能力简报"));
            assertTrue("System prompt must include consultant guidance",
                    sysPrompt.contains("不背功能菜单"));

            CommandCoordinator.clearSessionHistory(ctx);
            String fallback = "我已经连上了。你平时用手机和电脑最常干什么、最烦哪类琐事？直接说就行，我按你的习惯把最顺手的功能摆到眼前。";
            CommandCoordinator.appendConsultantGreetingToActiveSession(ctx, fallback, "随身助理");

            HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(ctx);
            List<HarnessSessionStore.TimelineEvent> timeline =
                    HarnessSessionStore.loadTimelineEvents(ctx, active.id);
            assertEquals(1, timeline.size());
            assertEquals(HarnessSessionStore.TYPE_ASSISTANT, timeline.get(0).type);
            assertEquals(fallback, timeline.get(0).body);

            JSONArray history = HarnessSessionStore.loadLlmHistory(ctx, active.id);
            assertEquals("Initial greeting must store valid user->model pair for Gemini/OpenAI", 2, history.length());
            assertEquals("user", history.getJSONObject(0).getString("role"));
            assertEquals("model", history.getJSONObject(1).getString("role"));
            assertEquals(fallback, history.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("text"));
        } finally {
            CommandCoordinator.clearSessionHistory();
            deleteRecursively(tmpDir);
        }

        // 29e. MainActivity & PocketAndMemoryDialogController 源码闭环守卫：一次性欢迎标记 + pocket 卡片通知读取引导
        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        String pocketCtrlSrc = readMainFile("java/io/github/shellmind/PocketAndMemoryDialogController.java");
        assertTrue(mainSrc.contains("sm_ai_consultant_welcomed_v1"));
        assertTrue(mainSrc.contains("maybeTriggerFirstAiConsultantGreeting()"));
        assertTrue(pocketCtrlSrc.contains("开启自动收取件码"));
        assertTrue(pocketCtrlSrc.contains("快递取件码自动收集已开启"));
        assertTrue(pocketCtrlSrc.contains("ShellMindNotificationService.isNotificationAccessEnabled(host)"));
    }

    private static String postLocalJson(String urlStr, String jsonBody) throws Exception {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        byte[] bytes = is != null ? readAllBytes(is) : new byte[0];
        conn.disconnect();
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] readAllBytes(java.io.InputStream is) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    private static String readRepoFile(String relPathFromRoot) throws Exception {
        File direct = new File(relPathFromRoot);
        File parent = new File("..", relPathFromRoot);
        File target = direct.exists() ? direct : parent;
        assertTrue("Expected repo file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    private static Context createInMemoryContext(File filesDir, Map<String, Object> spStore) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.startsWith("put") && args != null && args.length == 2) {
                        spStore.put(String.valueOf(args[0]), args[1]);
                        return proxy;
                    }
                    if ("remove".equals(name) && args != null && args.length == 1) {
                        spStore.remove(String.valueOf(args[0]));
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        spStore.clear();
                        return proxy;
                    }
                    if ("commit".equals(name)) return true;
                    return null;
                });

        SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("edit".equals(name)) return editor;
                    if ("getString".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getInt".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getLong".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("contains".equals(name)) return spStore.containsKey(args[0]);
                    if ("getAll".equals(name)) return spStore;
                    return null;
                });

        return new ContextWrapper(null) {
            @Override public File getFilesDir() { return filesDir; }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
