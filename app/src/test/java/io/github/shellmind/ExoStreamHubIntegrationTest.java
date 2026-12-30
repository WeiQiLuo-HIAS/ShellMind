package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind 阶段二全双工实时流总装集成回归测试 (ExoStreamHubIntegrationTest)：
 * 1. 真实 RFC 6455 回环服务端端到端：WS 建连暂停 HTTP 长轮询 -> session.attach/mirror ->
 *    session.send(含图片附件/voice)+实时 session.delta+send_ack -> control.action(payload)/ack ->
 *    WS 断链无缝降级恢复 HTTP 长轮询；
 * 2. 服务端不支持 WS 升级（HTTP 426/404）时立刻保持/拉起 HTTP 长轮询托底；
 * 3. decision.resolve_ack 严格守卫 A1 五态防误消卡 + decision.sync 秒级同步与撤销；
 * 4. 全双工 WS 路径接入 A4 持久化账本（与 HTTP 共享）+ 支付红线 blockedBySafetyGuard + unknown_interrupted 防重跑；
 * 5. 状态栏诚实链路文案（阿里云/公网 frp 全双工加密直连 / Wi-Fi 全双工直连 / 加密轮询中 / 离线零假绿灯）；
 * 6. 端点优先级（USB > 局域网 > 公网 frp > 远程）与无 E2EE 密钥拒连硬门禁 + 零彩色 emoji/商业硬编码守卫。
 */
public class ExoStreamHubIntegrationTest {

    private static final String FIXED_KEY_B64 = Base64.getEncoder().encodeToString(new byte[]{
            11, 22, 33, 44, 55, 66, 77, 88, 99, 100, 101, 102, 103, 104, 105, 106,
            107, 108, 109, 110, 111, 112, 113, 114, 115, 116, 117, 118, 119, 120, 121, 122
    });
    private static final String FIXED_KEY_ID = "a1b2c3d4";

    // 1. 全双工 WS 端到端总装：建连暂停 HTTP 轮询、mirror、流式 delta+图片附件、control.action、断线无缝降级恢复 HTTP 轮询
    @Test
    public void fullDuplexStreamEndToEndMirrorStreamingControlAndSeamlessHttpFallback() throws Exception {
        final byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);
        final List<JSONObject> serverReceivedC2s = new CopyOnWriteArrayList<>();
        final AtomicReference<Socket> activeServerSocketRef = new AtomicReference<>();
        final CountDownLatch mirrorPushedLatch = new CountDownLatch(1);
        final CountDownLatch wsConnectedLatch = new CountDownLatch(1);
        final CountDownLatch wsDisconnectedLatch = new CountDownLatch(1);
        final List<String> streamedDeltas = new CopyOnWriteArrayList<>();
        final List<String> streamedStages = new CopyOnWriteArrayList<>();
        final AtomicReference<ExoStreamHub.MirrorSnapshot> receivedMirror = new AtomicReference<>();
        final List<ExoStreamHub.ControlActionResult> receivedControlAcks = new CopyOnWriteArrayList<>();

        final AtomicBoolean pollerSuppressed = new AtomicBoolean(false);
        final AtomicBoolean pollerRunning = new AtomicBoolean(false);
        final AtomicInteger pollerEnsureCalls = new AtomicInteger(0);
        final AtomicInteger pollerSuppressTrueCount = new AtomicInteger(0);
        final AtomicInteger pollerSuppressFalseCount = new AtomicInteger(0);

        ExoStreamHub.FallbackPollerController pollerSpy = new ExoStreamHub.FallbackPollerController() {
            @Override
            public void setSuppressedByStream(boolean suppressed) {
                pollerSuppressed.set(suppressed);
                if (suppressed) {
                    pollerSuppressTrueCount.incrementAndGet();
                    pollerRunning.set(false);
                } else {
                    pollerSuppressFalseCount.incrementAndGet();
                }
            }

            @Override
            public void ensurePollerSynced() {
                pollerEnsureCalls.incrementAndGet();
                if (!pollerSuppressed.get()) {
                    pollerRunning.set(true);
                }
            }

            @Override
            public boolean isPollerRunning() {
                return pollerRunning.get();
            }
        };

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            final AtomicBoolean acceptOnce = new AtomicBoolean(true);
            Thread srvThread = new Thread(() -> {
                try {
                    Socket sock = server.accept();
                    activeServerSocketRef.set(sock);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    OutputStream out = sock.getOutputStream();

                    String reqHeaders = readHttpHeaderBlock(in);
                    assertTrue(reqHeaders.startsWith("GET /api/exoskeleton/v1/e2ee/stream HTTP/1.1"));
                    assertTrue(reqHeaders.contains("Authorization: Bearer tok_hub_1"));
                    String wsKey = extractHeader(reqHeaders, "Sec-WebSocket-Key");
                    writeWs101Response(out, wsKey);

                    // 读取 hello 并校验 clientAuthTagB64
                    ExoE2eeStreamClient.WsFrame helloFrame = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                    JSONObject hello = new JSONObject(new String(helloFrame.payload, StandardCharsets.UTF_8));
                    String clientNonceB64 = hello.getString("clientNonceB64");
                    String deviceId = hello.getString("deviceId");
                    String expectedClientTag = ExoE2eeStreamClient.computeClientHelloAuthTagB64(
                            key32, clientNonceB64, deviceId);
                    assertEquals("hello must carry valid clientAuthTagB64",
                            expectedClientTag, hello.getString("clientAuthTagB64"));

                    String serverNonceB64 = Base64.getEncoder().encodeToString(new byte[]{
                            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16
                    });
                    ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(
                            key32, clientNonceB64, serverNonceB64);
                    String serverTag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(
                            keys.s2cKey, clientNonceB64, serverNonceB64, deviceId);
                    JSONObject helloOk = new JSONObject()
                            .put("type", "hello_ok")
                            .put("v", 1)
                            .put("serverNonceB64", serverNonceB64)
                            .put("sessionId", "sess_live_01")
                            .put("resumedCount", 0)
                            .put("latestSeq", 0)
                            .put("authTagB64", serverTag);
                    ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                            helloOk.toString().getBytes(StandardCharsets.UTF_8), false);

                    long s2cSeq = 0L;
                    while (!sock.isClosed()) {
                        ExoE2eeStreamClient.WsFrame f = ExoE2eeStreamClient.readSingleWsFrame(in, 256 * 1024);
                        if (f == null || f.opcode == ExoE2eeStreamClient.OPCODE_CLOSE) break;
                        if (f.opcode == ExoE2eeStreamClient.OPCODE_PING) {
                            ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_PONG, f.payload, false);
                            continue;
                        }
                        if (f.opcode != ExoE2eeStreamClient.OPCODE_TEXT) continue;

                        JSONObject env = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
                        JSONObject msg = ExoE2eeStreamClient.decryptStreamEnvelope(keys.c2sKey, ExoE2eeStreamClient.DIR_C2S, deviceId, env);
                        serverReceivedC2s.add(msg);
                        String type = msg.optString("type", "");

                        if ("session.attach".equals(type)) {
                            JSONObject mirror = new JSONObject()
                                    .put("type", "session.mirror")
                                    .put("hostId", "host_alpha")
                                    .put("sessionId", "sess_live_01")
                                    .put("workspaceDir", "/repo/demo-app")
                                    .put("workspaceSummary", "当前活跃工作区：demo-app")
                                    .put("title", "核心改造对话")
                                    .put("runState", "RUN_STATE_IDLE")
                                    .put("blueprintDraftCount", 2)
                                    .put("hosts", new JSONArray().put(new JSONObject()
                                            .put("hostId", "host_alpha")
                                            .put("name", "书房主宿主")
                                            .put("callable", true)
                                            .put("status", "在线")))
                                    .put("sessions", new JSONArray().put(new JSONObject()
                                            .put("sessionId", "sess_live_01")
                                            .put("hostId", "host_alpha")
                                            .put("title", "核心改造对话")
                                            .put("workspaceDir", "/repo/demo-app")
                                            .put("runState", "RUN_STATE_IDLE")))
                                    .put("workspaces", new JSONArray()
                                            .put(new JSONObject().put("workspaceDir", "/repo/demo-app").put("name", "demo-app").put("active", true).put("blueprintDraftCount", 2))
                                            .put(new JSONObject().put("workspaceDir", "/repo/docs").put("name", "docs").put("active", false)))
                                    .put("messages", new JSONArray()
                                            .put(new JSONObject().put("role", "user").put("text", "检查一下测试"))
                                            .put(new JSONObject().put("role", "assistant").put("sender", "主宿主").put("text", "全部通过")));
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, mirror);
                            mirrorPushedLatch.countDown();
                        } else if ("session.send".equals(type)) {
                            String reqId = msg.getString("requestId");
                            if ("queued".equals(msg.optString("text"))) {
                                sendS2c(out, keys.s2cKey, ++s2cSeq, deviceId, new JSONObject()
                                        .put("type", "session.send_ack").put("requestId", reqId).put("ok", true)
                                        .put("hostId", "antigravity").put("sessionId", "sid")
                                        .put("deliveryStatus", "queued_for_hook_inject").put("deliveryId", "d-1")
                                        .put("wake", new JSONObject().put("state", "accepted")));
                                continue;
                            }
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", reqId).put("stage", "dispatched"));
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", reqId).put("stage", "reply").put("delta", "已查看你拍的图片，"));
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", reqId).put("stage", "reply").put("delta", "测试全部通过。"));
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", reqId).put("stage", "completed").put("done", true));
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "session.send_ack").put("requestId", reqId).put("ok", true)
                                    .put("hostId", "host_alpha").put("sessionId", "sess_live_01")
                                    .put("reply", "已查看你拍的图片，测试全部通过。"));
                        } else if ("control.action".equals(type)) {
                            String reqId = msg.getString("requestId");
                            String action = msg.getString("action");
                            s2cSeq++;
                            sendS2c(out, keys.s2cKey, s2cSeq, deviceId, new JSONObject()
                                    .put("type", "control.ack").put("requestId", reqId).put("action", action)
                                    .put("ok", true).put("result", new JSONObject().put("message", "已执行 " + action)));
                        }
                    }
                } catch (Throwable ignored) {}
                acceptOnce.set(false);
            }, "test-hub-ws-server");
            srvThread.setDaemon(true);
            srvThread.start();

            ExoStreamHub.UiObserver observer = new ExoStreamHub.UiObserver() {
                @Override
                public void onTransportModeChanged(ExoStreamHub.TransportMode mode, String channelUsed, boolean fullDuplex) {
                    if (mode == ExoStreamHub.TransportMode.FULL_DUPLEX_WS && fullDuplex) {
                        wsConnectedLatch.countDown();
                    } else if (wsConnectedLatch.getCount() == 0 && !fullDuplex) {
                        wsDisconnectedLatch.countDown();
                    }
                }

                @Override
                public void onMirrorUpdated(ExoStreamHub.MirrorSnapshot mirror) {
                    receivedMirror.set(mirror);
                }

                @Override
                public void onAssistantDelta(String requestId, String actorLabel, String accumulatedText, String stageNote, JSONObject artifact) {
                    if (stageNote != null && !stageNote.isEmpty()) streamedStages.add(stageNote);
                    if (accumulatedText != null && !accumulatedText.isEmpty()) streamedDeltas.add(accumulatedText);
                }

                @Override
                public void onControlAckReceived(ExoStreamHub.ControlActionResult res) {
                    receivedControlAcks.add(res);
                }
            };

            ExoStreamHub.Engine engine = new ExoStreamHub.Engine(
                    pollerSpy,
                    (cfg, listener) -> new ExoE2eeStreamClient(
                            ExoE2eeStreamClient.Config.builder()
                                    .baseUrl(cfg.baseUrl)
                                    .deviceId(cfg.deviceId)
                                    .keyId(cfg.keyId)
                                    .e2eeKeyB64(cfg.e2eeKeyB64)
                                    .bearerToken(cfg.bearerToken)
                                    .autoReconnect(false)
                                    .build(),
                            listener),
                    observer);

            ExoStreamHub.StreamEndpointSelection sel = new ExoStreamHub.StreamEndpointSelection(
                    "http://127.0.0.1:" + port,
                    ExoHostProfileStore.CHANNEL_REMOTE,
                    "aliyun_frp",
                    "host_desktop_1",
                    "书房主机",
                    FIXED_KEY_ID,
                    FIXED_KEY_B64,
                    "tok_hub_1",
                    "dev-hub-01");

            engine.syncToSelection(sel);
            assertTrue("WS stream must connect cleanly", wsConnectedLatch.await(5, TimeUnit.SECONDS));
            assertTrue("WS online MUST pause HTTP long-poll to save battery", pollerSuppressed.get());
            assertFalse("HTTP poller must not run while WS is active", pollerRunning.get());
            assertEquals(ExoStreamHub.TransportMode.FULL_DUPLEX_WS, engine.getTransportMode());

            // 校验自动 session.attach -> session.mirror 解析
            assertTrue("Mirror must arrive after connect", mirrorPushedLatch.await(5, TimeUnit.SECONDS));
            long mirrorDeadline = System.currentTimeMillis() + 3000L;
            while (receivedMirror.get() == null && System.currentTimeMillis() < mirrorDeadline) Thread.sleep(15L);
            ExoStreamHub.MirrorSnapshot snap = receivedMirror.get();
            assertNotNull(snap);
            assertEquals("sess_live_01", snap.sessionId);
            assertEquals("/repo/demo-app", snap.workspaceDir);
            assertEquals(2, snap.blueprintDraftCount);
            assertEquals(1, snap.hosts.size());
            assertEquals(1, snap.sessions.size());
            assertEquals(2, snap.workspaces.size());
            assertEquals(2, snap.messages.size());

            // 校验带语音转写与图片附件的流式发送
            JSONArray imgAtt = ExoStreamHub.buildImageAttachmentsJson("R0lGODlhAQABAAAAACw=");
            ExoStreamHub.StreamSendResult sendRes = engine.sendSessionMessageAndWait(
                    "host_alpha", "sess_live_01", "/repo/demo-app",
                    "帮我看下这张截图", "voice", imgAtt, "书房主宿主", 5_000L);
            assertTrue(sendRes.sentOverStream);
            assertTrue(sendRes.ok);
            assertTrue(sendRes.streamedAnyDelta);
            assertEquals("已查看你拍的图片，测试全部通过。", sendRes.reply);
            assertTrue("Must emit real streaming delta progression",
                    streamedDeltas.contains("已查看你拍的图片，")
                            && streamedDeltas.contains("已查看你拍的图片，测试全部通过。"));
            assertTrue("Must emit dispatched stage note", streamedStages.contains("已发给电脑助手处理"));

            // 校验服务端收到的 session.send 精确包含 inputMode=voice 和 dataB64 附件
            JSONObject sentFrame = findFrameByType(serverReceivedC2s, "session.send");
            assertNotNull(sentFrame);
            assertEquals("", findFrameByType(serverReceivedC2s, "session.attach").getString("sessionId"));
            assertEquals("existing", sentFrame.getString("mode"));
            assertEquals("host_alpha", sentFrame.getString("hostId"));
            assertEquals("sess_live_01", sentFrame.getString("sessionId"));
            assertEquals("/repo/demo-app", sentFrame.getString("workspaceDir"));
            assertTrue(sentFrame.getBoolean("autoActivateIdle"));
            assertEquals("voice", sentFrame.getString("inputMode"));
            assertEquals("R0lGODlhAQABAAAAACw=",
                    sentFrame.getJSONArray("attachments").getJSONObject(0).getString("dataB64"));

            ExoStreamHub.StreamSendResult queued = engine.sendSessionMessageAndWait(
                    "antigravity", "sid", "/repo/demo-app", "queued", "text", null, "fixture", 5_000L);
            assertTrue(queued.ok);
            assertTrue(queued.receipt.queued);
            assertEquals("d-1", queued.receipt.deliveryId);
            assertTrue(queued.reply.contains("等待原对话签收"));
            assertTrue(streamedStages.contains("已发送"));

            ExoStreamHub.StreamSendResult untargeted = engine.sendSessionMessageAndWait(
                    "host_alpha", "", "", "default", "text", null, "fixture", 5_000L);
            assertTrue(untargeted.ok);
            JSONObject latest = null;
            for (JSONObject f : serverReceivedC2s) if ("session.send".equals(f.optString("type"))) latest = f;
            assertNotNull(latest);
            assertEquals("", latest.getString("sessionId"));
            assertEquals("", latest.getString("workspaceDir"));
            assertFalse(latest.has("mode"));

            // 校验 control.action 使用 payload 字段（对齐 daemon/e2ee-stream.mjs:458）
            ExoStreamHub.ControlActionResult ctlRes = engine.sendControlActionSync(
                    ExoStreamHub.ACTION_SWITCH_WORKSPACE,
                    new JSONObject().put("workspaceDir", "/repo/docs"),
                    5_000L);
            assertTrue(ctlRes.sentOverStream);
            assertTrue(ctlRes.ok);
            assertEquals("已执行 switch_workspace", ctlRes.message);
            JSONObject ctlFrame = findFrameByType(serverReceivedC2s, "control.action");
            assertNotNull(ctlFrame);
            assertEquals("/repo/docs", ctlFrame.getJSONObject("payload").getString("workspaceDir"));
            assertFalse("Must NOT send deprecated params field", ctlFrame.has("params"));
            assertEquals(1, receivedControlAcks.size());

            // 模拟 WS 意外断链 -> 必须瞬间解除抑制并无缝恢复 HTTP 长轮询！
            Socket srvSock = activeServerSocketRef.get();
            assertNotNull(srvSock);
            srvSock.close();
            assertTrue("Engine must observe WS disconnect", wsDisconnectedLatch.await(5, TimeUnit.SECONDS));
            assertFalse("HTTP poller suppression MUST clear immediately on WS disconnect", pollerSuppressed.get());
            assertTrue("HTTP poller MUST resume seamlessly on WS disconnect", pollerRunning.get());
            assertEquals(ExoStreamHub.TransportMode.HTTP_POLLING_FALLBACK, engine.getTransportMode());
            assertTrue(pollerSuppressTrueCount.get() >= 1);
            assertTrue(pollerSuppressFalseCount.get() >= 2);
            assertTrue(pollerEnsureCalls.get() >= 2);

            engine.stopAndFallback(false);
        }
    }

    // 2. 服务端不支持 WS 升级（返回 HTTP 426 / 404）时立刻保持/拉起 HTTP 长轮询降级托底
    @Test
    public void unsupportedWsUpgradeFallsBackImmediatelyToHttpLongPoll() throws Exception {
        assertTrue(ExoE2eeStreamClient.isUpgradeUnsupportedReason("ws_upgrade_rejected:HTTP/1.1 426 Upgrade Required"));
        assertTrue(ExoE2eeStreamClient.isUpgradeUnsupportedReason("ws_upgrade_rejected:HTTP/1.1 404 Not Found"));
        assertFalse(ExoE2eeStreamClient.isUpgradeUnsupportedReason("eof"));

        final AtomicBoolean pollerSuppressed = new AtomicBoolean(false);
        final AtomicBoolean pollerRunning = new AtomicBoolean(false);
        final CountDownLatch fallbackNotified = new CountDownLatch(1);

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread srv = new Thread(() -> {
                try (Socket s = server.accept()) {
                    readHttpHeaderBlock(new BufferedInputStream(s.getInputStream()));
                    s.getOutputStream().write(
                            "HTTP/1.1 426 Upgrade Required\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().flush();
                } catch (Throwable ignored) {}
            }, "test-426-ws-srv");
            srv.setDaemon(true);
            srv.start();

            ExoStreamHub.Engine engine = new ExoStreamHub.Engine(
                    new ExoStreamHub.FallbackPollerController() {
                        @Override public void setSuppressedByStream(boolean suppressed) {
                            pollerSuppressed.set(suppressed);
                            if (suppressed) pollerRunning.set(false);
                        }
                        @Override public void ensurePollerSynced() {
                            if (!pollerSuppressed.get()) pollerRunning.set(true);
                        }
                        @Override public boolean isPollerRunning() { return pollerRunning.get(); }
                    },
                    (cfg, listener) -> new ExoE2eeStreamClient(
                            ExoE2eeStreamClient.Config.builder()
                                    .baseUrl(cfg.baseUrl).deviceId(cfg.deviceId)
                                    .keyId(cfg.keyId).e2eeKeyB64(cfg.e2eeKeyB64)
                                    .bearerToken(cfg.bearerToken).autoReconnect(false).build(),
                            listener),
                    new ExoStreamHub.UiObserver() {
                        @Override
                        public void onTransportModeChanged(ExoStreamHub.TransportMode mode, String channelUsed, boolean fullDuplex) {
                            if (mode == ExoStreamHub.TransportMode.HTTP_POLLING_FALLBACK && !fullDuplex) {
                                fallbackNotified.countDown();
                            }
                        }
                    });

            engine.syncToSelection(new ExoStreamHub.StreamEndpointSelection(
                    "http://127.0.0.1:" + port, ExoHostProfileStore.CHANNEL_REMOTE, "frp",
                    "h1", "主机", FIXED_KEY_ID, FIXED_KEY_B64, "tok", "dev-426"));

            assertTrue("Unsupported WS upgrade MUST immediately fall back to HTTP polling",
                    fallbackNotified.await(5, TimeUnit.SECONDS));
            assertFalse(engine.isConnected());
            assertFalse(pollerSuppressed.get());
            assertTrue(pollerRunning.get());
            assertTrue(engine.getLastDisconnectReason().contains("426"));
            engine.stopAndFallback(false);
        }
    }

    // 3. decision.resolve_ack A1 严格五态守门 & decision.sync 新增/秒级撤销解析
    @Test
    public void decisionResolveAckEnforcesA1StrictGateAndDecisionSyncParsesPushAndRevoke() throws Exception {
        // 3a. 404 not_found -> 坚决保留卡片
        ExoRemoteClient.EngineApprovalResult r404 = ExoStreamHub.parseDecisionResolveAck(new JSONObject()
                .put("type", "decision.resolve_ack")
                .put("ok", false)
                .put("status", "not_found")
                .put("matched", false)
                .put("resolved", false)
                .put("httpStatus", 404)
                .put("result", new JSONObject().put("ok", false).put("status", "not_found").put("matched", false).put("resolved", false)));
        assertFalse(r404.ok);
        assertEquals("not_found", r404.resolutionStatus);
        assertFalse(MainActivity.shouldDismissEngineQuestionAfterApproval(r404));

        // 3b. 409 conflict -> 坚决保留卡片
        ExoRemoteClient.EngineApprovalResult r409 = ExoStreamHub.parseDecisionResolveAck(new JSONObject()
                .put("type", "decision.resolve_ack")
                .put("ok", false)
                .put("result", new JSONObject().put("ok", false).put("status", "conflict").put("resolved", false).put("httpStatus", 409)));
        assertFalse(MainActivity.shouldDismissEngineQuestionAfterApproval(r409));

        // 3c. 假 200 但 matched=false -> 坚决拦截不消卡
        ExoRemoteClient.EngineApprovalResult rFake200 = ExoStreamHub.parseDecisionResolveAck(new JSONObject()
                .put("type", "decision.resolve_ack")
                .put("ok", true)
                .put("result", new JSONObject().put("ok", true).put("matched", false).put("resolved", false)));
        assertFalse(MainActivity.shouldDismissEngineQuestionAfterApproval(rFake200));

        // 3d. 权威 200 applied / already_resolved -> 放行消卡
        ExoRemoteClient.EngineApprovalResult rApplied = ExoStreamHub.parseDecisionResolveAck(new JSONObject()
                .put("type", "decision.resolve_ack")
                .put("ok", true)
                .put("result", new JSONObject().put("ok", true).put("status", "applied").put("matched", true).put("resolved", true)));
        assertTrue(MainActivity.shouldDismissEngineQuestionAfterApproval(rApplied));

        ExoRemoteClient.EngineApprovalResult rIdem = ExoStreamHub.parseDecisionResolveAck(new JSONObject()
                .put("type", "decision.resolve_ack")
                .put("ok", true)
                .put("result", new JSONObject().put("ok", true).put("status", "already_resolved").put("matched", true).put("resolved", true)));
        assertTrue(MainActivity.shouldDismissEngineQuestionAfterApproval(rIdem));

        // 3e. decision.sync 新增待拍板与撤销解析
        List<ExoRemoteClient.EngineQuestion> qs = ExoStreamHub.parseDecisionSyncQuestions(new JSONObject()
                .put("type", "decision.sync")
                .put("pendingDecisions", new JSONArray().put(new JSONObject()
                        .put("questionId", "q-sync-1")
                        .put("title", "确认合入主干？")
                        .put("options", new JSONArray().put("放行").put("暂缓")))));
        assertEquals(1, qs.size());
        assertEquals("q-sync-1", qs.get(0).questionId);

        List<String> revoked = ExoStreamHub.parseDecisionSyncResolvedIds(new JSONObject()
                .put("type", "decision.sync")
                .put("action", "resolved")
                .put("questionId", "q-sync-1"));
        assertEquals(Collections.singletonList("q-sync-1"), revoked);
    }

    // 4. 全双工 WS 路径复用 A4 持久化账本（防重复执行副作用 + 进程中断报 unknown_interrupted）+ 支付红线 blockedBySafetyGuard
    @Test
    public void wsRelayCommandEnforcesPersistentA4JournalSafetyGuardAndUnknownInterrupted() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_ws_a4_journal").toFile();
        try {
            File journalFile = new File(tmpDir, "shared_journal.json");
            RemoteRelayCommandPoller.FileCommandJournalStore journal =
                    new RemoteRelayCommandPoller.FileCommandJournalStore(journalFile);
            // 预先落盘一条上次执行途中被杀的 in_progress 记录
            journal.put(new RemoteRelayCommandPoller.CommandJournalEntry(
                    "cmd-ws-crashed", "mobile_action", RemoteRelayCommandPoller.JOURNAL_STATE_IN_PROGRESS,
                    false, null, "", false, "", System.currentTimeMillis(), 0L));

            final byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);
            final AtomicInteger sideEffectRuns = new AtomicInteger(0);
            final List<JSONObject> acksReceived = new CopyOnWriteArrayList<>();
            final List<JSONObject> resultsReceived = new CopyOnWriteArrayList<>();
            final CountDownLatch allFourResultsLatch = new CountDownLatch(4);

            try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
                int port = server.getLocalPort();
                Thread srv = new Thread(() -> {
                    try (Socket sock = server.accept()) {
                        BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                        OutputStream out = sock.getOutputStream();
                        String hdr = readHttpHeaderBlock(in);
                        writeWs101Response(out, extractHeader(hdr, "Sec-WebSocket-Key"));

                        ExoE2eeStreamClient.WsFrame hf = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                        JSONObject hello = new JSONObject(new String(hf.payload, StandardCharsets.UTF_8));
                        String cNonce = hello.getString("clientNonceB64");
                        String devId = hello.getString("deviceId");
                        String sNonce = Base64.getEncoder().encodeToString(new byte[]{
                                9, 8, 7, 6, 5, 4, 3, 2, 1, 0, 1, 2, 3, 4, 5, 6
                        });
                        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(key32, cNonce, sNonce);
                        String sTag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(keys.s2cKey, cNonce, sNonce, devId);
                        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                                new JSONObject().put("type", "hello_ok").put("v", 1).put("serverNonceB64", sNonce)
                                        .put("sessionId", "s_a4").put("resumedCount", 0).put("latestSeq", 0).put("authTagB64", sTag)
                                        .toString().getBytes(StandardCharsets.UTF_8), false);

                        // 连续下发 4 条指令：① 正常副作用 ② 重复同 ID ③ 支付确认红线 ④ 磁盘停留 in_progress 的崩溃指令
                        sendS2c(out, keys.s2cKey, 1L, devId, new JSONObject()
                                .put("type", "relay.command").put("commandId", "cmd-ws-once").put("commandType", "mobile_action")
                                .put("payload", new JSONObject().put("op", "bg_open")));
                        sendS2c(out, keys.s2cKey, 2L, devId, new JSONObject()
                                .put("type", "relay.command").put("commandId", "cmd-ws-once").put("commandType", "mobile_action")
                                .put("payload", new JSONObject().put("op", "bg_open")));
                        sendS2c(out, keys.s2cKey, 3L, devId, new JSONObject()
                                .put("type", "relay.command").put("commandId", "cmd-ws-pay").put("commandType", "mobile_action")
                                .put("payload", new JSONObject().put("op", "click_text").put("target", "确认支付")));
                        sendS2c(out, keys.s2cKey, 4L, devId, new JSONObject()
                                .put("type", "relay.command").put("commandId", "cmd-ws-crashed").put("commandType", "mobile_action")
                                .put("payload", new JSONObject().put("op", "bg_act_batch")));

                        while (resultsReceived.size() < 4) {
                            ExoE2eeStreamClient.WsFrame f = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                            if (f == null || f.opcode == ExoE2eeStreamClient.OPCODE_CLOSE) break;
                            if (f.opcode != ExoE2eeStreamClient.OPCODE_TEXT) continue;
                            JSONObject env = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
                            JSONObject dec = ExoE2eeStreamClient.decryptStreamEnvelope(keys.c2sKey, ExoE2eeStreamClient.DIR_C2S, devId, env);
                            String t = dec.optString("type", "");
                            if ("relay.ack".equals(t)) acksReceived.add(dec);
                            else if ("relay.result".equals(t)) {
                                resultsReceived.add(dec);
                                allFourResultsLatch.countDown();
                            }
                        }
                    } catch (Throwable ignored) {}
                }, "test-ws-a4-srv");
                srv.setDaemon(true);
                srv.start();

                RemoteRelayCommandPoller.CommandExecutor exec = cmd -> {
                    RemoteRelayCommandPoller.SafetyGuardVerdict v = RemoteRelayCommandPoller.evaluateSafetyGuard(
                            false, false, "", "", Collections.emptySet(), cmd.commandType, cmd.payload);
                    if (v.blocked) return RemoteRelayCommandPoller.ExecutionOutcome.blocked(v.reason);
                    int run = sideEffectRuns.incrementAndGet();
                    JSONObject o = new JSONObject();
                    try { o.put("run", run); } catch (Throwable ignored) {}
                    return RemoteRelayCommandPoller.ExecutionOutcome.success(o);
                };

                ExoE2eeStreamClient client = new ExoE2eeStreamClient(
                        ExoE2eeStreamClient.Config.builder()
                                .baseUrl("http://127.0.0.1:" + port)
                                .deviceId("dev-ws-a4")
                                .keyId(FIXED_KEY_ID)
                                .e2eeKeyB64(FIXED_KEY_B64)
                                .bearerToken("tok")
                                .autoReconnect(false)
                                .build(),
                        new ExoE2eeStreamClient.StreamListener() {},
                        exec,
                        () -> true,
                        Thread::sleep,
                        journal);
                client.start();
                assertTrue("All 4 relay results must be sent back over E2EE WS",
                        allFourResultsLatch.await(5, TimeUnit.SECONDS));
                client.close();

                assertEquals("Must send immediate relay.ack for all 4 frames", 4, acksReceived.size());
                assertEquals("Duplicate cmd-ws-once & crashed cmd-ws-crashed MUST NOT re-run side effects",
                        1, sideEffectRuns.get());

                // 校验支付拦截
                JSONObject payRes = findResultByCmdId(resultsReceived, "cmd-ws-pay");
                assertNotNull(payRes);
                assertFalse(payRes.getBoolean("ok"));
                assertTrue(payRes.optBoolean("blockedBySafetyGuard", false));

                // 校验中断恢复返回 unknown_interrupted
                JSONObject crashRes = findResultByCmdId(resultsReceived, "cmd-ws-crashed");
                assertNotNull(crashRes);
                assertFalse(crashRes.getBoolean("ok"));
                assertEquals(RemoteRelayCommandPoller.STATUS_UNKNOWN_INTERRUPTED, crashRes.getString("status"));

                // 校验重复指令重发原 run=1 结果
                int onceCount = 0;
                for (JSONObject r : resultsReceived) {
                    if ("cmd-ws-once".equals(r.optString("commandId", ""))) {
                        onceCount++;
                        assertTrue(r.getBoolean("ok"));
                        assertEquals(1, r.getJSONObject("result").getInt("run"));
                    }
                }
                assertEquals(2, onceCount);
            }
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 5. 状态栏诚实链路文案：全双工直连 vs 加密轮询中 vs 离线零假绿灯
    @Test
    public void connectionStateDisplaysHonestFullDuplexPollingAndZeroFakeGreenOfflineLabels() {
        // 5a. 阿里云 frp 全双工加密直连
        ConnectionStateEngine.Snapshot aliyunWs = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .remoteEndpointUrl("http://47.100.12.34:18957")
                        .remoteTransportLabel("阿里云 frp")
                        .fullDuplexStreamActive(true)
                        .build());
        assertEquals("远程已连", aliyunWs.activeLinkDisplayLabel);
        assertEquals("远程已连", aliyunWs.topPillText);
        assertTrue(aliyunWs.fullDuplexStreamActive);
        assertFalse(aliyunWs.relayPollingActive);

        // 5b. 阿里云 frp 降级加密轮询中
        ConnectionStateEngine.Snapshot aliyunPoll = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .remoteEndpointUrl("http://47.100.12.34:18957")
                        .remoteTransportLabel("阿里云 frp")
                        .fullDuplexStreamActive(false)
                        .relayPollingActive(true)
                        .build());
        assertEquals("远程连接中", aliyunPoll.activeLinkDisplayLabel);
        assertEquals("远程连接中", aliyunPoll.topPillText);
        assertFalse(aliyunPoll.fullDuplexStreamActive);
        assertTrue(aliyunPoll.relayPollingActive);

        // 5c. Wi-Fi 全双工直连
        ConnectionStateEngine.Snapshot wifiWs = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .desktopPaired(true)
                        .desktopOnline(true)
                        .fullDuplexStreamActive(true)
                        .build());
        assertEquals("Wi-Fi 已连", wifiWs.activeLinkDisplayLabel);
        assertTrue(wifiWs.fullDuplexStreamActive);

        // 5d. 零假绿灯铁律：未实测连通时，即便误传 fullDuplexStreamActive=true 也必须诚实显示「离线」！
        ConnectionStateEngine.Snapshot offlineGuard = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(false)
                        .desktopOnline(false)
                        .remoteEndpointUrl("http://47.100.12.34:18957")
                        .remoteTransportLabel("阿里云 frp")
                        .fullDuplexStreamActive(true)
                        .relayPollingActive(true)
                        .build());
        assertEquals("离线", offlineGuard.activeLinkDisplayLabel);
        assertFalse("Offline MUST NEVER claim fullDuplexStreamActive", offlineGuard.fullDuplexStreamActive);
        assertFalse("Offline MUST NEVER claim relayPollingActive", offlineGuard.relayPollingActive);
    }

    // 6. 端点优先级（USB > 局域网 > 公网 frp）+ 无 E2EE 密钥拒绝建连 + 合规守卫（零彩色 emoji / 零商业硬编码）
    @Test
    public void endpointSelectionPriorityNoPlaintextGuardAndComplianceCheck() throws Exception {
        ExoHostProfileStore.HostProfile hostWithAll = new ExoHostProfileStore.HostProfile(
                "h1", "书房主机", "http://127.0.0.1:18956",
                Collections.singletonList("http://192.168.1.8:18956"),
                Collections.singletonList("http://47.100.12.34:18957"),
                "tok_1", FIXED_KEY_B64, FIXED_KEY_ID,
                ExoHostProfileStore.DEFAULT_AGENT_HOST_ID, ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                ExoHostProfileStore.CHANNEL_LAN, 0L, "http://47.100.12.34:18957");

        // USB 优先
        ExoStreamHub.StreamEndpointSelection usbSel = ExoStreamHub.selectBestStreamEndpoint(
                hostWithAll, true, true, "http://127.0.0.1:18956", "", "", "dev-1");
        assertNotNull(usbSel);
        assertEquals(ExoHostProfileStore.CHANNEL_USB, usbSel.channel);

        // 连 Wi-Fi 选局域网
        ExoStreamHub.StreamEndpointSelection lanSel = ExoStreamHub.selectBestStreamEndpoint(
                hostWithAll, true, false, "", "", "", "dev-1");
        assertNotNull(lanSel);
        assertEquals(ExoHostProfileStore.CHANNEL_LAN, lanSel.channel);
        assertEquals("http://192.168.1.8:18956", lanSel.baseUrl);

        // 出门切 4G/5G 自动选公网 frp 加密直连
        ExoStreamHub.StreamEndpointSelection frpSel = ExoStreamHub.selectBestStreamEndpoint(
                hostWithAll, false, false, "", "", "", "dev-1");
        assertNotNull(frpSel);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, frpSel.channel);
        assertEquals("http://47.100.12.34:18957", frpSel.baseUrl);
        assertEquals("frp", frpSel.transportLabel);

        // 无 E2EE 密钥的主机坚决不允许建连（零公网明文铁律）
        ExoHostProfileStore.HostProfile plainHost = new ExoHostProfileStore.HostProfile(
                "h2", "无密钥主机", "", Collections.emptyList(),
                Collections.singletonList("http://47.100.12.34:18957"),
                "tok_2", "", "",
                ExoHostProfileStore.DEFAULT_AGENT_HOST_ID, ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                ExoHostProfileStore.CHANNEL_OFFLINE, 0L, "http://47.100.12.34:18957");
        assertNull("Host without E2EE key MUST be rejected from WS stream",
                ExoStreamHub.selectBestStreamEndpoint(plainHost, false, false, "", "", "", "dev-1"));

        // 合规守卫：ExoStreamHub 零彩色 emoji、零商业包名/域名硬编码
        File hubSrcFile = new File("src/main/java/io/github/shellmind/ExoStreamHub.java");
        if (!hubSrcFile.exists()) {
            hubSrcFile = new File("app/src/main/java/io/github/shellmind/ExoStreamHub.java");
        }
        String src = new String(Files.readAllBytes(hubSrcFile.toPath()), StandardCharsets.UTF_8);
        assertFalse("ExoStreamHub must contain zero color emoji", MonoIcons.containsColorEmoji(src));
        for (String banned : Arrays.asList("com.android.chrome", "com.microsoft.emmx", "tailscale.com", "cloudflare.com")) {
            assertFalse("ExoStreamHub must not hardcode commercial domain/pkg: " + banned, src.contains(banned));
        }
    }

    // ==================== 辅助工具 ====================

    private static void sendS2c(OutputStream out, byte[] s2cKey, long seq, String deviceId, JSONObject payload) throws Exception {
        JSONObject env = ExoE2eeStreamClient.encryptStreamEnvelope(
                s2cKey, ExoE2eeStreamClient.DIR_S2C, seq, deviceId, payload, null);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                env.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static JSONObject findFrameByType(List<JSONObject> list, String type) {
        for (JSONObject o : list) {
            if (type.equals(o.optString("type", ""))) return o;
        }
        return null;
    }

    private static JSONObject findResultByCmdId(List<JSONObject> list, String cmdId) {
        for (JSONObject o : list) {
            if (cmdId.equals(o.optString("commandId", ""))) return o;
        }
        return null;
    }

    private static String readHttpHeaderBlock(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) break;
            buf.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static String extractHeader(String block, String name) {
        String lowTarget = name.toLowerCase(Locale.ROOT);
        for (String line : block.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx <= 0) continue;
            if (line.substring(0, idx).trim().toLowerCase(Locale.ROOT).equals(lowTarget)) {
                return line.substring(idx + 1).trim();
            }
        }
        return "";
    }

    private static void writeWs101Response(OutputStream out, String wsKey) throws Exception {
        String accept = ExoE2eeStreamClient.computeWebSocketAccept(wsKey);
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();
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
