package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.shellmind.ProjectRoomClient.*;
import static org.junit.Assert.*;

/**
 * W3 专项纯 JVM 单测：
 * 1. 免项目新建自由话题帖（group-*）createTopicGroup 协议请求体与响应解析；
 * 2. 匿名态 DualSpeedMessage 显示化名、防泄密拦截点击跳原会话、揭盲后自动恢复；
 * 3. ProjectRoomDialog.buildContextualActionCards 真实操作卡生成（转委托 & 沉淀知识卡，不再空 Map）；
 * 4. DesktopReportActivity / TurnReplyActivity 成果找回互通与干净大白话来源标识；
 * 5. MemoryCard / MemoryRef 讨论溯源字段解析与向后兼容、ExoMemorySyncClient 溯源提案、DualMemoryVault 关键词/FTS 过滤；
 * 6. 静态门禁：零彩色 emoji、零商业包名、零裸 new AlertDialog.Builder(、全部 ProductTruthRegistry 锚点完整。
 */
public class SwarmRoomMemoryAndOutcomeAuditTest {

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

    // ==================== 1. 免项目新建自由话题帖（首选 /api/exoskeleton/thought）与匿名拒降级 ====================

    @Test
    public void thoughtRoutePreferredAndAnonymousRefusesDowngradeOrDuplicateCreation() throws Exception {
        assertEquals("/api/exoskeleton/thought", ProjectRoomClient.THOUGHT_PATH);
        assertEquals("/api/exoskeleton/project-room", ProjectRoomClient.PROJECT_ROOM_PATH);

        // 1.1 首选唯一议题路由 POST /api/exoskeleton/thought action="create" 请求体（逐字对齐 thought-topic.mjs addSeats）
        // 1.1a 有指定成员：映射为 participants 对象数组（含 kind/hostId/sessionId，绝不发纯字符串数组或 memberIds）且 autoRun=true
        JSONObject thoughtReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "匿名方案盲审",
                "请对比两套架构的弱网稳定性",
                Arrays.asList("codex:sess-1", "antigravity:sess-2", "codex:sess-1"),
                true,
                true,
                "req-thought-01"
        );
        assertEquals("create", thoughtReq.getString("action"));
        assertEquals("匿名方案盲审", thoughtReq.getString("title"));
        assertEquals("请对比两套架构的弱网稳定性", thoughtReq.getString("question"));
        assertTrue(thoughtReq.getBoolean("anonymous"));
        assertTrue(thoughtReq.getBoolean("blindFirstRound"));
        assertEquals("mobile_room", thoughtReq.getJSONObject("origin").getString("clientKind"));
        assertEquals("req-thought-01", thoughtReq.getString("requestId"));
        assertFalse("Thought creation must NOT require workspaceDir", thoughtReq.has("workspaceDir"));
        assertFalse("Thought creation must use participants instead of memberIds", thoughtReq.has("memberIds"));
        assertTrue(thoughtReq.getBoolean("autoRun"));
        JSONArray seatsArr = thoughtReq.getJSONArray("participants");
        assertEquals(2, seatsArr.length());
        JSONObject seat0 = seatsArr.getJSONObject(0);
        assertEquals("existing_session", seat0.getString("kind"));
        assertEquals("codex", seat0.getString("hostId"));
        assertEquals("sess-1", seat0.getString("sessionId"));
        assertEquals("codex:sess-1", seat0.getString("participantId"));
        assertFalse("Must NOT fabricate perspective from host/model", seat0.has("perspective"));
        JSONObject seat1 = seatsArr.getJSONObject(1);
        assertEquals("existing_session", seat1.getString("kind"));
        assertEquals("antigravity", seat1.getString("hostId"));
        assertEquals("sess-2", seat1.getString("sessionId"));
        assertEquals("antigravity:sess-2", seat1.getString("participantId"));
        assertFalse(seat1.has("perspective"));

        // 1.1a-2 传入无 hostId:sessionId 的纯裸 ID 时优雅忽略，绝不发坏字符串数组导致后端 addSeats 报错
        JSONObject bareIdsOnlyReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "无宿主机标识回退校验",
                "检查降级安全",
                Collections.singletonList("bare-id-without-host"),
                false,
                false,
                false,
                "req-bare-safe"
        );
        assertFalse("Unqualified bare IDs must NOT emit broken participants array", bareIdsOnlyReq.has("participants"));
        assertFalse(bareIdsOnlyReq.getBoolean("autoRun"));
        assertFalse("origin.roomId should be omitted when not launched from a room",
                bareIdsOnlyReq.getJSONObject("origin").has("roomId"));

        // 1.1a-3 从已有群选同事发起议题时，origin 自动携带 origin.roomId（与 thought-topic.mjs 对齐）
        JSONObject fromRoomReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "群内延伸议题",
                "围绕接口方案再深挖",
                Collections.singletonList("codex:sess-1"),
                false,
                false,
                false,
                "req-from-room",
                "C:/repo/demo"
        );
        assertEquals("mobile_room", fromRoomReq.getJSONObject("origin").getString("clientKind"));
        assertEquals("C:/repo/demo", fromRoomReq.getJSONObject("origin").getString("roomId"));

        // 1.1b 空阵容 + 一键双脑：传 preset="pair", autoRun=true, blindFirstRound=true（不传 participants）
        JSONObject pairReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "一键双脑对撞",
                "这个方案有哪些潜在边界坑？",
                Collections.emptyList(),
                false,
                false,
                true,
                "req-thought-pair"
        );
        assertEquals("pair", pairReq.getString("preset"));
        assertTrue(pairReq.getBoolean("autoRun"));
        assertTrue(pairReq.getBoolean("blindFirstRound"));
        assertFalse(pairReq.has("participants"));
        assertFalse(pairReq.has("memberIds"));

        // 1.1c 空阵容仅开帖：不传 participants/preset 且显式 autoRun=false
        JSONObject openOnlyReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "自由讨论占位帖",
                "",
                Collections.emptyList(),
                false,
                false,
                false,
                "req-thought-empty"
        );
        assertFalse(openOnlyReq.has("participants"));
        assertFalse(openOnlyReq.has("preset"));
        assertFalse(openOnlyReq.has("memberIds"));
        assertTrue(openOnlyReq.has("autoRun"));
        assertFalse(openOnlyReq.getBoolean("autoRun"));

        // 1.1d 彻底解耦 anonymous 与 blindFirstRound：支持「非匿名 + 首轮独立盲写」与「匿名 + 非盲写自由讨论」
        JSONObject nonAnonBlindReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "实名首轮独立评审",
                "各自先独立写出改进建议",
                Arrays.asList("codex:sess-1", "antigravity:sess-2"),
                false,
                true,
                false,
                "req-non-anon-blind"
        );
        assertFalse("Non-anonymous blind first round must keep anonymous=false", nonAnonBlindReq.getBoolean("anonymous"));
        assertTrue("Non-anonymous blind first round must keep blindFirstRound=true", nonAnonBlindReq.getBoolean("blindFirstRound"));
        assertTrue(nonAnonBlindReq.getBoolean("autoRun"));
        assertEquals(2, nonAnonBlindReq.getJSONArray("participants").length());

        JSONObject anonOpenReq = ProjectRoomClient.buildCreateThoughtTopicRequest(
                "匿名自由圆桌",
                "匿名畅所欲言",
                Collections.singletonList("codex:sess-1"),
                true,
                false,
                false,
                "req-anon-open"
        );
        assertTrue("Anonymous non-blind topic must keep anonymous=true", anonOpenReq.getBoolean("anonymous"));
        assertFalse("Anonymous non-blind topic must keep blindFirstRound=false", anonOpenReq.getBoolean("blindFirstRound"));

        // 1.1e participants 绝不把模型名/显示名硬填为 perspective，仅在显式指定时携带 perspective，且产出完整 existing_session 对象
        JSONObject plainParticipant = ProjectRoomClient.buildThoughtParticipant("codex:sess-1", "");
        assertEquals("existing_session", plainParticipant.getString("kind"));
        assertEquals("codex", plainParticipant.getString("hostId"));
        assertEquals("sess-1", plainParticipant.getString("sessionId"));
        assertEquals("codex:sess-1", plainParticipant.getString("participantId"));
        assertFalse("Participant must NOT fabricate perspective when user did not specify one",
                plainParticipant.has("perspective"));
        JSONObject explicitPerspectiveParticipant =
                ProjectRoomClient.buildThoughtParticipant("codex:sess-1", "红队安全审查");
        assertEquals("existing_session", explicitPerspectiveParticipant.getString("kind"));
        assertEquals("codex", explicitPerspectiveParticipant.getString("hostId"));
        assertEquals("sess-1", explicitPerspectiveParticipant.getString("sessionId"));
        assertEquals("红队安全审查", explicitPerspectiveParticipant.getString("perspective"));
        // 显式透传 hostId/sessionId/label 且 perspective 等于 hostId 时自动忽略不硬填
        JSONObject hostNamedParticipant = ProjectRoomClient.buildExistingSessionParticipant(
                "antigravity", "sess-9", "antigravity:sess-9", "反重力 · 11112222…aaaa", "antigravity");
        assertEquals("antigravity", hostNamedParticipant.getString("hostId"));
        assertEquals("sess-9", hostNamedParticipant.getString("sessionId"));
        assertEquals("反重力", hostNamedParticipant.getString("label"));
        assertFalse(hostNamedParticipant.has("perspective"));

        // 1.2 查回议题结贴成果与 conclusion.stale 陈旧判定：action="read"
        JSONObject readReq = ProjectRoomClient.buildReadThoughtTopicRequest("topic-2026-01");
        assertEquals("read", readReq.getString("action"));
        assertEquals("topic-2026-01", readReq.getString("topicId"));
        assertEquals("mobile_room", readReq.getJSONObject("origin").getString("clientKind"));

        JSONObject readResp = new JSONObject()
                .put("ok", true)
                .put("thought", new JSONObject()
                        .put("topicId", "topic-2026-01")
                        .put("roomId", "group-2026-01")
                        .put("title", "匿名方案盲审")
                        .put("status", "concluded")
                        .put("conclusion", new JSONObject()
                                .put("text", "最终采纳方案 A，已同步归档。")
                                .put("stale", true))
                        .put("anonymous", true)
                        .put("revealed", true));
        ThoughtTopicSnapshot snap = ProjectRoomClient.parseThoughtTopicResponse(readResp);
        assertEquals("topic-2026-01", snap.topicId);
        assertEquals("group-2026-01", snap.roomId);
        assertEquals("concluded", snap.status);
        assertEquals("最终采纳方案 A，已同步归档。", snap.conclusion);
        assertTrue(snap.anonymous);
        assertTrue(snap.revealed);
        assertTrue("conclusion.stale==true must be parsed onto ThoughtTopicSnapshot", snap.conclusionStale);
        assertTrue(ProjectRoomDialog.isConclusionStaleForDelegation(snap, false));

        // 1.2b conclusion.stale==true 时转委托守卫必须明确拦截并提醒先回读最新楼层，绝不直接委托旧结论
        AtomicBoolean launchedDelegate = new AtomicBoolean(false);
        AtomicReference<String> staleWarn = new AtomicReference<>("");
        boolean allowedWhenStale = ProjectRoomDialog.guardDelegateBeforeLaunch(
                snap.conclusionStale,
                () -> launchedDelegate.set(true),
                staleWarn::set
        );
        assertFalse("Stale conclusion MUST block direct delegation", allowedWhenStale);
        assertFalse(launchedDelegate.get());
        assertEquals("已有新补充，原结论已陈旧，请先回读最新楼层", staleWarn.get());

        // 结论未陈旧时正常放行委托
        boolean allowedWhenFresh = ProjectRoomDialog.guardDelegateBeforeLaunch(
                false,
                () -> launchedDelegate.set(true),
                staleWarn::set
        );
        assertTrue(allowedWhenFresh);
        assertTrue(launchedDelegate.get());

        // 1.3 匿名不支持（anonymousSupported==false 或 errorCode=="anonymous_unsupported"）必须明确拒发，绝不降级
        JSONObject unsupFlag = new JSONObject().put("ok", true).put("anonymousSupported", false)
                .put("group", new JSONObject().put("groupId", "group-leaked-real"));
        JSONObject unsupCode = new JSONObject().put("ok", false).put("errorCode", "anonymous_unsupported");
        assertTrue(ProjectRoomClient.isAnonymousUnsupportedResponse(unsupFlag));
        assertTrue(ProjectRoomClient.isAnonymousUnsupportedResponse(unsupCode));
        for (JSONObject rejected : Arrays.asList(unsupFlag, unsupCode)) {
            try {
                ProjectRoomClient.parseCreatedTopicGroup(rejected, "盲审", true, true);
                fail("Anonymous unsupported response must throw AnonymousUnsupportedException and never downgrade");
            } catch (ProjectRoomClient.AnonymousUnsupportedException expected) {
                assertTrue(expected.getMessage().contains("实名"));
            }
        }

        // 1.4 仅当 /api/exoskeleton/thought 返回明确加密 404/405/501、非匿名、且无业务 errorCode 时才允许平滑回退
        for (int code : new int[]{404, 405, 501}) {
            ExoRemoteClient.EngineJsonResponse legacyNotImpl = new ExoRemoteClient.EngineJsonResponse(
                    false, code, new JSONObject(), "LAN", "http://127.0.0.1", true, "http_" + code);
            assertTrue("Non-anonymous 404/405/501 without errorCode may smoothly fallback to legacy create_group: " + code,
                    ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(legacyNotImpl, false));
            assertFalse("Anonymous mode MUST NEVER fallback to legacy real group on " + code,
                    ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(legacyNotImpl, true));
        }

        // 明确业务拒绝（400/403/409/422 或带 errorCode/code 的响应）绝不落入老 /api/exoskeleton/project-room 回退分支
        for (int bizCode : new int[]{400, 403, 409, 422}) {
            ExoRemoteClient.EngineJsonResponse bizReject = new ExoRemoteClient.EngineJsonResponse(
                    false, bizCode, new JSONObject().put("ok", false).put("error", "业务校验未通过"),
                    "LAN", "http://127.0.0.1", true, "http_" + bizCode);
            assertFalse("Business rejection " + bizCode + " MUST NOT fallback to legacy create_group",
                    ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(bizReject, false));
            assertFalse(ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(bizReject, true));
        }
        ExoRemoteClient.EngineJsonResponse coded404 = new ExoRemoteClient.EngineJsonResponse(
                false, 404, new JSONObject().put("ok", false).put("errorCode", "room_not_authorized"),
                "LAN", "http://127.0.0.1", true, "http_404");
        assertFalse("404 with explicit business errorCode MUST NOT fallback to legacy create_group",
                ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(coded404, false));

        // 超时(outcomeUnknown) 与 5xx 严禁回退或另建新群
        ExoRemoteClient.EngineJsonResponse timeoutResp = new ExoRemoteClient.EngineJsonResponse(
                false, 0, new JSONObject(), "LAN", "http://127.0.0.1", false, "timeout", true);
        ExoRemoteClient.EngineJsonResponse server500 = new ExoRemoteClient.EngineJsonResponse(
                false, 500, new JSONObject(), "LAN", "http://127.0.0.1", true, "http_500");
        ExoRemoteClient.EngineJsonResponse server502 = new ExoRemoteClient.EngineJsonResponse(
                false, 502, new JSONObject(), "LAN", "http://127.0.0.1", true, "http_502");
        for (ExoRemoteClient.EngineJsonResponse noRetry : Arrays.asList(timeoutResp, server500, server502)) {
            assertFalse(ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(noRetry, false));
            assertFalse(ProjectRoomClient.shouldFallbackThoughtToLegacyCreateGroup(noRetry, true));
        }

        // 1.5 ProjectRoomDialog 诚实提示文案核验（不静默发进实名真群 / 不另建新群）
        String anonErrMsg = ProjectRoomDialog.formatCreateTopicFailureMessage(
                new ProjectRoomClient.AnonymousUnsupportedException("当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。"),
                true);
        assertTrue(anonErrMsg.contains("不支持匿名") && anonErrMsg.contains("实名"));

        String unknownErrMsg = ProjectRoomDialog.formatCreateTopicFailureMessage(
                new ProjectRoomClient.OutcomeUnknownException("自由话题创建请求已发出但回包未能确认，未自动重发或另建新群，请刷新列表核对。"),
                false);
        assertTrue(unknownErrMsg.contains("未能确认") && unknownErrMsg.contains("另建新群"));

        String anonGenericErr = ProjectRoomDialog.formatCreateTopicFailureMessage(
                new IllegalStateException("网络中断"), true);
        assertTrue(anonGenericErr.contains("未改发进实名真群"));
    }

    @Test
    public void createTopicGroupBuildsWorkspaceFreePayloadAndParsesGroupResponse() throws Exception {
        assertEquals("/api/exoskeleton/project-room", ProjectRoomClient.PROJECT_ROOM_PATH);

        // 普通自由话题帖：免 workspaceDir，不附带多余匿名/盲写扩展字段（兼容老后端）
        JSONObject plainReq = ProjectRoomClient.buildCreateTopicGroupRequest(
                "周会架构头脑风暴",
                Arrays.asList("codex:sess-1", "antigravity:sess-2", "codex:sess-1", " "),
                false,
                false,
                "req-topic-001"
        );
        assertEquals("create_group", plainReq.getString("action"));
        assertEquals("周会架构头脑风暴", plainReq.getString("title"));
        assertEquals("req-topic-001", plainReq.getString("requestId"));
        assertFalse("Topic group creation must NOT require workspaceDir", plainReq.has("workspaceDir"));
        assertFalse("Plain topic group must NOT attach anonymous flag", plainReq.has("anonymous"));
        assertFalse("Plain topic group must NOT attach blindFirstRound flag", plainReq.has("blindFirstRound"));
        assertEquals(2, plainReq.getJSONArray("memberIds").length());
        assertEquals("codex:sess-1", plainReq.getJSONArray("memberIds").getString(0));
        assertEquals("antigravity:sess-2", plainReq.getJSONArray("memberIds").getString(1));

        // 匿名 + 首轮盲评自由话题帖：显式携带 anonymous 与 blindFirstRound
        JSONObject anonReq = ProjectRoomClient.buildCreateTopicGroupRequest(
                "匿名方案盲审",
                Collections.singletonList("dsh:sess-9"),
                true,
                true,
                "req-topic-002"
        );
        assertEquals("create_group", anonReq.getString("action"));
        assertFalse(anonReq.has("workspaceDir"));
        assertTrue(anonReq.getBoolean("anonymous"));
        assertTrue(anonReq.getBoolean("blindFirstRound"));

        // 空标题或超长标题必须拦截
        try {
            ProjectRoomClient.buildCreateTopicGroupRequest("   ", Collections.emptyList(), false, false, "r1");
            fail("Blank title must fail");
        } catch (IllegalStateException expected) {}

        // 响应解析支持 group-* 免目录标识
        JSONObject serverResp = new JSONObject()
                .put("ok", true)
                .put("group", new JSONObject()
                        .put("groupId", "group-1735450000-abcd")
                        .put("title", "匿名方案盲审")
                        .put("anonymous", true)
                        .put("blindFirstRound", true));
        Project created = ProjectRoomClient.parseCreatedTopicGroup(serverResp, "兜底标题", true, true);
        assertEquals("group-1735450000-abcd", created.dir);
        assertEquals("匿名方案盲审", created.title);
        assertTrue(created.isCustomGroup);
        assertTrue(created.anonymousMode);
        assertTrue(created.blindFirstRound);

        // Draft 与 Message 匿名字段条件序列化与老数据向后兼容
        Feed feed = new Feed();
        JSONObject pageJson = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", created.dir)
                .put("participants", new JSONArray().put(new JSONObject()
                        .put("id", "codex:sess-1").put("name", "Codex").put("canSend", true).put("active", true)))
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "m-legacy").put("from", "Codex").put("fromId", "codex:sess-1").put("text", "老格式消息"))
                        .put(new JSONObject().put("id", "m-anon").put("from", "Codex").put("fromId", "codex:sess-1")
                                .put("text", "盲评意见").put("anonymous", true).put("anonymousAlias", "评委甲").put("revealed", false)));
        feed.merge(new Page(created, pageJson), false);

        Message legacyMsg = feed.messages.get("m-legacy");
        assertNotNull(legacyMsg);
        assertFalse(legacyMsg.anonymous);
        assertEquals("", legacyMsg.anonymousAlias);
        assertFalse(legacyMsg.revealed);

        Message anonMsg = feed.messages.get("m-anon");
        assertNotNull(anonMsg);
        assertTrue(anonMsg.anonymous);
        assertEquals("评委甲", anonMsg.anonymousAlias);
        assertFalse(anonMsg.revealed);

        // 普通草稿 payload 严禁附带 anonymous 字段
        Draft normalDraft = new Draft(created, "普通发言", "", Collections.singletonList("codex:sess-1"), feed);
        JSONObject normalBody = normalDraft.body();
        assertFalse(normalBody.has("anonymous"));
        assertFalse(normalBody.has("anonymousAlias"));

        // 匿名草稿 payload 才附带 anonymous 字段
        Draft anonDraft = new Draft(created, "匿名建议", "", "",
                Collections.singletonList("codex:sess-1"), false, Collections.emptyList(),
                true, "评委乙", false, feed, null);
        JSONObject anonBody = anonDraft.body();
        assertTrue(anonBody.getBoolean("anonymous"));
        assertEquals("评委乙", anonBody.getString("anonymousAlias"));
        assertFalse(anonBody.has("revealed"));
    }

    // ==================== 2. 匿名态显示化名与防泄密拦截、揭盲后恢复 ====================

    @Test
    public void anonymousMessageMasksIdentityBlocksJumpUntilRevealed() throws Exception {
        Project room = new Project(new JSONObject()
                .put("workspaceDir", "group-blind-2026")
                .put("title", "架构盲评会")
                .put("anonymous", true));
        JSONObject person = new JSONObject()
                .put("id", "antigravity:sess-secret-99")
                .put("name", "反重力 · 主控台")
                .put("canSend", true)
                .put("active", true);
        JSONObject hiddenRow = new JSONObject()
                .put("id", "msg-blind-1")
                .put("from", "反重力 · 主控台")
                .put("fromId", "antigravity:sess-secret-99")
                .put("text", "方案 A 的边界风险更低，建议优先采用。")
                .put("anonymous", true)
                .put("anonymousAlias", "评审员 1 号")
                .put("revealed", false);
        Feed feed = new Feed();
        feed.merge(new Page(room, new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("participants", new JSONArray().put(person))
                .put("messages", new JSONArray().put(hiddenRow))), false);

        List<HarnessV2Contracts.DualSpeedMessage> rawDual =
                feed.toDualSpeedMessages(room.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM);
        List<HarnessV2Contracts.DualSpeedMessage> normalized =
                ProjectRoomDialog.normalizeMessagesForHumanDisplay(rawDual, feed);
        assertEquals(1, normalized.size());
        HarnessV2Contracts.DualSpeedMessage masked = normalized.get(0);

        // 未揭盲态：只展示化名，绝不泄密真实模型名或宿主名
        assertTrue(masked.isAnonymousProtected());
        assertEquals("评审员 1 号", masked.actor);
        assertEquals("评审员 1 号", DualSpeedGroupTimelineView.resolveDisplaySenderName(masked));
        assertFalse(masked.actor.contains("反重力"));
        assertFalse("Unrevealed anonymous message must block jumping to original session",
                DualSpeedGroupTimelineView.canJumpToOriginalSession(masked));

        // 速览卡同样不泄密真实作者
        HarnessV2Contracts.CatchupBullet bullet =
                new HarnessV2Contracts.CatchupBullet("decision", "建议采用方案 A", "msg-blind-1", "", "");
        assertEquals("评审员 1 号",
                DualSpeedGroupTimelineView.briefSpeaker(room.dir, room.dir, normalized, bullet));

        // 点击发送者：必须拦截并给出防泄密提示，绝不触发打开原会话
        AtomicBoolean openedOriginal = new AtomicBoolean(false);
        AtomicReference<String> blockedHint = new AtomicReference<>("");
        boolean jumpedBeforeReveal = ProjectRoomDialog.handleSenderSelection(
                masked,
                () -> openedOriginal.set(true),
                blockedHint::set
        );
        assertFalse(jumpedBeforeReveal);
        assertFalse(openedOriginal.get());
        assertEquals(DualSpeedGroupTimelineView.ANONYMOUS_JUMP_BLOCKED_HINT, blockedHint.get());

        // 揭盲后：sameMessage 返回 false 触发刷新，真实名恢复，点击允许跳原会话
        JSONObject revealedRow = new JSONObject(hiddenRow.toString()).put("revealed", true);
        feed.merge(new Page(room, new JSONObject()
                .put("ok", true)
                .put("workspaceDir", room.dir)
                .put("participants", new JSONArray().put(person))
                .put("messages", new JSONArray().put(revealedRow))), false);
        List<HarnessV2Contracts.DualSpeedMessage> afterReveal =
                ProjectRoomDialog.normalizeMessagesForHumanDisplay(
                        feed.toDualSpeedMessages(room.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM), feed);
        HarnessV2Contracts.DualSpeedMessage unmasked = afterReveal.get(0);

        assertFalse(unmasked.isAnonymousProtected());
        assertFalse(DualSpeedGroupTimelineView.sameMessage(masked, unmasked));
        assertEquals("反重力 · 主控台", unmasked.actor);
        assertTrue(DualSpeedGroupTimelineView.canJumpToOriginalSession(unmasked));

        boolean jumpedAfterReveal = ProjectRoomDialog.handleSenderSelection(
                unmasked,
                () -> openedOriginal.set(true),
                blockedHint::set
        );
        assertTrue(jumpedAfterReveal);
        assertTrue(openedOriginal.get());
    }

    // ==================== 3. DualSpeedGroupTimelineView 真实 ContextualActionCard 接线 ====================

    @Test
    public void buildContextualActionCardsGeneratesDelegateAndSaveMemoryCardsForSubstantiveReplies() throws Exception {
        Project topicRoom = new Project(new JSONObject()
                .put("workspaceDir", "group-design-2026")
                .put("title", "前端重构话题")
                .put("isCustomGroup", true));

        String technicalConclusion = "结论：样品 S-2026-0412 对应接口已完成排查，建议把重试超时调到 12 秒并补充单测。\n"
                + "关键堆栈：at io.github.shellmind.SyncWorker.run(SyncWorker.java:88)";

        JSONObject mUser = new JSONObject().put("id", "m-u1").put("self", true).put("fromId", "owner")
                .put("text", "大家看一下重构结论");
        JSONObject mProcLog = new JSONObject().put("id", "m-p1").put("from", "Codex").put("fromId", "codex:1")
                .put("text", "已认领任务 T-0091");
        JSONObject mShortAck = new JSONObject().put("id", "m-s1").put("from", "Codex").put("fromId", "codex:1")
                .put("text", "好的，马上看");
        JSONObject mConclusion = new JSONObject().put("id", "m-c1").put("from", "Codex").put("fromId", "codex:1")
                .put("text", technicalConclusion).put("threadId", "th-review-1").put("refVersionId", "v2");
        JSONObject mMilestone = new JSONObject().put("id", "m-m1").put("from", "反重力").put("fromId", "antigravity:1")
                .put("kind", "milestone").put("milestone", true)
                .put("text", "接口联调全部通过，准备进入验收阶段。");

        Feed feed = new Feed();
        feed.merge(new Page(topicRoom, new JSONObject()
                .put("ok", true)
                .put("workspaceDir", topicRoom.dir)
                .put("participants", new JSONArray())
                .put("messages", new JSONArray().put(mUser).put(mProcLog).put(mShortAck).put(mConclusion).put(mMilestone))),
                false);

        List<HarnessV2Contracts.DualSpeedMessage> dualMsgs =
                ProjectRoomDialog.normalizeMessagesForHumanDisplay(
                        feed.toDualSpeedMessages(topicRoom.dir, HarnessV2Contracts.SpaceKind.PROJECT_ROOM), feed);
        Map<String, HarnessV2Contracts.ContextualActionCard> cards =
                ProjectRoomDialog.buildContextualActionCards(dualMsgs, feed);

        assertFalse("ContextualActionCard map must NOT be empty", cards.isEmpty());
        assertEquals(2, cards.size());
        assertNull("User messages should not get redundant action cards", cards.get("m-u1"));
        assertNull("Machine process logs should not get action cards", cards.get("m-p1"));
        assertNull("Short chatter should not get action cards", cards.get("m-s1"));

        HarnessV2Contracts.ContextualActionCard conclusionCard = cards.get("m-c1");
        assertNotNull(conclusionCard);
        assertEquals("转给电脑执行", conclusionCard.primaryLabel);
        assertEquals("沉淀为知识卡", conclusionCard.secondaryLabel);
        assertEquals("group-design-2026", conclusionCard.targetHostId);
        assertEquals("m-c1", conclusionCard.targetSessionId);
        assertEquals("v2", conclusionCard.refVersionId);

        HarnessV2Contracts.ContextualActionCard milestoneCard = cards.get("m-m1");
        assertNotNull(milestoneCard);
        assertEquals("里程碑后续操作", milestoneCard.title);

        // 转委托提示词保留原文零正则清洗，并适配免目录自由话题上下文
        HarnessV2Contracts.DualSpeedMessage targetMsg = dualMsgs.get(3);
        String delegatePrompt = ProjectRoomDialog.buildDelegatePromptFromRoomMessage(topicRoom, targetMsg);
        assertTrue(delegatePrompt.contains("自由话题「前端重构话题」"));
        assertTrue(delegatePrompt.contains("第 2 版"));
        assertTrue("Delegate prompt must preserve exact message body verbatim",
                delegatePrompt.contains(technicalConclusion));

        // 沉淀知识卡来源溯源精确传递
        ExoMemorySyncClient.MemorySourceProvenance prov =
                ProjectRoomDialog.buildMemoryProvenanceFromRoomMessage(topicRoom, targetMsg);
        assertEquals("group-design-2026", prov.sourceRoomId);
        assertEquals("th-review-1", prov.sourceThreadId);
        assertEquals("m-c1", prov.sourceMessageId);

        JSONObject proposeWithProv = ExoMemorySyncClient.buildMemoryProposePayload(
                "mobile-notes", "前端重构话题 · 讨论结论", technicalConclusion, prov);
        assertEquals("group-design-2026", proposeWithProv.getString("sourceRoomId"));
        assertEquals("th-review-1", proposeWithProv.getString("sourceThreadId"));
        assertEquals("m-c1", proposeWithProv.getString("sourceMessageId"));

        // 无溯源提案保持完全向后兼容
        JSONObject proposePlain = ExoMemorySyncClient.buildMemoryProposePayload(
                "mobile-notes", "普通标题", "普通内容");
        assertFalse(proposePlain.has("sourceRoomId"));
        assertFalse(proposePlain.has("sourceThreadId"));
        assertFalse(proposePlain.has("sourceMessageId"));

        // 确认 ProjectRoomDialog.renderDualSpeedTimeline 已真实接线，不再传 Collections.emptyMap()
        String roomSrc = readMainJava("ProjectRoomDialog.java");
        assertTrue(roomSrc.contains("buildContextualActionCards(renderedDualMessages, feed)"));
        assertFalse("renderDualSpeedTimeline must not pass hardcoded Collections.emptyMap() for actions",
                roomSrc.contains("activeCatchupBrief,\n                java.util.Collections.emptyMap(),"));
    }

    // ==================== 4. 成果找回互通（DesktopReportActivity & TurnReplyActivity） ====================

    @Test
    public void reportAndTurnReplyExtractDiscussionLinksWithCleanHumanBadges() throws Exception {
        // 4.1 电脑汇报携带免目录自由话题 topicId / group-*
        JSONObject topicRow = new JSONObject()
                .put("reportId", "rep-topic-1")
                .put("title", "重构排查完成")
                .put("text", "已完成接口改造并通过测试。")
                .put("hostId", "codex")
                .put("topicId", "group-1735450000-a1b2")
                .put("topicTitle", "重构专项讨论 · #a1b2c3d4");
        DesktopReports.Report topicReport = new DesktopReports.Report(topicRow, 1735450000000L);
        DesktopReportActivity.DiscussionLink topicLink =
                DesktopReportActivity.extractDiscussionLink(topicRow, topicReport);
        assertTrue(topicLink.available());
        assertTrue(topicLink.topicGroup);
        assertEquals("group-1735450000-a1b2", topicLink.roomId);
        assertEquals("来源：自由话题 · 重构专项讨论", topicLink.sourceBadge);
        assertFalse(topicLink.sourceBadge.contains("#a1b2c3d4"));
        assertFalse(topicLink.sourceBadge.contains("group-1735"));

        // 4.2 电脑汇报 workspaceDir 直接为 @all
        JSONObject allRow = new JSONObject()
                .put("reportId", "rep-all-2")
                .put("title", "全员进展汇总")
                .put("text", "今日三项任务均已落地。")
                .put("workspaceDir", "@all");
        DesktopReports.Report allReport = new DesktopReports.Report(allRow, 1735450001000L);
        DesktopReportActivity.DiscussionLink allLink =
                DesktopReportActivity.extractDiscussionLink(allRow, allReport);
        assertTrue(allLink.available());
        assertEquals("@all", allLink.roomId);
        assertEquals("来源：全员大群", allLink.sourceBadge);

        // 4.3 普通汇报（无 roomId）：展示友好中文来源名
        JSONObject plainRow = new JSONObject()
                .put("reportId", "rep-plain-3")
                .put("title", "脚本运行完毕")
                .put("text", "全部数据已导出。")
                .put("hostId", "antigravity");
        DesktopReports.Report plainReport = new DesktopReports.Report(plainRow, 1735450002000L);
        DesktopReportActivity.DiscussionLink plainLink =
                DesktopReportActivity.extractDiscussionLink(plainRow, plainReport);
        assertFalse(plainLink.available());
        assertEquals("来源：反重力", plainLink.sourceBadge);

        // 4.4 TurnReplyActivity 关联讨论定位与来源净化
        RemoteCodexChat.Target groupTarget = new RemoteCodexChat.Target(
                "codex", "sess-1234", "group-99887766", "方案论证",
                "idle", "2026-12-29T04:00:00Z", "方案论证 · #abcdef12", "");
        String assocGroup = TurnReplyActivity.resolveAssociatedRoomId(groupTarget, "", "");
        assertEquals("group-99887766", assocGroup);
        String groupBadge = TurnReplyActivity.formatCleanSourceLabel(groupTarget, assocGroup);
        assertEquals("来源：自由话题 · 方案论证", groupBadge);
        assertFalse(groupBadge.contains("abcdef12"));
        assertFalse(groupBadge.contains("group-9988"));

        RemoteCodexChat.Target repoTarget = new RemoteCodexChat.Target(
                "antigravity", "sess-5678", "C:/repo/ShellMind", "修复测试",
                "idle", "2026-12-29T04:00:00Z", "ShellMind", "");
        String assocRepo = TurnReplyActivity.resolveAssociatedRoomId(repoTarget, "", "");
        assertEquals("C:/repo/ShellMind", assocRepo);
        assertEquals("来源：项目讨论 · ShellMind",
                TurnReplyActivity.formatCleanSourceLabel(repoTarget, assocRepo));
    }

    // ==================== 5. 知识资产讨论溯源与移动端本地关键词/FTS 过滤 ====================

    @Test
    public void memoryCardAndRefPreserveDiscussionProvenanceAndSupportLocalSearch() throws Exception {
        // 5.1 远端 JSON 解析：兼顾带讨论溯源新卡片与无溯源老卡片
        String remotePayload = new JSONObject()
                .put("cards", new JSONArray()
                        .put(new JSONObject()
                                .put("id", "cortex/domains/work.md#1")
                                .put("path", "cortex/domains/work.md")
                                .put("title", "弱网重连策略")
                                .put("summary", "手机切 4G 后使用 3 秒退避间隔核对原号")
                                .put("category", "work")
                                .put("sourceRoomId", "group-net-2026")
                                .put("sourceThreadId", "th-net-1")
                                .put("sourceMessageId", "room-msg-88"))
                        .put(new JSONObject()
                                .put("id", "cortex/canon/style.md")
                                .put("path", "cortex/canon/style.md")
                                .put("text", "汇报优先先说结论再展开步骤")
                                .put("category", "canon")))
                .toString();

        List<DualMemoryVault.MemoryCard> parsed = DualMemoryVault.parseRemoteMemoryCardsJson(remotePayload);
        assertEquals(2, parsed.size());

        DualMemoryVault.MemoryCard fromRoom = parsed.get(0);
        assertTrue(fromRoom.hasDiscussionSource());
        assertEquals("group-net-2026", fromRoom.sourceRoomId);
        assertEquals("th-net-1", fromRoom.sourceThreadId);
        assertEquals("room-msg-88", fromRoom.sourceMessageId);
        assertEquals("来自讨论帖", fromRoom.sourceDisplayLabel());
        assertEquals("work · 来自讨论帖", PocketAndMemoryDialogController.formatMemoryCardBadge(fromRoom));
        JSONObject serialized = fromRoom.toJson();
        assertEquals("group-net-2026", serialized.getString("sourceRoomId"));
        assertEquals("th-net-1", serialized.getString("sourceThreadId"));
        assertEquals("room-msg-88", serialized.getString("sourceMessageId"));

        DualMemoryVault.MemoryCard legacyDesktop = parsed.get(1);
        assertFalse(legacyDesktop.hasDiscussionSource());
        assertEquals("", legacyDesktop.sourceRoomId);
        assertEquals("电脑同步", legacyDesktop.sourceDisplayLabel());
        assertEquals("核心原则 · 电脑同步", PocketAndMemoryDialogController.formatMemoryCardBadge(legacyDesktop));

        // 本地卡片（旧 6 参构造器 100% 向后兼容）
        DualMemoryVault.MemoryCard localCard = new DualMemoryVault.MemoryCard(
                "local_pref_1", "出差订酒店优先选靠地铁站", "个人习惯", "local", false, 1735450000000L);
        assertFalse(localCard.hasDiscussionSource());
        assertEquals("本机", localCard.sourceDisplayLabel());
        assertEquals("个人习惯 · 本机", PocketAndMemoryDialogController.formatMemoryCardBadge(localCard));

        DualMemoryVault.MemoryCard staleCard = new DualMemoryVault.MemoryCard(
                "local_pref_old", "旧版弱网重连方案（已废弃）", "个人习惯", "local", true, 1735440000000L);

        // 5.2 ExoRemoteClient.MemoryRef 溯源解析与转 MemoryCard 透传
        JSONArray refsJson = new JSONArray()
                .put(new JSONObject()
                        .put("id", "ref-1")
                        .put("path", "cortex/domains/work.md")
                        .put("title", "弱网重连策略")
                        .put("summary", "3 秒退避核对")
                        .put("category", "work")
                        .put("provenance", new JSONObject()
                                .put("roomId", "group-net-2026")
                                .put("threadId", "th-net-1")
                                .put("messageId", "room-msg-88")))
                .put(new JSONObject()
                        .put("id", "ref-legacy")
                        .put("path", "cortex/canon/style.md")
                        .put("title", "回答风格")
                        .put("summary", "简洁明了"));
        List<ExoRemoteClient.MemoryRef> refs = ExoRemoteClient.parseMemoryRefs(refsJson);
        assertEquals(2, refs.size());
        assertTrue(refs.get(0).hasDiscussionSource());
        assertEquals("group-net-2026", refs.get(0).sourceRoomId);
        assertEquals("th-net-1", refs.get(0).sourceThreadId);
        assertEquals("room-msg-88", refs.get(0).sourceMessageId);
        assertEquals("来自讨论帖", refs.get(0).sourceDisplayLabel());

        DualMemoryVault.MemoryCard converted = refs.get(0).toMemoryCard();
        assertEquals("group-net-2026", converted.sourceRoomId);
        assertEquals("th-net-1", converted.sourceThreadId);
        assertEquals("room-msg-88", converted.sourceMessageId);

        assertFalse(refs.get(1).hasDiscussionSource());
        assertEquals("电脑同步", refs.get(1).sourceDisplayLabel());

        // 旧 6 参 MemoryRef 构造器保持向后兼容
        ExoRemoteClient.MemoryRef legacyRef = new ExoRemoteClient.MemoryRef(
                "id-old", "cortex/a.md", "标题", "摘要", "分类", false);
        assertEquals("", legacyRef.sourceRoomId);
        assertFalse(legacyRef.hasDiscussionSource());

        // 5.3 本地关键词实时过滤：多词 AND、来源标注搜索、活跃优先过时
        List<DualMemoryVault.MemoryCard> pool = Arrays.asList(staleCard, fromRoom, legacyDesktop, localCard);
        List<DualMemoryVault.MemoryCard> hitWeakNet = DualMemoryVault.filterMemoryCardsByQuery(pool, "弱网 重连");
        assertEquals(2, hitWeakNet.size());
        assertEquals("Active card must rank ahead of stale card", fromRoom.id, hitWeakNet.get(0).id);
        assertEquals(staleCard.id, hitWeakNet.get(1).id);

        List<DualMemoryVault.MemoryCard> hitBySource = DualMemoryVault.filterMemoryCardsByQuery(pool, "来自讨论帖");
        assertEquals(1, hitBySource.size());
        assertEquals(fromRoom.id, hitBySource.get(0).id);

        List<DualMemoryVault.MemoryCard> hitMetro = DualMemoryVault.searchMemoryCardsLocal(null, pool, "地铁");
        assertEquals(1, hitMetro.size());
        assertEquals(localCard.id, hitMetro.get(0).id);

        assertEquals(4, DualMemoryVault.filterMemoryCardsByQuery(pool, "   ").size());
        assertTrue(DualMemoryVault.filterMemoryCardsByQuery(pool, "完全不存在的词").isEmpty());
    }

    // ==================== 6. 静态硬门禁（零彩色 emoji、零商业包名、零裸 AlertDialog、全部锚点完整） ====================

    @Test
    public void staticHardGatesHoldAcrossAllModifiedProductionFiles() throws Exception {
        List<String> zeroEmojiFiles = Arrays.asList(
                "HarnessV2Contracts.java",
                "ProjectRoomClient.java",
                "ProjectRoomDialog.java",
                "DualSpeedGroupTimelineView.java",
                "DesktopReportActivity.java",
                "TurnReplyActivity.java",
                "DualMemoryVault.java",
                "ExoMemorySyncClient.java",
                "PocketAndMemoryDialogController.java"
        );
        List<String> modifiedFiles = new ArrayList<>(zeroEmojiFiles);
        modifiedFiles.add("ExoRemoteClient.java");

        String pkgTencent = "com." + "tencent.";
        String pkgAlibaba = "com." + "alibaba.";
        String pkgAlipay = "com." + "eg.android.";

        for (String name : zeroEmojiFiles) {
            String src = readMainJava(name);
            assertFalse(name + " must contain zero color emoji", MonoIcons.containsColorEmoji(src));
        }

        // ExoRemoteClient 新增的 MemoryRef 溯源区与 parseMemoryRefs 同样保持零彩色 emoji
        String exoSrc = readMainJava("ExoRemoteClient.java");
        int memRefStart = exoSrc.indexOf("public static final class MemoryRef");
        int memRefEnd = exoSrc.indexOf("public static final class AgentHostInfo", memRefStart);
        assertTrue(memRefStart > 0 && memRefEnd > memRefStart);
        assertFalse("ExoRemoteClient.MemoryRef must contain zero color emoji",
                MonoIcons.containsColorEmoji(exoSrc.substring(memRefStart, memRefEnd)));

        for (String name : modifiedFiles) {
            String src = readMainJava(name);
            assertFalse(name + " must not hardcode commercial package names",
                    src.contains(pkgTencent) || src.contains(pkgAlibaba) || src.contains(pkgAlipay));
            assertEquals(name + " must contain zero raw AlertDialog.Builder instantiations",
                    0, countOccurrences(src, "new AlertDialog.Builder("));
        }

        // ProductTruthRegistry 全部必需 UI 锚点完整无缺
        String roomSrc = readMainJava("ProjectRoomDialog.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_ROOM_UI_ANCHORS) {
            assertTrue("Missing REQUIRED_ROOM_UI_ANCHORS in ProjectRoomDialog: " + anchor,
                    roomSrc.contains(anchor));
        }

        String reportSrc = readMainJava("DesktopReportActivity.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_REPORT_UI_ANCHORS) {
            assertTrue("Missing REQUIRED_REPORT_UI_ANCHORS in DesktopReportActivity: " + anchor,
                    reportSrc.contains(anchor));
        }
        assertTrue(reportSrc.contains("if(developerMode && report.update==null)builder.setNeutralButton(\"检查更新\""));
        assertEquals("DesktopReportActivity must retain exactly 3 developer-gated PairedUpdate.show sites",
                3, countOccurrences(reportSrc, "PairedUpdate.show("));

        String replySrc = readMainJava("TurnReplyActivity.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_REPLY_UI_ANCHORS) {
            assertTrue("Missing REQUIRED_REPLY_UI_ANCHORS in TurnReplyActivity: " + anchor,
                    replySrc.contains(anchor));
        }

        String memDlgSrc = readMainJava("PocketAndMemoryDialogController.java");
        assertTrue(memDlgSrc.contains("照上次的来"));
        assertTrue(memDlgSrc.contains("标过时"));
        assertTrue(memDlgSrc.contains("恢复"));
        assertTrue(memDlgSrc.contains("searchMemoryCardsLocal"));
    }
}
