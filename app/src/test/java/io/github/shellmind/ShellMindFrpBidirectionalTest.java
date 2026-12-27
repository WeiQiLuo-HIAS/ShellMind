package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind 公网 frp + exo-e2ee-v1 双向控制通道全链路纯 JVM 单元测试：
 * 1. exo://pair 含阿里云/自建 frp URL（http://<ip>:<port> 与 https://<domain>）解析、往返与无 E2EE 公网明文拦截；
 * 2. ExoHostProfileStore.updateHostCustomFrpUrl 只输公网地址复用已配对 E2EE 密钥与 testFrpRemoteEndpoint 加密实测；
 * 3. 局域网断连/切 4G/5G 自动切换公网 frp E2EE 通道（绝不发公网明文）+ ConnectionStateEngine 诚实链路标签（零假绿灯）；
 * 4. RemoteRelayCommandPoller 经真实 E2EE 网关拉取 relay/pull、分发 ping/status/decision_push/ocr/mobile_action 并回传 relay/result；
 * 5. 支付/密码/银行/隐身物理红线安全拦截（前置拦截 + OCR 二次敏感拦截 + 副屏 payment_blocked 后置拦截）强制上报 blockedBySafetyGuard: true；
 * 6. 省电与断网容错纪律：指数退避 2s -> 5s -> 15s -> 30s、无网络阻塞挂起不刷电、网络恢复秒唤醒、取消配对即停机清理；
 * 7. 新增与改动文件零彩色 emoji、零商业硬编码合规守卫。
 */
public class ShellMindFrpBidirectionalTest {

    private static final byte[] FIXED_KEY_32 = createTestKey32();
    private static final String FIXED_KEY_B64 = Base64.getEncoder().encodeToString(FIXED_KEY_32);
    private static final String FIXED_KEY_ID = "4a8f1c2e";

    private static byte[] createTestKey32() {
        byte[] k = new byte[32];
        for (int i = 0; i < 32; i++) {
            k[i] = (byte) (0x31 + i);
        }
        return k;
    }

    @After
    public void tearDown() {
        RemoteRelayCommandPoller.stopQuietly();
        ExoRemoteClient.testCellularOnlyOverride = null;
        ExoRemoteClient.setUsbDirectOverrideForTest(null);
        ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
        ExoRemoteClient.clearUsbDirectCache();
        ExoRemoteClient.clearActiveEngineChannelCache();
        ExoRemoteClient.setLastKnownDesktopOfflineForTest(false);
        ShellMindAccessibilityService.setLastScreenSensitiveForTest(false);
        AutoStealthGuard.syncManualStealthOverride(false);
        LocalOcrEngine.resetToDefaultProvider();
        CommandCoordinator.clearPendingRemoteQuestionsForTest(null);
        CommandCoordinator.detachSink(null);
    }

    // 1. exo://pair 含公网 frp URL（http://<ip>:<port> 与 https://<domain>）解析，及无密钥拒收裸公网 HTTP
    @Test
    public void parsePairUriSupportsPublicFrpHttpAndHttpsWithE2eeAndRejectsPlainWithoutE2ee() throws Exception {
        JSONObject payloadObj = new JSONObject()
                .put("v", 1)
                .put("hostId", "host-frp-01")
                .put("hostName", "实验室主力主机")
                .put("lanUrls", new JSONArray().put("http://192.168.31.88:8955"))
                .put("usbUrl", "http://127.0.0.1:8955")
                .put("remoteUrls", new JSONArray()
                        .put("http://47.100.12.34:18955")
                        .put("https://frp.my-lab-node.example:8443"))
                .put("token", "tok_frp_secret_01")
                .put("e2eeKey", FIXED_KEY_B64)
                .put("keyId", FIXED_KEY_ID)
                .put("pairCode", "618293");

        String pairUri = "exo://pair?v=1&d=" + ExoE2eeCrypto.encodeBase64Url(
                payloadObj.toString().getBytes(StandardCharsets.UTF_8));

        ExoE2eeCrypto.PairPayload parsed = ExoE2eeCrypto.parsePairUri("一键配对：" + pairUri + "。");
        assertTrue("exo://pair with frp remoteUrls must parse ok", parsed.ok);
        assertEquals("exo_uri", parsed.sourceKind);
        assertEquals("host-frp-01", parsed.hostId);
        assertEquals("实验室主力主机", parsed.hostName);
        assertTrue(parsed.hasE2ee());
        assertEquals(Collections.singletonList("http://192.168.31.88:8955"), parsed.lanUrls);
        assertEquals(Arrays.asList("http://47.100.12.34:18955", "https://frp.my-lab-node.example:8443"),
                parsed.remoteUrls);

        // 校验 frp 地址识别辅助函数
        assertTrue(ExoE2eeCrypto.isPublicIpv4Host("47.100.12.34"));
        assertFalse(ExoE2eeCrypto.isPublicIpv4Host("192.168.31.88"));
        assertFalse(ExoE2eeCrypto.isPublicIpv4Host("100.88.1.2"));
        assertFalse(ExoE2eeCrypto.isPublicIpv4Host("127.0.0.1"));
        assertTrue(ExoE2eeCrypto.isPublicPlainHttpUrl("http://47.100.12.34:18955"));
        assertFalse(ExoE2eeCrypto.isPublicPlainHttpUrl("https://frp.my-lab-node.example"));
        assertFalse(ExoE2eeCrypto.isPublicPlainHttpUrl("http://192.168.31.88:8955"));
        assertTrue(ExoE2eeCrypto.isFrpPublicEndpoint("http://47.100.12.34:18955"));
        assertTrue(ExoE2eeCrypto.isFrpPublicEndpoint("https://frp.my-lab-node.example:8443"));

        // 无 E2EE 密钥的配对 JSON 不得放行公网明文 http://
        JSONObject noKeyObj = new JSONObject()
                .put("v", 1)
                .put("hostId", "host-no-key")
                .put("remoteUrls", new JSONArray().put("http://47.100.12.34:18955"))
                .put("token", "tok_plain");
        ExoE2eeCrypto.PairPayload noKeyParsed = ExoE2eeCrypto.parsePairUri(noKeyObj.toString());
        assertTrue(noKeyParsed.remoteUrls.isEmpty());

        // 裸公网明文 URL 与危险协议依然必须拦截
        assertFalse(ExoE2eeCrypto.parsePairUri("http://public-plain.example.org/api").ok);
        assertFalse(ExoE2eeCrypto.parsePairUri("javascript:alert(1)").ok);
        assertEquals("", ExoE2eeCrypto.sanitizeFrpRemoteUrl("javascript:alert(1)"));
        assertEquals("http://47.100.12.34:18955",
                ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase("http://47.100.12.34:18955/api/exoskeleton/v1/e2ee"));
    }

    // 2. 只输自建公网中转地址复用已配对 E2EE 密钥 + 局域网断连切 4G/5G 自动走 frp E2EE 通道 + 绝不发公网明文
    @Test
    public void lanDisconnectAutoFailoverToFrpE2eeAndNeverSendsPublicPlaintext() throws Exception {
        final AtomicInteger e2eeGatewayHits = new AtomicInteger(0);
        final AtomicInteger plaintextHits = new AtomicInteger(0);
        final AtomicReference<String> lastInnerPath = new AtomicReference<>("");
        final AtomicReference<String> lastEncHeader = new AtomicReference<>("");
        final AtomicReference<String> lastKeyIdHeader = new AtomicReference<>("");

        String fixtureHost = "shellmind-fixture.internal";
        assertTrue("JVM fixture must stay on this machine", java.net.InetAddress.getByName(fixtureHost).isLoopbackAddress());
        File tmpDir = Files.createTempDirectory("sm_frp_failover").toFile();

        try (ServerSocket ss = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        ParsedHttpReq req = readHttpRequest(sock.getInputStream());
                        if (req.requestLine.contains(ExoE2eeCrypto.E2EE_ENDPOINT_PATH)) {
                            e2eeGatewayHits.incrementAndGet();
                            lastEncHeader.set(req.headers.getOrDefault("x-exo-enc", ""));
                            lastKeyIdHeader.set(req.headers.getOrDefault("x-exo-key-id", ""));
                            JSONObject reqEnv = new JSONObject(req.body);
                            JSONObject inner = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                                    FIXED_KEY_32, FIXED_KEY_ID, reqEnv, System.currentTimeMillis(), 300_000L);
                            lastInnerPath.set(inner.optString("path", ""));
                            JSONObject respData = new JSONObject()
                                    .put("ok", true)
                                    .put("hostId", "host-study")
                                    .put("hostName", "书房主力机")
                                    .put("hosts", new JSONArray());
                            JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                    FIXED_KEY_32, FIXED_KEY_ID, 200, respData,
                                    ExoE2eeCrypto.generateRandomIv12(),
                                    System.currentTimeMillis(),
                                    reqEnv.getString("nonce"));
                            writeHttpJson(sock.getOutputStream(), 200, respEnv.toString());
                        } else {
                            plaintextHits.incrementAndGet();
                            writeHttpJson(sock.getOutputStream(), 426,
                                    "{\"ok\":false,\"error\":\"plaintext_blocked\"}");
                        }
                    } catch (Throwable ignored) {}
                }
            }, "sm-test-frp-failover-srv");
            srv.setDaemon(true);
            srv.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoRemoteClient.setUsbDirectOverrideForTest(false);

            // 预置一个已配对主机（有不可达 LAN 地址 + E2EE 密钥 + Token），尚无公网地址
            ExoHostProfileStore.HostProfile initial = ExoHostProfileStore.upsertHost(ctx,
                    new ExoHostProfileStore.HostProfile(
                            "host-study",
                            "书房主力机",
                            "",
                            Collections.singletonList("http://192.168.253.253:18955"),
                            Collections.emptyList(),
                            "tok_study_1",
                            FIXED_KEY_B64,
                            FIXED_KEY_ID,
                            ExoHostProfileStore.DEFAULT_AGENT_HOST_ID),
                    true);
            assertNotNull(initial);
            assertFalse(initial.hasFrpRemote());

            // 仅输入公网 frp 地址更新主机 -> 完整保留原 E2EE 密钥、Token 和局域网地址
            String frpUrlToSave = "http://" + fixtureHost + ":" + port;
            ExoHostProfileStore.HostProfile updated = ExoHostProfileStore.updateHostCustomFrpUrl(
                    ctx, "host-study", frpUrlToSave);
            assertNotNull(updated);
            assertEquals(FIXED_KEY_B64, updated.e2eeKey);
            assertEquals(FIXED_KEY_ID, updated.keyId);
            assertEquals("tok_study_1", updated.token);
            assertEquals(Collections.singletonList("http://192.168.253.253:18955"), updated.lanUrls);
            assertEquals(frpUrlToSave, updated.customFrpUrl);
            assertTrue(updated.remoteUrls.contains(frpUrlToSave));
            assertTrue(updated.hasFrpRemote());

            // 模拟出门切纯 4G/5G：跳过不可达私网 LAN，自动切公网 frp E2EE 加密通道
            ExoRemoteClient.testCellularOnlyOverride = true;
            {
                ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(ctx, updated);
                assertTrue("4G failover over frp E2EE must succeed: " + st.error, st.ok);
                assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, st.channelUsed);
                assertTrue("Remote request MUST be E2EE encrypted", st.encrypted);
                assertEquals("书房主力机", st.hostName);
                assertEquals(1, e2eeGatewayHits.get());
                assertEquals("Must NEVER send plaintext request to remote gateway", 0, plaintextHits.get());
                assertEquals("/api/exoskeleton/mobile/status", lastInnerPath.get());
                assertEquals(ExoE2eeCrypto.ENC_SCHEME_VALUE, lastEncHeader.get());
                assertEquals(FIXED_KEY_ID, lastKeyIdHeader.get());

                // 连通性实测按钮底层 testFrpRemoteEndpoint 同样走 E2EE 网关并回报真实延迟
                ExoRemoteClient.FrpProbeResult pr = ExoRemoteClient.testFrpRemoteEndpoint(
                        ctx, updated, frpUrlToSave);
                assertTrue("testFrpRemoteEndpoint must succeed: " + pr.error, pr.ok);
                assertTrue(pr.encrypted);
                assertTrue(pr.latencyMs >= 1L);
                assertEquals(2, e2eeGatewayHits.get());
                assertEquals(0, plaintextHits.get());
            }

            // 硬安全门禁：无 E2EE 密钥时向公网 http://<ip>:<port> 发请求必须被直接拒绝，绝不发明文！
            ExoHostProfileStore.HostProfile noE2eeHost = new ExoHostProfileStore.HostProfile(
                    "host-no-e2ee", "无密钥主机", "",
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok_plain", "", "", ExoHostProfileStore.DEFAULT_AGENT_HOST_ID);
            ExoRemoteClient.FrpProbeResult blockedProbe = ExoRemoteClient.testFrpRemoteEndpoint(
                    ctx, noE2eeHost, "http://47.100.12.34:18955");
            assertFalse("Public frp without E2EE key must be rejected", blockedProbe.ok);
            assertTrue(blockedProbe.error.contains("加密密钥"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 3. ConnectionStateEngine 诚实链路标签：Wi-Fi 局域网直连 -> 阿里云/公网 frp 加密直连 -> 离线（零假绿灯）
    @Test
    public void connectionStateEngineShowsHonestLinkLabelsForLanFrpAndOffline() {
        // 3a. Wi-Fi 局域网直连
        ConnectionStateEngine.Snapshot lanSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopOnline(true)
                        .desktopName("书房主机")
                        .remoteEngineConfigured(true)
                        .remoteEndpointUrl("http://47.100.12.34:18955")
                        .build());
        assertEquals(ConnectionStateEngine.RouteTier.LAN_WIFI, lanSnap.activeRouteTier);
        assertEquals("Wi-Fi 局域网直连", lanSnap.activeLinkDisplayLabel);
        assertEquals(ThemeManager.SEMANTIC_GREEN, lanSnap.topPillDotColorHex);

        // 3b. 出门切 4G/5G 命中公网 frp 加密直连
        ConnectionStateEngine.Snapshot frpSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .desktopOnline(false)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .remoteEndpointUrl("http://47.100.12.34:18955")
                        .remoteTransportLabel("aliyun_frp")
                        .activeHostName("书房主机")
                        .build());
        assertEquals(ConnectionStateEngine.RouteTier.REMOTE_TUNNEL, frpSnap.activeRouteTier);
        assertEquals("阿里云 frp 加密直连", frpSnap.engineChannelLabel);
        assertEquals("阿里云 frp 加密直连", frpSnap.activeLinkDisplayLabel);
        assertEquals("阿里云 frp 加密直连", frpSnap.topPillText);
        assertEquals(ThemeManager.SEMANTIC_GREEN, frpSnap.topPillDotColorHex);

        // 3c. 自动识别裸公网 IP:端口为公网 frp 加密直连
        ConnectionStateEngine.Snapshot genericFrpSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .desktopOnline(false)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .remoteEndpointUrl("http://47.100.12.34:18955")
                        .build());
        assertEquals("公网 frp 加密直连", genericFrpSnap.engineChannelLabel);
        assertEquals("公网 frp 加密直连", genericFrpSnap.topPillText);

        // 3d. 断网离线后严禁假绿灯（topPillDotColorHex 绝不能为绿，activeLinkDisplayLabel 必须为「离线」）
        ConnectionStateEngine.Snapshot offlineFrpSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .desktopOnline(false)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(false)
                        .remoteEndpointUrl("http://47.100.12.34:18955")
                        .activeHostName("书房主机")
                        .build());
        assertFalse("Offline state must NOT claim connected", offlineFrpSnap.isEngineConnected());
        assertEquals("离线", offlineFrpSnap.activeLinkDisplayLabel);
        assertNotEquals("Offline state must NEVER show green dot",
                ThemeManager.SEMANTIC_GREEN, offlineFrpSnap.topPillDotColorHex);
    }

    // 4. RemoteRelayCommandPoller 端到端真实 E2EE 网关：拉取 relay/pull -> 分发 ping / decision_push / ocr / mobile_action -> 回传 relay/result
    @Test
    public void remoteRelayPollerEndToEndE2eePullDispatchAndReportResult() throws Exception {
        final List<String> observedPullPaths = new CopyOnWriteArrayList<>();
        final List<JSONObject> observedAcks = new CopyOnWriteArrayList<>();
        final List<JSONObject> observedResults = new CopyOnWriteArrayList<>();
        final AtomicInteger pullSeq = new AtomicInteger(0);
        final List<ExoRemoteClient.EngineQuestion> receivedDecisions = new CopyOnWriteArrayList<>();

        File tmpDir = Files.createTempDirectory("sm_frp_relay_e2e").toFile();
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = ss.getLocalPort();
            final String gatewayOrigin = "http://127.0.0.1:" + port;

            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        ParsedHttpReq req = readHttpRequest(sock.getInputStream());
                        assertTrue("Every relay request MUST hit /api/exoskeleton/v1/e2ee",
                                req.requestLine.contains(ExoE2eeCrypto.E2EE_ENDPOINT_PATH));
                        JSONObject reqEnv = new JSONObject(req.body);
                        JSONObject inner = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                                FIXED_KEY_32, FIXED_KEY_ID, reqEnv, System.currentTimeMillis(), 300_000L);
                        String innerMethod = inner.getString("method");
                        String innerPath = inner.getString("path");

                        JSONObject respData = new JSONObject();
                        if ("GET".equals(innerMethod) && innerPath.startsWith(RemoteRelayCommandPoller.PATH_RELAY_PULL)) {
                            observedPullPaths.add(innerPath);
                            int n = pullSeq.incrementAndGet();
                            JSONArray cmds = new JSONArray();
                            if (n == 1) {
                                cmds.put(new JSONObject()
                                        .put("commandId", "cmd-ping-1")
                                        .put("commandType", "ping")
                                        .put("payload", new JSONObject())
                                        .put("createdAt", "2026-12-23T17:30:00Z"));
                                cmds.put(new JSONObject()
                                        .put("commandId", "cmd-decision-2")
                                        .put("commandType", "decision_push")
                                        .put("payload", new JSONObject()
                                                .put("questionId", "q-remote-99")
                                                .put("title", "允许向生产分支推送修复补丁吗？")
                                                .put("detail", "共改动 2 个文件，单测全部通过")
                                                .put("hostName", "书房主力机")
                                                .put("options", new JSONArray().put("立即放行").put("暂缓")))
                                        .put("createdAt", "2026-12-23T17:30:01Z"));
                                cmds.put(new JSONObject()
                                        .put("commandId", "cmd-ocr-3")
                                        .put("commandType", "ocr")
                                        .put("payload", new JSONObject()
                                                .put("imageBase64", Base64.getEncoder().encodeToString("fake-jpeg".getBytes(StandardCharsets.UTF_8))))
                                        .put("createdAt", "2026-12-23T17:30:02Z"));
                                cmds.put(new JSONObject()
                                        .put("commandId", "cmd-pay-4")
                                        .put("commandType", "mobile_action")
                                        .put("payload", new JSONObject()
                                                .put("op", "bg_act_batch")
                                                .put("click_text", "确认支付 198.00 元"))
                                        .put("createdAt", "2026-12-23T17:30:03Z"));
                            }
                            respData.put("ok", true).put("commands", cmds);
                        } else if ("POST".equals(innerMethod)
                                && RemoteRelayCommandPoller.PATH_RELAY_ACK.equals(innerPath)) {
                            observedAcks.add(inner.getJSONObject("body"));
                            respData.put("ok", true);
                        } else if ("POST".equals(innerMethod)
                                && RemoteRelayCommandPoller.PATH_RELAY_RESULT.equals(innerPath)) {
                            observedResults.add(inner.getJSONObject("body"));
                            respData.put("ok", true);
                        }
                        JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                FIXED_KEY_32, FIXED_KEY_ID, 200, respData,
                                ExoE2eeCrypto.generateRandomIv12(),
                                System.currentTimeMillis(),
                                reqEnv.getString("nonce"));
                        writeHttpJson(sock.getOutputStream(), 200, respEnv.toString());
                    } catch (Throwable ignored) {}
                }
            }, "sm-test-relay-e2ee-srv");
            srv.setDaemon(true);
            srv.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            CommandCoordinator.attachSink(new CommandCoordinator.UiSink() {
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
                public void onEngineQuestionsReceived(List<ExoRemoteClient.EngineQuestion> questions) {
                    if (questions != null) receivedDecisions.addAll(questions);
                }
            });

            // 注入纯 JVM 离线 OCR 替身（正常文本）
            LocalOcrEngine.setProvider(new LocalOcrEngine.OcrProvider() {
                @Override public String getEngineName() { return "test-offline-ocr"; }
                @Override public boolean isAvailable(Context c) { return true; }
                @Override
                public LocalOcrEngine.OcrResult recognize(Context c, android.graphics.Bitmap bitmap, long timeoutMs) {
                    return LocalOcrEngine.OcrResult.success("test-offline-ocr", 18L,
                            Collections.singletonList(new LocalOcrEngine.OcrLine("快递取件码 8-2-401", 20, 40, 320, 90)));
                }
            });

            RemoteRelayCommandPoller.RuntimeConditionProvider cond = new RemoteRelayCommandPoller.RuntimeConditionProvider() {
                @Override public boolean isPairedAndEnabled() { return true; }
                @Override public boolean isNetworkAvailable() { return true; }
                @Override public String getDeviceId() { return "shellmind-dev-01"; }
            };
            RemoteRelayCommandPoller.RelayTransport transport = new RemoteRelayCommandPoller.RelayTransport() {
                @Override
                public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                    return ExoRemoteClient.executeE2eeEngineRequest(
                            ctx, gatewayOrigin, FIXED_KEY_B64, FIXED_KEY_ID, "tok_relay_1",
                            "GET", RemoteRelayCommandPoller.buildPullPath(deviceId, waitMs), null, 6_000);
                }

                @Override
                public ExoRemoteClient.EngineJsonResponse ackCommand(JSONObject ackBody) {
                    return ExoRemoteClient.executeE2eeEngineRequest(
                            ctx, gatewayOrigin, FIXED_KEY_B64, FIXED_KEY_ID, "tok_relay_1",
                            "POST", RemoteRelayCommandPoller.PATH_RELAY_ACK, ackBody, 6_000);
                }

                @Override
                public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                    return ExoRemoteClient.executeE2eeEngineRequest(
                            ctx, gatewayOrigin, FIXED_KEY_B64, FIXED_KEY_ID, "tok_relay_1",
                            "POST", RemoteRelayCommandPoller.PATH_RELAY_RESULT, resultBody, 6_000);
                }
            };

            // 包装默认 Android 分发器，但对纯 JVM 下 BitmapFactory.decodeByteArray 返回 null 的 ocr 做直连 provider 验证
            RemoteRelayCommandPoller.CommandExecutor exec = cmd -> {
                if ("ocr".equals(cmd.commandType)) {
                    RemoteRelayCommandPoller.SafetyGuardVerdict v = RemoteRelayCommandPoller.evaluateSafetyGuard(
                            false, false, "", "", Collections.emptySet(), "ocr", cmd.payload);
                    if (v.blocked) return RemoteRelayCommandPoller.ExecutionOutcome.blocked(v.reason);
                    LocalOcrEngine.OcrResult r = LocalOcrEngine.getActiveProvider().recognize(ctx, null, 3000L);
                    if (BgVirtualDisplayManager.isOcrResultSensitive(r)) {
                        return RemoteRelayCommandPoller.ExecutionOutcome.blocked("OCR 敏感画面拦截");
                    }
                    JSONObject o = new JSONObject();
                    try {
                        o.put("engine", r.engineName).put("compactText", r.compactText).put("lineCount", r.lineCount());
                    } catch (Throwable ignored) {}
                    return RemoteRelayCommandPoller.ExecutionOutcome.success(o);
                }
                return RemoteRelayCommandPoller.dispatchAndroidCommand(ctx, cmd);
            };

            RemoteRelayCommandPoller poller = new RemoteRelayCommandPoller(
                    cond, transport, exec, ms -> {}, RemoteRelayCommandPoller.DEFAULT_WAIT_MS);
            assertTrue("Single E2EE pull-and-process cycle must succeed", poller.pollAndProcessOnce());

            // 校验拉取路径与查询参数精确符合契约
            assertEquals(1, observedPullPaths.size());
            assertEquals("/api/exoskeleton/mobile/relay/pull?deviceId=shellmind-dev-01&waitMs=25000",
                    observedPullPaths.get(0));

            // 校验 4 条指令均已通过 E2EE 先回传 relay/ack 再回传 relay/result
            assertEquals(4, observedAcks.size());
            assertEquals(4, observedResults.size());

            // 4a. ping 状态回报
            JSONObject rPing = findResultByCmdId(observedResults, "cmd-ping-1");
            assertNotNull(rPing);
            assertEquals("shellmind-dev-01", rPing.getString("deviceId"));
            assertTrue(rPing.getBoolean("ok"));
            assertTrue(rPing.getJSONObject("result").getBoolean("online"));
            assertTrue(rPing.getJSONObject("result").has("bgDisplayReady"));
            assertTrue(rPing.getJSONObject("result").has("networkRoute"));

            // 4b. decision_push 实时推送到手机待拍板卡片（A5 诚实四字段校验）
            JSONObject rDec = findResultByCmdId(observedResults, "cmd-decision-2");
            assertNotNull(rDec);
            assertTrue(rDec.getBoolean("ok"));
            JSONObject decRes = rDec.getJSONObject("result");
            assertTrue(decRes.getBoolean("persistedInInbox"));
            assertFalse(decRes.getBoolean("openedByUser"));
            assertFalse(decRes.getBoolean("resolved"));
            assertEquals(1, receivedDecisions.size());
            assertEquals("q-remote-99", receivedDecisions.get(0).questionId);
            assertEquals("允许向生产分支推送修复补丁吗？", receivedDecisions.get(0).title);
            assertEquals(Arrays.asList("立即放行", "暂缓"), receivedDecisions.get(0).options);

            // 4c. ocr 正常离线识别回传
            JSONObject rOcr = findResultByCmdId(observedResults, "cmd-ocr-3");
            assertNotNull(rOcr);
            assertTrue(rOcr.getBoolean("ok"));
            assertTrue(rOcr.getJSONObject("result").getString("compactText").contains("8-2-401"));

            // 4d. 触发支付确认红线的 mobile_action 必须拦截并回传 blockedBySafetyGuard: true
            JSONObject rPay = findResultByCmdId(observedResults, "cmd-pay-4");
            assertNotNull(rPay);
            assertFalse("Payment confirm remote command MUST fail", rPay.getBoolean("ok"));
            assertTrue("Payment confirm MUST report blockedBySafetyGuard=true",
                    rPay.optBoolean("blockedBySafetyGuard", false));
            assertFalse("Blocked command must not return result payload", rPay.has("result"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 5. 全方位支付/密码/银行/隐身/OCR 二次敏感红线拦截守卫验证
    @Test
    public void safetyGuardBlocksPaymentPasswordBankStealthAndSensitiveOcrWithFlag() throws Exception {
        Set<String> blacklist = new HashSet<>(Arrays.asList("com.icbc", "com.unionpay"));

        // 5a. 隐身保护态 -> 拦截
        RemoteRelayCommandPoller.SafetyGuardVerdict stealthV = RemoteRelayCommandPoller.evaluateSafetyGuard(
                true, false, "", "", blacklist, "background_task", new JSONObject());
        assertTrue(stealthV.blocked);

        // 5b. 当前屏幕敏感密码/支付页标志 -> 拦截
        RemoteRelayCommandPoller.SafetyGuardVerdict sensScreenV = RemoteRelayCommandPoller.evaluateSafetyGuard(
                false, true, "", "", blacklist, "ocr", new JSONObject());
        assertTrue(sensScreenV.blocked);

        // 5c. 命中隐私银行黑名单包名 -> 拦截
        RemoteRelayCommandPoller.SafetyGuardVerdict bankV = RemoteRelayCommandPoller.evaluateSafetyGuard(
                false, false, "", "com.icbc", blacklist, "background_task", new JSONObject());
        assertTrue(bankV.blocked);

        // 5d. 步骤中藏有支付确认点击或高危 Shell -> 拦截
        JSONObject sneakySteps = new JSONObject()
                .put("steps", new JSONArray().put(new JSONObject().put("op", "click_text").put("target", "立即付款")));
        assertTrue(RemoteRelayCommandPoller.evaluateSafetyGuard(
                false, false, "", "", blacklist, "mobile_action", sneakySteps).blocked);

        JSONObject riskyShell = new JSONObject().put("cmd", "rm -rf /sdcard/Download");
        assertTrue(RemoteRelayCommandPoller.evaluateSafetyGuard(
                false, false, "", "", blacklist, "mobile_action", riskyShell).blocked);

        // 5d-2. 非毁机日常运维命令（am force-stop / settings put）不再被电脑反控静默硬杀
        JSONObject forceStopShell = new JSONObject().put("cmd", "am force-stop com.example.demo");
        assertFalse("am force-stop must NOT be silently blocked as destructive",
                RemoteRelayCommandPoller.evaluateSafetyGuard(
                        false, false, "", "", blacklist, "mobile_action", forceStopShell).blocked);
        JSONObject settingsPutShell = new JSONObject().put("cmd", "settings put system screen_off_timeout 60000");
        assertFalse("settings put must NOT be silently blocked as destructive",
                RemoteRelayCommandPoller.evaluateSafetyGuard(
                        false, false, "", "", blacklist, "mobile_action", settingsPutShell).blocked);

        // 5e. 副屏后置返回 payment_blocked -> normalizeMobileOpOutcome 强制转为 blockedBySafetyGuard=true 且不透传截图
        JSONObject bgBlockedRaw = new JSONObject()
                .put("ok", true)
                .put("guardState", "payment_blocked")
                .put("screenshotBase64", "SENSITIVE_PIXELS_MUST_BE_DROPPED")
                .put("message", "已冻结支付确认页");
        RemoteRelayCommandPoller.ExecutionOutcome normBlocked =
                RemoteRelayCommandPoller.normalizeMobileOpOutcome(bgBlockedRaw);
        assertFalse(normBlocked.ok);
        assertTrue(normBlocked.blockedBySafetyGuard);
        JSONObject reportBody = RemoteRelayCommandPoller.buildResultRequestBody("dev-1", "cmd-pay-post", normBlocked);
        assertFalse(reportBody.getBoolean("ok"));
        assertTrue(reportBody.getBoolean("blockedBySafetyGuard"));
        assertFalse("Must NEVER leak screenshot on payment_blocked",
                reportBody.toString().contains("SENSITIVE_PIXELS"));

        // 5e-2. 普通结果文案或普通报错中包含“支付/付款/密码”子串（无结构化安全拦截状态）绝不被抹零或误标 blockedBySafetyGuard
        JSONObject benignPayTextOk = new JSONObject()
                .put("ok", true)
                .put("guardState", "normal")
                .put("message", "已打开账单页，页面展示历史支付与付款记录说明");
        RemoteRelayCommandPoller.ExecutionOutcome normBenignOk =
                RemoteRelayCommandPoller.normalizeMobileOpOutcome(benignPayTextOk);
        assertTrue("Benign success mentioning 支付/付款 must NOT be wiped", normBenignOk.ok);
        assertFalse(normBenignOk.blockedBySafetyGuard);
        assertNotNull(normBenignOk.result);

        JSONObject benignPwdErr = new JSONObject()
                .put("ok", false)
                .put("guardState", "normal")
                .put("error", "未找到修改密码帮助文档条目");
        RemoteRelayCommandPoller.ExecutionOutcome normBenignErr =
                RemoteRelayCommandPoller.normalizeMobileOpOutcome(benignPwdErr);
        assertFalse(normBenignErr.ok);
        assertFalse("Normal failure mentioning 密码 without guardState must NOT set blockedBySafetyGuard",
                normBenignErr.blockedBySafetyGuard);
        assertEquals("未找到修改密码帮助文档条目", normBenignErr.error);

        // 5f. 正常非敏感指令放行
        JSONObject benign = new JSONObject().put("op", "bg_search").put("app", "天气").put("query", "北京明天天气");
        assertFalse(RemoteRelayCommandPoller.evaluateSafetyGuard(
                false, false, "io.github.shellmind", "", blacklist, "background_task", benign).blocked);
    }

    // 6. 省电与断网容错纪律：指数退避 2s -> 5s -> 15s -> 30s、无网络挂起不刷电、网络恢复唤醒、取消配对立刻停机
    @Test
    public void pollerEnforcesExponentialBackoffSuspendsOfflineAndStopsOnUnpair() throws Exception {
        // 6a. 精确验证退避阶梯函数
        assertEquals(2_000L, RemoteRelayCommandPoller.computeBackoffMs(1));
        assertEquals(5_000L, RemoteRelayCommandPoller.computeBackoffMs(2));
        assertEquals(15_000L, RemoteRelayCommandPoller.computeBackoffMs(3));
        assertEquals(30_000L, RemoteRelayCommandPoller.computeBackoffMs(4));
        assertEquals(30_000L, RemoteRelayCommandPoller.computeBackoffMs(9));

        // 6b. 连续失败 5 次记录实际休眠序列，第 6 次成功归零，随后断网挂起（0 请求刷电），网络恢复唤醒后取消配对立即退出
        final AtomicBoolean paired = new AtomicBoolean(true);
        final AtomicBoolean netOnline = new AtomicBoolean(true);
        final AtomicInteger pullAttempts = new AtomicInteger(0);
        final List<Long> recordedSleeps = new CopyOnWriteArrayList<>();
        final CountDownLatch reachedFiveFailures = new CountDownLatch(1);
        final CountDownLatch recoveredThenOffline = new CountDownLatch(1);
        final CountDownLatch resumedAfterNetworkBack = new CountDownLatch(1);

        RemoteRelayCommandPoller.RuntimeConditionProvider cond = new RemoteRelayCommandPoller.RuntimeConditionProvider() {
            @Override public boolean isPairedAndEnabled() { return paired.get(); }
            @Override public boolean isNetworkAvailable() { return netOnline.get(); }
            @Override public String getDeviceId() { return "dev-power-test"; }
        };
        RemoteRelayCommandPoller.RelayTransport transport = new RemoteRelayCommandPoller.RelayTransport() {
            @Override
            public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                int idx = pullAttempts.incrementAndGet();
                if (idx <= 5) {
                    return new ExoRemoteClient.EngineJsonResponse(
                            false, 0, new JSONObject(), "NONE", "", true, "timeout");
                }
                if (idx == 6) {
                    // 第 6 次成功，随后切为断网状态
                    netOnline.set(false);
                    recoveredThenOffline.countDown();
                    return new ExoRemoteClient.EngineJsonResponse(
                            true, 200, new JSONObject(), ExoHostProfileStore.CHANNEL_REMOTE, "frp", true, "");
                }
                // 网络恢复后的第 7 次拉取：模拟取消配对，让线程干净退出
                resumedAfterNetworkBack.countDown();
                paired.set(false);
                return new ExoRemoteClient.EngineJsonResponse(
                        true, 200, new JSONObject(), ExoHostProfileStore.CHANNEL_REMOTE, "frp", true, "");
            }

            @Override
            public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
            }
        };

        RemoteRelayCommandPoller.Sleeper recordingSleeper = ms -> {
            recordedSleeps.add(ms);
            if (recordedSleeps.size() == 5) {
                reachedFiveFailures.countDown();
            }
        };

        RemoteRelayCommandPoller poller = new RemoteRelayCommandPoller(
                cond, transport, cmd -> RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject()),
                recordingSleeper, 25_000);
        poller.start();

        assertTrue("Poller must complete 5 backoff failures quickly with virtual sleeper",
                reachedFiveFailures.await(3, TimeUnit.SECONDS));
        assertTrue("Poller must recover on 6th attempt and enter offline suspension",
                recoveredThenOffline.await(3, TimeUnit.SECONDS));

        // 校验前 5 次失败的精确指数退避序列：2s -> 5s -> 15s -> 30s -> 30s（先拷贝快照避免 COWSubList 并发校验异常）
        List<Long> sleepSnapshot = new ArrayList<>(recordedSleeps);
        assertEquals(Arrays.asList(2_000L, 5_000L, 15_000L, 30_000L, 30_000L),
                sleepSnapshot.subList(0, 5));

        // 等待进入无网络挂起态，并验证挂起期间绝不空转刷电（pullAttempts 保持 6 不增长）
        long deadline = System.currentTimeMillis() + 2000L;
        while (!poller.isWaitingForNetwork() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L);
        }
        assertTrue("Poller MUST suspend when network is unavailable", poller.isWaitingForNetwork());
        int countWhileOffline = pullAttempts.get();
        Thread.sleep(120L);
        assertEquals("Poller MUST NOT busy-loop while offline", countWhileOffline, pullAttempts.get());

        // 恢复网络并唤醒 -> 瞬间继续拉取，然后取消配对立即停止并释放线程
        netOnline.set(true);
        poller.notifyNetworkAvailable();
        assertTrue("Poller must wake up immediately when network returns",
                resumedAfterNetworkBack.await(3, TimeUnit.SECONDS));

        long stopDeadline = System.currentTimeMillis() + 2000L;
        while (poller.isRunning() && System.currentTimeMillis() < stopDeadline) {
            Thread.sleep(15L);
        }
        assertFalse("Poller MUST stop cleanly after unpairing", poller.isRunning());
    }

    // 7. 电脑端 mobile-relay 精细协议对齐：SAFE_ID_RE 清洗、deviceName/appVersion 透传与 replaced/closed 柔和退让
    @Test
    public void relayProtocolAlignsWithDesktopSafeIdMetaAndClosedReplacedBackoff() throws Exception {
        assertEquals("shellmind-dev_01:ok",
                RemoteRelayCommandPoller.sanitizeRelayDeviceId(" shellmind-dev_01:ok /?!# "));
        assertEquals("shellmind-mobile", RemoteRelayCommandPoller.sanitizeRelayDeviceId("   !!!   "));

        String metaPath = RemoteRelayCommandPoller.buildPullPath("dev-01", 25_000, "RedMagic 10", "4.2.0");
        assertTrue(metaPath.startsWith("/api/exoskeleton/mobile/relay/pull?deviceId=dev-01&waitMs=25000"));
        assertTrue(metaPath.contains("&deviceName="));
        assertTrue(metaPath.contains("&appVersion=4.2.0"));

        final AtomicBoolean keepRunning = new AtomicBoolean(true);
        final AtomicInteger step = new AtomicInteger(0);
        final List<Long> sleeps = new CopyOnWriteArrayList<>();
        final CountDownLatch doneTwo = new CountDownLatch(1);

        RemoteRelayCommandPoller poller = new RemoteRelayCommandPoller(
                new RemoteRelayCommandPoller.RuntimeConditionProvider() {
                    @Override public boolean isPairedAndEnabled() { return keepRunning.get(); }
                    @Override public boolean isNetworkAvailable() { return true; }
                    @Override public String getDeviceId() { return "dev-align-1"; }
                },
                new RemoteRelayCommandPoller.RelayTransport() {
                    @Override
                    public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                        int n = step.incrementAndGet();
                        JSONObject d = new JSONObject();
                        try {
                            d.put("ok", true).put("commands", new JSONArray());
                            if (n == 1) d.put("replaced", true);
                            else if (n == 2) d.put("closed", true);
                            else keepRunning.set(false);
                        } catch (Throwable ignored) {}
                        return new ExoRemoteClient.EngineJsonResponse(true, 200, d, "REMOTE", "frp", true, "");
                    }
                    @Override
                    public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                        return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                    }
                },
                cmd -> RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject()),
                ms -> {
                    sleeps.add(ms);
                    if (sleeps.size() >= 2) doneTwo.countDown();
                },
                25_000
        );
        poller.start();
        assertTrue(doneTwo.await(3, TimeUnit.SECONDS));
        poller.stop();
        assertEquals("replaced=true must yield 1000ms", Long.valueOf(1_000L), sleeps.get(0));
        assertEquals("closed=true must yield 5000ms", Long.valueOf(5_000L), sleeps.get(1));
    }

    // 8. A1 阻断回归：未匹配(404/matched=false)、冲突(409)、服务端异常(500)坚决不删待办卡；仅 applied / already_resolved 才允许消卡
    @Test
    public void a1ApprovalUnmatchedConflictOrErrorNeverDismissesPendingCard() throws Exception {
        // 8a. HTTP 404 not_found -> matched=false, resolved=false, 不得删卡
        ExoRemoteClient.EngineApprovalResult notFound404 = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(false, 404,
                        new JSONObject().put("ok", false).put("status", "not_found").put("matched", false).put("resolved", false),
                        "REMOTE", "frp", true, "http_404"));
        assertFalse(notFound404.ok);
        assertFalse(notFound404.matched);
        assertFalse(notFound404.resolved);
        assertEquals("not_found", notFound404.resolutionStatus);
        assertFalse("404 not_found MUST keep pending card",
                MainActivity.shouldDismissEngineQuestionAfterApproval(notFound404));

        // 8b. 即使旧/异常代理返回 HTTP 200 但 matched=false / resolved=false -> 坚决拦截不删卡！
        ExoRemoteClient.EngineApprovalResult fake200Unmatched = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(true, 200,
                        new JSONObject().put("ok", true).put("matched", false).put("resolved", false),
                        "REMOTE", "frp", true, ""));
        assertFalse(fake200Unmatched.ok);
        assertFalse(fake200Unmatched.matched);
        assertFalse(fake200Unmatched.resolved);
        assertFalse("HTTP 200 with matched=false MUST NEVER dismiss card",
                MainActivity.shouldDismissEngineQuestionAfterApproval(fake200Unmatched));

        // 8c. HTTP 409 conflict -> 保留卡片并给出冲突提示
        ExoRemoteClient.EngineApprovalResult conflict409 = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(false, 409,
                        new JSONObject().put("ok", false).put("status", "conflict").put("resolved", false),
                        "REMOTE", "frp", true, "conflict"));
        assertFalse(conflict409.ok);
        assertEquals("conflict", conflict409.resolutionStatus);
        assertFalse("409 conflict MUST keep pending card",
                MainActivity.shouldDismissEngineQuestionAfterApproval(conflict409));
        assertTrue(MainActivity.formatApprovalRejectionMessage(conflict409).contains("冲突"));

        // 8d. HTTP 500 error -> 保留卡片
        ExoRemoteClient.EngineApprovalResult error500 = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(false, 500,
                        new JSONObject().put("ok", false).put("status", "error"),
                        "REMOTE", "frp", true, "internal_error"));
        assertFalse(MainActivity.shouldDismissEngineQuestionAfterApproval(error500));

        // 8e. 权威 applied 与 already_resolved -> 放行消卡
        ExoRemoteClient.EngineApprovalResult applied = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(true, 200,
                        new JSONObject().put("ok", true).put("status", "applied").put("matched", true).put("resolved", true),
                        "REMOTE", "frp", true, ""));
        assertTrue(applied.ok);
        assertTrue(applied.matched);
        assertTrue(applied.resolved);
        assertEquals("applied", applied.resolutionStatus);
        assertTrue(MainActivity.shouldDismissEngineQuestionAfterApproval(applied));

        ExoRemoteClient.EngineApprovalResult alreadyResolved = ExoRemoteClient.parseEngineApprovalResponse(
                new ExoRemoteClient.EngineJsonResponse(true, 200,
                        new JSONObject().put("ok", true).put("status", "already_resolved").put("matched", true).put("resolved", true),
                        "REMOTE", "frp", true, ""));
        assertTrue(MainActivity.shouldDismissEngineQuestionAfterApproval(alreadyResolved));
    }

    // 9. A4 高可靠持久化账本回归：relay/ack 确认、断网回执持久化重试、重复 ID 零副作用重发旧结果、进程被杀重开回报 unknown_interrupted
    @Test
    public void a4PersistentJournalRetriesReportsBlocksDuplicateSideEffectsAndReportsUnknownInterrupted() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_a4_journal").toFile();
        try {
            File journalFile = new File(tmpDir, "relay_journal.json");
            RemoteRelayCommandPoller.FileCommandJournalStore journal1 =
                    new RemoteRelayCommandPoller.FileCommandJournalStore(journalFile);

            final List<JSONObject> ackedBodies = new CopyOnWriteArrayList<>();
            final List<JSONObject> reportedBodies = new CopyOnWriteArrayList<>();
            final AtomicInteger sideEffectExecCount = new AtomicInteger(0);
            final AtomicInteger reportCallCount = new AtomicInteger(0);
            final AtomicInteger pullPhase = new AtomicInteger(0);

            RemoteRelayCommandPoller.RuntimeConditionProvider cond = new RemoteRelayCommandPoller.RuntimeConditionProvider() {
                @Override public boolean isPairedAndEnabled() { return true; }
                @Override public boolean isNetworkAvailable() { return true; }
                @Override public String getDeviceId() { return "dev-a4-01"; }
            };

            RemoteRelayCommandPoller.RelayTransport transport = new RemoteRelayCommandPoller.RelayTransport() {
                @Override
                public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                    int phase = pullPhase.incrementAndGet();
                    JSONArray cmds = new JSONArray();
                    try {
                        if (phase == 1) {
                            // 第 1 次拉取收到全新副作用指令 cmd-side-1
                            cmds.put(new JSONObject()
                                    .put("commandId", "cmd-side-1")
                                    .put("commandType", "mobile_action")
                                    .put("payload", new JSONObject().put("op", "bg_open")));
                        } else if (phase == 3) {
                            // 第 3 次拉取：模拟电脑端重发同一 commandId（网络重传/重复下发）
                            cmds.put(new JSONObject()
                                    .put("commandId", "cmd-side-1")
                                    .put("commandType", "mobile_action")
                                    .put("payload", new JSONObject().put("op", "bg_open")));
                        }
                    } catch (Throwable ignored) {}
                    JSONObject d = new JSONObject();
                    try { d.put("ok", true).put("commands", cmds); } catch (Throwable ignored) {}
                    return new ExoRemoteClient.EngineJsonResponse(true, 200, d, "REMOTE", "frp", true, "");
                }

                @Override
                public ExoRemoteClient.EngineJsonResponse ackCommand(JSONObject ackBody) {
                    ackedBodies.add(ackBody);
                    return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                }

                @Override
                public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                    int n = reportCallCount.incrementAndGet();
                    reportedBodies.add(resultBody);
                    if (n == 1) {
                        // 第 1 次回传模拟切网失败 -> 必须保留在持久化待回传队列中！
                        return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", true, "network_lost");
                    }
                    return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                }
            };

            RemoteRelayCommandPoller.CommandExecutor exec = cmd -> {
                int c = sideEffectExecCount.incrementAndGet();
                JSONObject res = new JSONObject();
                try { res.put("execRun", c); } catch (Throwable ignored) {}
                return RemoteRelayCommandPoller.ExecutionOutcome.success(res);
            };

            RemoteRelayCommandPoller poller1 = new RemoteRelayCommandPoller(
                    cond, transport, exec, ms -> {}, 25_000, journal1);

            // 9a. 第 1 轮：先发 ack -> 落盘 in_progress -> 执行 1 次 -> 落盘 terminal_pending_report -> 回传失败返回 false
            assertFalse("Failed reportResult MUST return false so loop backs off & retries",
                    poller1.pollAndProcessOnce());
            assertEquals("Must call relay/ack before executing", 1, ackedBodies.size());
            assertEquals("cmd-side-1", ackedBodies.get(0).getString("commandId"));
            assertEquals(1, sideEffectExecCount.get());
            assertEquals(1, journal1.listPendingReports().size());

            // 9b. 模拟 App 进程重启后从同一持久化文件恢复：第 2 轮自动补发待回传队列直至电脑确认，0 重复执行！
            RemoteRelayCommandPoller.FileCommandJournalStore journal2 =
                    new RemoteRelayCommandPoller.FileCommandJournalStore(journalFile);
            assertEquals("Pending report must survive process restart", 1, journal2.listPendingReports().size());
            RemoteRelayCommandPoller poller2 = new RemoteRelayCommandPoller(
                    cond, transport, exec, ms -> {}, 25_000, journal2);
            assertTrue("Retry flush should confirm reportResult", poller2.pollAndProcessOnce());
            assertEquals("Side effect MUST NOT re-execute on report retry", 1, sideEffectExecCount.get());
            assertEquals("Pending report queue must clear only after server confirmation",
                    0, journal2.listPendingReports().size());
            assertEquals(RemoteRelayCommandPoller.JOURNAL_STATE_REPORTED, journal2.get("cmd-side-1").state);

            // 9c. 第 3 轮：再次收到重复 cmd-side-1 -> 绝不重复执行副作用，直接重发原已存终态结果！
            assertTrue(poller2.pollAndProcessOnce());
            assertEquals("Duplicate commandId MUST execute 0 extra times", 1, sideEffectExecCount.get());
            assertEquals(3, reportedBodies.size());
            assertEquals(1, reportedBodies.get(2).getJSONObject("result").getInt("execRun"));

            // 9d. 模拟某指令在执行中途进程被杀（磁盘停留在 in_progress）-> 重启再次收到同 ID 绝不盲目重跑，回传 unknown_interrupted！
            journal2.put(new RemoteRelayCommandPoller.CommandJournalEntry(
                    "cmd-killed-midway", "mobile_action", RemoteRelayCommandPoller.JOURNAL_STATE_IN_PROGRESS,
                    false, null, "", false, "", System.currentTimeMillis(), 0L));

            RemoteRelayCommandPoller.FileCommandJournalStore journalAfterCrash =
                    new RemoteRelayCommandPoller.FileCommandJournalStore(journalFile);
            final List<JSONObject> crashReports = new CopyOnWriteArrayList<>();
            final AtomicInteger crashExecCount = new AtomicInteger(0);
            RemoteRelayCommandPoller pollerAfterCrash = new RemoteRelayCommandPoller(
                    cond,
                    new RemoteRelayCommandPoller.RelayTransport() {
                        @Override
                        public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                            JSONObject d = new JSONObject();
                            try {
                                d.put("ok", true).put("commands", new JSONArray().put(new JSONObject()
                                        .put("commandId", "cmd-killed-midway")
                                        .put("commandType", "mobile_action")
                                        .put("payload", new JSONObject().put("op", "bg_act_batch"))));
                            } catch (Throwable ignored) {}
                            return new ExoRemoteClient.EngineJsonResponse(true, 200, d, "REMOTE", "frp", true, "");
                        }
                        @Override
                        public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                            crashReports.add(resultBody);
                            return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                        }
                    },
                    cmd -> {
                        crashExecCount.incrementAndGet();
                        return RemoteRelayCommandPoller.ExecutionOutcome.success(new JSONObject());
                    },
                    ms -> {},
                    25_000,
                    journalAfterCrash);

            assertTrue(pollerAfterCrash.pollAndProcessOnce());
            assertEquals("Interrupted in_progress command MUST NOT blindly re-run side effects",
                    0, crashExecCount.get());
            assertEquals(1, crashReports.size());
            assertFalse(crashReports.get(0).getBoolean("ok"));
            assertEquals(RemoteRelayCommandPoller.STATUS_UNKNOWN_INTERRUPTED,
                    crashReports.get(0).getString("status"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 10. A5 decision_push 诚实回执：严格区分 persistedInInbox / notificationPosted / notificationReason / openedByUser / resolved
    @Test
    public void a5DecisionPushReportsHonestInboxNotificationAndUserState() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_a5_decision").toFile();
        try {
            Context ctxNoNotif = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            CommandCoordinator.clearPendingRemoteQuestionsForTest(ctxNoNotif);

            // 10a. 有真实待办，但无 NotificationManager（或通知权限关闭）-> persistedInInbox=true, notificationPosted=false, openedByUser=false, resolved=false
            RemoteRelayCommandPoller.RelayCommand realPush = new RemoteRelayCommandPoller.RelayCommand(
                    "cmd-dec-real", "decision_push",
                    new JSONObject()
                            .put("questionId", "q-a5-1")
                            .put("title", "确认发布新版本吗？")
                            .put("hostName", "书房主机"),
                    "2026-12-23T18:10:00Z");
            RemoteRelayCommandPoller.ExecutionOutcome realOut =
                    RemoteRelayCommandPoller.dispatchAndroidCommand(ctxNoNotif, realPush);
            assertTrue(realOut.ok);
            assertTrue("Must persist real question into inbox", realOut.result.getBoolean("persistedInInbox"));
            assertFalse("Without notification permission/service MUST report notificationPosted=false",
                    realOut.result.getBoolean("notificationPosted"));
            assertFalse("notificationReason must explain why notification was not posted",
                    realOut.result.optString("notificationReason", "").isEmpty());
            assertFalse("openedByUser must honestly be false on push", realOut.result.getBoolean("openedByUser"));
            assertFalse("resolved must honestly be false on push", realOut.result.getBoolean("resolved"));
            assertEquals(1, realOut.result.getInt("questionCount"));

            // 10b. 空载荷 decision_push -> 绝不凭空造假待办，persistedInInbox=false, notificationPosted=false, notificationReason=empty_questions
            RemoteRelayCommandPoller.RelayCommand emptyPush = new RemoteRelayCommandPoller.RelayCommand(
                    "cmd-dec-empty", "decision_push", new JSONObject(), "2026-12-23T18:10:01Z");
            RemoteRelayCommandPoller.ExecutionOutcome emptyOut =
                    RemoteRelayCommandPoller.dispatchAndroidCommand(ctxNoNotif, emptyPush);
            assertTrue(emptyOut.ok);
            assertFalse(emptyOut.result.getBoolean("persistedInInbox"));
            assertFalse(emptyOut.result.getBoolean("notificationPosted"));
            assertEquals("empty_questions", emptyOut.result.getString("notificationReason"));
            assertFalse(emptyOut.result.getBoolean("openedByUser"));
            assertFalse(emptyOut.result.getBoolean("resolved"));
            assertEquals(0, emptyOut.result.getInt("questionCount"));

            // 10c. 仅包含撤销 resolvedIds 的 decision_push -> 撤销原待办，persistedInInbox=false, notificationPosted=false, notificationReason=resolve_only
            RemoteRelayCommandPoller.RelayCommand revokeOnlyPush = new RemoteRelayCommandPoller.RelayCommand(
                    "cmd-dec-revoke", "decision_push",
                    new JSONObject().put("resolvedIds", new JSONArray().put("q-a5-1")),
                    "2026-12-23T18:10:02Z");
            RemoteRelayCommandPoller.ExecutionOutcome revokeOut =
                    RemoteRelayCommandPoller.dispatchAndroidCommand(ctxNoNotif, revokeOnlyPush);
            assertTrue(revokeOut.ok);
            assertFalse(revokeOut.result.getBoolean("persistedInInbox"));
            assertFalse(revokeOut.result.getBoolean("notificationPosted"));
            assertEquals("resolve_only", revokeOut.result.getString("notificationReason"));
            assertEquals(1, revokeOut.result.getInt("resolvedRevokedCount"));
            assertTrue("Revoked question must be removed from inbox",
                    CommandCoordinator.getPendingRemoteQuestions(ctxNoNotif).isEmpty());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 11. 合规守卫：新增模块零彩色 emoji、零商业包名/域名硬编码
    @Test
    public void frpBidirectionalModuleHasZeroColorEmojiAndZeroCommercialHardcoding() throws Exception {
        for (String rel : Arrays.asList(
                "java/io/github/shellmind/RemoteRelayCommandPoller.java",
                "java/io/github/shellmind/ExoE2eeCrypto.java",
                "java/io/github/shellmind/ExoHostProfileStore.java",
                "java/io/github/shellmind/ConnectionStateEngine.java")) {
            String src = readMainFile(rel);
            assertFalse(rel + " must contain zero color emoji", MonoIcons.containsColorEmoji(src));
            for (String banned : Arrays.asList("com.android.chrome", "com.microsoft.emmx", "tailscale.com", "cloudflare.com")) {
                assertFalse(rel + " must not hardcode commercial domain/pkg: " + banned, src.contains(banned));
            }
        }
    }

    // ==================== 纯 JVM 测试工具方法 ====================

    private static JSONObject findResultByCmdId(List<JSONObject> list, String cmdId) {
        for (JSONObject o : list) {
            if (cmdId.equals(o.optString("commandId", ""))) return o;
        }
        return null;
    }

    private static final class ParsedHttpReq {
        final String requestLine;
        final Map<String, String> headers;
        final String body;
        ParsedHttpReq(String requestLine, Map<String, String> headers, String body) {
            this.requestLine = requestLine;
            this.headers = headers;
            this.body = body;
        }
    }

    private static ParsedHttpReq readHttpRequest(InputStream in) throws Exception {
        StringBuilder hdr = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            hdr.append((char) c);
            int len = hdr.length();
            if (len >= 4 && hdr.charAt(len - 4) == '\r' && hdr.charAt(len - 3) == '\n'
                    && hdr.charAt(len - 2) == '\r' && hdr.charAt(len - 1) == '\n') {
                break;
            }
        }
        String[] lines = hdr.toString().split("\r\n");
        String reqLine = lines.length > 0 ? lines[0] : "";
        Map<String, String> headers = new ConcurrentHashMap<>();
        int contentLen = 0;
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx <= 0) continue;
            String k = lines[i].substring(0, idx).trim().toLowerCase(Locale.ROOT);
            String v = lines[i].substring(idx + 1).trim();
            headers.put(k, v);
            if ("content-length".equals(k)) {
                contentLen = Integer.parseInt(v);
            }
        }
        byte[] bodyBytes = new byte[Math.max(0, contentLen)];
        int offset = 0;
        while (offset < bodyBytes.length) {
            int n = in.read(bodyBytes, offset, bodyBytes.length - offset);
            if (n < 0) break;
            offset += n;
        }
        return new ParsedHttpReq(reqLine, headers, new String(bodyBytes, StandardCharsets.UTF_8));
    }

    private static void writeHttpJson(OutputStream os, int status, String json) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String resp = "HTTP/1.1 " + status + " OK\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        os.write(resp.getBytes(StandardCharsets.US_ASCII));
        os.write(body);
        os.flush();
    }


    private static String readMainFile(String relPath) throws Exception {
        File f = new File("src/main/" + relPath);
        if (!f.exists()) {
            f = new File("app/src/main/" + relPath);
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static Context createInMemoryContext(File filesDir, Map<String, Object> spStore) {
        SharedPreferences sp = createInMemoryPrefs(spStore);
        return new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return filesDir; }
            @Override public File getCacheDir() { return filesDir; }
            @Override public Object getSystemService(String name) { return null; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    @SuppressWarnings("unchecked")
    private static SharedPreferences createInMemoryPrefs(Map<String, Object> store) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if (m.startsWith("put") && args != null && args.length == 2) {
                        if (args[1] == null) store.remove(args[0]);
                        else store.put((String) args[0], args[1]);
                        return proxy;
                    }
                    if ("remove".equals(m) && args != null && args.length == 1) {
                        store.remove(args[0]);
                        return proxy;
                    }
                    if ("clear".equals(m)) {
                        store.clear();
                        return proxy;
                    }
                    if ("commit".equals(m)) return true;
                    return null;
                });
        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("edit".equals(m)) return editor;
                    if ("getAll".equals(m)) return new ConcurrentHashMap<>(store);
                    if ("contains".equals(m)) return store.containsKey(args[0]);
                    if ("getString".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getInt".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Number ? ((Number) v).intValue() : args[1];
                    }
                    if ("getLong".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Number ? ((Number) v).longValue() : args[1];
                    }
                    if ("getFloat".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Number ? ((Number) v).floatValue() : args[1];
                    }
                    if ("getStringSet".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Set ? v : args[1];
                    }
                    return null;
                });
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
