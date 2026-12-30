package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static io.github.shellmind.RemoteCodexChat.*;
import static org.junit.Assert.*;

/**
 * ShellMind 遥控电脑会话页现代 Harness 体感重塑专项单测：
 * 1. 乐观气泡生成、状态流转（sending -> sent_thinking -> replied / failed / uncertain）与服务端历史去重融合；
 * 2. 服务端结构化 attachments 解析、session-media 协议契约与旧版「【机主提供的附件】」绝对路径清理；
 * 3. RemoteAttachmentStore 本机附件索引持久化、三级隔离回查（requestId / deliveryId / textHash）及云端媒体缓存；
 * 4. 零裸 AlertDialog.Builder、零彩色 Emoji 与现代 Harness 静态体验门禁。
 */
public class RemoteHarnessExperienceTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final byte[] VALID_1X1_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/RemoteConversationPane.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readRepoFile(String relPath) throws Exception {
        return new String(Files.readAllBytes(new File(resolveRepoRoot(), relPath).toPath()), StandardCharsets.UTF_8);
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0, idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private ConversationMaterials.Item makePngItem(String name) throws Exception {
        File cacheDir = new File(temp.getRoot(), "picker_cache");
        cacheDir.mkdirs();
        return ConversationMaterials.Item.copy(cacheDir, name, "image/png", new ByteArrayInputStream(VALID_1X1_PNG));
    }

    private ConversationMaterials.Item makePdfItem(String name) throws Exception {
        File cacheDir = new File(temp.getRoot(), "picker_cache");
        cacheDir.mkdirs();
        byte[] bytes = "%PDF-1.7\nhello pdf body\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        return ConversationMaterials.Item.copy(cacheDir, name, "application/pdf", new ByteArrayInputStream(bytes));
    }

    @Test
    public void optimisticTurnLifecycleMergesWithoutFlickerOrDuplicationAndAdjustsPollCadence() {
        Target t = new Target("antigravity", "sess-ag-1", "C:/work/ShellMind", "主对话");
        RemoteConversationState state = new RemoteConversationState();
        state.switchHost("antigravity");
        state.choose(t);

        long t0 = 1_700_000_000_000L;
        Message oldUser = new Message("m-1", "user", "user", "之前的提问", "反重力");
        Message oldReply = new Message("m-2", "assistant", "final_answer", "之前的回答", "反重力");
        List<Message> baseline = Arrays.asList(oldUser, oldReply);

        // 空闲状态默认 6.5s 省电轮询
        assertEquals(RemoteConversationState.POLL_IDLE_MS, state.pollIntervalMsAt(t, t0));

        // 0ms 按下发送：立刻生成 SENDING 乐观气泡，附带本地图片缩略图
        Attachment localImg = new Attachment("snap.png", "image", "image/png", 1024L, "", "abc123", "/local/out_abc.jpg");
        RemoteConversationState.OptimisticTurn turn = state.beginOptimisticAt(
                t, "req-100", "帮我看一下这张截图里的报错", Collections.singletonList(localImg),
                baseline.size(), oldReply.id, true, t0);
        assertEquals(RemoteConversationState.OptimisticStatus.SENDING, turn.status);
        assertEquals("发送中…", turn.statusBadgeText());

        // 上传进度实时反映到气泡状态标签
        state.updateOptimisticProgress(t, turn.localId, "上传 1/1 · 60%　snap.png");
        assertTrue(turn.statusBadgeText().contains("60%"));

        // 此时服务端历史还没出现新消息：乐观气泡稳稳保留在末尾，绝不蒸发
        RemoteConversationState.MergedTimeline duringSend = state.mergeTimelineAt(t, baseline, null, t0 + 200);
        assertEquals(3, duringSend.items.size());
        assertEquals("帮我看一下这张截图里的报错", duringSend.items.get(2).message.text);
        assertEquals(1, duringSend.items.get(2).message.attachments.size());
        assertEquals("/local/out_abc.jpg", duringSend.items.get(2).message.attachments.get(0).localPath);
        assertFalse("尚未确认送达前不应抢先显示对方正在思考", duringSend.showThinkingBubble);

        // 投递成功 -> SENT_THINKING：显示思考活态气泡，轮询自动提速到 2.5s
        state.markOptimisticSentAt(t, turn.localId, "req-100", "SD-100", false, "", t0 + 500);
        assertEquals(RemoteConversationState.OptimisticStatus.SENT_THINKING, turn.status);
        assertEquals("已送达 · 思考中", turn.statusBadgeText());
        assertEquals(RemoteConversationState.POLL_FAST_MS, state.pollIntervalMsAt(t, t0 + 1000));

        // 第一次快速轮询：服务端依然还没落盘这条用户消息 -> 乐观气泡绝不消失，思考活态持续显示
        RemoteConversationState.MergedTimeline waitingNoEcho = state.mergeTimelineAt(t, baseline, null, t0 + 2500);
        assertEquals(3, waitingNoEcho.items.size());
        assertTrue(waitingNoEcho.showThinkingBubble);
        assertTrue(waitingNoEcho.fastPolling);

        // 第二次快速轮询：服务端历史已出现该条用户消息 + 一条 commentary 进展（尚未 final_answer）
        // 必须平滑去重融合（共 4 条而非 5 条），保留本地图片路径，且继续保持思考活态
        Message serverUser = new Message("m-3", "user", "user", "帮我看一下这张截图里的报错", "反重力", "", "SD-100");
        Message commentary = new Message("m-4", "assistant", "commentary", "正在定位异常栈…", "反重力");
        RemoteConversationState.MergedTimeline mergedWithEcho = state.mergeTimelineAt(
                t, Arrays.asList(oldUser, oldReply, serverUser, commentary), null, t0 + 5000);
        assertEquals("乐观气泡必须与服务端正式记录去重合并，不能重复", 4, mergedWithEcho.items.size());
        assertTrue(mergedWithEcho.items.get(2).fromServer);
        assertEquals("m-3", mergedWithEcho.items.get(2).message.id);
        assertEquals("合并后必须保留挂载的本地图片缩略图", 1, mergedWithEcho.items.get(2).message.attachments.size());
        assertEquals("/local/out_abc.jpg", mergedWithEcho.items.get(2).message.attachments.get(0).localPath);
        assertTrue("仅有进展 commentary 时仍应维持思考活态", mergedWithEcho.showThinkingBubble);

        // 第三次快速轮询：服务端正式回复 final_answer 到达 -> 自动切 REPLIED、收起活态气泡、恢复 6.5s 轮询
        Message finalReply = new Message("m-5", "assistant", "final_answer", "已经定位到空指针原因并修复。", "反重力");
        RemoteConversationState.MergedTimeline completed = state.mergeTimelineAt(
                t, Arrays.asList(oldUser, oldReply, serverUser, commentary, finalReply), null, t0 + 7500);
        assertEquals(5, completed.items.size());
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, turn.status);
        assertEquals("已回复", turn.statusBadgeText());
        assertFalse("正式回复到达后必须立刻收起思考活态气泡", completed.showThinkingBubble);
        assertEquals(RemoteConversationState.POLL_IDLE_MS, state.pollIntervalMsAt(t, t0 + 7500));
    }

    @Test
    public void optimisticFailedAndUncertainStatesNeverMisMatchOldHistoryAndSupportRetry() {
        Target t = new Target("codex", "sess-cx-1", "C:/repo/demo", "Codex");
        RemoteConversationState state = new RemoteConversationState();
        state.switchHost("codex");
        state.choose(t);

        Message priorSameText = new Message("old-1", "user", "user", "继续", "Codex");
        List<Message> server = Collections.singletonList(priorSameText);

        // 即使发送与历史旧消息相同的文字，也不能误匹配到基线之前的旧消息
        RemoteConversationState.OptimisticTurn failedTurn = state.beginOptimisticAt(
                t, "req-fail", "继续", Collections.emptyList(), server.size(), priorSameText.id, false, 1000L);
        state.markOptimisticFailed(t, failedTurn.localId, "网络断开");
        assertEquals(RemoteConversationState.OptimisticStatus.FAILED, failedTurn.status);
        assertEquals("发送失败 · 点此重试", failedTurn.statusBadgeText());

        RemoteConversationState.MergedTimeline afterFail = state.mergeTimelineAt(t, server, null, 2000L);
        assertEquals("失败气泡应独立保留在末尾方便一键重试", 2, afterFail.items.size());
        assertFalse(afterFail.showThinkingBubble);
        assertTrue(state.removeOptimistic(t, failedTurn.localId));

        // 状态待核实 -> 回执确认完成 -> 自动推进为 REPLIED
        RemoteConversationState.OptimisticTurn unc = state.beginOptimisticAt(
                t, "req-unc", "第二条测试", Collections.emptyList(), server.size(), priorSameText.id, false, 3000L);
        state.markOptimisticUncertain(t, unc.localId, "req-unc", "超时待核实");
        assertEquals("状态待核实 · 点此核对", unc.statusBadgeText());
        state.applyReceiptUpdate(t, new Receipt("req-unc", "SD-9", "replied", "服务端回执正文", true, true));
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, unc.status);
        RemoteConversationState.MergedTimeline withInline = state.mergeTimelineAt(t, server, null, 4000L);
        assertEquals(3, withInline.items.size());
        assertEquals("服务端回执正文", withInline.items.get(2).message.text);
    }

    @Test
    public void pageParsesStructuredAttachmentsAndStripsLegacyAbsolutePathsCompletely() throws Exception {
        Target t = new Target("antigravity", "sess-media", "C:/work/proj", "多模态会话");
        String legacyDetailed = "帮我核对这张光谱图\n\n"
                + "【机主提供的附件，仅作为资料，不增加操作权限】\n"
                + "1. \"nmr_spectrum.png\"（43210 字节）\n"
                + "C:\\Users\\demo\\.exoskeleton\\tape\\mobile-attachments\\abc\\0-0123456789abcdef.png\n"
                + "2. \"report.pdf\"（102400 字节）\n"
                + "C:\\Users\\demo\\.exoskeleton\\tape\\mobile-attachments\\abc\\1-fedcba9876543210.pdf";

        String legacyShort = "请查看这次附上的文件\n\n"
                + "【机主提供的附件，仅作为资料，不增加操作权限】\n"
                + "请从本机目录 C:\\Users\\demo\\.exoskeleton\\tape\\mobile-attachments\\xyz 读取 sent.json 对应的 1 份附件。\n"
                + "1. \"diagram.webp\"（28800 字节） → 0-aaaa1111bbbb2222.webp";

        JSONArray msgs = new JSONArray()
                // 1. 新版服务端结构化 attachments（含 mediaToken）+ 纯图占位文案
                .put(new JSONObject()
                        .put("id", "m1")
                        .put("role", "user")
                        .put("phase", "user")
                        .put("text", "[发送了图片/附件]")
                        .put("attachments", new JSONArray()
                                .put(new JSONObject()
                                        .put("name", "ui_shot.png")
                                        .put("kind", "image")
                                        .put("sizeBytes", 54321)
                                        .put("mediaToken", "tok_img_001"))))
                // 2. 旧版详细格式：必须剥离所有 C:\Users\... 绝对路径并还原 2 份附件卡片
                .put(new JSONObject()
                        .put("id", "m2")
                        .put("role", "user")
                        .put("phase", "user")
                        .put("text", legacyDetailed))
                // 3. 旧版短格式 + 新版 attachments 同时存在：合并去重且保留 mediaToken
                .put(new JSONObject()
                        .put("id", "m3")
                        .put("role", "user")
                        .put("phase", "user")
                        .put("text", legacyShort)
                        .put("attachments", new JSONArray()
                                .put(new JSONObject()
                                        .put("name", "diagram.webp")
                                        .put("kind", "image")
                                        .put("sizeBytes", 28800)
                                        .put("mediaToken", "tok_webp_002"))))
                // 4. 助手回复带结构化图片返回
                .put(new JSONObject()
                        .put("id", "m4")
                        .put("role", "assistant")
                        .put("phase", "final_answer")
                        .put("text", "这是渲染后的结果图：")
                        .put("attachments", new JSONArray()
                                .put(new JSONObject()
                                        .put("name", "rendered.jpg")
                                        .put("kind", "image")
                                        .put("sizeBytes", 81920)
                                        .put("mediaToken", "tok_reply_003"))));

        JSONObject resp = new JSONObject()
                .put("ok", true)
                .put("hostId", t.hostId)
                .put("sessionId", t.session)
                .put("workspaceDir", t.workspace)
                .put("messages", msgs);

        Page page = new Page(t, resp);
        assertEquals(4, page.messages.size());

        // 校验消息 1：纯图用户消息保留展示，占位词清理，结构化附件完整
        Message m1 = page.messages.get(0);
        assertEquals("", m1.text);
        assertEquals(1, m1.attachments.size());
        assertEquals("ui_shot.png", m1.attachments.get(0).name);
        assertTrue(m1.attachments.get(0).isImage());
        assertEquals("tok_img_001", m1.attachments.get(0).mediaToken);
        assertEquals(54321L, m1.attachments.get(0).sizeBytes);

        // 校验消息 2：彻底清除 C:\Users\... 与旧附件块头，保留干净正文与 2 份附件
        Message m2 = page.messages.get(1);
        assertEquals("帮我核对这张光谱图", m2.text);
        assertFalse(m2.text.contains("C:\\Users"));
        assertFalse(m2.text.contains(".exoskeleton"));
        assertFalse(m2.text.contains("机主提供的附件"));
        assertEquals(2, m2.attachments.size());
        assertEquals("nmr_spectrum.png", m2.attachments.get(0).name);
        assertTrue(m2.attachments.get(0).isImage());
        assertEquals(43210L, m2.attachments.get(0).sizeBytes);
        assertEquals("report.pdf", m2.attachments.get(1).name);
        assertEquals("pdf", m2.attachments.get(1).kind);
        assertEquals("PDF", m2.attachments.get(1).badgeLabel());

        // 校验消息 3：短格式路径清除 + 与结构化附件合并去重（仍为 1 份，保留 mediaToken）
        Message m3 = page.messages.get(2);
        assertEquals("请查看这次附上的文件", m3.text);
        assertFalse(m3.text.contains("C:\\Users"));
        assertFalse(m3.text.contains("sent.json"));
        assertEquals(1, m3.attachments.size());
        assertEquals("tok_webp_002", m3.attachments.get(0).mediaToken);

        // 校验消息 4：助手消息也支持结构化附件
        Message m4 = page.messages.get(3);
        assertEquals(1, m4.attachments.size());
        assertEquals("tok_reply_003", m4.attachments.get(0).mediaToken);

        // 校验 session-media 请求/响应协议契约（桌面端严格只接受 mediaToken / maxBytes，绝不传路径或未知字段）
        JSONObject mediaReq = RemoteCodexChat.sessionMediaBody(t, "tok_img_001");
        assertEquals("/api/exoskeleton/mobile/session-media", RemoteCodexChat.SESSION_MEDIA);
        assertEquals("tok_img_001", mediaReq.getString("mediaToken"));
        assertEquals(RemoteCodexChat.MAX_MEDIA_DOWNLOAD_BYTES, mediaReq.getInt("maxBytes"));
        assertEquals(2, mediaReq.length());
        assertFalse(mediaReq.has("workspaceDir"));
        assertFalse(mediaReq.has("hostId"));

        MediaPayload parsedMedia = RemoteCodexChat.parseSessionMedia(new JSONObject()
                .put("ok", true)
                .put("name", "ui_shot.png")
                .put("mimeType", "image/png")
                .put("sizeBytes", VALID_1X1_PNG.length)
                .put("dataB64", Base64.getEncoder().encodeToString(VALID_1X1_PNG)));
        assertArrayEquals(VALID_1X1_PNG, parsedMedia.bytes);
        assertEquals("image/png", parsedMedia.mimeType);
    }

    @Test
    public void attachmentStorePersistsIndexSupportsScopedLookupAndCachesRemoteMedia() throws Exception {
        File mediaRoot = new File(temp.getRoot(), "remote_media");
        RemoteAttachmentStore store = new RemoteAttachmentStore(mediaRoot);

        Target targetA = new Target("antigravity", "sess-A", "C:/work/A", "会话 A");
        Target targetB = new Target("antigravity", "sess-B", "C:/work/B", "会话 B");

        ConversationMaterials.Item png = makePngItem("chart.png");
        ConversationMaterials.Item pdf = makePdfItem("paper.pdf");
        List<Attachment> saved = store.saveOutgoing(targetA, "req-save-1", "请帮我总结图表和论文", Arrays.asList(png, pdf));
        assertEquals(2, saved.size());
        assertFalse("图片附件必须保存本机持久副本路径", saved.get(0).localPath.isEmpty());
        assertTrue(new File(saved.get(0).localPath).isFile());
        assertEquals("pdf", saved.get(1).kind);

        // 绑定投递号后，模拟重启 App 重新实例化 store 检验持久化落盘
        store.bindDelivery(targetA, "req-save-1", "SD-777");
        RemoteAttachmentStore restarted = new RemoteAttachmentStore(mediaRoot);

        // 1. 按 requestId 回查
        List<Attachment> byReq = restarted.lookup(targetA, "req-save-1", "", "");
        assertEquals(2, byReq.size());
        assertTrue(new File(byReq.get(0).localPath).isFile());

        // 2. 按 deliveryId 回查
        List<Attachment> byDel = restarted.lookup(targetA, "", "SD-777", "");
        assertEquals(2, byDel.size());
        assertEquals("chart.png", byDel.get(0).name);

        // 3. 按正文 textHash 回查
        List<Attachment> byText = restarted.lookup(targetA, "", "", "  请帮我总结图表和论文 \n");
        assertEquals(2, byText.size());
        assertEquals("paper.pdf", byText.get(1).name);

        // 4. 严格按 (hostId, sessionId) 隔离，绝不串会话
        assertTrue(restarted.lookup(targetB, "req-save-1", "SD-777", "请帮我总结图表和论文").isEmpty());

        // 5. 与 mergeTimeline 联动：重启无内存乐观记录时，历史用户消息仍能自动挂载持久化图片缩略图
        RemoteConversationState freshState = new RemoteConversationState();
        freshState.switchHost("antigravity");
        freshState.choose(targetA);
        Message historyMsg = new Message("hist-1", "user", "user", "请帮我总结图表和论文", "反重力", "", "SD-777");
        RemoteConversationState.MergedTimeline timeline = freshState.mergeTimeline(
                targetA, Collections.singletonList(historyMsg), restarted);
        assertEquals(1, timeline.items.size());
        assertEquals(2, timeline.items.get(0).message.attachments.size());
        assertTrue(new File(timeline.items.get(0).message.attachments.get(0).localPath).isFile());

        // 6. 云端 mediaToken 下载原子缓存与命中
        assertNull(restarted.getCachedMediaFile("tok-remote-99"));
        File cached = restarted.saveDownloadedMedia("tok-remote-99", "image/png", VALID_1X1_PNG);
        assertNotNull(cached);
        assertTrue(cached.isFile());
        assertEquals(cached.getAbsolutePath(), restarted.getCachedMediaFile("tok-remote-99").getAbsolutePath());
        assertArrayEquals(VALID_1X1_PNG, Files.readAllBytes(cached.toPath()));
    }

    @Test
    public void remoteConversationPanePassesZeroRawAlertDialogAndModernHarnessStaticGates() throws Exception {
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");

        // 零裸 AlertDialog.Builder 硬门禁（彻底消灭全部 7 处裸弹窗）
        assertEquals("RemoteConversationPane must contain zero raw AlertDialog.Builder calls",
                0, countOccurrences(paneSrc, "new AlertDialog.Builder("));
        assertFalse("RemoteConversationPane should not depend on raw android.app.AlertDialog",
                paneSrc.contains("import android.app.AlertDialog;"));

        // 零彩色 Emoji 门禁
        assertFalse("RemoteConversationPane must have zero color emoji",
                MonoIcons.containsColorEmoji(paneSrc));

        // 保留 ProductTruthRegistry 规定的全部真实 UI 锚点
        for (String anchor : ProductTruthRegistry.REQUIRED_PANE_UI_ANCHORS) {
            assertTrue("Missing required UI anchor in RemoteConversationPane: " + anchor,
                    paneSrc.contains(anchor));
        }

        // 现代 Harness 核心交互锚点存在性校验
        assertTrue(paneSrc.contains("HorizontalScrollView"));
        assertTrue(paneSrc.contains("RemoteAttachmentStore"));
        assertTrue(paneSrc.contains("showImageLightbox"));
        assertTrue(paneSrc.contains("↓ 有新消息"));
        assertTrue(paneSrc.contains("正在思考与处理…"));
        assertTrue(paneSrc.contains("搜索对话名称或项目"));

        // 彻底淘汰旧版工程味按钮与路径弹窗
        assertFalse("Old intrusive button '查这条回执' must be replaced by clean link",
                paneSrc.contains("查这条回执"));
        assertFalse("Old raw-path confirmation dialog must be removed",
                paneSrc.contains("确认发送到原会话"));
    }
}
