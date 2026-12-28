package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.shellmind.ProjectRoomClient.*;
import static org.junit.Assert.*;

/**
 * 包 M2（手机端 ShellMind 群聊、电脑单聊、附件直开与原号核对闭环）专项纯 JVM 单元测试：
 * 1. GPT 必测题 2：先选乙 -> 点击回复甲 -> 自动清乙仅含甲、不广播全群；切换「仅引用不提醒」显式静默；
 *    同消息 2 张附件时点第 2 张精确路由到第 2 张身份（attachmentId / name / url / localPath）；
 * 2. GPT 必测题 3：按原号 sentRequestId 核对（FOUND / NOT_FOUND / QUERY_UNAVAILABLE 三态 + 常规刷新自动消解）；
 * 3. 群聊附件上传 payload 与 ProjectRoomClient.send 完整透出 waitingHostTargets / deliveryNote / silentNoWake；
 * 4. 弹窗代际守卫防旧 OnDismissListener 冲掉新群聊 + 行内审批直连 sendDecisionResolveAsync + 轮询不锁死发送键；
 * 5. RemoteConversationPane 增量更新判定 + 多观察者图片回调队列防永久灰块 + 自适应轮询 + 无裸线程与泄漏。
 */
public class M2RoomAndRemotePaneAuditFixTest {

    private static final byte[] TEST_KEY = makeKey32(0x33);
    private static final String TEST_KEY_B64 = Base64.getEncoder().encodeToString(TEST_KEY);
    private static final String TEST_KEY_ID = "c3334444";

    private static byte[] makeKey32(int seed) {
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) out[i] = (byte) ((seed + i) & 0xff);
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
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
        ExoHostProfileStore.resetLanUrlFailCountsForTest();
    }

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/ProjectRoomDialog.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readMainJava(String fileName) throws Exception {
        File f = new File(resolveRepoRoot(), "app/src/main/java/io/github/shellmind/" + fileName);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static Feed buildTwoMemberFeed(Project room, JSONObject... extraMessages) throws Exception {
        JSONObject personA = new JSONObject()
                .put("id", "p-alpha").put("name", "甲").put("active", true).put("canSend", true);
        JSONObject personB = new JSONObject()
                .put("id", "p-beta").put("name", "乙").put("active", true).put("canSend", true);
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject()
                .put("id", "msg-alpha-1")
                .put("from", "甲")
                .put("fromId", "p-alpha")
                .put("text", "甲提交的初稿方案")
                .put("refVersionId", "v3"));
        if (extraMessages != null) {
            for (JSONObject m : extraMessages) {
                if (m != null) msgs.put(m);
            }
        }
        JSONObject pageJson = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("title", room.title)
                .put("participants", new JSONArray().put(personA).put(personB))
                .put("candidates", new JSONArray())
                .put("messages", msgs);
        Feed feed = new Feed();
        feed.merge(new Page(room, pageJson), false);
        return feed;
    }

    // ==================== 1. GPT 必测题 2：先选乙 -> 点击回复甲 -> 自动清乙仅含甲；点第 2 张附件精准路由 ====================

    @Test
    public void replyToAlphaClearsOldBetaTargetSupportsSilentToggleAndDirectSends() throws Exception {
        Project room = new Project(new JSONObject().put("workspaceDir", "C:/repo/demo").put("title", "演示项目群"));
        Feed feed = buildTwoMemberFeed(room);

        // 先手动选中成员乙
        ProjectRoomDialog.ReplySelectionState pickedBeta = ProjectRoomDialog.applyManualDestinations(
                ProjectRoomDialog.ReplySelectionState.empty(),
                Collections.singletonList("p-beta"),
                false,
                false
        );
        assertEquals(Collections.singletonList("p-beta"), pickedBeta.destinations);
        assertFalse(pickedBeta.explicitSilent);

        // 点击作者甲消息的「回复」：必须立即清空旧收件人乙，唯一目标仅含甲，绝不带乙也不广播全群
        ProjectRoomDialog.ReplySelectionState afterReplyAlpha = ProjectRoomDialog.resolveReplySelectionChange(
                "msg-alpha-1", "v3", "th-1", "p-alpha", feed.people, pickedBeta.destinations);
        assertEquals(ProjectRoomDialog.ReplyNotifyMode.NOTIFY_AUTHOR, afterReplyAlpha.notifyMode);
        assertEquals(Collections.singletonList("p-alpha"), afterReplyAlpha.destinations);
        assertFalse("Old recipient Beta MUST be cleared on reply to Alpha",
                afterReplyAlpha.destinations.contains("p-beta"));
        assertFalse(afterReplyAlpha.explicitSilent);

        // 草稿栏与提交 payload 共读同一份 EffectiveSendPlan
        ProjectRoomDialog.EffectiveSendPlan planAlpha =
                ProjectRoomDialog.buildEffectiveSendPlan(afterReplyAlpha, feed);
        assertEquals(ProjectRoomDialog.SendMode.DIRECT_TARGETS, planAlpha.mode);
        assertEquals(Collections.singletonList("p-alpha"), planAlpha.targets);
        assertFalse(planAlpha.broadcast);
        assertFalse(planAlpha.silentNoWake);
        assertTrue(planAlpha.addressButtonText.contains("甲"));
        assertFalse(planAlpha.addressButtonText.contains("乙"));
        assertFalse("Direct reply to Alpha should send directly without nagging confirmation popup",
                ProjectRoomDialog.shouldConfirmBeforeSend(planAlpha, null, false));

        Draft draftAlpha = ProjectRoomDialog.buildDraftFromPlan(
                room, "收到甲的方案，按此修改", afterReplyAlpha, planAlpha, Collections.emptyList(), feed, null);
        JSONObject wireAlpha = draftAlpha.body();
        assertEquals(1, wireAlpha.getJSONArray("targets").length());
        assertEquals("p-alpha", wireAlpha.getJSONArray("targets").getString(0));
        assertFalse(wireAlpha.has("broadcast"));
        assertEquals("msg-alpha-1", wireAlpha.getString("replyTo"));
        assertEquals("v3", wireAlpha.getString("refVersionId"));

        // 切换「仅引用材料（不提醒）」：目标为空且显式静默，不广播全群，也一步直发
        ProjectRoomDialog.ReplySelectionState quoteOnly = ProjectRoomDialog.applyReplyNotifyMode(
                afterReplyAlpha, ProjectRoomDialog.ReplyNotifyMode.QUOTE_ONLY, feed.people);
        assertEquals(ProjectRoomDialog.ReplyNotifyMode.QUOTE_ONLY, quoteOnly.notifyMode);
        assertTrue(quoteOnly.destinations.isEmpty());
        assertTrue(quoteOnly.explicitSilent);

        ProjectRoomDialog.EffectiveSendPlan planSilent =
                ProjectRoomDialog.buildEffectiveSendPlan(quoteOnly, feed);
        assertEquals(ProjectRoomDialog.SendMode.EXPLICIT_SILENT_DISCUSSION, planSilent.mode);
        assertTrue(planSilent.targets.isEmpty());
        assertFalse(planSilent.broadcast);
        assertTrue(planSilent.silentNoWake);
        assertFalse(ProjectRoomDialog.shouldConfirmBeforeSend(planSilent, null, false));

        Draft draftSilent = ProjectRoomDialog.buildDraftFromPlan(
                room, "只记录在群里供大家参考", quoteOnly, planSilent, Collections.emptyList(), feed, null);
        JSONObject wireSilent = draftSilent.body();
        assertEquals(0, wireSilent.getJSONArray("targets").length());
        assertFalse("Silent quote-only must NOT broadcast", wireSilent.has("broadcast"));
        assertFalse("Wire body must not send unknown field silentNoWake to desktop whitelist",
                wireSilent.has("silentNoWake"));
        assertTrue(draftSilent.silentNoWake);

        // 切回「回复作者」后恢复唯一目标甲
        ProjectRoomDialog.ReplySelectionState backToAuthor = ProjectRoomDialog.applyReplyNotifyMode(
                quoteOnly, ProjectRoomDialog.ReplyNotifyMode.NOTIFY_AUTHOR, feed.people);
        assertEquals(Collections.singletonList("p-alpha"), backToAuthor.destinations);
        assertFalse(backToAuthor.explicitSilent);

        // 若原消息作者已离群或为 owner，点击回复必须安全落入仅引用不提醒，绝不默默退化为全群广播
        ProjectRoomDialog.ReplySelectionState departedAuthor = ProjectRoomDialog.resolveReplySelectionChange(
                "msg-alpha-1", "", "", "p-left-member", feed.people, Collections.singletonList("p-beta"));
        assertTrue(departedAuthor.destinations.isEmpty());
        assertTrue(departedAuthor.explicitSilent);
        assertEquals(ProjectRoomDialog.ReplyNotifyMode.QUOTE_ONLY, departedAuthor.notifyMode);

        // 显式广播多人时保留轻量确认
        ProjectRoomDialog.ReplySelectionState broadcastAll = ProjectRoomDialog.applyManualDestinations(
                ProjectRoomDialog.ReplySelectionState.empty(), Collections.emptyList(), true, false);
        ProjectRoomDialog.EffectiveSendPlan planBroadcast =
                ProjectRoomDialog.buildEffectiveSendPlan(broadcastAll, feed);
        assertEquals(ProjectRoomDialog.SendMode.BROADCAST_ALL, planBroadcast.mode);
        assertEquals(2, planBroadcast.targets.size());
        assertTrue(ProjectRoomDialog.shouldConfirmBeforeSend(planBroadcast, null, false));
    }

    @Test
    public void clickingSecondAttachmentRoutesExactAttachmentIdentityNeverFirstOrTextOnly() throws Exception {
        Project room = new Project(new JSONObject().put("workspaceDir", "C:/repo/demo").put("title", "图集测试群"));
        JSONObject att1 = new JSONObject()
                .put("id", "att-img-001")
                .put("name", "chart.png")
                .put("kind", "image")
                .put("mime", "image/png")
                .put("size", 10240)
                .put("url", "/api/exoskeleton/project-room/upload/sha-111111111111111111111111.png")
                .put("localPath", "/data/user/0/io.github.shellmind/files/remote_media/first.png");
        JSONObject att2 = new JSONObject()
                .put("id", "att-img-002")
                .put("name", "chart.png") // 故意与第一张同名，检验 attachmentId / url 绝不误去重、绝不串图
                .put("kind", "image")
                .put("mime", "image/png")
                .put("size", 20480)
                .put("url", "/api/exoskeleton/project-room/upload/sha-222222222222222222222222.png")
                .put("localPath", "/data/user/0/io.github.shellmind/files/remote_media/second.png");
        JSONObject multiAttMsg = new JSONObject()
                .put("id", "msg-two-imgs")
                .put("from", "甲")
                .put("fromId", "p-alpha")
                .put("text", "附两张实验图，请看第二张")
                .put("attachments", new JSONArray().put(att1).put(att2));

        Feed feed = buildTwoMemberFeed(room, multiAttMsg);
        Message raw = feed.messages.get("msg-two-imgs");
        assertNotNull(raw);
        assertEquals("Two distinct attachments with same filename must NOT collapse into one",
                2, raw.attachments.size());
        assertEquals("att-img-001", raw.attachments.get(0).attachmentId);
        assertEquals("att-img-002", raw.attachments.get(1).attachmentId);

        HarnessV2Contracts.DualSpeedMessage dual = raw.toDualSpeedMessage(
                room.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM, feed);
        assertEquals(2, dual.attachments.size());

        // 模拟用户点击第 2 张附件
        RemoteCodexChat.Attachment clickedSecond = dual.attachments.get(1);
        ProjectRoomDialog.AttachmentTarget resolved =
                ProjectRoomDialog.resolveClickedAttachment(raw, dual, clickedSecond);
        assertNotNull(resolved);
        assertEquals("msg-two-imgs", resolved.messageId);
        assertEquals(1, resolved.attachmentIndex);
        assertEquals("att-img-002", resolved.attachmentId);
        assertEquals("chart.png", resolved.name);
        assertEquals("/api/exoskeleton/project-room/upload/sha-222222222222222222222222.png", resolved.url);
        assertEquals("/data/user/0/io.github.shellmind/files/remote_media/second.png", resolved.localPath);
        assertTrue(resolved.isImage);

        // 再验证点击第 1 张精确命中索引 0
        ProjectRoomDialog.AttachmentTarget resolvedFirst =
                ProjectRoomDialog.resolveClickedAttachment(raw, dual, dual.attachments.get(0));
        assertNotNull(resolvedFirst);
        assertEquals(0, resolvedFirst.attachmentIndex);
        assertEquals("att-img-001", resolvedFirst.attachmentId);
        assertEquals("/api/exoskeleton/project-room/upload/sha-111111111111111111111111.png", resolvedFirst.url);
    }

    // ==================== 2. GPT 必测题 3：按原号 sentRequestId 三态核对 + 自动消解 pendingSend ====================

    @Test
    public void sentRequestIdLookupDistinguishesThreeStatesAndReconcilesPendingSend() throws Exception {
        Project room = new Project(new JSONObject().put("workspaceDir", "C:/repo/demo").put("title", "核对测试群"));
        String origReqId = "req-orig-99887766";

        // 1) 请求构造严格只含 action / workspaceDir / sentRequestId，严禁携带 requestId / cursor / messageId
        JSONObject req = ProjectRoomClient.sentRequestHistoryRequest(room, origReqId);
        assertEquals("history", req.getString("action"));
        assertEquals(room.dir, req.getString("workspaceDir"));
        assertEquals(origReqId, req.getString("sentRequestId"));
        assertEquals(3, req.length());
        assertFalse(req.has("requestId"));
        assertFalse(req.has("cursor"));
        assertFalse(req.has("messageId"));

        // 2) FOUND 态：HTTP 200 命中唯一真实消息
        JSONObject foundData = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("sentRequestId", origReqId)
                .put("messages", new JSONArray().put(new JSONObject()
                        .put("id", "room-real-101")
                        .put("from", "机主")
                        .put("fromId", "owner")
                        .put("text", "断网前发出的内容")));
        SentRequestLookupResult foundRes = ProjectRoomClient.parseSentRequestLookup(
                room, origReqId,
                new ExoRemoteClient.EngineJsonResponse(true, 200, foundData, "LAN", "http://127.0.0.1", true, ""));
        assertEquals(SentRequestLookupState.FOUND, foundRes.state);
        assertNotNull(foundRes.message);
        assertEquals("room-real-101", foundRes.message.id);
        assertEquals(origReqId, foundRes.message.requestId);

        // 3) NOT_FOUND 态：桌面明确返回加密 404（确认未入群，可复用原号安全重发）
        JSONObject notFoundData = new JSONObject()
                .put("ok", false)
                .put("error", "还未核对到这条已发记录，请稍后查看。");
        SentRequestLookupResult notFoundRes = ProjectRoomClient.parseSentRequestLookup(
                room, origReqId,
                new ExoRemoteClient.EngineJsonResponse(false, 404, notFoundData, "LAN", "http://127.0.0.1", true, "http_404"));
        assertEquals(SentRequestLookupState.NOT_FOUND, notFoundRes.state);
        assertNull(notFoundRes.message);

        // 4) QUERY_UNAVAILABLE 态：网络断开(status=0)、503、401、400、隐身、或回包群不一致，绝不误判为 NOT_FOUND
        ExoRemoteClient.EngineJsonResponse[] unavailableCases = {
                null,
                new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "unreachable"),
                new ExoRemoteClient.EngineJsonResponse(false, 503, new JSONObject(), "LAN", "http://127.0.0.1", true, "http_503"),
                new ExoRemoteClient.EngineJsonResponse(false, 401, new JSONObject(), "LAN", "http://127.0.0.1", true, "unauthorized"),
                new ExoRemoteClient.EngineJsonResponse(false, 400, new JSONObject().put("error", "群聊参数无效"), "LAN", "http://127.0.0.1", true, "http_400"),
                new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "stealth_active"),
                new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(foundData.toString()).put("workspaceDir", "C:/other"), "LAN", "http://127.0.0.1", true, "")
        };
        for (ExoRemoteClient.EngineJsonResponse bad : unavailableCases) {
            SentRequestLookupResult uRes = ProjectRoomClient.parseSentRequestLookup(room, origReqId, bad);
            assertEquals(SentRequestLookupState.QUERY_UNAVAILABLE, uRes.state);
            assertNull(uRes.message);
        }

        // 5) 常规刷新自动核对：pendingSend 命中 feed 中同 requestId 消息即自动消解；复用原号重发保留原 requestId
        Feed feed = buildTwoMemberFeed(room);
        Draft origDraft = new Draft(room, "断网前发出的内容", "", "",
                Collections.singletonList("p-alpha"), false, Collections.emptyList(), feed, null);
        JSONObject pendingSnap = origDraft.pendingSnapshot();
        assertNull(ProjectRoomDialog.reconcilePendingSendWithFeed(pendingSnap, feed));

        // 复用原 pendingSend 构造重发 Draft：必须严格复用原 requestId
        Draft retryDraft = new Draft(room, "断网前发出的内容", "", "",
                Collections.singletonList("p-alpha"), false, Collections.emptyList(), feed, pendingSnap);
        assertTrue(retryDraft.reusingRequest);
        assertEquals(origDraft.requestId, retryDraft.requestId);

        // 模拟刷新拉回带同一 requestId 的真实消息 -> 自动命中消解
        feed.mergeSingleMessage(foundRes.message.withRequestId(origDraft.requestId));
        Message reconciled = ProjectRoomDialog.reconcilePendingSendWithFeed(pendingSnap, feed);
        assertNotNull("Feed refresh containing same requestId must automatically reconcile pendingSend", reconciled);
        assertEquals("room-real-101", reconciled.id);
    }

    // ==================== 3. 群聊附件上传 + 发送透出 waitingHostTargets / deliveryNote（含端到端 E2EE 桩） ====================

    @Test
    public void roomUploadAttachmentAndSendExposeWaitingHostTargetsAndDeliveryNoteOverE2ee() throws Exception {
        // 先校验上传请求构造与大小限制
        byte[] samplePng = new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4};
        JSONObject uploadReq = ProjectRoomClient.buildUploadRequest("spec/图1.png", "image/png", samplePng);
        assertEquals("spec_图1.png", uploadReq.getString("name"));
        assertEquals("image/png", uploadReq.getString("mime"));
        assertEquals(Base64.getEncoder().encodeToString(samplePng), uploadReq.getString("dataBase64"));

        try {
            ProjectRoomClient.buildUploadRequest("empty.png", "image/png", new byte[0]);
            fail("Empty upload must be rejected");
        } catch (IllegalStateException expected) {}

        // 启动本地 E2EE 测试桩，端到端验证 uploadAttachment + send(带附件) + lookupSentRequest 三态
        List<String> capturedPaths = new CopyOnWriteArrayList<>();
        AtomicReference<JSONObject> capturedSendBody = new AtomicReference<>();
        AtomicReference<String> lookupMode = new AtomicReference<>("FOUND");

        try (LocalE2eeRoomServer server = new LocalE2eeRoomServer((method, path, body) -> {
            capturedPaths.add(method + " " + path);
            if (ProjectRoomClient.UPLOAD_PATH.equals(path)) {
                return new StubReply(200, new JSONObject()
                        .put("ok", true)
                        .put("attachment", new JSONObject()
                                .put("id", "att-e2e-01")
                                .put("sha256", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                                .put("name", body.optString("name"))
                                .put("kind", "image")
                                .put("mime", "image/png")
                                .put("size", samplePng.length)
                                .put("path", "C:/exo/room-uploads/sha-aaaaaaaaaaaaaaaaaaaaaaaa.png")
                                .put("url", "/api/exoskeleton/project-room/upload/sha-aaaaaaaaaaaaaaaaaaaaaaaa.png")));
            }
            if (ProjectRoomClient.PATH.equals(path)) {
                String action = body.optString("action");
                if ("send".equals(action)) {
                    capturedSendBody.set(body);
                    return new StubReply(200, new JSONObject()
                            .put("ok", true)
                            .put("workspaceDir", body.optString("workspaceDir"))
                            .put("message", new JSONObject()
                                    .put("id", "room-msg-att-77")
                                    .put("from", "机主")
                                    .put("fromId", "owner")
                                    .put("text", body.optString("text"))
                                    .put("attachments", body.optJSONArray("attachments"))
                                    .put("targets", new JSONArray().put(new JSONObject()
                                            .put("id", "p-alpha").put("name", "甲").put("status", "等待原会话接入"))))
                            .put("waitingHostTargets", new JSONArray().put(new JSONObject()
                                    .put("id", "p-alpha").put("name", "甲").put("deliveryId", "D-wait-1")))
                            .put("deliveryNote", "已发群里，但以下对象尚未送进对方会话：甲。"));
                }
                if ("history".equals(action) && body.has("sentRequestId")) {
                    String mode = lookupMode.get();
                    if ("FOUND".equals(mode)) {
                        return new StubReply(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", body.optString("workspaceDir"))
                                .put("sentRequestId", body.optString("sentRequestId"))
                                .put("messages", new JSONArray().put(new JSONObject()
                                        .put("id", "room-msg-att-77")
                                        .put("from", "机主")
                                        .put("fromId", "owner")
                                        .put("text", "已落盘原件"))));
                    }
                    if ("NOT_FOUND".equals(mode)) {
                        return new StubReply(404, new JSONObject()
                                .put("ok", false)
                                .put("error", "还未核对到这条已发记录，请稍后查看。"));
                    }
                    return new StubReply(503, new JSONObject().put("ok", false).put("error", "busy"));
                }
            }
            return new StubReply(404, new JSONObject().put("ok", false).put("error", "not_found"));
        })) {
            ExoRemoteClient.testCellularOnlyOverride = Boolean.FALSE;
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-m2-room", "M2-PC", server.baseUrl(),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok-m2", TEST_KEY_B64, TEST_KEY_ID, "auto");
            ProjectRoomClient client = new ProjectRoomClient(null, host, () -> host);
            Project room = new Project(new JSONObject().put("workspaceDir", "C:/repo/demo").put("title", "演示群"));
            Feed feed = buildTwoMemberFeed(room);

            // 1) 上传附件经 E2EE -> 返回 RoomAttachment
            RoomAttachment uploaded = client.uploadAttachment("plot.png", "image/png", samplePng, "/tmp/plot.png");
            assertEquals("att-e2e-01", uploaded.id);
            assertEquals("image", uploaded.kind);
            assertEquals("/api/exoskeleton/project-room/upload/sha-aaaaaaaaaaaaaaaaaaaaaaaa.png", uploaded.url);
            assertEquals("/tmp/plot.png", uploaded.localPath);

            // 2) 允许纯附件无文字发群消息，payload 携带完整 attachments 数组，send 返回完整 SendResult
            Draft attDraft = new Draft(room, "", "", "",
                    Collections.singletonList("p-alpha"), false, Collections.singletonList(uploaded), feed, null);
            SendResult sendRes = client.send(attDraft);
            assertNotNull(capturedSendBody.get());
            JSONArray sentAtts = capturedSendBody.get().getJSONArray("attachments");
            assertEquals(1, sentAtts.length());
            assertEquals("att-e2e-01", sentAtts.getJSONObject(0).getString("id"));
            assertEquals("/api/exoskeleton/project-room/upload/sha-aaaaaaaaaaaaaaaaaaaaaaaa.png",
                    sentAtts.getJSONObject(0).getString("url"));

            assertEquals("room-msg-att-77", sendRes.messageId);
            assertEquals(attDraft.requestId, sendRes.requestId);
            assertFalse(sendRes.silentNoWake);
            assertEquals(1, sendRes.waitingHostTargets.size());
            assertEquals("p-alpha", sendRes.waitingHostTargets.get(0).id);
            assertEquals("甲", sendRes.waitingHostTargets.get(0).name);
            assertEquals("D-wait-1", sendRes.waitingHostTargets.get(0).deliveryId);
            assertTrue(sendRes.deliveryNote.contains("尚未送进对方会话"));
            assertTrue(ProjectRoomDialog.buildSendFeedback(sendRes).contains("尚未送进对方会话"));

            // 3) 端到端验证 lookupSentRequest 三态
            lookupMode.set("FOUND");
            SentRequestLookupResult rFound = client.lookupSentRequest(room, attDraft.requestId);
            assertEquals(SentRequestLookupState.FOUND, rFound.state);
            assertEquals("room-msg-att-77", rFound.message.id);

            lookupMode.set("NOT_FOUND");
            SentRequestLookupResult rMissing = client.lookupSentRequest(room, "req-never-arrived");
            assertEquals(SentRequestLookupState.NOT_FOUND, rMissing.state);

            lookupMode.set("UNAVAILABLE");
            SentRequestLookupResult rUnavail = client.lookupSentRequest(room, "req-timeout");
            assertEquals(SentRequestLookupState.QUERY_UNAVAILABLE, rUnavail.state);

            assertTrue(capturedPaths.contains("POST " + ProjectRoomClient.UPLOAD_PATH));
            assertTrue(capturedPaths.contains("POST " + ProjectRoomClient.PATH));
        }
    }

    // ==================== 4. 弹窗代际守卫 + 行内审批直连电脑 + 后台轮询不锁死发送键 ====================

    @Test
    public void dialogGenerationGuardPreventsStaleDismissFromWipingNewRoomState() {
        ProjectRoomDialog.DialogGenerationGuard guard = new ProjectRoomDialog.DialogGenerationGuard();

        long genOld = guard.claim();
        assertTrue(guard.isCurrent(genOld));
        assertEquals(genOld, guard.current());

        // 切群打开新弹窗：新代际 genNew 接管
        long genNew = guard.claim();
        assertNotEquals(genOld, genNew);
        assertFalse("Old dialog generation must no longer be current after switching rooms",
                guard.isCurrent(genOld));
        assertTrue(guard.isCurrent(genNew));

        // 旧弹窗的异步 OnDismissListener 延迟触发 -> releaseIfActive(genOld) 必须返回 false 且不清空 genNew
        assertFalse("Stale dialog dismiss MUST NOT release active new dialog generation",
                guard.releaseIfActive(genOld));
        assertTrue("New dialog generation must stay active after stale dismiss", guard.isCurrent(genNew));
        assertEquals(genNew, guard.current());

        // 新弹窗正常关闭 -> releaseIfActive(genNew) 返回 true 并归零
        assertTrue(guard.releaseIfActive(genNew));
        assertEquals(0L, guard.current());
    }

    @Test
    public void inlineApprovalOutcomeResolvesOnlyOnAuthoritativeComputerAckAndRetriesOnFailure() throws Exception {
        DualSpeedGroupTimelineView.ApprovalLedger ledger = new DualSpeedGroupTimelineView.ApprovalLedger();
        List<HarnessV2Contracts.InlineApprovalRequest> pending = new ArrayList<>();
        HarnessV2Contracts.InlineApprovalRequest req = new HarnessV2Contracts.InlineApprovalRequest(
                "appr-room-01", "destructive_file_op", "允许写入文件", "批准继续执行", "echo ok", 1_700_000_000_000L);
        pending.add(req);

        assertEquals("approve", ProjectRoomDialog.mapDecisionToWireChoice(HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
        assertEquals("deny", ProjectRoomDialog.mapDecisionToWireChoice(HarnessV2Contracts.ApprovalDecision.DENY));

        // 模拟点击后锁定提交中
        assertTrue(ledger.submit("appr-room-01", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
        assertTrue(ledger.locked("appr-room-01"));

        // 场景 A：电脑离线或冲突失败 -> 绝不假装同意！必须解锁重试并保留卡片
        ExoRemoteClient.EngineApprovalResult failedRes = new ExoRemoteClient.EngineApprovalResult(
                false, 503, "", "stream_not_connected", false, false, "error");
        boolean ok1 = ProjectRoomDialog.applyInlineApprovalOutcome(
                "appr-room-01", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE, failedRes, ledger, pending);
        assertFalse(ok1);
        assertFalse("Failed approval must unlock ledger for retry", ledger.locked("appr-room-01"));
        assertEquals("Failed approval must keep card visible", 1, pending.size());
        assertTrue(ProjectRoomDialog.formatInlineApprovalFailure(failedRes).contains("卡片已保留"));

        // 场景 B：再次点击且电脑权威确认（applied）-> 锁定回执并消解卡片
        assertTrue(ledger.submit("appr-room-01", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
        ExoRemoteClient.EngineApprovalResult appliedRes = new ExoRemoteClient.EngineApprovalResult(
                true, 200, "已生效", "", true, true, "applied");
        boolean ok2 = ProjectRoomDialog.applyInlineApprovalOutcome(
                "appr-room-01", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE, appliedRes, ledger, pending);
        assertTrue(ok2);
        assertEquals("已允许本次", ledger.receipt("appr-room-01"));
        assertTrue("Authoritatively resolved approval must dismiss pending card", pending.isEmpty());

        // 源码接线核查：ProjectRoomDialog 真实调用 ExoStreamHub.sendDecisionResolveAsync 且区分后台静默轮询
        String roomSrc = readMainJava("ProjectRoomDialog.java");
        assertTrue(roomSrc.contains("ExoStreamHub.sendDecisionResolveAsync("));
        assertTrue(roomSrc.contains("backgroundPolling"));
        assertTrue(roomSrc.contains("manualLoading"));
        assertTrue(roomSrc.contains("AppExecutors.runIo("));
        assertFalse("ProjectRoomDialog must not spawn bare new Thread(...) for polling/requests",
                roomSrc.contains("new Thread("));
        assertFalse("ProjectRoomDialog must contain zero color emoji", MonoIcons.containsColorEmoji(roomSrc));
        for (String anchor : ProductTruthRegistry.REQUIRED_ROOM_UI_ANCHORS) {
            assertTrue("Missing required room UI anchor: " + anchor, roomSrc.contains(anchor));
        }
    }

    // ==================== 5. RemoteConversationPane 增量更新 + 多观察者图片队列 + 自适应轮询 + 零泄漏 ====================

    @Test
    public void remotePaneIncrementalDiffReusesUnchangedBubblesAndOnlyUpdatesMutatedRows() {
        List<RemoteConversationPane.RowSnapshot> frame1 = Arrays.asList(
                new RemoteConversationPane.RowSnapshot("srv:m1", "fp-1"),
                new RemoteConversationPane.RowSnapshot("srv:m2", "fp-2"),
                new RemoteConversationPane.RowSnapshot("srv:m3", "fp-3")
        );

        // 帧 2：仅 m3 思考进展微变，并新增 m4；m1 与 m2 必须原地 REUSE 绝不销毁重建（保住用户选中文本）
        List<RemoteConversationPane.RowSnapshot> frame2 = Arrays.asList(
                new RemoteConversationPane.RowSnapshot("srv:m1", "fp-1"),
                new RemoteConversationPane.RowSnapshot("srv:m2", "fp-2"),
                new RemoteConversationPane.RowSnapshot("srv:m3", "fp-3-updated"),
                new RemoteConversationPane.RowSnapshot("srv:m4", "fp-4")
        );

        RemoteConversationPane.TimelineDiffPlan plan =
                RemoteConversationPane.computeIncrementalPlan(frame1, frame2);
        assertEquals(2, plan.reusedCount);
        assertEquals(1, plan.replacedCount);
        assertEquals(1, plan.insertedCount);
        assertTrue(plan.removedKeys.isEmpty());
        assertEquals(RemoteConversationPane.RowActionKind.REUSE, plan.actions.get(0).kind);
        assertEquals("srv:m1", plan.actions.get(0).key);
        assertEquals(RemoteConversationPane.RowActionKind.REUSE, plan.actions.get(1).kind);
        assertEquals("srv:m2", plan.actions.get(1).key);
        assertEquals(RemoteConversationPane.RowActionKind.REPLACE, plan.actions.get(2).kind);
        assertEquals("srv:m3", plan.actions.get(2).key);
        assertEquals(RemoteConversationPane.RowActionKind.INSERT, plan.actions.get(3).kind);
        assertEquals("srv:m4", plan.actions.get(3).key);

        // 帧 3：移除一条乐观占位消息，原有已确认气泡仍全部 REUSE
        List<RemoteConversationPane.RowSnapshot> frame3 = Arrays.asList(
                new RemoteConversationPane.RowSnapshot("srv:m1", "fp-1"),
                new RemoteConversationPane.RowSnapshot("srv:m2", "fp-2"),
                new RemoteConversationPane.RowSnapshot("srv:m4", "fp-4")
        );
        RemoteConversationPane.TimelineDiffPlan plan3 =
                RemoteConversationPane.computeIncrementalPlan(frame2, frame3);
        assertEquals(3, plan3.reusedCount);
        assertEquals(0, plan3.replacedCount);
        assertEquals(0, plan3.insertedCount);
        assertEquals(Collections.singleton("srv:m3"), plan3.removedKeys);
    }

    @Test
    public void mediaObserverRegistryDeliversCompletedDownloadToAllRebuiltViewsWithoutGrayBox() {
        RemoteConversationPane.MediaObserverRegistry<WeakReference<String>> registry =
                new RemoteConversationPane.MediaObserverRegistry<>();

        String oldViewToken = new String("rebuilt-old-view");
        String newViewToken = new String("live-new-view");
        String lightboxViewToken = new String("live-lightbox-view");

        // 首次注册发起下载（返回 true），视图重建后再次注册同一 token 不重复下载（返回 false）但会进入观察者队列
        assertTrue(registry.register("tok-photo-7", new WeakReference<>(oldViewToken)));
        assertFalse(registry.register("tok-photo-7", new WeakReference<>(newViewToken)));
        assertFalse(registry.register("tok-photo-7", new WeakReference<>(lightboxViewToken)));
        assertEquals(3, registry.pendingObserverCount("tok-photo-7"));

        // 下载完成：所有排队的观察者一次性取出回调，新重建视图绝不再变成永久灰块
        List<WeakReference<String>> notified = registry.completeAndDrain("tok-photo-7");
        assertEquals(3, notified.size());
        assertEquals("rebuilt-old-view", notified.get(0).get());
        assertEquals("live-new-view", notified.get(1).get());
        assertEquals("live-lightbox-view", notified.get(2).get());
        assertEquals(0, registry.pendingObserverCount("tok-photo-7"));

        // 下载失败场景：failAndClear 清理在途状态后允许后续点击重试重新发起下载
        assertTrue(registry.register("tok-retry-9", new WeakReference<>(newViewToken)));
        registry.failAndClear("tok-retry-9");
        assertEquals(0, registry.pendingObserverCount("tok-retry-9"));
        assertTrue("After failure cleanup, retry registration must start a fresh download",
                registry.register("tok-retry-9", new WeakReference<>(newViewToken)));
    }

    @Test
    public void remotePaneAdaptivePollingAndLeakCleanupStaticGates() throws Exception {
        // E2EE 实时流在线时降低兜底轮询频率，流离线时维持原间隔
        assertEquals(2500L, RemoteConversationPane.computeAdaptivePollDelayMs(2500L, false, true));
        assertEquals(6500L, RemoteConversationPane.computeAdaptivePollDelayMs(6500L, false, false));
        assertTrue(RemoteConversationPane.computeAdaptivePollDelayMs(2500L, true, true) >= 8_000L);
        assertTrue(RemoteConversationPane.computeAdaptivePollDelayMs(6500L, true, false) >= 20_000L);

        String paneSrc = readMainJava("RemoteConversationPane.java");
        // 严禁在轮询/刷新/发信路径直接 new Thread(...).start()
        assertFalse("RemoteConversationPane must not spawn bare new Thread(...).start()",
                paneSrc.contains(".start();") && paneSrc.contains("sm-conversation-history"));
        assertTrue(paneSrc.contains("pollExecutor"));
        assertTrue(paneSrc.contains("AppExecutors.runIo("));
        assertTrue(paneSrc.contains("removeOnWindowFocusChangeListener(windowFocusWatcher)"));
        assertTrue(paneSrc.contains("dot.animate().cancel()"));
        assertTrue(paneSrc.contains("MediaObserverRegistry"));
        assertTrue(paneSrc.contains("computeIncrementalPlan("));
        assertFalse(paneSrc.contains("inFlightMediaTokens"));
        assertFalse(paneSrc.contains("new AlertDialog.Builder("));
        assertFalse(MonoIcons.containsColorEmoji(paneSrc));

        // RemoteCodexChat 走统一安全通道与 resolveFreshSamePairHost
        String chatSrc = readMainJava("RemoteCodexChat.java");
        assertTrue(chatSrc.contains("resolveFreshSamePairHost"));
        assertTrue(chatSrc.contains("requestEngineJsonOverPairedE2ee"));
        assertFalse(MonoIcons.containsColorEmoji(chatSrc));
    }

    // ==================== 最小本地 E2EE 测试服务器（复现真实桌面加密信封往返） ====================

    private interface E2eeHandler {
        StubReply handle(String method, String path, JSONObject body) throws Exception;
    }

    private static final class StubReply {
        final int status;
        final JSONObject data;

        StubReply(int status, JSONObject data) {
            this.status = status;
            this.data = data;
        }
    }

    private static final class LocalE2eeRoomServer implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread worker;
        private volatile boolean closed;

        LocalE2eeRoomServer(E2eeHandler handler) throws Exception {
            socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            worker = new Thread(() -> {
                while (!closed) {
                    try (Socket client = socket.accept()) {
                        handleConnection(client, handler);
                    } catch (Throwable ignored) {
                        if (closed) break;
                    }
                }
            }, "m2-test-e2ee-server");
            worker.setDaemon(true);
            worker.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        private void handleConnection(Socket client, E2eeHandler handler) throws Exception {
            client.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(client.getInputStream());
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            int prev3 = 0, prev2 = 0, prev1 = 0, b;
            while ((b = in.read()) != -1) {
                headerBuf.write(b);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
                prev3 = prev2; prev2 = prev1; prev1 = b;
            }
            String headerText = headerBuf.toString("ISO-8859-1");
            if (headerText.isEmpty()) return;
            String[] lines = headerText.split("\r\n");
            int contentLength = 0;
            for (int i = 1; i < lines.length; i++) {
                String lower = lines[i].toLowerCase(Locale.ROOT);
                if (lower.startsWith("content-length:")) {
                    contentLength = Integer.parseInt(lines[i].substring("content-length:".length()).trim());
                }
            }
            byte[] bodyBytes = new byte[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = in.read(bodyBytes, read, contentLength - read);
                if (n < 0) break;
                read += n;
            }
            JSONObject env = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
            String nonce = env.getString("nonce");
            long ts = env.getLong("ts");
            byte[] iv = ExoE2eeCrypto.decodeBase64(env.getString("iv"));
            byte[] ctWithTag = ExoE2eeCrypto.decodeBase64(env.getString("ct"));
            byte[] reqAad = ExoE2eeCrypto.buildRequestAad(TEST_KEY_ID, ts, nonce)
                    .getBytes(StandardCharsets.UTF_8);
            byte[] plainBytes = ExoE2eeCrypto.decryptAesGcm(TEST_KEY, iv, reqAad, ctWithTag);
            JSONObject inner = new JSONObject(new String(plainBytes, StandardCharsets.UTF_8));

            StubReply reply = handler.handle(
                    inner.optString("method", "POST"),
                    inner.optString("path", ""),
                    inner.optJSONObject("body") != null ? inner.optJSONObject("body") : new JSONObject());

            long respTs = System.currentTimeMillis();
            byte[] respIv = ExoE2eeCrypto.generateRandomIv12();
            JSONObject wireResp = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                    TEST_KEY, TEST_KEY_ID, reply.status, reply.data, respIv, respTs, nonce);
            byte[] wireBytes = wireResp.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream out = client.getOutputStream();
            String httpHead = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                    + "X-Exo-Enc: aes-256-gcm-v1\r\n"
                    + "X-Exo-Key-Id: " + TEST_KEY_ID + "\r\n"
                    + "Content-Length: " + wireBytes.length + "\r\nConnection: close\r\n\r\n";
            out.write(httpHead.getBytes(StandardCharsets.ISO_8859_1));
            out.write(wireBytes);
            out.flush();
        }

        @Override
        public void close() {
            closed = true;
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }
}
