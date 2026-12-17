package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests for ShellMind Joint Development Batch 1:
 * 1. /companion/progress realtime approval parsing + dismiss + expired approval detection;
 * 2. GET /remote/state nested schema (latestSeq, board.*, pendingApprovals[], events[].kind/topic);
 * 3. Canonical 8 failureKind enums + WAITING_HUMAN + recovery button ranking + handoffTarget/packageName extraction;
 * 4. Engineering remote mode separation + /remote/dialogue route + 404/5xx reverse-relay fallback + atomic photo wake honest receipt;
 * 5. BgVirtualDisplayManager bg_action alias, forced includeScreenshot/registerPreview, manifest ops JSONArray, reverse-relay data & requestId fixes, UUID idempotencyKeys;
 * 6. DeviceAssetCard Self-Blueprint zero-leak encapsulation.
 */
public class ShellMindBatch1Test {

    @Test
    public void remoteStateParsesNestedBoardLatestSeqApprovalsAndEvents() throws Exception {
        JSONObject state = new JSONObject()
                .put("latestSeq", 42)
                .put("board", new JSONObject()
                        .put("workspaceName", "AlphaProject")
                        .put("backlog", 5)
                        .put("inProgress", 2)
                        .put("inReview", 1)
                        .put("done", 9)
                        .put("busyWorkers", 3)
                        .put("activeTickets", new JSONArray()
                                .put(new JSONObject().put("id", "T-1").put("title", "Align contract").put("status", "in_progress")))
                        .put("questions", new JSONArray()
                                .put(new JSONObject()
                                        .put("questionId", "q-101")
                                        .put("question", "Choose target branch?")
                                        .put("status", "open")
                                        .put("options", new JSONArray().put("main").put("release")))
                                .put(new JSONObject()
                                        .put("questionId", "q-closed")
                                        .put("question", "Already answered")
                                        .put("status", "answered")
                                        .put("options", new JSONArray().put("ok")))))
                .put("pendingApprovals", new JSONArray()
                        .put(new JSONObject()
                                .put("approvalId", "apr-001")
                                .put("summary", "git push --force")
                                .put("riskLevel", "high")
                                .put("status", "pending"))
                        .put(new JSONObject()
                                .put("approvalId", "apr-old")
                                .put("summary", "already decided")
                                .put("status", "approved")))
                .put("events", new JSONArray()
                        .put(new JSONObject().put("kind", "ticket.updated").put("summary", "T-1 moved"))
                        .put(new JSONObject().put("topic", "approval.requested").put("summary", "Waiting confirm")));

        assertEquals(42L, ExoRemoteClient.extractStateLatestSeq(state, 0L));
        assertEquals(17L, ExoRemoteClient.extractStateLatestSeq(new JSONObject().put("seq", 17), 0L));

        ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(state);
        assertEquals(42L, snap.latestSeq);
        assertEquals("AlphaProject", snap.workspaceName);
        assertEquals(5, snap.backlog);
        assertEquals(2, snap.inProgress);
        assertEquals(1, snap.inReview);
        assertEquals(9, snap.done);
        assertEquals(3, snap.busyWorkers);
        assertTrue(snap.hasBoardSummary);
        assertEquals(1, snap.activeTickets.size());
        assertEquals("T-1", snap.activeTickets.get(0).getString("id"));
        assertEquals(1, snap.pendingQuestions.size());
        assertEquals("q-101", snap.pendingQuestions.get(0).getString("questionId"));
        assertEquals(1, snap.pendingApprovals.size());
        assertEquals("apr-001", snap.pendingApprovals.get(0).getString("approvalId"));
        assertEquals(2, snap.recentEvents.size());
        assertEquals("ticket.updated", ExoRemoteClient.extractEventKind(snap.recentEvents.get(0)));
        assertEquals("approval.requested", ExoRemoteClient.extractEventKind(snap.recentEvents.get(1)));

        // Event fallback recognizes kind/topic question.opened
        JSONObject evOnlyState = new JSONObject()
                .put("events", new JSONArray()
                        .put(new JSONObject()
                                .put("topic", "question.opened")
                                .put("payload", new JSONObject()
                                        .put("questionId", "q-ev")
                                        .put("question", "Deploy now?")
                                        .put("options", new JSONArray().put("Yes").put("No")))));
        List<JSONObject> evQs = ExoRemoteClient.extractPendingQuestions(evOnlyState);
        assertEquals(1, evQs.size());
        assertEquals("q-ev", evQs.get(0).getString("questionId"));

        // Live loopback test verifying probeAndFetchState advances lastSeq from latestSeq
        Context ctx = createInMemoryPrefsContext();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            List<String> reqLines = Collections.synchronizedList(new ArrayList<>());
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket sock = server.accept()) {
                        HttpReq req = readHttpReq(sock);
                        if (req == null) continue;
                        reqLines.add(req.requestLine);
                        writeJson(sock, 200, new JSONObject()
                                .put("latestSeq", 88)
                                .put("board", new JSONObject().put("workspaceName", "LiveWS"))
                                .toString());
                    } catch (Throwable ignored) {
                        if (server.isClosed()) break;
                    }
                }
            }, "test-state-latestseq");
            t.setDaemon(true);
            t.start();

            String hubUrl = "http://127.0.0.1:" + server.getLocalPort() + "/api/workbench-v2";
            ConfigManager.saveHubConfig(ctx, hubUrl, "tok_state_88", "", "Desk");
            ExoRemoteClient.ProbeStatus ps1 = ExoRemoteClient.probeAndFetchState(ctx, true);
            assertTrue(ps1.authorized);
            assertTrue(ps1.message.contains("seq=88"));
            ExoRemoteClient.ProbeStatus ps2 = ExoRemoteClient.probeAndFetchState(ctx, false);
            assertTrue(ps2.authorized);
            assertTrue(reqLines.get(1).contains("sinceSeq=88"));
        }
    }

    @Test
    public void canonicalEightFailureKindsAndWaitingHumanAlignment() throws Exception {
        String[] canonical8 = {
                CommandCoordinator.FAILURE_APPROVAL_REQUIRED,
                CommandCoordinator.FAILURE_HANDOFF_REQUIRED,
                CommandCoordinator.FAILURE_MODEL_RATE_LIMIT,
                CommandCoordinator.FAILURE_TOOL_TIMEOUT,
                CommandCoordinator.FAILURE_PHONE_OFFLINE,
                CommandCoordinator.FAILURE_TOOL_FAILED,
                CommandCoordinator.FAILURE_INTERRUPTED,
                CommandCoordinator.FAILURE_EMPTY_REPLY
        };
        for (String kind : canonical8) {
            assertEquals(kind, CommandCoordinator.normalizeFailureKind(kind, "", ""));
        }

        // Legacy fallback normalization
        assertEquals("approval_required", CommandCoordinator.normalizeFailureKind("permission_or_approval", "", ""));
        assertEquals("handoff_required", CommandCoordinator.normalizeFailureKind("handoff_human", "", ""));
        assertEquals("model_rate_limit", CommandCoordinator.normalizeFailureKind("rate_limit", "", ""));
        assertEquals("tool_timeout", CommandCoordinator.normalizeFailureKind("timeout", "", ""));
        assertEquals("phone_offline", CommandCoordinator.normalizeFailureKind("offline", "", ""));
        assertEquals("tool_failed", CommandCoordinator.normalizeFailureKind("desktop_error", "", ""));
        assertEquals("interrupted", CommandCoordinator.normalizeFailureKind("cancelled", "", ""));
        assertEquals("empty_reply", CommandCoordinator.normalizeFailureKind("empty", "", ""));

        // WAITING_HUMAN strictly triggered on handoff_required and approval_required
        assertTrue(CommandCoordinator.isWaitingHumanFailureKind("handoff_required", ""));
        assertTrue(CommandCoordinator.isWaitingHumanFailureKind("approval_required", ""));
        assertTrue(CommandCoordinator.isWaitingHumanFailureKind("tool_failed", "apr-1"));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("model_rate_limit", ""));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("tool_timeout", ""));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("phone_offline", ""));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("tool_failed", ""));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("interrupted", ""));
        assertFalse(CommandCoordinator.isWaitingHumanFailureKind("empty_reply", ""));

        // Button priority ordering
        List<String> aprRank = CommandCoordinator.rankRecoveryActionsForFailure("approval_required", "apr-9", "");
        assertEquals("approve", aprRank.get(0));
        assertEquals("reject", aprRank.get(1));

        List<String> handoffRank = CommandCoordinator.rankRecoveryActionsForFailure("handoff_required", "", "com.example.shop");
        assertEquals("handoff", handoffRank.get(0));

        assertEquals("flash", CommandCoordinator.rankRecoveryActionsForFailure("model_rate_limit", "", "").get(0));
        assertEquals("flash", CommandCoordinator.rankRecoveryActionsForFailure("tool_timeout", "", "").get(0));
        assertEquals("flash", CommandCoordinator.rankRecoveryActionsForFailure("empty_reply", "", "").get(0));
        assertEquals("flash", CommandCoordinator.rankRecoveryActionsForFailure("interrupted", "", "").get(0));
        assertEquals("local", CommandCoordinator.rankRecoveryActionsForFailure("phone_offline", "", "").get(0));
        assertEquals("local", CommandCoordinator.rankRecoveryActionsForFailure("tool_failed", "", "").get(0));

        // onDesktopAsyncReply with handoff_required sets session status to WAITING_HUMAN
        Path tempDir = Files.createTempDirectory("shellmind-b1-handoff-");
        try {
            Context ctx = createInMemoryPrefsContext(tempDir.toFile());
            HarnessSessionStore.SessionMeta s = HarnessSessionStore.createNewSession(ctx, "接力状态测试");
            String reqId = "req-handoff-" + System.nanoTime();
            CommandCoordinator.onDesktopAsyncReply(
                    ctx, reqId, s.id, false, "", "pro", "l3_main", "life", "",
                    "handoff_required", "登录验证", "请手动完成短信验证", "com.example.app", "");
            HarnessSessionStore.SessionMeta after = HarnessSessionStore.getSessionMeta(ctx, s.id);
            assertNotNull(after);
            assertEquals(HarnessSessionStore.STATUS_WAITING_HUMAN, after.status);
        } finally {
            deleteDirQuietly(tempDir.toFile());
        }
    }

    @Test
    public void handoffTargetAndPackageNameExtractionAvoidsJsonCorruption() throws Exception {
        // Priority 1: handoffTarget.packageName
        JSONObject withTarget = new JSONObject()
                .put("handoffTarget", new JSONObject()
                        .put("packageName", "com.example.demo")
                        .put("appName", "DemoApp"))
                .put("handoffPackage", "{\"packageName\":\"com.wrong.legacy\"}");
        assertEquals("com.example.demo", ExoRemoteClient.extractHandoffPackage(null, withTarget));

        // Priority 2: pure string handoffPackage
        JSONObject withPurePkg = new JSONObject().put("handoffPackage", "com.example.wallet");
        assertEquals("com.example.wallet", ExoRemoteClient.extractHandoffPackage(null, withPurePkg));

        // Priority 3: JSON string accidentally placed in handoffPackage
        JSONObject withJsonStr = new JSONObject()
                .put("handoffPackage", "{\"appName\":\"ShopDemo\",\"packageName\":\"com.example.shop\"}");
        assertEquals("com.example.shop", ExoRemoteClient.extractHandoffPackage(null, withJsonStr));
        assertEquals("com.example.shop",
                ExoRemoteClient.resolveHandoffPackageString(null, "{\"packageName\":\"com.example.shop\"}"));

        // BgVirtualDisplayManager handoff result structure & dumpsys display parser
        JSONObject handoffOut = BgVirtualDisplayManager.buildHandoffResult(
                "com.example.travel", "TravelDemo", "需完成登录验证", "已小窗拉起");
        assertTrue(handoffOut.getBoolean("ok"));
        assertTrue(handoffOut.getBoolean("handedOff"));
        assertEquals("captcha_or_login", handoffOut.getString("guardState"));
        assertEquals("com.example.travel", handoffOut.getString("packageName"));
        assertEquals("com.example.travel", handoffOut.getString("currentApp"));
        assertEquals("com.example.travel", handoffOut.getJSONObject("handoffTarget").getString("packageName"));
        assertEquals("TravelDemo", handoffOut.getJSONObject("handoffTarget").getString("appName"));

        String sampleDumpsys = ""
                + "  Display #0 (activities from top to bottom):\n"
                + "    mResumedActivity: ActivityRecord{abc u0 io.github.shellmind/.MainActivity t1}\n"
                + "  Display #3 (activities from top to bottom):\n"
                + "    topResumedActivity=ActivityRecord{def u0 com.example.offscreen/.SearchActivity t9}\n";
        assertEquals("com.example.offscreen",
                BgVirtualDisplayManager.parseDisplayTopPackageFromDumpsys(sampleDumpsys, 3));
    }

    @Test
    public void companionProgressParsesApprovalFieldsAndExpiredApprovalDetectorWorks() throws Exception {
        final String[] captured = new String[7];
        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "123456"; }
            @Override public String getHubToken() { return "tok_b1_apr"; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "dev_b1"; }
            @Override public String getDeviceName() { return "PhoneB1"; }
            @Override public JSONArray getCapabilities() { return new JSONArray(); }
            @Override public boolean isVirtualDisplayReady() { return true; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
            @Override public void onDesktopProgress(
                    String requestId,
                    String mobileSessionId,
                    String stepText,
                    boolean backgroundAppActive,
                    String appName,
                    String approvalId,
                    String approvalSummary,
                    String humanReason,
                    String riskLevel,
                    String stepReached
            ) {
                captured[0] = requestId;
                captured[1] = mobileSessionId;
                captured[2] = approvalId;
                captured[3] = approvalSummary;
                captured[4] = humanReason;
                captured[5] = riskLevel;
                captured[6] = stepReached;
            }
        };

        MobileCompanionServer server = new MobileCompanionServer(0, false, bridge);
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getPort();
            JSONObject progressPayload = new JSONObject()
                    .put("requestId", "req-apr-1")
                    .put("mobileSessionId", "s_apr_1")
                    .put("stepText", "准备执行删除临时目录")
                    .put("approvalId", "apr-live-77")
                    .put("approvalSummary", "rm -rf ./tmp_build")
                    .put("humanReason", "即将清理构建缓存目录，需机主确认")
                    .put("riskLevel", "high")
                    .put("stepReached", "第 2 步：清理缓存");

            HttpResp resp = httpCall("POST", base + "/companion/progress", "tok_b1_apr", progressPayload.toString());
            assertEquals(200, resp.code);
            assertEquals("req-apr-1", captured[0]);
            assertEquals("s_apr_1", captured[1]);
            assertEquals("apr-live-77", captured[2]);
            assertEquals("rm -rf ./tmp_build", captured[3]);
            assertEquals("即将清理构建缓存目录，需机主确认", captured[4]);
            assertEquals("high", captured[5]);
            assertEquals("第 2 步：清理缓存", captured[6]);
        } finally {
            server.stop();
        }

        // Expired / missing approval detection + UUID idempotencyKey
        assertTrue(ExoRemoteClient.isApprovalExpiredOrMissing(new JSONObject().put("ok", false).put("expired", true)));
        assertTrue(ExoRemoteClient.isApprovalExpiredOrMissing(new JSONObject().put("ok", false).put("found", false)));
        assertTrue(ExoRemoteClient.isApprovalExpiredOrMissing(new JSONObject().put("ok", false).put("httpCode", 404)));
        assertFalse(ExoRemoteClient.isApprovalExpiredOrMissing(new JSONObject().put("ok", true).put("found", true)));

        JSONObject approveBody = ExoRemoteClient.buildApprovePayload("apr-live-77", true, null);
        assertEquals("apr-live-77", approveBody.getString("approvalId"));
        assertEquals("approve", approveBody.getString("decision"));
        assertTrue(approveBody.getString("idempotencyKey").startsWith("apr:"));
        assertTrue(approveBody.getString("idempotencyKey").length() >= 36);
    }

    @Test
    public void dialogueRouteIncludesWorkspaceFallsBackOn404AndReverseRelayFixesWork() throws Exception {
        // 1. Reverse relay failure branch reads both outer & data fields + handoffTarget
        JSONObject nestedErr = new JSONObject()
                .put("ok", false)
                .put("status", 200)
                .put("data", new JSONObject()
                        .put("ok", false)
                        .put("status", "input_required")
                        .put("requestId", "req-rev-9")
                        .put("failureKind", "handoff_required")
                        .put("stepReached", "进入登录页")
                        .put("humanReason", "请完成扫码登录")
                        .put("approvalId", "")
                        .put("handoffTarget", new JSONObject().put("packageName", "com.example.auth")));
        ExoRemoteClient.DelegateResult parsedErr =
                ExoRemoteClient.parseReverseRelayResult("查询订单", "auto", false, nestedErr);
        assertNotNull(parsedErr);
        assertFalse(parsedErr.accepted);
        assertEquals("req-rev-9", parsedErr.requestId);
        assertEquals("handoff_required", parsedErr.failureKind);
        assertEquals("进入登录页", parsedErr.stepReached);
        assertEquals("请完成扫码登录", parsedErr.humanReason);
        assertEquals("com.example.auth", parsedErr.handoffPackage);

        // 2. /remote/replies reverse relay payload includes ?requestId=... in path
        JSONObject replyRelay = ExoRemoteClient.buildFetchRemoteReplyRelayPayload("req_xyz_123");
        assertEquals("GET", replyRelay.getString("method"));
        assertEquals("/remote/replies?requestId=req_xyz_123", replyRelay.getString("path"));
        assertEquals("req_xyz_123", replyRelay.getString("requestId"));

        // 3. /remote/dialogue GET path includes workspaceDir
        String dlgGetPath = ExoRemoteClient.buildRoleDialogueGetPath("@coordinator", "T-5", 30, "C:/work/demo");
        assertTrue(dlgGetPath.startsWith("/remote/dialogue?limit=30"));
        assertTrue(dlgGetPath.contains("target="));
        assertTrue(dlgGetPath.contains("ticketId=T-5"));
        assertTrue(dlgGetPath.contains("workspaceDir="));

        // 4. Live direct 404 on /remote/dialogue gracefully falls back to reverse relay
        Context ctx = createInMemoryPrefsContext();
        List<String> directPaths = Collections.synchronizedList(new ArrayList<>());
        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "654321"; }
            @Override public String getHubToken() { return "tok_rev_dlg"; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "dev_rev"; }
            @Override public String getDeviceName() { return "PhoneRev"; }
            @Override public JSONArray getCapabilities() { return new JSONArray(); }
            @Override public boolean isVirtualDisplayReady() { return false; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
        };
        MobileCompanionServer companion = new MobileCompanionServer(0, false, bridge);
        companion.start();

        try (ServerSocket direct404Server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread directThread = new Thread(() -> {
                while (!direct404Server.isClosed()) {
                    try (Socket sock = direct404Server.accept()) {
                        HttpReq req = readHttpReq(sock);
                        if (req == null) continue;
                        directPaths.add(req.requestLine);
                        writeJson(sock, 404, "{\"ok\":false,\"error\":\"not_found\"}");
                    } catch (Throwable ignored) {
                        if (direct404Server.isClosed()) break;
                    }
                }
            }, "test-direct-404");
            directThread.setDaemon(true);
            directThread.start();

            String compBase = "http://127.0.0.1:" + companion.getPort();
            Thread relayPoller = new Thread(() -> {
                long deadline = System.currentTimeMillis() + 5000L;
                while (System.currentTimeMillis() < deadline && companion.isAlive()) {
                    try {
                        HttpResp outbox = httpCall("GET", compBase + "/companion/outbox", "tok_rev_dlg", null);
                        JSONArray reqs = new JSONObject(outbox.body).optJSONArray("requests");
                        if (reqs != null && reqs.length() > 0) {
                            JSONObject item = reqs.getJSONObject(0);
                            String reqId = item.getString("reqId");
                            JSONObject payload = item.getJSONObject("payload");
                            JSONObject inboxBody = new JSONObject()
                                    .put("reqId", reqId)
                                    .put("ok", true)
                                    .put("status", 200)
                                    .put("data", new JSONObject()
                                            .put("ok", true)
                                            .put("echoPath", payload.optString("path", "")));
                            httpCall("POST", compBase + "/companion/inbox", "tok_rev_dlg", inboxBody.toString());
                            break;
                        }
                        Thread.sleep(50);
                    } catch (Throwable ignored) {}
                }
            }, "test-relay-poller");
            relayPoller.setDaemon(true);
            relayPoller.start();

            String hubUrl = "http://127.0.0.1:" + direct404Server.getLocalPort() + "/api/workbench-v2";
            ConfigManager.saveHubConfig(ctx, hubUrl, "tok_rev_dlg", "", "Desk");

            JSONObject res = ExoRemoteClient.sendRoleDialogue(ctx, "@coordinator", "检查构建", "", false);
            assertTrue("Expected reverse relay fallback to succeed on 404, got: " + res, res.optBoolean("ok", false));
            assertTrue(res.optBoolean("viaReverseRelay", false));
            assertEquals("/remote/dialogue", res.optString("echoPath", ""));
            assertFalse(directPaths.isEmpty());
            assertTrue(directPaths.get(0).contains("/api/workbench-v2/remote/dialogue"));
        } finally {
            companion.stop();
        }
    }

    @Test
    public void engineeringRemoteModeSeparationAndHonestPhotoWakeReceipt() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        // Default global contextMode is "life"
        assertEquals("life", ConfigManager.getExoContextMode(ctx));

        List<JSONObject> capturedPayloads = Collections.synchronizedList(new ArrayList<>());
        try (ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            AtomicInteger artifactMode = new AtomicInteger(1); // 1=atomic ok, 2=atomic wake failed
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket sock = server.accept()) {
                        HttpReq req = readHttpReq(sock);
                        if (req == null) continue;
                        if (req.body != null && req.body.trim().startsWith("{")) {
                            capturedPayloads.add(new JSONObject(req.body));
                        }
                        if (req.requestLine.contains("/remote/mobile/artifact")) {
                            int mode = artifactMode.get();
                            if (mode == 1) {
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("artifactPath", "/tmp/p1.jpg")
                                        .put("coordinatorWoken", true)
                                        .toString());
                            } else {
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("artifactPath", "/tmp/p2.jpg")
                                        .put("coordinatorWoken", false)
                                        .put("wakeError", "coordinator_busy")
                                        .toString());
                            }
                        } else {
                            writeJson(sock, 200, new JSONObject()
                                    .put("ok", true)
                                    .put("reply", "done")
                                    .put("pending", false)
                                    .toString());
                        }
                    } catch (Throwable ignored) {
                        if (server.isClosed()) break;
                    }
                }
            }, "test-eng-photo");
            t.setDaemon(true);
            t.start();

            String hubUrl = "http://127.0.0.1:" + server.getLocalPort() + "/api/workbench-v2";
            ConfigManager.saveHubConfig(ctx, hubUrl, "tok_eng_1", "C:/proj/app", "Desk");

            // Card 1 engineering remote command MUST force contextMode == "engineering"
            ExoRemoteClient.DelegateResult engRes = ExoRemoteClient.delegateEngineeringCommandToExo(
                    ctx, "跑一下单元测试", "s1", "工程");
            assertTrue(engRes.accepted);
            JSONObject engPayload = capturedPayloads.get(0);
            assertEquals("engineering", engPayload.getString("contextMode"));
            assertTrue(engPayload.getString("idempotencyKey").startsWith("cmd:"));

            // Home chat delegatePromptToExo stays "life"
            ExoRemoteClient.DelegateResult lifeRes = ExoRemoteClient.delegatePromptToExo(
                    ctx, "今天吃什么", false, "s2", "闲聊");
            assertTrue(lifeRes.accepted);
            JSONObject lifePayload = capturedPayloads.get(1);
            assertEquals("life", lifePayload.getString("contextMode"));

            // Photo atomic upload + wake success
            artifactMode.set(1);
            ExoRemoteClient.PhotoUploadWakeResult wakeOk = ExoRemoteClient.uploadPhotoAndWakeCoordinator(
                    ctx, "ZmFrZS1pbWc=", "手机现场拍照", "按草图改页面");
            assertTrue(wakeOk.uploadOk);
            assertTrue(wakeOk.coordinatorWoken);
            assertTrue(wakeOk.displayMessage.contains("并通知电脑助手"));
            JSONObject artPayload = capturedPayloads.get(2);
            assertEquals("C:/proj/app", artPayload.getString("workspaceDir"));
            assertTrue(artPayload.getBoolean("wakeCoordinator"));
            assertEquals("按草图改页面", artPayload.getString("wakeText"));
            assertTrue(artPayload.getString("idempotencyKey").startsWith("art:"));

            // Photo atomic upload succeeded but wakeCoordinator failed -> MUST be honest!
            artifactMode.set(2);
            ExoRemoteClient.PhotoUploadWakeResult wakeFail = ExoRemoteClient.uploadPhotoAndWakeCoordinator(
                    ctx, "ZmFrZS1pbWc=", "手机现场拍照", "再试一次");
            assertTrue(wakeFail.uploadOk);
            assertFalse(wakeFail.coordinatorWoken);
            assertEquals("coordinator_busy", wakeFail.wakeError);
            assertTrue(wakeFail.displayMessage.contains("暂未通知电脑助手"));
            assertFalse(wakeFail.displayMessage.contains("并通知电脑助手"));
        }

        // Legacy workbench without coordinatorWoken falls back to /remote/dialogue and checks ok strictly
        ExoRemoteClient.PhotoUploadWakeResult legacyFail = ExoRemoteClient.evaluatePhotoUploadWake(
                new JSONObject().put("ok", true).put("id", "art-old"),
                "prompt",
                () -> {
                    try {
                        return new JSONObject().put("ok", false).put("error", "dialogue_404").put("httpCode", 404);
                    } catch (Exception e) {
                        return new JSONObject();
                    }
                });
        assertTrue(legacyFail.uploadOk);
        assertFalse(legacyFail.coordinatorWoken);
        assertTrue(legacyFail.displayMessage.contains("暂未通知电脑助手"));
        assertTrue(legacyFail.displayMessage.contains("dialogue_404"));

        ExoRemoteClient.PhotoUploadWakeResult legacyOk = ExoRemoteClient.evaluatePhotoUploadWake(
                new JSONObject().put("ok", true).put("id", "art-old-2"),
                "prompt",
                () -> {
                    try {
                        return new JSONObject().put("ok", true);
                    } catch (Exception e) {
                        return new JSONObject();
                    }
                });
        assertTrue(legacyOk.uploadOk);
        assertTrue(legacyOk.coordinatorWoken);
        assertTrue(legacyOk.displayMessage.contains("并通知电脑助手"));
    }

    @Test
    public void bgActionAliasForcedScreenshotAndDeviceAssetCardZeroLeak() throws Exception {
        // bg_action alias -> bg_act_batch
        assertEquals("bg_act_batch", BgVirtualDisplayManager.normalizeOp("bg_action"));
        assertEquals("bg_act_batch", BgVirtualDisplayManager.normalizeOp("BG_ACTION"));

        // Forced screenshot even when page has readable text nodes
        JSONObject readableSnap = new JSONObject()
                .put("guardState", "normal")
                .put("nodeCount", 2)
                .put("nodes", new JSONArray()
                        .put(new JSONObject().put("text", "首页"))
                        .put(new JSONObject().put("text", "搜索")));
        assertFalse(BgVirtualDisplayManager.needsVisionFallback(readableSnap));

        JSONObject targetNoFlag = new JSONObject();
        BgVirtualDisplayManager.applyScreenshotOrVisionFallback(
                targetNoFlag, readableSnap, new JSONObject(), "ZmFrZS1qcGc=");
        assertFalse(targetNoFlag.has("imageJpegB64"));

        JSONObject targetIncludeShot = new JSONObject();
        BgVirtualDisplayManager.applyScreenshotOrVisionFallback(
                targetIncludeShot, readableSnap, new JSONObject().put("includeScreenshot", true), "ZmFrZS1qcGc=");
        assertEquals("ZmFrZS1qcGc=", targetIncludeShot.getString("imageJpegB64"));
        assertTrue(targetIncludeShot.getBoolean("screenshotAttached"));

        JSONObject targetRegPreview = new JSONObject();
        BgVirtualDisplayManager.applyScreenshotOrVisionFallback(
                targetRegPreview, readableSnap, new JSONObject().put("registerPreview", true), "ZmFrZS1qcGc=");
        assertEquals("ZmFrZS1qcGc=", targetRegPreview.getString("imageJpegB64"));

        // Payment blocked must never attach screenshot even with includeScreenshot=true
        JSONObject payBlockedSnap = new JSONObject().put("guardState", "payment_blocked").put("nodeCount", 1);
        JSONObject targetPay = new JSONObject();
        BgVirtualDisplayManager.applyScreenshotOrVisionFallback(
                targetPay, payBlockedSnap, new JSONObject().put("includeScreenshot", true), "ZmFrZS1qcGc=");
        assertFalse(targetPay.has("imageJpegB64"));

        // Manifest ops is JSONArray and MCP tools declare includeScreenshot + registerPreview
        JSONObject manifest = BgVirtualDisplayManager.buildCompanionManifest(null, 8953, new JSONArray());
        JSONArray opsArr = manifest.getJSONArray("ops");
        assertEquals(9, opsArr.length());
        assertEquals("mobile_search", opsArr.getJSONObject(0).getString("name"));
        assertTrue(manifest.getJSONObject("opsMap").has("bg_search"));
        assertTrue(manifest.getJSONObject("opsMap").has("bg_scroll_collect"));

        JSONArray mcpTools = MobileCompanionServer.buildMcpToolsList();
        for (int i = 0; i < mcpTools.length(); i++) {
            JSONObject tool = mcpTools.getJSONObject(i);
            String name = tool.getString("name");
            if ("mobile_search".equals(name) || "mobile_open".equals(name) || "mobile_act".equals(name)) {
                JSONObject props = tool.getJSONObject("inputSchema").getJSONObject("properties");
                assertTrue(name + " must expose includeScreenshot", props.has("includeScreenshot"));
                assertTrue(name + " must expose registerPreview", props.has("registerPreview"));
            }
        }

        // DeviceAssetCard.renderFilteredMarkdown must be private (LLM prompt only, zero UI leak)
        Method m = DeviceAssetCard.class.getDeclaredMethod("renderFilteredMarkdown", Context.class, String.class);
        assertTrue("renderFilteredMarkdown must be private to prevent UI Self-Blueprint leaks",
                Modifier.isPrivate(m.getModifiers()));
    }

    private static final class HttpReq {
        final String requestLine;
        final String body;
        HttpReq(String requestLine, String body) {
            this.requestLine = requestLine;
            this.body = body;
        }
    }

    private static HttpReq readHttpReq(Socket sock) throws Exception {
        sock.setSoTimeout(3000);
        InputStream is = sock.getInputStream();
        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
        int p3 = 0, p2 = 0, p1 = 0, b;
        while ((b = is.read()) != -1) {
            hdrBuf.write(b);
            if (p3 == '\r' && p2 == '\n' && p1 == '\r' && b == '\n') break;
            p3 = p2;
            p2 = p1;
            p1 = b;
        }
        String rawHeaders = new String(hdrBuf.toByteArray(), StandardCharsets.US_ASCII);
        String[] lines = rawHeaders.split("\\r\\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) return null;
        int contentLen = 0;
        for (int i = 1; i < lines.length; i++) {
            String low = lines[i].toLowerCase(Locale.ROOT);
            if (low.startsWith("content-length:")) {
                contentLen = Integer.parseInt(lines[i].substring("content-length:".length()).trim());
            }
        }
        String body = "";
        if (contentLen > 0) {
            byte[] buf = new byte[contentLen];
            int total = 0;
            while (total < contentLen) {
                int n = is.read(buf, total, contentLen - total);
                if (n < 0) break;
                total += n;
            }
            body = new String(buf, 0, total, StandardCharsets.UTF_8);
        }
        return new HttpReq(lines[0], body);
    }

    private static void writeJson(Socket sock, int status, String json) throws Exception {
        byte[] respBytes = json.getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK" : (status == 404 ? "Not Found" : "Error");
        String hdr = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + respBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream os = sock.getOutputStream();
        os.write(hdr.getBytes(StandardCharsets.US_ASCII));
        os.write(respBytes);
        os.flush();
    }

    private static final class HttpResp {
        final int code;
        final String body;
        HttpResp(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResp httpCall(String method, String urlStr, String bearer, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(4000);
            if (bearer != null && !bearer.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
            }
            return new HttpResp(code, sb.toString());
        } finally {
            conn.disconnect();
        }
    }

    private static void deleteDirQuietly(File dir) {
        if (dir == null || !dir.exists()) return;
        try (Stream<Path> walk = Files.walk(dir.toPath())) {
            walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    private static Context createInMemoryPrefsContext() {
        return createInMemoryPrefsContext(null);
    }

    private static Context createInMemoryPrefsContext(final File filesDir) {
        final Map<String, Object> store = new ConcurrentHashMap<>();
        final SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getString".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof String ? (String) v : (String) args[1];
                    } else if ("getBoolean".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Boolean ? (Boolean) v : (Boolean) args[1];
                    } else if ("getInt".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Integer ? (Integer) v : (Integer) args[1];
                    } else if ("getLong".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Long ? (Long) v : (Long) args[1];
                    } else if ("getFloat".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Float ? (Float) v : (Float) args[1];
                    } else if ("getStringSet".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Set ? (Set<?>) v : (Set<?>) args[1];
                    } else if ("contains".equals(name)) {
                        return store.containsKey(args[0]);
                    } else if ("getAll".equals(name)) {
                        return new HashMap<>(store);
                    } else if ("edit".equals(name)) {
                        final Map<String, Object> pending = new HashMap<>();
                        final Set<String> removals = new HashSet<>();
                        final boolean[] clearFlag = {false};
                        return Proxy.newProxyInstance(
                                SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class},
                                (ep, em, ea) -> {
                                    String en = em.getName();
                                    if ("putString".equals(en) || "putBoolean".equals(en)
                                            || "putInt".equals(en) || "putLong".equals(en)
                                            || "putFloat".equals(en) || "putStringSet".equals(en)) {
                                        if (ea[1] == null) {
                                            removals.add((String) ea[0]);
                                            pending.remove(ea[0]);
                                        } else {
                                            pending.put((String) ea[0], ea[1]);
                                            removals.remove(ea[0]);
                                        }
                                        return ep;
                                    } else if ("remove".equals(en)) {
                                        removals.add((String) ea[0]);
                                        pending.remove(ea[0]);
                                        return ep;
                                    } else if ("clear".equals(en)) {
                                        clearFlag[0] = true;
                                        pending.clear();
                                        removals.clear();
                                        return ep;
                                    } else if ("apply".equals(en) || "commit".equals(en)) {
                                        if (clearFlag[0]) store.clear();
                                        for (String r : removals) store.remove(r);
                                        store.putAll(pending);
                                        return "commit".equals(en) ? Boolean.TRUE : null;
                                    }
                                    return null;
                                });
                    }
                    return null;
                });
        return new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return filesDir != null ? filesDir : super.getFilesDir(); }
        };
    }
}
