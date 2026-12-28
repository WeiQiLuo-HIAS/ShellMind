package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static io.github.shellmind.ProjectRoomClient.*;
import static org.junit.Assert.*;

/**
 * 包 R4（手机端 ShellMind 清除系统生成十六进制/UUID 编码与桌面可读命名体系对齐）专属纯 JVM 单测：
 * 1. cleanHumanParticipantName 清除历史短 UUID/十六进制尾巴并按 fromId 动态回映当前可读名，
 *    且严禁对用户/Agent 正文里的样品编号、代码、报错堆栈、版本号做任何正则清洗；
 * 2. HostProfile.displayName / humanDisplayName 零十六进制指纹前缀 + 多台同名自动 (2) 消歧，
 *    同时保持既有 shortLabel / identityLabel 签名与语义兼容；
 * 3. 群聊正面展示纯人话：隐藏系统 versionId（pilot-1228-...）/ T-xxxx / SD-xxx / room-xxx / group-xxx / 64 位哈希 / 英文状态词，
 *    收拢纯机器过程日志（认领/交还/自动已读）为轻单行提示，对超长技术报文与含 detail 字段消息提供首屏核心摘要与展开计划；
 * 4. 4-Tab 视图（群聊/百宝箱/我的）电脑名、群聊名、直聊标题/副标题与版本号全量净化；
 * 5. 底层 requestId / sentRequestId / messageId / attachmentId / sha256 精确核对能力零退化，
 *    且 4+1 个文件保持零彩色 emoji、零商业包名硬编码、ProductTruthRegistry UI 锚点 100% 完整。
 */
public class R4HumanReadabilityAuditTest {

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

    private static ExoHostProfileStore.HostProfile host(String id, String name, String keyId) {
        return new ExoHostProfileStore.HostProfile(
                id,
                name,
                "",
                Collections.singletonList("http://192.168.1.10:18956"),
                Collections.emptyList(),
                "tok-" + id,
                "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                keyId,
                ExoHostProfileStore.DEFAULT_AGENT_HOST_ID
        );
    }

    private static HarnessV2Contracts.DualSpeedMessage roomMsg(
            String id,
            String role,
            String actor,
            String sessionId,
            String text,
            String refMessageId,
            String refVersionId
    ) {
        return new HarnessV2Contracts.DualSpeedMessage(
                id,
                "C:/repo/lab",
                HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                role,
                actor,
                sessionId,
                text,
                "2026-12-28T10:00:00Z",
                HarnessV2Contracts.MessageVisibility.MAIN,
                "",
                refMessageId,
                refVersionId,
                HarnessV2Contracts.LiveState.REPLIED,
                "room",
                Collections.emptyList()
        );
    }

    // ==================== 1. 成员名去短 UUID + 动态回映 + 严禁清洗正文 ====================

    @Test
    public void cleanHumanParticipantNameStripsShortUuidAndDynamicallyMapsRosterWithoutTouchingBodyText() throws Exception {
        Project room = new Project(new JSONObject()
                .put("workspaceDir", "C:/repo/lab")
                .put("title", "实验协作群"));

        JSONObject pAnti = new JSONObject()
                .put("id", "antigravity:11112222-3333-4444-8555-66667777aaaa")
                .put("name", "反重力 · 主控台")
                .put("sessionHint", "11112222…aaaa")
                .put("canSend", true)
                .put("active", true);
        JSONObject pCodex = new JSONObject()
                .put("id", "codex:aaaa1111-4455-4b11-8899-aabbccddbbbb")
                .put("name", "Codex · 前端审查")
                .put("sessionHint", "aaaa1111...bbbb")
                .put("canSend", true)
                .put("active", true);

        String preciousTechnicalBody = "样品编号 S-2026-0412（批次 T-0082，commit 11112222-3333-4444-8555-66667777aaaa）实测结果：\n"
                + "版本 v4.4.0 在 25°C 下出现异常：\n"
                + "java.lang.IllegalStateException: hash=a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90\n"
                + "    at io.github.shellmind.Parser.decode(Parser.java:142)\n"
                + "建议按 room-2026 参数核对 SD-109 标样。";

        JSONObject legacyMsg = new JSONObject()
                .put("id", "room-msg-legacy-1")
                .put("from", "反重力 · 11112222…aaaa")
                .put("fromId", "antigravity:11112222-3333-4444-8555-66667777aaaa")
                .put("text", preciousTechnicalBody)
                .put("refVersionId", "pilot-1228-9f8e7d6c");

        JSONObject pageJson = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("participants", new JSONArray().put(pAnti).put(pCodex))
                .put("candidates", new JSONArray())
                .put("messages", new JSONArray().put(legacyMsg));
        Feed feed = new Feed();
        feed.merge(new Page(room, pageJson), false);

        // 1) 无 feed 场景直接剥离历史老消息残留的短 UUID / 十六进制后缀
        assertEquals("反重力",
                ProjectRoomDialog.cleanHumanParticipantName("反重力 · 11112222…aaaa", "", null));
        assertEquals("Codex",
                ProjectRoomDialog.cleanHumanParticipantName("Codex · aaaa1111...bbbb", "", null));
        assertEquals("反重力 · 主控台",
                ProjectRoomDialog.cleanHumanParticipantName("反重力 · 主控台 · 11112222…aaaa", "", null));
        assertEquals("Codex",
                ProjectRoomDialog.cleanHumanParticipantName("Codex (aaaa1111…bbbb)", "", null));
        assertEquals("主力电脑",
                ProjectRoomDialog.cleanHumanParticipantName("#E4A91B · 主力电脑", "", null));
        // 纯数字日期尾缀不被误伤
        assertEquals("实验记录 · 20261228",
                DualSpeedGroupTimelineView.cleanHumanParticipantName("实验记录 · 20261228"));

        // 2) 有 feed 场景：优先按 fromId 从当前群名册动态回映最新可读名并剥掉 sessionHint 尾巴
        assertEquals("反重力 · 主控台",
                ProjectRoomDialog.cleanHumanParticipantName(
                        "反重力 · 11112222…aaaa",
                        "antigravity:11112222-3333-4444-8555-66667777aaaa",
                        feed));
        assertEquals("Codex · 前端审查",
                ProjectRoomDialog.cleanHumanParticipantName(
                        "旧名 · aaaa1111...bbbb",
                        "codex:aaaa1111-4455-4b11-8899-aabbccddbbbb",
                        feed));

        // 3) 群聊展示投影：作者名动态更新干净，正文 100% 原样保留零改动
        List<HarnessV2Contracts.DualSpeedMessage> rawDual =
                feed.toDualSpeedMessages(room.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM);
        List<HarnessV2Contracts.DualSpeedMessage> normalized =
                ProjectRoomDialog.normalizeMessagesForHumanDisplay(rawDual, feed);
        assertEquals(1, normalized.size());
        HarnessV2Contracts.DualSpeedMessage out = normalized.get(0);
        assertEquals("反重力 · 主控台", out.actor);
        assertFalse(out.actor.contains("11112222"));
        assertEquals("Message body MUST stay 100% intact with sample IDs, stack traces, versions, hashes",
                preciousTechnicalBody, out.text);
        // 底层精确 ID 原样保留
        assertEquals("room-msg-legacy-1", out.id);
        assertEquals("antigravity:11112222-3333-4444-8555-66667777aaaa", out.sessionId);
        assertEquals("pilot-1228-9f8e7d6c", out.refVersionId);

        // 4) @ 定向发收件人按钮名同步净化，绝不露出短 UUID
        ProjectRoomDialog.ReplySelectionState selCodex = ProjectRoomDialog.applyManualDestinations(
                ProjectRoomDialog.ReplySelectionState.empty(),
                Collections.singletonList("codex:aaaa1111-4455-4b11-8899-aabbccddbbbb"),
                false,
                false);
        ProjectRoomDialog.EffectiveSendPlan plan = ProjectRoomDialog.buildEffectiveSendPlan(selCodex, feed);
        assertTrue(plan.addressButtonText.contains("Codex · 前端审查"));
        assertFalse(plan.addressButtonText.contains("aaaa1111"));
        assertFalse(plan.addressButtonText.contains("bbbb"));
    }

    // ==================== 2. 电脑名去 #XXXXXX 指纹前缀 + 多台同名自动 (2) 消歧 ====================

    @Test
    public void hostProfileHumanDisplayNameRemovesHexPrefixAndDisambiguatesDuplicateNames() {
        ExoHostProfileStore.HostProfile mainPc = host("host-a1", "主力电脑", "11112222");
        ExoHostProfileStore.HostProfile labPc = host("host-b2", "实验室台式机", "33334444");
        ExoHostProfileStore.HostProfile secondMainPc = host("host-c3", "#E4A91B · 主力电脑", "55556666");
        ExoHostProfileStore.HostProfile thirdMainPc = host("host-d4", "主力电脑", "77778888");

        // 构造时自动剥离意外带入的十六进制指纹前缀
        assertEquals("主力电脑", secondMainPc.hostName);
        assertEquals("主力电脑", mainPc.displayName());
        assertEquals("实验室台式机", labPc.displayName());
        assertFalse(mainPc.displayName().contains("#"));

        // 单台或不同名电脑：直接展示干净电脑名
        List<ExoHostProfileStore.HostProfile> distinctList = Arrays.asList(mainPc, labPc);
        assertEquals("主力电脑", mainPc.humanDisplayName(distinctList));
        assertEquals("实验室台式机", labPc.humanDisplayName(distinctList));

        // 多台同名电脑：第一台保持干净，第二/三台自动附加简洁序号 (2)/(3)，绝无十六进制前缀
        List<ExoHostProfileStore.HostProfile> dupList = Arrays.asList(mainPc, labPc, secondMainPc, thirdMainPc);
        assertEquals("主力电脑", mainPc.humanDisplayName(dupList));
        assertEquals("实验室台式机", labPc.humanDisplayName(dupList));
        assertEquals("主力电脑 (2)", secondMainPc.humanDisplayName(dupList));
        assertEquals("主力电脑 (3)", thirdMainPc.humanDisplayName(dupList));
        for (ExoHostProfileStore.HostProfile p : dupList) {
            String shown = p.humanDisplayName(dupList);
            assertFalse("Human display name must never contain # hex prefix: " + shown, shown.contains("#"));
        }

        // 既有 shortLabel / identityLabel 签名与行为仍 100% 兼容底层验签与既有单测
        assertTrue(mainPc.shortLabel().startsWith("#"));
        assertTrue(mainPc.identityLabel().contains(mainPc.hostName));
        assertNotEquals(mainPc.identityLabel(), secondMainPc.identityLabel());

        // 4-Tab 页面电脑名净化：即使上游传入裸 shortLabel (#A3F91C) 或 "#E4A91B · 主力电脑" 也能干净还原
        assertEquals("主力电脑 (2)",
                MobileRedesignViews.sanitizePcDisplayName(secondMainPc.shortLabel(), dupList, secondMainPc, "我的电脑"));
        assertEquals("主力电脑 (2)",
                MobileRedesignViews.sanitizePcDisplayName("#E4A91B · 主力电脑", dupList, secondMainPc, "我的电脑"));
        assertEquals("主力电脑",
                MobileRedesignViews.sanitizePcDisplayName("#A3F91C", distinctList, mainPc, "我的电脑"));
        assertEquals("已配对电脑",
                MobileRedesignViews.sanitizePcDisplayName("#A3F91C", Collections.emptyList(), null, "已配对电脑"));
    }

    // ==================== 3. 群聊隐藏系统编码、过程日志降噪、超长报文/detail 首屏摘要 ====================

    @Test
    public void timelineHidesSystemCodesCollapsesMachineProcessLogsAndPlansLongBodyWithDetail() {
        // 3.1 系统编码版本串与引用卡片文案净化（保留纯数字短版号 v2 -> 第 2 版）
        HarnessV2Contracts.DualSpeedMessage sysVerOnly = roomMsg(
                "m-sys-ver", "assistant", "Codex", "s1", "已更新方案", "", "pilot-1228-abc123");
        assertEquals("System-generated versionId must stay hidden on human card",
                "", DualSpeedGroupTimelineView.humanReferenceCaption(sysVerOnly));

        HarnessV2Contracts.DualSpeedMessage shortVerOnly = roomMsg(
                "m-short-ver", "assistant", "Codex", "s1", "第二版方案", "", "v2");
        assertEquals("第 2 版", DualSpeedGroupTimelineView.humanReferenceCaption(shortVerOnly));

        HarnessV2Contracts.DualSpeedMessage replySysRef = roomMsg(
                "m-reply-sys", "assistant", "反重力", "s2", "同意调整", "room-17350000-a3f91c", "pilot-1228-abc123");
        String replyCaption = DualSpeedGroupTimelineView.humanReferenceCaption(replySysRef);
        assertEquals("引用了较早消息 · 查看原话", replyCaption);
        assertFalse(replyCaption.contains("room-"));
        assertFalse(replyCaption.contains("pilot-1228"));

        DualSpeedGroupTimelineView.VersionLockedReplyBanner sysBanner =
                new DualSpeedGroupTimelineView.VersionLockedReplyBanner("room-17350000-a3f91c", "pilot-1228-abc123", "摘要");
        assertEquals("正在回复指定消息", sysBanner.humanBannerText());
        assertFalse(sysBanner.humanBannerText().contains("pilot-1228"));
        assertEquals("room-17350000-a3f91c", sysBanner.refMessageId);
        assertEquals("pilot-1228-abc123", sysBanner.refVersionId);

        DualSpeedGroupTimelineView.VersionLockedReplyBanner shortBanner =
                new DualSpeedGroupTimelineView.VersionLockedReplyBanner("m-short-ver", "v3", "第三版");
        assertEquals("正在回复第 3 版", shortBanner.humanBannerText());

        // 3.2 原始英文状态词转人话、系统编码识别覆盖 T-xxxx / SD-xxx / group-xxx / room-xxx / 64 位 sha256
        assertEquals("已送达", DualSpeedGroupTimelineView.humanizeStatusText("delivered"));
        assertEquals("排队中", DualSpeedGroupTimelineView.humanizeStatusText("queued"));
        assertEquals("已认领", DualSpeedGroupTimelineView.humanizeStatusText("claimed"));
        assertEquals("已交还", DualSpeedGroupTimelineView.humanizeStatusText("released"));
        assertEquals("", DualSpeedGroupTimelineView.humanizeStatusText("SD-9081"));
        assertEquals("", DualSpeedGroupTimelineView.humanizeStatusText("a".repeat(64)));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("T-0082"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("SD-1024"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("group-17350000-a3f9"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("room-9988aabb"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("pilot-1228-7bd12"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("f".repeat(64)));
        assertFalse(DualSpeedGroupTimelineView.isSystemGeneratedCode("外骨骼实验群"));

        // 3.3 过程日志（认领/交还/自动已读）自动收拢降噪，人话汇报与用户消息绝不被误折
        HarnessV2Contracts.DualSpeedMessage humanAsk = roomMsg(
                "m1", "user", "我", "owner", "大家核对一下这版架构方案", "", "");
        HarnessV2Contracts.DualSpeedMessage logClaim = roomMsg(
                "m2", "assistant", "Codex · aaaa1111…bbbb", "s-codex", "已认领 T-0082", "", "pilot-1228-01");
        HarnessV2Contracts.DualSpeedMessage logAutoRead = roomMsg(
                "m3", "system", "反重力 · 11112222…aaaa", "s-anti", "自动已读", "", "");
        HarnessV2Contracts.DualSpeedMessage logRelease = roomMsg(
                "m4", "assistant", "Codex · aaaa1111…bbbb", "s-codex", "已交还任务 T-0082", "", "");
        HarnessV2Contracts.DualSpeedMessage realReport = roomMsg(
                "m5", "assistant", "Codex", "s-codex", "核对完成：方案结论通过，唯一风险在弱网重试间隔，建议调到 3 秒。", "", "");

        assertFalse(DualSpeedGroupTimelineView.isMachineProcessLog(humanAsk));
        assertTrue(DualSpeedGroupTimelineView.isMachineProcessLog(logClaim));
        assertTrue(DualSpeedGroupTimelineView.isMachineProcessLog(logAutoRead));
        assertTrue(DualSpeedGroupTimelineView.isMachineProcessLog(logRelease));
        assertFalse(DualSpeedGroupTimelineView.isMachineProcessLog(realReport));

        List<HarnessV2Contracts.DualSpeedMessage> timeline =
                Arrays.asList(humanAsk, logClaim, logAutoRead, logRelease, realReport);
        List<DualSpeedGroupTimelineView.RenderBlock> collapsed =
                DualSpeedGroupTimelineView.buildRenderBlocks(timeline, Collections.emptySet(), false);
        assertEquals(3, collapsed.size());
        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, collapsed.get(0).kind);
        assertEquals("m1", collapsed.get(0).message.id);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.COLLAPSED_PROCESS_LOG, collapsed.get(1).kind);
        assertEquals(3, collapsed.get(1).threadMessages.size());
        String procSummary = collapsed.get(1).threadSummary.topicLabel;
        assertTrue(procSummary.contains("3 条协作流转提示"));
        assertFalse("Collapsed process log summary must hide ticket ID", procSummary.contains("T-0082"));
        assertFalse("Collapsed process log summary must hide short UUID", procSummary.contains("11112222"));
        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, collapsed.get(2).kind);
        assertEquals("m5", collapsed.get(2).message.id);

        // 展开过程日志组后可核查明细；全展开模式也全部平铺
        List<DualSpeedGroupTimelineView.RenderBlock> expandedProc =
                DualSpeedGroupTimelineView.buildRenderBlocks(
                        timeline, Collections.singleton(collapsed.get(1).threadId), false);
        assertEquals(6, expandedProc.size());
        List<DualSpeedGroupTimelineView.RenderBlock> flatAll =
                DualSpeedGroupTimelineView.buildRenderBlocks(timeline, Collections.emptySet(), true);
        assertEquals(5, flatAll.size());

        // 3.4 超长技术报文 & 含 detail 字段消息：首屏突出核心结论，展开 100% 保留原文与细节
        String shortConclusion = "已定位到同步超时原因，只需把超时阈值从 5 秒调整为 12 秒。";
        String techDetail = "diff --git a/Sync.java b/Sync.java\n@@ -12,4 +12,4 @@\n-timeout=5000\n+timeout=12000\nT-0082 / S-2026-0412";
        DualSpeedGroupTimelineView.BodyCollapsePlan detailPlan =
                DualSpeedGroupTimelineView.planBodyDisplay(shortConclusion, techDetail);
        assertTrue(detailPlan.shouldCollapse);
        assertEquals(shortConclusion, detailPlan.previewText);
        assertEquals(shortConclusion, detailPlan.fullText);
        assertEquals(techDetail, detailPlan.detailText);
        assertEquals("查看技术细节", detailPlan.expandLabel);

        StringBuilder hugeTechReport = new StringBuilder();
        hugeTechReport.append("结论：构建脚本已通过，样品 S-2026-0412 与版本 v4.4.0 核验一致。\n");
        hugeTechReport.append("改动集中在两个解析文件，已补充回归用例。\n");
        for (int line = 1; line <= 30; line++) {
            hugeTechReport.append("    at io.github.shellmind.TraceLine.step").append(line)
                    .append("(TraceLine.java:").append(line * 10).append(") #").append(line).append('\n');
        }
        String rawHuge = hugeTechReport.toString();
        DualSpeedGroupTimelineView.BodyCollapsePlan longPlan =
                DualSpeedGroupTimelineView.planBodyDisplay(rawHuge, "");
        assertTrue(longPlan.shouldCollapse);
        assertTrue(longPlan.previewText.contains("结论：构建脚本已通过，样品 S-2026-0412 与版本 v4.4.0 核验一致。"));
        assertTrue(longPlan.previewText.length() < rawHuge.length() / 2);
        assertEquals("Full text must remain 100% verbatim without regex scrubbing", rawHuge, longPlan.fullText);
        assertEquals("展开完整内容", longPlan.expandLabel);
    }

    // ==================== 4. 4-Tab 视图净化 + 底层原号核对零退化 + 静态门禁 ====================

    @Test
    public void fourTabViewSanitizersAndPendingVerifyPreserveExactUnderlyingIdsAndAnchors() throws Exception {
        // 4.1 4-Tab 群标题、直聊标题/副标题与版本号散列净化
        assertEquals("产品方案讨论群",
                MobileRedesignViews.sanitizeRoomTitle("产品方案讨论群 · #a1b2c3d4", "group-17350000-a3f9"));
        assertEquals("未命名话题群",
                MobileRedesignViews.sanitizeRoomTitle("group-17350000-a3f9", "group-17350000-a3f9"));
        assertEquals("ShellMind",
                MobileRedesignViews.sanitizeRoomTitle("room-9f8e7d6c", "C:/workspace/ShellMind"));
        assertEquals("全员活跃大群",
                MobileRedesignViews.sanitizeRoomTitle("group-all", "@all"));

        RemoteCodexChat.Target fallbackTarget = new RemoteCodexChat.Target(
                "codex", "aaaa1111-4455-4b11-8899-aabbccddbbbb", "", "",
                "RUN_STATE_RUNNING", "2026-12-28T10:00:00Z", "实验项目 · 11112222…aaaa", "");
        String cleanTargetTitle = MobileRedesignViews.sanitizeDirectTargetTitle(fallbackTarget);
        assertEquals("Codex 对话", cleanTargetTitle);
        assertFalse(cleanTargetTitle.contains("#"));
        assertFalse(cleanTargetTitle.contains("bbbb"));

        String cleanTargetSub = MobileRedesignViews.sanitizeDirectTargetSubtitle(fallbackTarget);
        assertTrue(cleanTargetSub.contains("实验项目"));
        assertFalse(cleanTargetSub.contains("11112222"));

        assertEquals("4.4.0", MobileRedesignViews.sanitizeVersionLabel("4.4.0+g8a7b6c5d"));
        assertEquals("4.4.0", MobileRedesignViews.sanitizeVersionLabel("4.4.0-sha.9f8e7d6c"));
        assertEquals("4.4.0", MobileRedesignViews.sanitizeVersionLabel("4.4.0"));

        // 4.2 待核对发送横幅改用纯大白话（绝不糊 req-xxxx / SD-xxxx），同时底层 requestId / messageId / attachmentId / sha256 零退化
        String idleBanner = ProjectRoomDialog.formatPendingVerifyBannerText(false, false);
        String checkingBanner = ProjectRoomDialog.formatPendingVerifyBannerText(true, false);
        String missingBanner = ProjectRoomDialog.formatPendingVerifyBannerText(false, true);
        for (String banner : Arrays.asList(idleBanner, checkingBanner, missingBanner)) {
            assertFalse(banner.contains("req-"));
            assertFalse(banner.contains("SD-"));
            assertFalse(banner.contains("原号"));
        }
        assertTrue(checkingBanner.contains("正在核对刚才发出的消息"));

        // 底层精确核对能力验证：requestId + sentRequestId + attachmentId + sha256 完整无损
        Project room = new Project(new JSONObject().put("workspaceDir", "C:/repo/demo").put("title", "核心群"));
        JSONObject pAlpha = new JSONObject().put("id", "p-alpha").put("name", "反重力 · 11112222…aaaa")
                .put("canSend", true).put("active", true);
        String exactSha = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef";
        JSONObject attJson = new JSONObject()
                .put("id", "att-exact-09")
                .put("sha256", exactSha)
                .put("name", "spectrum.png")
                .put("kind", "image")
                .put("mime", "image/png")
                .put("size", 8192)
                .put("url", "/api/exoskeleton/project-room/upload/sha-1234567890abcdef12345678.png");
        JSONObject msgWithDetailAndAtt = new JSONObject()
                .put("id", "room-exact-55")
                .put("requestId", "req-exact-20261228")
                .put("from", "反重力 · 11112222…aaaa")
                .put("fromId", "p-alpha")
                .put("text", "请核对谱图")
                .put("detail", "峰值 1720 cm^-1，积分面积 4.12")
                .put("attachments", new JSONArray().put(attJson));
        Feed feed = new Feed();
        feed.merge(new Page(room, new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("participants", new JSONArray().put(pAlpha))
                .put("messages", new JSONArray().put(msgWithDetailAndAtt))), false);

        // extractMessageDetails 精确提取 detail
        Map<String, String> details = ProjectRoomDialog.extractMessageDetails(feed);
        assertEquals("峰值 1720 cm^-1，积分面积 4.12", details.get("room-exact-55"));

        // pendingSend 自动按 requestId 核对消解零退化
        JSONObject pending = new JSONObject().put("requestId", "req-exact-20261228");
        Message reconciled = ProjectRoomDialog.reconcilePendingSendWithFeed(pending, feed);
        assertNotNull(reconciled);
        assertEquals("room-exact-55", reconciled.id);
        assertEquals("req-exact-20261228", reconciled.requestId);

        // 附件底层 attachmentId / sha256 精确解析零退化
        List<HarnessV2Contracts.DualSpeedMessage> normalized =
                ProjectRoomDialog.normalizeMessagesForHumanDisplay(
                        feed.toDualSpeedMessages(room.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM), feed);
        ProjectRoomDialog.AttachmentTarget resolvedAtt = ProjectRoomDialog.resolveClickedAttachment(
                reconciled, normalized.get(0), normalized.get(0).attachments.get(0));
        assertNotNull(resolvedAtt);
        assertEquals("room-exact-55", resolvedAtt.messageId);
        assertEquals("att-exact-09", resolvedAtt.attachmentId);
        assertEquals(exactSha, resolvedAtt.sha256);

        // 4.3 静态门禁：4 个生产文件零彩色 emoji、零商业包名硬编码、保留全部 ProductTruthRegistry 群聊 UI 锚点
        for (String name : Arrays.asList(
                "ExoHostProfileStore.java",
                "ProjectRoomDialog.java",
                "DualSpeedGroupTimelineView.java",
                "MobileRedesignViews.java")) {
            String src = readMainJava(name);
            assertFalse(name + " must contain zero color emoji", MonoIcons.containsColorEmoji(src));
            String pkgTencent = "com." + "tencent.";
            String pkgAlibaba = "com." + "alibaba.";
            String pkgAlipay = "com." + "eg.android.";
            assertFalse(name + " must not hardcode commercial package names",
                    src.contains(pkgTencent) || src.contains(pkgAlibaba) || src.contains(pkgAlipay));
        }
        String roomSrc = readMainJava("ProjectRoomDialog.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_ROOM_UI_ANCHORS) {
            assertTrue("Missing ProductTruthRegistry room UI anchor: " + anchor, roomSrc.contains(anchor));
        }
    }
}
