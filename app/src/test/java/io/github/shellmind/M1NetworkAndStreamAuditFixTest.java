package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.SocketFactory;

import static org.junit.Assert.*;

/**
 * 包 M1（统一通道选路、配对防覆写、E2EE 流客户端与跨端事件总线）专项纯 JVM 回归测试：
 * 1. 统一通道顺序规划（同网获胜首跳优先，无缓存严格 USB -> LAN -> REMOTE(E2EE)）+ 业务 LAN 失败反哺熔断与僵尸 IP 淘汰；
 * 2. 全局 USB 缓存按 hostId 隔离 + A 电脑 USB 401 绝不阻断 B 电脑远程 E2EE 通道；
 * 3. Wi-Fi 与 SoftAP 热点混开时 SoftAP 热点接口排在家用 Wi-Fi 兜底之前 + sendEngineChat 透传原图附件；
 * 4. 默认扫描端口 18956 首位 + /health 优先探测 + LAN 发现不强切当前电脑 + 网络指纹排序去抖动；
 * 5. 重扫码换密钥权威覆盖旧高分档案（彻底消除永久 401）+ 严禁仅凭相同 hostName 合并不同 hostId 电脑；
 * 6. ExoE2eeStreamClient 出站帧超限绝不递增 seq、绝不掐断健康 WS 连接（后续正常帧 seq 连续送达）+ WSS 超时/防死锁/清理同步；
 * 7. ExoStreamHub 完整解析急停/恢复/交接/无 questionId 审批 + 重连 mirror 差集消解旧卡 + 审批全字段透出；
 * 8. ExoMemorySyncClient 补齐合法 path 与 mode=append + HTTP 400/500 返回真实错误不静默吞掉；
 * 9. ConnectionStateEngine 严禁用 System.currentTimeMillis() 伪造最近验活时间。
 */
public class M1NetworkAndStreamAuditFixTest {

    private static final byte[] KEY_A = makeKey32(0x11);
    private static final String KEY_A_B64 = Base64.getEncoder().encodeToString(KEY_A);
    private static final String KEY_ID_A = "aaaa1111";

    private static final byte[] KEY_B = makeKey32(0x55);
    private static final String KEY_B_B64 = Base64.getEncoder().encodeToString(KEY_B);
    private static final String KEY_ID_B = "bbbb2222";

    private static byte[] makeKey32(int seed) {
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) out[i] = (byte) (seed + i);
        return out;
    }

    @After
    public void tearDown() {
        ExoConnectionResilienceEngine.global().getLanBreaker().resetAll();
        ExoConnectionResilienceEngine.global().clearForStealthOrUnpaired();
        ExoRemoteClient.clearActiveEngineChannelCache();
        ExoRemoteClient.clearUsbDirectCache();
        ExoRemoteClient.testCellularOnlyOverride = null;
        ExoRemoteClient.setUsbDirectOverrideForTest(null);
        ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
        ExoHostProfileStore.resetLanUrlFailCountsForTest();
        ExoStreamHub.clearExplicitTargetSession();
    }

    // ==================== 1. 统一通道排序 + 同网获胜首跳缓存 + LAN 失败反哺熔断与淘汰 ====================

    @Test
    public void unifiedChannelPlanUsesFreshWinnerFirstAndOrdersUsbLanRemoteOtherwise() {
        AtomicLong clock = new AtomicLong(10_000_000L);
        ExoConnectionResilienceEngine.LanCircuitBreaker breaker =
                new ExoConnectionResilienceEngine.LanCircuitBreaker(2, 180_000L);
        ExoConnectionResilienceEngine.Coordinator coord = new ExoConnectionResilienceEngine.Coordinator(
                breaker, new ExoConnectionResilienceEngine.DisconnectNoticeTimer(), clock::get, 250L, 4_000L);

        ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                "pc-unified-1", "主力电脑",
                "http://127.0.0.1:18956",
                Arrays.asList("http://192.168.10.20:18956", "http://192.168.10.21:18956"),
                Collections.singletonList("http://203.0.113.88:18957"),
                "tok-u1", KEY_A_B64, KEY_ID_A, "auto");

        // 1a. 无首跳缓存（非蜂窝、未熔断）：严格 USB -> LAN -> REMOTE
        List<ExoConnectionResilienceEngine.CandidateEndpoint> defaultPlan = coord.buildUnifiedChannelPlan(
                host, false, true, "", "wifi:lab-1", false);
        assertEquals(4, defaultPlan.size());
        assertEquals(ExoHostProfileStore.CHANNEL_USB, defaultPlan.get(0).channel);
        assertEquals(ExoHostProfileStore.CHANNEL_LAN, defaultPlan.get(1).channel);
        assertEquals("http://192.168.10.20:18956", defaultPlan.get(1).url);
        assertEquals(ExoHostProfileStore.CHANNEL_LAN, defaultPlan.get(2).channel);
        assertEquals("http://192.168.10.21:18956", defaultPlan.get(2).url);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, defaultPlan.get(3).channel);

        // 1b. 纯蜂窝网络：直接跳过 LAN，按 USB -> REMOTE
        List<ExoConnectionResilienceEngine.CandidateEndpoint> cellPlan = coord.buildUnifiedChannelPlan(
                host, true, false, "", "cell:901", false);
        assertEquals(2, cellPlan.size());
        assertEquals(ExoHostProfileStore.CHANNEL_USB, cellPlan.get(0).channel);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, cellPlan.get(1).channel);

        // 1c. 同网络已验通获胜通道（如第二个 LAN）直接作为首跳！
        coord.recordVerifiedWinningChannel(
                host.hostId, ExoHostProfileStore.CHANNEL_LAN, "http://192.168.10.21:18956", "wifi:lab-1");
        List<ExoConnectionResilienceEngine.CandidateEndpoint> winnerPlan = coord.buildUnifiedChannelPlan(
                host, false, true, "", "wifi:lab-1", false);
        assertEquals(ExoHostProfileStore.CHANNEL_LAN, winnerPlan.get(0).channel);
        assertEquals("http://192.168.10.21:18956", winnerPlan.get(0).url);

        // 1d. 切网后旧网 LAN 首跳缓存立即失效，恢复标准 USB -> LAN -> REMOTE
        List<ExoConnectionResilienceEngine.CandidateEndpoint> switchedNetPlan = coord.buildUnifiedChannelPlan(
                host, false, true, "", "wifi:home-2", false);
        assertEquals(ExoHostProfileStore.CHANNEL_USB, switchedNetPlan.get(0).channel);
        assertEquals("http://192.168.10.20:18956", switchedNetPlan.get(1).url);

        // 1e. 超过 TTL（3 分钟）后原网缓存同样自动失效
        clock.addAndGet(ExoConnectionResilienceEngine.VERIFIED_CHANNEL_CACHE_TTL_MS + 1_000L);
        List<ExoConnectionResilienceEngine.CandidateEndpoint> expiredPlan = coord.buildUnifiedChannelPlan(
                host, false, true, "", "wifi:lab-1", false);
        assertEquals(ExoHostProfileStore.CHANNEL_USB, expiredPlan.get(0).channel);

        // 1f. LAN 熔断打开后跳过所有 LAN
        breaker.recordLanFailure("wifi:lab-1", clock.get(), "timeout1");
        breaker.recordLanFailure("wifi:lab-1", clock.get(), "timeout2");
        List<ExoConnectionResilienceEngine.CandidateEndpoint> trippedPlan = coord.buildUnifiedChannelPlan(
                host, false, false, "", "wifi:lab-1", false);
        for (ExoConnectionResilienceEngine.CandidateEndpoint c : trippedPlan) {
            assertNotEquals("LAN must be skipped when circuit breaker is open",
                    ExoHostProfileStore.CHANNEL_LAN, c.channel);
        }
    }

    @Test
    public void businessLanFailureTripsCircuitBreakerAndPrunesDeadLanIp() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_m1_lan_feedback").toFile();
        int closedPort = allocateClosedPort();
        String deadLan = "http://192.168.254.254:" + closedPort;
        String liveLocal = "http://127.0.0.1:";

        try (ServerSocket remoteSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int remotePort = remoteSrv.getLocalPort();
            Thread th = startSimpleE2eeServer(remoteSrv, KEY_A, KEY_ID_A, "tok-a", 200,
                    new JSONObject().put("ok", true).put("via", "remote"));

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testCellularOnlyOverride = false;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            String remoteOrigin = "http://203.0.113.50:" + remotePort;
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-lan-fb", "测试主机", "",
                    Collections.singletonList(deadLan),
                    Collections.singletonList(remoteOrigin),
                    "tok-a", KEY_A_B64, KEY_ID_A, "auto");
            ExoHostProfileStore.upsertHost(ctx, host, true);

            List<ExoRemoteClient.PairedE2eeCandidate> cands = Arrays.asList(
                    new ExoRemoteClient.PairedE2eeCandidate(deadLan, ExoHostProfileStore.CHANNEL_LAN, 150),
                    new ExoRemoteClient.PairedE2eeCandidate(liveLocal + remotePort, ExoHostProfileStore.CHANNEL_REMOTE, 1500)
            );
            String netKey = "wifi:office-dead-lan";

            // 连续 2 次业务撞死链 LAN 失败 -> 触发 LanCircuitBreaker 熔断
            for (int i = 0; i < 2; i++) {
                ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                        ctx, host, cands, netKey, "GET", "/api/exoskeleton/mobile/status", null, 3000, true);
                assertTrue("Remote fallback must succeed on attempt " + i, r.ok);
                assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, r.channelUsed);
            }
            assertTrue("2 business LAN failures MUST open LanCircuitBreaker",
                    ExoConnectionResilienceEngine.global().getLanBreaker().isOpen(netKey, System.currentTimeMillis()));

            // 第 3 次业务撞死链 LAN 失败 -> 达到淘汰阈值，自动从 HostProfile 中淘汰僵尸 LAN IP
            ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    ctx, host, cands, netKey, "GET", "/api/exoskeleton/mobile/status", null, 3000, true);
            ExoHostProfileStore.HostProfile afterPrune = ExoHostProfileStore.getHostById(ctx, host.hostId);
            assertNotNull(afterPrune);
            assertFalse("Zombie dead LAN URL MUST be pruned after threshold failures",
                    afterPrune.lanUrls.contains(deadLan));

            remoteSrv.close();
            th.join(2000);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // ==================== 2. 全局 USB 缓存绑定 hostId + A 电脑 USB 401 绝不阻断 B 电脑远程通道 ====================

    @Test
    public void usbCacheIsBoundToHostIdAndComputerAUsb401NeverBlocksComputerBRemote() throws Exception {
        // 2a. 绑定 hostId 隔离测试
        ExoRemoteClient.recordDetectedUsbOrigin("pc-A", "http://127.0.0.1:18956");
        assertTrue(ExoRemoteClient.isUsbDirectDetectedForHost("pc-A"));
        assertEquals("http://127.0.0.1:18956", ExoRemoteClient.getLastDetectedUsbOriginForHost("pc-A"));
        assertFalse("USB cache bound to pc-A MUST NOT leak to pc-B",
                ExoRemoteClient.isUsbDirectDetectedForHost("pc-B"));
        assertEquals("USB origin bound to pc-A MUST NOT leak to pc-B",
                "", ExoRemoteClient.getLastDetectedUsbOriginForHost("pc-B"));

        // 2b. 端到端测试：电脑 A 监听本地 USB 返回 401，电脑 B 走远程 E2EE 返回 200 -> 电脑 B 必须成功而非被 401 阻断！
        try (ServerSocket usbServerOfPcA = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
             ServerSocket remoteServerOfPcB = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {

            final int usbPortA = usbServerOfPcA.getLocalPort();
            final int remotePortB = remoteServerOfPcB.getLocalPort();
            Thread thA = startSimpleE2eeServer(usbServerOfPcA, KEY_A, KEY_ID_A, "tok-a", 401,
                    new JSONObject().put("ok", false).put("error", "unauthorized_wrong_pc"));
            Thread thB = startSimpleE2eeServer(remoteServerOfPcB, KEY_B, KEY_ID_B, "tok-b", 200,
                    new JSONObject().put("ok", true).put("hostId", "pc-B").put("reply", "from_pc_B_remote"));

            ExoHostProfileStore.HostProfile hostB = new ExoHostProfileStore.HostProfile(
                    "pc-B", "电脑 B",
                    "http://127.0.0.1:" + usbPortA, // 同一本地端口实际连着电脑 A
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok-b", KEY_B_B64, KEY_ID_B, "auto");

            List<ExoRemoteClient.PairedE2eeCandidate> candidates = Arrays.asList(
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + usbPortA, ExoHostProfileStore.CHANNEL_USB, 600),
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + remotePortB, ExoHostProfileStore.CHANNEL_REMOTE, 1500)
            );
            ExoRemoteClient.EngineJsonResponse resp = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    null, hostB, candidates, "cell:5g", "GET", "/api/exoskeleton/mobile/status", null, 3000, true);
            assertTrue("USB 401 from pc-A MUST NOT block pc-B remote channel: " + resp.error, resp.ok);
            assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, resp.channelUsed);
            assertEquals("pc-B", resp.data.getString("hostId"));

            usbServerOfPcA.close();
            remoteServerOfPcB.close();
            thA.join(2000);
            thB.join(2000);
        }
    }

    // ==================== 3. SoftAP 热点接口排在家用 Wi-Fi 兜底前 + sendEngineChat 透传原图附件 ====================

    @Test
    public void softApInterfaceRanksAheadOfFallbackHomeWifiAndSendEngineChatPreservesImageAttachments() throws Exception {
        SocketFactory dummyFactory = SocketFactory.getDefault();
        List<ExoRemoteClient.PhysicalLanNetworkDesc> cmNets = Collections.singletonList(
                new ExoRemoteClient.PhysicalLanNetworkDesc(
                        "wlan0-home", false, true,
                        Collections.singletonList("192.168.1.50/24"), dummyFactory));
        List<ExoRemoteClient.LocalLanInterface> softApIfaces = Collections.singletonList(
                new ExoRemoteClient.LocalLanInterface(
                        "ap0", (Inet4Address) InetAddress.getByName("192.168.43.1"), 24,
                        InetAddress.getByName("192.168.43.255")));

        // 命中热点网段 192.168.43.100 时，必须优先选 SOFT_AP_INTERFACE，绝不误绑家用 Wi-Fi 兜底！
        assertEquals(ExoRemoteClient.LanSocketRouteKind.SOFT_AP_INTERFACE,
                ExoRemoteClient.decideLanRawSocketRoute("192.168.43.100", cmNets, softApIfaces));
        // 命中家用 Wi-Fi 精确网段 192.168.1.88 时，仍优先选 EXACT_PHYSICAL_NET
        assertEquals(ExoRemoteClient.LanSocketRouteKind.EXACT_PHYSICAL_NET,
                ExoRemoteClient.decideLanRawSocketRoute("192.168.1.88", cmNets, softApIfaces));
        // 未命中任何精确网段时，才退回家用 Wi-Fi 兜底
        assertEquals(ExoRemoteClient.LanSocketRouteKind.FALLBACK_WIFI_NET,
                ExoRemoteClient.decideLanRawSocketRoute("10.0.0.8", cmNets, softApIfaces));

        // 验证 sendEngineChat 带图片附件重载（WS 降级 HTTP 时不丢原图）
        final AtomicReference<JSONObject> observedChatBody = new AtomicReference<>();
        try (ServerSocket srv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = srv.getLocalPort();
            Thread th = new Thread(() -> {
                try (Socket sock = srv.accept()) {
                    String rawBody = readHttpRequestBody(sock.getInputStream());
                    observedChatBody.set(new JSONObject(rawBody));
                    byte[] respBytes = new JSONObject()
                            .put("ok", true)
                            .put("hostId", "codex")
                            .put("sessionId", "sess-1")
                            .put("workspaceDir", "/repo/demo")
                            .put("reply", "已收到你的原图附件")
                            .toString().getBytes(StandardCharsets.UTF_8);
                    String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + respBytes.length + "\r\nConnection: close\r\n\r\n";
                    sock.getOutputStream().write(hdr.getBytes(StandardCharsets.US_ASCII));
                    sock.getOutputStream().write(respBytes);
                    sock.getOutputStream().flush();
                } catch (Throwable ignored) {}
            }, "m1-chat-img-srv");
            th.setDaemon(true);
            th.start();

            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-img", "图片主机", "http://127.0.0.1:" + port,
                    Collections.emptyList(), Collections.emptyList(), "tok-img", "", "", "codex");
            ExoRemoteClient.EngineChatResult res = ExoRemoteClient.sendEngineChat(
                    null, host, "codex", "sess-1", "/repo/demo",
                    "请看这张图", "req-img-01", "R0lGODlhAQABAAAAACw=");
            assertTrue("sendEngineChat with image attachment must succeed: " + res.error, res.ok);
            assertEquals("已收到你的原图附件", res.reply);
            JSONObject sent = observedChatBody.get();
            assertNotNull(sent);
            assertEquals("R0lGODlhAQABAAAAACw=", sent.getString("imageJpegB64"));
            JSONArray atts = sent.getJSONArray("attachments");
            assertEquals(1, atts.length());
            assertEquals("R0lGODlhAQABAAAAACw=", atts.getJSONObject(0).getString("dataB64"));

            srv.close();
            th.join(2000);
        }
    }

    // ==================== 4. 默认端口 18956 + /health + 自动发现不强切电脑 + 网络指纹排序去抖动 ====================

    @Test
    public void defaultScanPortIs18956HealthCheckWorksDiscoveryDoesNotHijackActiveHostAndNetworkKeyIsOrderInvariant() throws Exception {
        // 4a. 默认扫描端口首位为 18956，同时兼容兜底 8955..8962 和 8952
        List<Integer> ports = ExoRemoteClient.collectFallbackProbePorts("", "");
        assertEquals("Default scan port MUST put 18956 first", Integer.valueOf(18956), ports.get(0));
        assertTrue(ports.contains(8955));
        assertTrue(ports.contains(8962));
        assertTrue(ports.contains(8952));
        assertEquals(18956, ExoRemoteClient.DEFAULT_ENGINE_PORT);

        // 4b. /health 响应校验
        assertTrue(ExoPairingDiscoveryClient.isValidHealthBody(
                "{\"ok\":true,\"port\":18956,\"apiBase\":\"http://127.0.0.1:18956/api/workbench-v2\",\"standalone\":true}"));
        assertFalse(ExoPairingDiscoveryClient.isValidHealthBody("<html>login</html>"));
        assertFalse(ExoPairingDiscoveryClient.isValidHealthBody("{\"ok\":false}"));

        // 4c. LAN 自动发现绝不 makeActive=true 强切用户当前选定的电脑
        File tmpDir = Files.createTempDirectory("sm_m1_disc_no_hijack").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoHostProfileStore.upsertHost(ctx, new ExoHostProfileStore.HostProfile(
                    "pc-A", "实验室 A", "",
                    Collections.singletonList("http://192.168.1.10:18956"),
                    Collections.emptyList(), "tok-a", KEY_A_B64, KEY_ID_A, "auto"), true);
            ExoHostProfileStore.upsertHost(ctx, new ExoHostProfileStore.HostProfile(
                    "pc-B", "家里电脑 B", "",
                    Collections.singletonList("http://10.0.0.20:18956"),
                    Collections.singletonList("http://203.0.113.20:18957"),
                    "tok-b", KEY_B_B64, KEY_ID_B, "auto"), true);
            assertEquals("pc-B", ExoHostProfileStore.getActiveHost(ctx).hostId);

            // 局域网广播扫到了电脑 A 的新 IP -> 只合并更新电脑 A 的 LAN 地址，绝不强切掉用户选中的电脑 B！
            ExoRemoteClient.DiscoveredEngineHost discA = new ExoRemoteClient.DiscoveredEngineHost(
                    "pc-A", "实验室 A", KEY_ID_A,
                    Collections.singletonList("http://192.168.1.99:18956"),
                    "", Collections.emptyList(), "192.168.1.99");
            ExoHostProfileStore.HostProfile mergedA = ExoRemoteClient.matchAndMergeDiscoveredHost(ctx, discA);
            assertNotNull(mergedA);
            assertEquals("http://192.168.1.99:18956", mergedA.lanUrls.get(0));
            assertEquals("LAN discovery MUST NOT hijack user's active computer",
                    "pc-B", ExoHostProfileStore.getActiveHost(ctx).hostId);
        } finally {
            deleteRecursively(tmpDir);
        }

        // 4d. 网络指纹对网卡顺序与 CIDR 乱序完全去抖动，绝不自清 3 分钟熔断
        ExoConnectionResilienceEngine.NetworkFingerprintEntry wifiNet =
                new ExoConnectionResilienceEngine.NetworkFingerprintEntry(
                        "wifi", 100L, "wlan0", Arrays.asList("192.168.1.20/24", "192.168.1.10/24"));
        ExoConnectionResilienceEngine.NetworkFingerprintEntry ethNet =
                new ExoConnectionResilienceEngine.NetworkFingerprintEntry(
                        "ethernet", 50L, "eth0", Collections.singletonList("10.0.0.5/24"));
        ExoConnectionResilienceEngine.NetworkFingerprintEntry cellNet =
                new ExoConnectionResilienceEngine.NetworkFingerprintEntry(
                        "cellular", 200L, "rmnet0", Collections.emptyList());

        String keyOrder1 = ExoConnectionResilienceEngine.buildDeterministicNetworkKey(
                Arrays.asList(ethNet, cellNet, wifiNet), false, "bssid=aa:bb", 0L);
        String keyOrder2 = ExoConnectionResilienceEngine.buildDeterministicNetworkKey(
                Arrays.asList(cellNet, wifiNet, ethNet), false, "bssid=aa:bb", 0L);
        String keyOrder3 = ExoConnectionResilienceEngine.buildDeterministicNetworkKey(
                Arrays.asList(wifiNet, ethNet, cellNet), false, "bssid=aa:bb", 0L);
        assertEquals(keyOrder1, keyOrder2);
        assertEquals(keyOrder2, keyOrder3);
        assertTrue(keyOrder1.contains("192.168.1.10/24"));
    }

    // ==================== 5. 重扫码权威覆写新密钥防永久 401 + 严禁仅凭同名合并不同 hostId 电脑 ====================

    @Test
    public void rescanPairPayloadAuthoritativelyOverwritesOldHighScoreCredentialsAndNeverMergesDifferentHostIdsByName() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_m1_rescan_creds").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            // 构造旧档案（拥有极高历史分：活跃 + E2EE + customFrpUrl + lastOnlineAtMs > 0）
            ExoHostProfileStore.HostProfile oldHighScore = new ExoHostProfileStore.HostProfile(
                    "pc-lab-01", "实验室工作站",
                    "http://127.0.0.1:18956",
                    Collections.singletonList("http://192.168.1.10:18956"),
                    Collections.singletonList("http://203.0.113.10:18957"),
                    "old_stale_token", KEY_A_B64, KEY_ID_A,
                    "codex", "Codex", ExoHostProfileStore.CHANNEL_REMOTE,
                    System.currentTimeMillis(),
                    "http://203.0.113.10:18957");
            ExoHostProfileStore.upsertHost(ctx, oldHighScore, true);

            // 重扫码同一台电脑（相同 hostId），换发全新 token / e2eeKey / keyId，历史分为 0
            ExoE2eeCrypto.PairPayload rotatedPayload = ExoE2eeCrypto.parsePairUri(
                    "{\"v\":1,\"hostId\":\"pc-lab-01\",\"hostName\":\"实验室工作站\","
                            + "\"lanUrls\":[\"http://192.168.1.55:18956\"],"
                            + "\"remoteUrls\":[\"http://203.0.113.10:18957\"],"
                            + "\"token\":\"brand_new_token_2026\","
                            + "\"e2eeKey\":\"" + KEY_B_B64 + "\",\"keyId\":\"" + KEY_ID_B + "\"}");
            assertTrue(rotatedPayload.ok);

            ExoHostProfileStore.HostProfile updated = ExoHostProfileStore.importPairPayload(ctx, rotatedPayload, true);
            assertNotNull(updated);
            assertEquals("pc-lab-01", updated.hostId);
            assertEquals("New token MUST overwrite old high-score profile", "brand_new_token_2026", updated.token);
            assertEquals("New e2eeKey MUST overwrite old high-score profile", KEY_B_B64, updated.e2eeKey);
            assertEquals("New keyId MUST overwrite old high-score profile", KEY_ID_B, updated.keyId);
            assertEquals("Credential rotation must reset stale online status",
                    ExoHostProfileStore.CHANNEL_OFFLINE, updated.lastActiveChannel);
            assertEquals(0L, updated.lastOnlineAtMs);
            assertEquals("http://192.168.1.55:18956", updated.lanUrls.get(0));
            assertEquals("brand_new_token_2026", ExoHostProfileStore.getActiveHost(ctx).token);
            assertEquals(1, ExoHostProfileStore.listHosts(ctx).size());

            // 严禁仅凭相同 hostName 合并两台不同 hostId 的电脑（哪怕都无 E2EE 或仅一方有 E2EE）
            ExoHostProfileStore.HostProfile plainPc1 = new ExoHostProfileStore.HostProfile(
                    "pc-real-001", "办公室台式机", "",
                    Collections.singletonList("http://192.168.1.31:18956"),
                    Collections.emptyList(), "tok-1", "", "", "auto");
            ExoHostProfileStore.HostProfile plainPc2 = new ExoHostProfileStore.HostProfile(
                    "pc-real-002", "办公室台式机", "",
                    Collections.singletonList("http://192.168.1.32:18956"),
                    Collections.emptyList(), "tok-2", "", "", "auto");
            assertFalse("Two concrete distinct hostIds with same hostName MUST NOT be merged",
                    ExoHostProfileStore.isSamePhysicalHost(plainPc1, plainPc2));

            ExoHostProfileStore.HostProfile mixedPc2 = new ExoHostProfileStore.HostProfile(
                    "pc-real-002", "实验室工作站", "",
                    Collections.singletonList("http://192.168.1.32:18956"),
                    Collections.emptyList(), "tok-2", "", "", "auto");
            assertFalse("Distinct hostId without E2EE MUST NOT merge into E2EE host of same name",
                    ExoHostProfileStore.isSamePhysicalHost(updated, mixedPc2));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // ==================== 6. ExoE2eeStreamClient 帧超限不掐断健康 WS + seq 保持连续 ====================

    @Test
    public void oversizedOutboundFrameReturnsFalseWithoutDisconnectingOrAdvancingSeq() throws Exception {
        final List<Long> receivedSeqs = new CopyOnWriteArrayList<>();
        final List<String> receivedTexts = new CopyOnWriteArrayList<>();
        final CountDownLatch gotTwoValidFrames = new CountDownLatch(2);
        final CountDownLatch connectedLatch = new CountDownLatch(1);
        final AtomicBoolean unexpectedDisconnect = new AtomicBoolean(false);

        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                try (Socket sock = ss.accept()) {
                    sock.setSoTimeout(5000);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    OutputStream out = sock.getOutputStream();
                    WsTestServerCtx hs = acceptWsHandshake(in, out, KEY_A, KEY_ID_A);

                    while (receivedTexts.size() < 2) {
                        ExoE2eeStreamClient.WsFrame f = ExoE2eeStreamClient.readSingleWsFrame(in, 256 * 1024);
                        if (f == null || f.opcode == ExoE2eeStreamClient.OPCODE_CLOSE) break;
                        if (f.opcode != ExoE2eeStreamClient.OPCODE_TEXT) continue;
                        JSONObject env = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
                        receivedSeqs.add(env.getLong("s"));
                        JSONObject plain = ExoE2eeStreamClient.decryptStreamEnvelope(
                                hs.keys.c2sKey, ExoE2eeStreamClient.DIR_C2S, hs.deviceId, env);
                        receivedTexts.add(plain.optString("text", ""));
                        gotTwoValidFrames.countDown();
                    }
                    Thread.sleep(200L);
                } catch (Throwable ignored) {}
            }, "m1-ws-oversize-srv");
            srv.setDaemon(true);
            srv.start();

            ExoE2eeStreamClient.Config cfg = ExoE2eeStreamClient.Config.builder()
                    .baseUrl("http://127.0.0.1:" + port)
                    .deviceId("dev-oversize")
                    .keyId(KEY_ID_A)
                    .e2eeKeyB64(KEY_A_B64)
                    .maxFrameBytes(1024) // 严格 1KB 上限便于单测验证
                    .autoReconnect(false)
                    .pingIntervalMs(60_000L)
                    .build();

            ExoE2eeStreamClient client = new ExoE2eeStreamClient(cfg, new ExoE2eeStreamClient.StreamListener() {
                @Override public void onConnected(ExoE2eeStreamClient.HandshakeInfo info) { connectedLatch.countDown(); }
                @Override public void onDisconnected(String reason, Throwable error) {
                    if (!"closed_by_client".equals(reason)) unexpectedDisconnect.set(true);
                }
            });
            client.start();
            try {
                assertTrue(connectedLatch.await(4, TimeUnit.SECONDS));
                assertTrue(client.isConnected());

                // 第 1 条正常帧（seq=1）
                assertTrue(client.sendSessionMessage("s1", "hello-1", null));

                // 第 2 条超限帧（> 1024B）：必须直接返回 false，但连接必须保持健康在线！
                StringBuilder huge = new StringBuilder();
                for (int i = 0; i < 2000; i++) huge.append('X');
                assertFalse("Oversized frame MUST return false",
                        client.sendSessionMessage("s1", huge.toString(), null));
                assertTrue("Reject reason must record outbound_frame_exceeds_max_bytes",
                        client.getLastSendRejectReason().contains("outbound_frame_exceeds_max_bytes"));
                assertTrue("Healthy WebSocket MUST remain connected after oversized outbound frame",
                        client.isConnected());
                assertFalse("Oversized outbound frame MUST NOT trigger disconnect", unexpectedDisconnect.get());

                // 紧接着再发第 3 条正常帧：必须成功送达，且 seq 紧接为 2（没有被超限帧污染跳号！）
                assertTrue("Subsequent normal frame MUST succeed on the same healthy WS",
                        client.sendSessionMessage("s1", "hello-2", null));

                assertTrue("Server must receive both normal frames cleanly",
                        gotTwoValidFrames.await(4, TimeUnit.SECONDS));
                assertEquals(Arrays.asList("hello-1", "hello-2"), receivedTexts);
                assertEquals("Client seq MUST stay contiguous [1, 2] without gap",
                        Arrays.asList(1L, 2L), receivedSeqs);
            } finally {
                client.close();
            }
        }

        // 源码守卫：确认 WSS setSoTimeout、非阻塞 tryLock 关闭与 finally 锁保护全部就位
        String streamSrc = readMainJava("ExoE2eeStreamClient.java");
        int soIdx = streamSrc.indexOf("ssl.setSoTimeout(config.handshakeTimeoutMs);");
        int hsIdx = streamSrc.indexOf("ssl.startHandshake();");
        assertTrue("ssl.setSoTimeout MUST be called before ssl.startHandshake()", soIdx > 0 && soIdx < hsIdx);
        assertTrue("closeActiveSocketQuietly MUST use non-blocking writeLock.tryLock()",
                streamSrc.contains("writeLock.tryLock()"));
    }

    // ==================== 7. ExoStreamHub 急停/交接/审批全字段解析 + 重连 mirror 差集消解旧卡 ====================

    @Test
    public void streamHubParsesSafetyHandoffRemoteApprovalFullFieldsAndMirrorResolvedDiff() throws Exception {
        // 7a. 急停与恢复解析（支持 safety.emergency_stop / safety.stopped / safety.resumed，无 questionId）
        ExoStreamHub.SafetyStateEvent stopEv = ExoStreamHub.parseSafetyEvent(new JSONObject()
                .put("type", "decision.sync")
                .put("action", "safety.emergency_stop")
                .put("reason", "用户触发全局急停")
                .put("eventId", "ev-stop-1"));
        assertNotNull(stopEv);
        assertTrue(stopEv.halted);
        assertEquals("用户触发全局急停", stopEv.reason);
        assertEquals("ev-stop-1", stopEv.eventId);

        ExoStreamHub.SafetyStateEvent resumeEv = ExoStreamHub.parseSafetyEvent(new JSONObject()
                .put("type", "safety.resumed")
                .put("reason", "已解除急停"));
        assertNotNull(resumeEv);
        assertFalse(resumeEv.halted);

        // 7b. 交接就绪解析（支持 handoff_ready / task.handoff_ready，无 questionId 也不丢弃）
        ExoStreamHub.HandoffReadyEvent handoffEv = ExoStreamHub.parseHandoffReadyEvent(new JSONObject()
                .put("type", "decision.sync")
                .put("action", "task.handoff_ready")
                .put("handoffId", "hf-009")
                .put("projectName", "ShellMind")
                .put("summary", "移动端测试已跑通，等待人工验收"));
        assertNotNull(handoffEv);
        assertEquals("hf-009", handoffEv.handoffId);
        assertEquals("ShellMind", handoffEv.projectName);
        assertEquals("移动端测试已跑通，等待人工验收", handoffEv.summary);

        // 7c. remote.approval（无 questionId）+ 审批全字段透出（topic/projectName/goal/changeSummary/waitingImpact）
        List<ExoRemoteClient.EngineQuestion> approvalList = ExoStreamHub.parseDecisionSyncQuestions(new JSONObject()
                .put("type", "remote.approval")
                .put("action", "remote.approval")
                .put("topic", "修改核心路由")
                .put("projectName", "dsh-workbench-v2")
                .put("goal", "合并双端通道选路策略")
                .put("changeSummary", "调整 3 个文件并补充单测")
                .put("waitingImpact", "确认后将自动跑全量测试"));
        assertEquals("remote.approval without questionId MUST NOT be dropped", 1, approvalList.size());
        ExoRemoteClient.EngineQuestion q = approvalList.get(0);
        assertFalse(q.questionId.isEmpty());
        assertEquals("修改核心路由", q.topic);
        assertEquals("dsh-workbench-v2", q.projectName);
        assertEquals("合并双端通道选路策略", q.goal);
        assertEquals("调整 3 个文件并补充单测", q.changeSummary);
        assertEquals("确认后将自动跑全量测试", q.waitingImpact);

        // 7d. 重连镜像 session.mirror 消费显式 resolvedIds 并差集计算消解桌面已决旧卡
        List<String> computed = ExoStreamHub.computeMirrorResolvedIds(
                Arrays.asList("q-old-resolved-on-pc", "q-still-open"),
                Collections.singletonList(new ExoRemoteClient.EngineQuestion(
                        "q-still-open", "仍在等拍板", "详情", "电脑", Collections.singletonList("同意"))),
                Collections.singletonList("q-explicit-resolved"));
        assertTrue(computed.contains("q-old-resolved-on-pc"));
        assertTrue(computed.contains("q-explicit-resolved"));
        assertFalse(computed.contains("q-still-open"));

        // 7e. 真实端到端 WS Engine 验证急停、交接就绪与重连 mirror 自动消解旧卡
        final CountDownLatch gotSafety = new CountDownLatch(1);
        final CountDownLatch gotHandoff = new CountDownLatch(1);
        final CountDownLatch gotMirrorResolved = new CountDownLatch(1);
        final AtomicReference<ExoStreamHub.SafetyStateEvent> observedSafety = new AtomicReference<>();
        final AtomicReference<ExoStreamHub.HandoffReadyEvent> observedHandoff = new AtomicReference<>();
        final List<String> observedMirrorResolved = new CopyOnWriteArrayList<>();

        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                try (Socket sock = ss.accept()) {
                    sock.setSoTimeout(5000);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    OutputStream out = sock.getOutputStream();
                    WsTestServerCtx hs = acceptWsHandshake(in, out, KEY_A, KEY_ID_A);

                    // 等待首帧 session.attach
                    ExoE2eeStreamClient.readSingleWsFrame(in, 65536);

                    // 1) 初始 mirror 带待决 q-desktop-1
                    sendS2cEncrypted(out, hs, 1L, new JSONObject()
                            .put("type", "session.mirror")
                            .put("hostId", "codex")
                            .put("pendingDecisions", new JSONArray().put(new JSONObject()
                                    .put("questionId", "q-desktop-1")
                                    .put("topic", "执行数据库迁移")
                                    .put("question", "是否应用迁移脚本？"))));
                    // 2) 推送急停事件（无 questionId）
                    sendS2cEncrypted(out, hs, 2L, new JSONObject()
                            .put("type", "decision.sync")
                            .put("action", "safety.stopped")
                            .put("halted", true)
                            .put("reason", "桌面手动急停"));
                    // 3) 推送交接就绪事件（无 questionId）
                    sendS2cEncrypted(out, hs, 3L, new JSONObject()
                            .put("type", "decision.sync")
                            .put("action", "handoff_ready")
                            .put("handoffId", "hf-live-88")
                            .put("projectName", "ShellMind")
                            .put("summary", "交接包已生成"));
                    // 4) 再次推送 mirror（q-desktop-1 已在桌面端消解，pendingDecisions 为空）
                    sendS2cEncrypted(out, hs, 4L, new JSONObject()
                            .put("type", "session.mirror")
                            .put("hostId", "codex")
                            .put("pendingDecisions", new JSONArray()));
                    Thread.sleep(300L);
                } catch (Throwable ignored) {}
            }, "m1-hub-events-srv");
            srv.setDaemon(true);
            srv.start();

            ExoStreamHub.Engine engine = new ExoStreamHub.Engine(
                    null,
                    (cfg, listener) -> new ExoE2eeStreamClient(
                            ExoE2eeStreamClient.Config.builder()
                                    .baseUrl(cfg.baseUrl).deviceId(cfg.deviceId)
                                    .keyId(cfg.keyId).e2eeKeyB64(cfg.e2eeKeyB64)
                                    .bearerToken(cfg.bearerToken).autoReconnect(false).build(),
                            listener),
                    new ExoStreamHub.UiObserver() {
                        @Override public void onSafetyStateChanged(ExoStreamHub.SafetyStateEvent event) {
                            observedSafety.set(event);
                            gotSafety.countDown();
                        }
                        @Override public void onHandoffReadyReceived(ExoStreamHub.HandoffReadyEvent event) {
                            observedHandoff.set(event);
                            gotHandoff.countDown();
                        }
                        @Override public void onDecisionSyncReceived(
                                List<ExoRemoteClient.EngineQuestion> questions, List<String> resolvedIds) {
                            if (resolvedIds != null && !resolvedIds.isEmpty()) {
                                observedMirrorResolved.addAll(resolvedIds);
                                gotMirrorResolved.countDown();
                            }
                        }
                    });
            engine.syncToSelection(new ExoStreamHub.StreamEndpointSelection(
                    "http://127.0.0.1:" + port, ExoHostProfileStore.CHANNEL_REMOTE, "frp",
                    "pc-events-1", "测试电脑", KEY_ID_A, KEY_A_B64, "tok-a", "dev-events"));
            try {
                assertTrue("Must receive safety event over live WS", gotSafety.await(4, TimeUnit.SECONDS));
                assertTrue("Must receive handoff_ready over live WS", gotHandoff.await(4, TimeUnit.SECONDS));
                assertTrue("Must compute resolvedIds on subsequent mirror", gotMirrorResolved.await(4, TimeUnit.SECONDS));
                assertTrue(observedSafety.get().halted);
                assertEquals("桌面手动急停", observedSafety.get().reason);
                assertEquals("hf-live-88", observedHandoff.get().handoffId);
                assertTrue("q-desktop-1 must be auto-resolved when absent from subsequent mirror",
                        observedMirrorResolved.contains("q-desktop-1"));
            } finally {
                engine.stopAndFallback(false);
            }
        }
    }

    // ==================== 8. ExoMemorySyncClient 补齐合法 path + HTTP 400/500 返回真实失败 ====================

    @Test
    public void memoryProposalIncludesValidPathAndReportsHttp400And500Honestly() throws Exception {
        // 8a. path 映射与 payload 字段
        JSONObject pDefault = ExoMemorySyncClient.buildMemoryProposePayload("", "偏好", "回复尽量简洁");
        assertEquals("domains/mobile-notes.md", pDefault.getString("path"));
        assertEquals("append", pDefault.getString("mode"));
        assertEquals("回复尽量简洁", pDefault.getString("content"));

        JSONObject pWork = ExoMemorySyncClient.buildMemoryProposePayload("work", "风格", "先说结论");
        assertEquals("domains/work.md", pWork.getString("path"));

        // 8b. 真实回环 HTTP 400 -> 必须返回 synced=false, fallbackLocal=false, httpCode=400 与真实服务端错误文案
        final AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
        final AtomicInteger statusToReturn = new AtomicInteger(400);
        final AtomicReference<String> errorToReturn = new AtomicReference<>("Invalid cortex path");
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread th = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        String rawBody = readHttpRequestBody(sock.getInputStream());
                        receivedBody.set(new JSONObject(rawBody));
                        byte[] resp = new JSONObject()
                                .put("ok", false)
                                .put("error", errorToReturn.get())
                                .toString().getBytes(StandardCharsets.UTF_8);
                        String hdr = "HTTP/1.1 " + statusToReturn.get() + " Error\r\n"
                                + "Content-Type: application/json\r\nContent-Length: " + resp.length
                                + "\r\nConnection: close\r\n\r\n";
                        sock.getOutputStream().write(hdr.getBytes(StandardCharsets.US_ASCII));
                        sock.getOutputStream().write(resp);
                        sock.getOutputStream().flush();
                    } catch (Throwable ignored) {}
                }
            }, "m1-memory-err-srv");
            th.setDaemon(true);
            th.start();

            String hubUrl = "http://127.0.0.1:" + port + "/api/workbench-v2";
            ExoRemoteClient.MemoryProposeResult res400 = ExoMemorySyncClient.proposeMemoryCardToDesktopUrl(
                    null, hubUrl, "tok-1", "mobile-notes", "测试标题", "测试记忆内容");
            assertFalse(res400.synced);
            assertFalse("HTTP 400 MUST NOT be silently swallowed as fallbackLocal", res400.fallbackLocal);
            assertEquals(400, res400.httpCode);
            assertTrue("Must surface real server error detail: " + res400.message,
                    res400.message.contains("Invalid cortex path"));
            assertEquals("domains/mobile-notes.md", receivedBody.get().getString("path"));

            statusToReturn.set(500);
            errorToReturn.set("disk_write_failed");
            ExoRemoteClient.MemoryProposeResult res500 = ExoMemorySyncClient.proposeMemoryCardToDesktopUrl(
                    null, hubUrl, "tok-1", "work", "测试标题", "测试记忆内容");
            assertFalse(res500.synced);
            assertFalse(res500.fallbackLocal);
            assertEquals(500, res500.httpCode);
            assertTrue(res500.message.contains("disk_write_failed"));

            ss.close();
            th.join(2000);
        }
    }

    // ==================== 9. ConnectionStateEngine 严禁伪造当前时间戳 ====================

    @Test
    public void connectionStateEngineNeverFabricatesCurrentTimeAsVerifiedOnlineTimestamp() {
        // 即使传入 desktopOnline=true 但未提供真实 verifiedOnlineAtMs，绝不能用 System.currentTimeMillis() 伪造！
        ConnectionStateEngine.Snapshot unverifiedOnline = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .desktopPaired(true)
                        .desktopOnline(true)
                        .lastRecentlyReachableAtMs(0L)
                        .verifiedOnlineAtMs(0L)
                        .build());
        assertEquals("Must NOT fabricate verifiedOnlineAtMs using System.currentTimeMillis()",
                0L, unverifiedOnline.verifiedOnlineAtMs);
        assertEquals(0L, unverifiedOnline.lastRecentlyReachableAtMs);
        assertEquals(ExoConnectionResilienceEngine.ConnectionStage.CONFIGURED, unverifiedOnline.connectionStage);

        // 传入真实的历史已验证时间戳 -> 原样诚实保留，绝不改写成 now
        long realVerifiedAt = 1_700_000_123_456L;
        ConnectionStateEngine.Snapshot honestOnline = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .desktopPaired(true)
                        .desktopOnline(true)
                        .verifiedOnlineAtMs(realVerifiedAt)
                        .build());
        assertEquals(realVerifiedAt, honestOnline.verifiedOnlineAtMs);
        assertEquals(realVerifiedAt, honestOnline.lastRecentlyReachableAtMs);
        assertEquals(ExoConnectionResilienceEngine.ConnectionStage.VERIFIED_PAIRED_ONLINE, honestOnline.connectionStage);
    }

    // ==================== 测试桩工具 ====================

    private static final class WsTestServerCtx {
        final String deviceId;
        final ExoE2eeStreamClient.SessionKeys keys;
        WsTestServerCtx(String deviceId, ExoE2eeStreamClient.SessionKeys keys) {
            this.deviceId = deviceId;
            this.keys = keys;
        }
    }

    private static WsTestServerCtx acceptWsHandshake(
            BufferedInputStream in, OutputStream out, byte[] key32, String keyId) throws Exception {
        ByteArrayOutputStream hdr = new ByteArrayOutputStream(512);
        int st = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new IllegalStateException("eof");
            hdr.write(b);
            if (st == 0 && b == '\r') st = 1;
            else if (st == 1 && b == '\n') st = 2;
            else if (st == 2 && b == '\r') st = 3;
            else if (st == 3 && b == '\n') break;
            else st = (b == '\r') ? 1 : 0;
        }
        String[] lines = new String(hdr.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx > 0) headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.ROOT), lines[i].substring(idx + 1).trim());
        }
        String accept = ExoE2eeStreamClient.computeWebSocketAccept(headers.getOrDefault("sec-websocket-key", ""));
        String resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        ExoE2eeStreamClient.WsFrame helloFrame = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
        JSONObject hello = new JSONObject(new String(helloFrame.payload, StandardCharsets.UTF_8));
        assertEquals(keyId, hello.getString("keyId"));
        String devId = hello.getString("deviceId");
        String cNonce = hello.getString("clientNonceB64");
        String sNonce = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16});
        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(key32, cNonce, sNonce);
        String tag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(keys.s2cKey, cNonce, sNonce, devId);
        JSONObject helloOk = new JSONObject()
                .put("type", "hello_ok")
                .put("v", 1)
                .put("serverNonceB64", sNonce)
                .put("sessionId", "sess-m1-test")
                .put("resumedCount", 0)
                .put("latestSeq", 0)
                .put("authTagB64", tag);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                helloOk.toString().getBytes(StandardCharsets.UTF_8), false);
        return new WsTestServerCtx(devId, keys);
    }

    private static void sendS2cEncrypted(
            OutputStream out, WsTestServerCtx hs, long seq, JSONObject frame) throws Exception {
        JSONObject env = ExoE2eeStreamClient.encryptStreamEnvelope(
                hs.keys.s2cKey, ExoE2eeStreamClient.DIR_S2C, seq, hs.deviceId, frame, null);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                env.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static Thread startSimpleE2eeServer(
            ServerSocket ss, byte[] key32, String keyId, String expectedToken,
            int httpCode, JSONObject replyPayload
    ) {
        Thread th = new Thread(() -> {
            while (!ss.isClosed()) {
                try (Socket sock = ss.accept()) {
                    sock.setSoTimeout(3000);
                    String rawBody = readHttpRequestBody(sock.getInputStream());
                    byte[] respBytes;
                    if (httpCode >= 200 && httpCode < 300) {
                        JSONObject env = new JSONObject(rawBody);
                        ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                                key32, keyId, env, System.currentTimeMillis(), 300_000L);
                        JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                key32, keyId, 200, replyPayload,
                                ExoE2eeCrypto.generateRandomIv12(), System.currentTimeMillis(), env.getString("nonce"));
                        respBytes = respEnv.toString().getBytes(StandardCharsets.UTF_8);
                    } else {
                        respBytes = replyPayload.toString().getBytes(StandardCharsets.UTF_8);
                    }
                    String hdr = "HTTP/1.1 " + httpCode + " Fixture\r\n"
                            + "Content-Type: application/json\r\nContent-Length: " + respBytes.length
                            + "\r\nConnection: close\r\n\r\n";
                    sock.getOutputStream().write(hdr.getBytes(StandardCharsets.US_ASCII));
                    sock.getOutputStream().write(respBytes);
                    sock.getOutputStream().flush();
                } catch (Throwable ignored) {}
            }
        }, "m1-e2ee-fixture-srv");
        th.setDaemon(true);
        th.start();
        return th;
    }

    private static String readHttpRequestBody(InputStream in) throws Exception {
        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
        int prev4 = 0;
        int b;
        while ((b = in.read()) != -1) {
            hdrBuf.write(b);
            prev4 = ((prev4 << 8) | (b & 0xFF));
            if (prev4 == 0x0D0A0D0A) break;
        }
        String hdr = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
        int contentLen = 0;
        for (String line : hdr.split("\\r\\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                contentLen = Integer.parseInt(line.substring("content-length:".length()).trim());
            }
        }
        byte[] bodyBytes = new byte[Math.max(0, contentLen)];
        int off = 0;
        while (off < bodyBytes.length) {
            int n = in.read(bodyBytes, off, bodyBytes.length - off);
            if (n < 0) break;
            off += n;
        }
        return new String(bodyBytes, 0, off, StandardCharsets.UTF_8);
    }

    private static int allocateClosedPort() throws Exception {
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return tmp.getLocalPort();
        }
    }

    private static String readMainJava(String fileName) throws Exception {
        File direct = new File("src/main/java/io/github/shellmind/" + fileName);
        File nested = new File("app/src/main/java/io/github/shellmind/" + fileName);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file: " + target.getAbsolutePath(), target.exists());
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
