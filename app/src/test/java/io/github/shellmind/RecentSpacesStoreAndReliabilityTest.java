package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Wave 1 — Worker M1 底座与消息收发/实时同步可靠性专项单元测试：
 * 1. RecentSpacesStore（4 类空间持久化账本、置顶与最近访问排序、草稿/滚动位/活态、按 hostId 分桶目录热缓存与群列表热缓存）；
 * 2. ProjectRoomClient（requestId/clientRequestId 匹配、roomSeq 防倒灌、seq/atMs 稳定排序、乐观上屏与收敛、Windows 路径归一化）；
 * 3. RemoteCodexChat + RemoteConversationState（Windows 路径归一化、LRU 8 会话热缓存与滚动位、乐观状态与草稿持久化、10 分钟快轮询+busy 联动、防误判 REPLIED）；
 * 4. ExoStreamHub（room.updated / session.updated / session.reply_ready 推送与活跃状态、断连 45s 宽限保留 pendingSends 接住重连补帧、OrphanReplayListener 接管迟到补帧）；
 * 5. ExoRemoteClient 超时预算校准（USB/LAN 26s, REMOTE 32s）+ CommandCoordinator 异步 queued 闭环跟踪器。
 */
public class RecentSpacesStoreAndReliabilityTest {

    private static final String TEST_KEY_B64 = Base64.getEncoder().encodeToString(new byte[]{
            21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36,
            37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52
    });
    private static final String TEST_KEY_ID = "d9e8f7a6";

    @After
    public void tearDown() {
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
        CommandCoordinator.cancelAllQueuedReplyTrackers();
    }

    private static final class MapValues implements RecentSpacesStore.Values {
        final Map<String, String> data = new HashMap<>();

        @Override
        public synchronized String get(String key) {
            return data.getOrDefault(key, "");
        }

        @Override
        public synchronized void put(String key, String value) {
            data.put(key, value == null ? "" : value);
        }

        @Override
        public synchronized void remove(String key) {
            data.remove(key);
        }
    }

    // ==================== 1. RecentSpacesStore 统一账本与分桶热缓存 ====================

    @Test
    public void recentSpacesStorePersistsOrderingPinningDraftsScrollAndBucketsAcrossRestart() throws Exception {
        MapValues backing = new MapValues();
        RecentSpacesStore store = new RecentSpacesStore(backing);

        String pairA = "pair-alpha";
        String idLocal = RecentSpacesStore.localSpaceId("main");
        String idDirect = RecentSpacesStore.directSpaceId(pairA, "codex", "sess-1");
        String idRoom = RecentSpacesStore.roomSpaceId(pairA, "C:\\Work\\ShellMind\\");
        String idRoomSameNorm = RecentSpacesStore.roomSpaceId(pairA, "c:/work/shellmind");
        String idGlobal = RecentSpacesStore.globalRoomSpaceId(pairA);

        assertEquals("Windows path normalization must produce identical stable room spaceId",
                idRoom, idRoomSameNorm);
        assertEquals("room:" + pairA + ":@all", idGlobal);
        assertEquals("room:" + pairA + ":group-TopicA",
                RecentSpacesStore.roomSpaceId(pairA, "group-TopicA"));
        assertNotEquals(
                RecentSpacesStore.roomSpaceId(pairA, "group-TopicA"),
                RecentSpacesStore.roomSpaceId(pairA, "group-topica"));

        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(idLocal, RecentSpacesStore.SpaceKind.LOCAL)
                .title("手机随身助理").subtitle("刚刚聊过").build(), 1000L);
        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(idDirect, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey(pairA).hostId("codex").sessionId("sess-1").workspaceDir("C:/Work/ShellMind")
                .title("Codex 修复单测").subtitle("运行中").build(), 2000L);
        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(idRoom, RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                .pairKey(pairA).workspaceDir("C:/Work/ShellMind")
                .title("ShellMind 项目群").subtitle("甲：已提交").build(), 3000L);
        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(idGlobal, RecentSpacesStore.SpaceKind.GLOBAL_ROOM)
                .pairKey(pairA).workspaceDir("@all")
                .title("全员大群").subtitle("汇总进展").build(), 4000L);

        assertEquals(idGlobal, store.getLastActiveSpace().spaceId);
        assertEquals(idRoom, store.getLastExitedSpace().spaceId);
        assertEquals(idGlobal, store.getMostRecentNonLocal().spaceId);

        // 置顶 2 个空间：按最近活跃排序，idDirect 收到更新活跃时间 9000 后应排在 idLocal(活跃 5000) 前面
        store.setPinned(idLocal, true);
        store.setPinned(idDirect, true);
        store.updateLiveStatus(idLocal, "本地整理完毕", 0, false, false, 5000L);
        store.updateLiveStatus(idDirect, "正在运行测试", 2, true, true, 9000L);
        store.updateDraft(idRoom, "这是未发完的群聊草稿内容");
        store.updateScroll(idRoom, 640, "msg-88");

        List<RecentSpacesStore.SpaceEntry> ordered = store.listOrderedSpaces();
        assertEquals(4, ordered.size());
        assertEquals(idDirect, ordered.get(0).spaceId);
        assertEquals(idLocal, ordered.get(1).spaceId);
        assertEquals(idGlobal, ordered.get(2).spaceId);
        assertEquals(idRoom, ordered.get(3).spaceId);

        // 验证按 hostId 分桶热缓存：codex / antigravity / dsh 互不清空
        List<RemoteCodexChat.Target> codexList = Collections.singletonList(
                new RemoteCodexChat.Target("codex", "c-1", "C:/work/a", "Codex A", "RUNNING", "2026-12-29T10:00:00Z", "A", "运行中"));
        List<RemoteCodexChat.Target> agList = Collections.singletonList(
                new RemoteCodexChat.Target("antigravity", "ag-1", "C:/work/b", "AG B", "IDLE", "2026-12-29T09:00:00Z", "B", "空闲"));
        List<RemoteCodexChat.Target> dshList = Collections.singletonList(
                new RemoteCodexChat.Target("dsh", "dsh-1", "C:/work/c", "DSH C", "WAITING", "2026-12-29T08:00:00Z", "C", "等待"));

        store.saveHostTargets(pairA, "codex", codexList);
        store.saveHostTargets(pairA, "antigravity", agList);
        store.saveHostTargets(pairA, "dsh", dshList);

        List<ProjectRoomClient.Project> roomProjects = Arrays.asList(
                new ProjectRoomClient.Project(new JSONObject().put("workspaceDir", "@all").put("title", "全员大群").put("memberCount", 4)),
                new ProjectRoomClient.Project(new JSONObject().put("workspaceDir", "C:/Work/ShellMind").put("title", "ShellMind").put("unreadCount", 3))
        );
        store.saveRoomProjects(pairA, roomProjects);

        // 模拟冷启动重建 Store（使用同一持久化 Values）
        RecentSpacesStore restarted = new RecentSpacesStore(backing);
        assertEquals(idGlobal, restarted.getLastActiveSpace().spaceId);
        assertEquals(idRoom, restarted.getLastExitedSpace().spaceId);

        RecentSpacesStore.SpaceEntry restoredRoom = restarted.getSpace(idRoom);
        assertNotNull(restoredRoom);
        assertTrue(restoredRoom.hasDraft);
        assertEquals("这是未发完的群聊草稿内容", restarted.getDraftText(idRoom));
        assertEquals(640, restoredRoom.scrollY);
        assertEquals("msg-88", restoredRoom.scrollAnchorId);

        RecentSpacesStore.SpaceEntry restoredDirect = restarted.getSpace(idDirect);
        assertNotNull(restoredDirect);
        assertTrue(restoredDirect.pinned);
        assertTrue(restoredDirect.busy);
        assertTrue(restoredDirect.needsAttention);
        assertEquals(2, restoredDirect.unreadCount);

        // 跨重启冷启动立即可读 3 个分桶的会话目录且互不覆盖
        assertEquals(1, restarted.loadHostTargets(pairA, "codex").size());
        assertEquals("c-1", restarted.loadHostTargets(pairA, "codex").get(0).session);
        assertEquals(1, restarted.loadHostTargets(pairA, "antigravity").size());
        assertEquals("ag-1", restarted.loadHostTargets(pairA, "antigravity").get(0).session);
        assertEquals(1, restarted.loadHostTargets(pairA, "dsh").size());
        assertEquals("dsh-1", restarted.loadHostTargets(pairA, "dsh").get(0).session);

        // 跨重启冷启动立即可读群列表
        List<ProjectRoomClient.Project> restoredProjects = restarted.loadRoomProjects(pairA);
        assertEquals(2, restoredProjects.size());
        assertEquals("@all", restoredProjects.get(0).dir);
        assertEquals("C:/Work/ShellMind", restoredProjects.get(1).dir);
        assertEquals(3, restoredProjects.get(1).unreadCount);

        // setLastActiveSpace 与 remove
        restarted.setLastActiveSpace(idDirect);
        assertEquals(idDirect, restarted.getLastActiveSpace().spaceId);
        assertEquals(idGlobal, restarted.getLastExitedSpace().spaceId);
        assertTrue(restarted.remove(idRoom));
        assertNull(restarted.getSpace(idRoom));
    }

    // ==================== 2. ProjectRoomClient: seq 排序、防倒灌、乐观收敛与路径归一化 ====================

    @Test
    public void projectRoomClientNormalizesPathsSortsBySeqBlocksRollbackAndReconcilesOptimistic() throws Exception {
        // 2a. 路径归一化校验
        assertTrue(ProjectRoomClient.sameWorkspaceDir("C:\\Users\\HP\\Proj\\", "c:/users/hp/proj"));
        assertTrue(ProjectRoomClient.sameWorkspaceDir("C:\\", "c:/"));
        assertFalse(ProjectRoomClient.sameWorkspaceDir("C:/alpha", "C:/beta"));
        assertTrue(ProjectRoomClient.sameWorkspaceDir("@all", "@all"));
        assertFalse(ProjectRoomClient.sameWorkspaceDir("@all", "@ALL"));
        assertTrue(ProjectRoomClient.sameWorkspaceDir("group-Abc", "group-Abc"));
        assertFalse(ProjectRoomClient.sameWorkspaceDir("group-Abc", "group-abc"));

        ProjectRoomClient.Project room = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "C:\\Work\\Demo\\").put("title", "Demo"));

        // Page 接受不同斜杠/盘符大小写的同一项目目录
        JSONObject p10Json = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", "c:/work/demo")
                .put("roomSeq", 10L)
                .put("participants", new JSONArray().put(
                        new JSONObject().put("id", "p-a").put("name", "甲").put("active", true).put("canSend", true)))
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "m-10").put("seq", 10L).put("at", "2026-12-29T10:00:10Z")
                                .put("from", "甲").put("fromId", "p-a").put("text", "第十条最新修订"))
                        .put(new JSONObject().put("id", "m-8").put("seq", 8L).put("at", "2026-12-29T10:00:08Z")
                                .put("from", "甲").put("fromId", "p-a").put("text", "第八条")));

        ProjectRoomClient.Feed feed = new ProjectRoomClient.Feed();
        assertTrue(feed.merge(new ProjectRoomClient.Page(room, p10Json), false));
        assertEquals(10L, feed.roomSeq);
        // 自动按 seq 升序排成 [m-8, m-10]
        assertEquals(Arrays.asList("m-8", "m-10"), new ArrayList<>(feed.messages.keySet()));

        // 2b. 单条乱序插入 seq=9 必须稳定插到 m-8 与 m-10 中间
        feed.mergeSingleMessage(new ProjectRoomClient.Message(new JSONObject()
                .put("id", "m-9").put("seq", 9L).put("at", "2026-12-29T10:00:09Z")
                .put("from", "甲").put("fromId", "p-a").put("text", "第九条")));
        assertEquals(Arrays.asList("m-8", "m-9", "m-10"), new ArrayList<>(feed.messages.keySet()));

        // 2c. 服务端单调序号防倒灌：收到旧快照 roomSeq=8（内含 m-10 旧正文），绝不倒退 roomSeq，也不覆写 m-10
        JSONObject staleJson = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", "C:/Work/Demo")
                .put("roomSeq", 8L)
                .put("participants", new JSONArray())
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "m-10").put("seq", 10L).put("text", "陈旧版本正文"))
                        .put(new JSONObject().put("id", "m-7").put("seq", 7L).put("text", "第七条补齐")));
        feed.merge(new ProjectRoomClient.Page(room, staleJson), false);
        assertEquals("roomSeq must never regress", 10L, feed.roomSeq);
        assertEquals("Newer message text must not be overwritten by stale snapshot",
                "第十条最新修订", feed.messages.get("m-10").text);
        assertEquals(1, feed.people.size()); // 旧快照不清空已有成员

        // 2d. 乐观上屏 -> 失败标记 -> 服务端带 clientRequestId 精准去重替换
        ProjectRoomClient.Message opt = feed.addOptimisticMessage(
                "local-opt-1", "req-room-42", "马上发出去的新消息",
                Collections.singletonList("photo.png"), "2026-12-29T10:01:00Z");
        assertNotNull(opt);
        assertTrue(opt.optimistic);
        assertFalse(opt.failed);
        assertSame(opt, feed.findByRequestId("req-room-42"));

        assertTrue(feed.markOptimisticFailed("req-room-42", "网络短暂中断"));
        ProjectRoomClient.Message failedOpt = feed.findByRequestId("req-room-42");
        assertTrue(failedOpt.failed);
        assertEquals("网络短暂中断", failedOpt.errorText);

        // 服务端确认回包只携带 clientRequestId（不带 requestId）且分配正式 seq=11
        ProjectRoomClient.Message srvMsg = new ProjectRoomClient.Message(new JSONObject()
                .put("id", "m-11")
                .put("clientRequestId", "req-room-42")
                .put("seq", 11L)
                .put("at", "2026-12-29T10:01:01Z")
                .put("from", "我")
                .put("fromId", "owner")
                .put("self", true)
                .put("text", "马上发出去的新消息"));
        assertTrue(feed.reconcileOptimisticWithServer(srvMsg));
        assertNull("Local optimistic ID must be replaced by server message ID", feed.messages.get("local-opt-1"));
        assertNotNull(feed.messages.get("m-11"));
        assertFalse(feed.messages.get("m-11").optimistic);
        assertFalse(feed.messages.get("m-11").failed);
        assertEquals("m-11", feed.findByRequestId("req-room-42").id);
        assertEquals(11L, feed.roomSeq);

        // 2e. SendResult 与 sentRequestLookup 同样容忍 Windows 路径大小写与斜杠差异
        ProjectRoomClient.Draft draft = new ProjectRoomClient.Draft(
                room, "核对发送", "", "", Collections.singletonList("p-a"), false, Collections.emptyList(), feed, null);
        ProjectRoomClient.SendResult sendRes = ProjectRoomClient.SendResult.parseSendResponse(
                draft, new JSONObject().put("ok", true).put("workspaceDir", "c:/work/demo")
                        .put("messageId", "m-12").put("requestId", draft.requestId));
        assertEquals("m-12", sendRes.messageId);

        ProjectRoomClient.SentRequestLookupResult lookupRes = ProjectRoomClient.parseSentRequestLookup(
                room, "req-room-42",
                new ExoRemoteClient.EngineJsonResponse(true, 200,
                        new JSONObject().put("ok", true).put("workspaceDir", "c:/work/demo")
                                .put("sentRequestId", "req-room-42")
                                .put("messages", new JSONArray().put(new JSONObject().put("id", "m-11").put("text", "ok"))),
                        "LAN", "http://127.0.0.1", true, ""));
        assertEquals(ProjectRoomClient.SentRequestLookupState.FOUND, lookupRes.state);
    }

    @Test
    public void projectRoomFeedSortsByAtMsWhenSeqAbsent() throws Exception {
        ProjectRoomClient.Project room = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "@all").put("title", "大群"));
        ProjectRoomClient.Feed feed = new ProjectRoomClient.Feed();
        feed.mergeSingleMessage(new ProjectRoomClient.Message(new JSONObject()
                .put("id", "t3").put("at", "2026-12-29T10:00:30Z").put("text", "第三条")));
        feed.mergeSingleMessage(new ProjectRoomClient.Message(new JSONObject()
                .put("id", "t1").put("at", "2026-12-29T10:00:10Z").put("text", "第一条")));
        feed.mergeSingleMessage(new ProjectRoomClient.Message(new JSONObject()
                .put("id", "t2").put("at", "2026-12-29T10:00:20Z").put("text", "第二条")));
        assertEquals(Arrays.asList("t1", "t2", "t3"), new ArrayList<>(feed.messages.keySet()));
    }

    // ==================== 3. RemoteCodexChat 路径归一化 + RemoteConversationState LRU/持久化/防误判 ====================

    @Test
    public void remoteCodexChatNormalizesWindowsWorkspaceDir() throws Exception {
        RemoteCodexChat.Target target = new RemoteCodexChat.Target("codex", "sess-win", "C:\\Work\\App\\", "App");
        JSONObject pageJson = new JSONObject()
                .put("ok", true)
                .put("hostId", "codex")
                .put("sessionId", "sess-win")
                .put("workspaceDir", "c:/work/app")
                .put("messages", new JSONArray().put(new JSONObject()
                        .put("id", "u1").put("role", "user").put("phase", "user").put("text", "你好")));
        RemoteCodexChat.Page page = new RemoteCodexChat.Page(target, pageJson);
        assertEquals(1, page.messages.size());

        RemoteCodexChat.Receipt route = RemoteCodexChat.Receipt.pending("req-1", "");
        RemoteCodexChat.Receipt readRes = RemoteCodexChat.read(target, route, new JSONObject()
                .put("ok", true).put("hostId", "codex").put("sessionId", "sess-win")
                .put("conversationId", "sess-win").put("workspaceDir", "c:/work/app")
                .put("requestId", "req-1").put("deliveryId", "D-1")
                .put("state", "replied").put("completed", true).put("reply", "搞定了"));
        assertTrue(readRes.completed);
        assertEquals("搞定了", readRes.reply);

        assertTrue(RemoteCodexChat.workspaceMatches("C:\\Work\\App\\", new JSONObject().put("workspaceDir", "c:/work/app")));
        assertFalse(RemoteCodexChat.workspaceMatches("C:\\Work\\App", new JSONObject().put("workspaceDir", "c:/work/other")));
    }

    @Test
    public void remoteConversationStateLruPersistenceTenMinPollAndNoFalseReplied() {
        Map<String, String> backing = new HashMap<>();
        RemoteConversationState.PersistenceStore store = new RemoteConversationState.PersistenceStore() {
            @Override public String get(String key) { return backing.getOrDefault(key, ""); }
            @Override public void put(String key, String value) { backing.put(key, value); }
        };

        RemoteConversationState state = new RemoteConversationState(store);

        // 3a. LRU 8 会话热缓存与 scrollY 保留
        for (int i = 1; i <= 10; i++) {
            String k = "codex\nC:/w\nsess-" + i;
            state.putCachedMessagesAt(k, Collections.singletonList(
                    new RemoteCodexChat.Message("m-" + i, "user", "user", "msg " + i, "Codex")), 1000L * i);
            state.saveScrollY(k, i * 100);
        }
        assertEquals(RemoteConversationState.MESSAGE_CACHE_MAX_SESSIONS, state.cachedSessionCount());
        assertFalse("Oldest session 1 must be evicted", state.hasCachedMessages("codex\nC:/w\nsess-1"));
        assertFalse("Oldest session 2 must be evicted", state.hasCachedMessages("codex\nC:/w\nsess-2"));
        assertTrue(state.hasCachedMessages("codex\nC:/w\nsess-10"));
        assertEquals(1000, state.getScrollY("codex\nC:/w\nsess-10"));
        assertEquals("msg 10", state.getCachedMessages("codex\nC:/w\nsess-10").get(0).text);

        // 3b. 防误判 REPLIED：发送新消息时旧历史里已有旧 assistant final_answer 或刚完成上一轮任务，绝不能提前把未匹配的新消息标为 REPLIED
        RemoteCodexChat.Target t = new RemoteCodexChat.Target("antigravity", "sess-ag", "C:/repo/app", "主对话");
        state.switchHost("antigravity");
        state.choose(t);
        state.edit("草稿半截话");

        long t0 = 10_000_000L;
        RemoteCodexChat.Message oldUser = new RemoteCodexChat.Message("m-1", "user", "user", "上一个问题", "反重力");
        RemoteConversationState.OptimisticTurn turnB = state.beginOptimisticAt(
                t, "req-B", "新发出的问题 B", Collections.emptyList(),
                1, oldUser.id, false, t0);
        state.markOptimisticSentAt(t, turnB.localId, "req-B", "D-B", false, "", t0 + 500L);

        // 电脑刚刚回复完上一轮问题 A，但新消息 B 尚未出现在服务端历史里
        RemoteCodexChat.Message oldReplyA = new RemoteCodexChat.Message("m-2", "assistant", "final_answer", "上一轮问题的回复", "反重力");
        RemoteConversationState.MergedTimeline tl1 = state.mergeTimelineAt(
                t, Arrays.asList(oldUser, oldReplyA), null, t0 + 2_000L);
        assertEquals("Unmatched optimistic turn B MUST NOT be misclassified as REPLIED by prior turn's final_answer",
                RemoteConversationState.OptimisticStatus.SENT_THINKING, turnB.status);
        assertTrue(tl1.showThinkingBubble);

        // 3c. 10 分钟快轮询窗口（240s > 旧 180s 仍保持快轮询；超过 10 分钟但 hostBusy=true 仍保持快轮询）
        assertEquals(RemoteConversationState.POLL_FAST_MS, state.pollIntervalMsAt(t, t0 + 240_000L));
        assertEquals(RemoteConversationState.POLL_IDLE_MS, state.pollIntervalMsAt(t, t0 + 610_000L));
        state.setHostBusy(t, true);
        assertEquals(RemoteConversationState.POLL_FAST_MS, state.pollIntervalMsAt(t, t0 + 610_000L));
        state.setHostBusy(t, false);

        // 3d. 持久化恢复（含未确认 SENT_THINKING + SENDING 自动降级为 UNCERTAIN + 草稿恢复）
        RemoteConversationState.OptimisticTurn sendingTurn = state.beginOptimisticAt(
                t, "req-C", "正在发出的 C", Collections.emptyList(), 2, oldReplyA.id, false, t0 + 3000L);
        assertEquals(RemoteConversationState.OptimisticStatus.SENDING, sendingTurn.status);

        RemoteConversationState restored = new RemoteConversationState(store);
        assertEquals("草稿半截话", restored.draft(t));
        List<RemoteConversationState.OptimisticTurn> restoredTurns = restored.optimisticTurns(t);
        assertEquals(2, restoredTurns.size());
        assertEquals(RemoteConversationState.OptimisticStatus.SENT_THINKING, restoredTurns.get(0).status);
        assertEquals("D-B", restoredTurns.get(0).deliveryId);
        assertEquals("SENDING turn must recover as UNCERTAIN after restart",
                RemoteConversationState.OptimisticStatus.UNCERTAIN, restoredTurns.get(1).status);

        // 3e. 服务端带匹配 deliveryId 的 final_answer 到达 -> 精准收敛为 REPLIED
        RemoteCodexChat.Message replyForB = new RemoteCodexChat.Message(
                "m-3", "assistant", "final_answer", "问题 B 的准确回答", "反重力", "req-B", "D-B");
        restored.mergeTimelineAt(t, Arrays.asList(oldUser, oldReplyA, replyForB), null, t0 + 10_000L);
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, restoredTurns.get(0).status);
    }

    // ==================== 4. ExoStreamHub: 推送事件 + 断连宽限接住补帧 + OrphanReplayListener ====================

    @Test
    public void streamHubDispatchesRoomAndSessionPushAndSurvivesReconnectReplayAndOrphanAck() throws Exception {
        final byte[] key32 = ExoE2eeCrypto.decodeBase64(TEST_KEY_B64);
        final CountDownLatch roomPushLatch = new CountDownLatch(1);
        final CountDownLatch sessionPushLatch = new CountDownLatch(2);
        final CountDownLatch orphanDeltaLatch = new CountDownLatch(1);
        final CountDownLatch orphanAckLatch = new CountDownLatch(1);
        final AtomicReference<String> roomPushSummary = new AtomicReference<>();
        final List<String> sessionPushEvents = new CopyOnWriteArrayList<>();
        final AtomicReference<String> orphanAckSummary = new AtomicReference<>();
        final AtomicReference<String> orphanDeltaText = new AtomicReference<>();
        final CountDownLatch firstConnectedLatch = new CountDownLatch(1);
        final CountDownLatch secondConnectedLatch = new CountDownLatch(1);
        final AtomicInteger connectionCount = new AtomicInteger(0);
        final AtomicReference<String> capturedInflightReqId = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            final AtomicBoolean serverStop = new AtomicBoolean(false);
            Thread srvThread = new Thread(() -> {
                long s2cSeq = 0L;
                while (!serverStop.get() && !server.isClosed()) {
                    try (Socket sock = server.accept()) {
                        int connNo = connectionCount.incrementAndGet();
                        BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                        OutputStream out = sock.getOutputStream();
                        String hdr = readHttpHeaderBlock(in);
                        writeWs101Response(out, extractHeader(hdr, "Sec-WebSocket-Key"));

                        ExoE2eeStreamClient.WsFrame hf = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                        JSONObject hello = new JSONObject(new String(hf.payload, StandardCharsets.UTF_8));
                        String cNonce = hello.getString("clientNonceB64");
                        String devId = hello.getString("deviceId");
                        String sNonce = Base64.getEncoder().encodeToString(new byte[]{
                                (byte) connNo, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16
                        });
                        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(key32, cNonce, sNonce);
                        String sTag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(keys.s2cKey, cNonce, sNonce, devId);
                        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                                new JSONObject().put("type", "hello_ok").put("v", 1)
                                        .put("serverNonceB64", sNonce).put("sessionId", "sess-stream-1")
                                        .put("resumedCount", connNo > 1 ? 2 : 0)
                                        .put("latestSeq", s2cSeq).put("authTagB64", sTag)
                                        .toString().getBytes(StandardCharsets.UTF_8), false);

                        if (connNo == 1) {
                            // 1) 下推 decision.sync 包裹的 room.updated / session.reply_ready（对齐桌面端 e2ee-stream-handlers.mjs 真实线缆格式）与直发 session.updated
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "decision.sync").put("action", "room.updated").put("eventName", "room.updated")
                                    .put("workspaceDir", "C:/Work/Demo")
                                    .put("roomSeq", 42L).put("messageId", "msg-42").put("reason", "new_message"));
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "session.updated").put("hostId", "codex").put("sessionId", "s-1")
                                    .put("deliveryId", "D-1").put("requestId", "R-1").put("state", "in_progress"));
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "decision.sync").put("action", "session.reply_ready").put("eventName", "session.reply_ready")
                                    .put("hostId", "codex").put("sessionId", "s-1")
                                    .put("deliveryId", "D-1").put("requestId", "R-1"));

                            // 2) 等待客户端发 session.send -> 先回第一段 delta，然后故意强断 Socket！
                            while (!sock.isClosed()) {
                                ExoE2eeStreamClient.WsFrame f = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                                if (f == null || f.opcode == ExoE2eeStreamClient.OPCODE_CLOSE) break;
                                if (f.opcode != ExoE2eeStreamClient.OPCODE_TEXT) continue;
                                JSONObject env = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
                                JSONObject msg = ExoE2eeStreamClient.decryptStreamEnvelope(
                                        keys.c2sKey, ExoE2eeStreamClient.DIR_C2S, devId, env);
                                if ("session.send".equals(msg.optString("type"))) {
                                    String reqId = msg.getString("requestId");
                                    capturedInflightReqId.set(reqId);
                                    sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                            .put("type", "session.delta").put("requestId", reqId)
                                            .put("hostId", "codex").put("sessionId", "s-1")
                                            .put("delta", "断线前第一段，"));
                                    Thread.sleep(60L);
                                    sock.close(); // 模拟中途断网！
                                    break;
                                }
                            }
                        } else if (connNo == 2) {
                            // 重连后：服务端 RingBuffer 重放第二段 delta + send_ack，再追加一条已超期的孤儿补帧！
                            String inflightReq = capturedInflightReqId.get();
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", inflightReq)
                                    .put("hostId", "codex").put("sessionId", "s-1")
                                    .put("delta", "重连后补齐第二段。"));
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "session.send_ack").put("requestId", inflightReq)
                                    .put("ok", true).put("hostId", "codex").put("sessionId", "s-1")
                                    .put("reply", "断线前第一段，重连后补齐第二段。"));

                            // 模拟已退出宽限期的孤儿补帧（reqId 不在 pendingSends 中）
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "session.delta").put("requestId", "req-expired-999")
                                    .put("hostId", "antigravity").put("sessionId", "ag-9")
                                    .put("delta", "迟到的增量"));
                            sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                    .put("type", "session.send_ack").put("requestId", "req-expired-999")
                                    .put("ok", true).put("hostId", "antigravity").put("sessionId", "ag-9")
                                    .put("deliveryId", "D-999").put("reply", "迟到但完整落盘的回答"));
                            Thread.sleep(400L);
                        }
                    } catch (Throwable ignored) {}
                }
            }, "test-reconnect-replay-srv");
            srvThread.setDaemon(true);
            srvThread.start();

            ExoStreamHub.Engine engine = new ExoStreamHub.Engine(
                    new ExoStreamHub.FallbackPollerController() {
                        @Override public void setSuppressedByStream(boolean suppressed) {}
                        @Override public void ensurePollerSynced() {}
                        @Override public boolean isPollerRunning() { return false; }
                    },
                    (cfg, listener) -> new ExoE2eeStreamClient(
                            ExoE2eeStreamClient.Config.builder()
                                    .baseUrl(cfg.baseUrl).deviceId(cfg.deviceId)
                                    .keyId(cfg.keyId).e2eeKeyB64(cfg.e2eeKeyB64)
                                    .bearerToken(cfg.bearerToken).autoReconnect(true).build(),
                            listener, null, () -> true, ms -> Thread.sleep(Math.min(ms, 80L))),
                    new ExoStreamHub.UiObserver() {
                        @Override
                        public void onTransportModeChanged(ExoStreamHub.TransportMode mode, String channelUsed, boolean fullDuplex) {
                            if (fullDuplex) {
                                if (firstConnectedLatch.getCount() > 0) firstConnectedLatch.countDown();
                                else secondConnectedLatch.countDown();
                            }
                        }
                    });

            engine.addRoomUpdateListener((ws, roomSeq, msgId, reason) -> {
                roomPushSummary.set(ws + "|" + roomSeq + "|" + msgId + "|" + reason);
                roomPushLatch.countDown();
            });
            engine.addSessionUpdateListener((hId, sId, delId, reqId, st) -> {
                sessionPushEvents.add(hId + "|" + sId + "|" + delId + "|" + reqId + "|" + st);
                sessionPushLatch.countDown();
            });
            engine.addOrphanReplayListener(new ExoStreamHub.OrphanReplayListener() {
                @Override
                public void onOrphanSessionDelta(String requestId, String hostId, String sessionId,
                                                 String deltaText, String stageNote, JSONObject rawFrame) {
                    if ("req-expired-999".equals(requestId)) {
                        orphanDeltaText.set(deltaText);
                        orphanDeltaLatch.countDown();
                    }
                }

                @Override
                public void onOrphanSessionSendAck(String requestId, String hostId, String sessionId,
                                                   String deliveryId, boolean ok, String reply, String error, JSONObject rawFrame) {
                    if ("req-expired-999".equals(requestId)) {
                        orphanAckSummary.set(hostId + "|" + sessionId + "|" + deliveryId + "|" + ok + "|" + reply);
                        orphanAckLatch.countDown();
                    }
                }
            });

            engine.syncToSelection(new ExoStreamHub.StreamEndpointSelection(
                    "http://127.0.0.1:" + port, ExoHostProfileStore.CHANNEL_REMOTE, "frp",
                    "pc-1", "主力电脑", TEST_KEY_ID, TEST_KEY_B64, "tok-1", "dev-m1-test"));

            assertTrue("First WS connection must establish", firstConnectedLatch.await(5, TimeUnit.SECONDS));
            assertTrue("room.updated push must arrive", roomPushLatch.await(5, TimeUnit.SECONDS));
            assertTrue("session.updated + session.reply_ready push must arrive", sessionPushLatch.await(5, TimeUnit.SECONDS));

            assertEquals("C:/Work/Demo|42|msg-42|new_message", roomPushSummary.get());
            assertTrue(sessionPushEvents.contains("codex|s-1|D-1|R-1|in_progress"));
            assertTrue(sessionPushEvents.contains("codex|s-1|D-1|R-1|replied"));
            assertTrue(engine.hasActiveRoomPush());
            assertTrue(engine.hasActiveSessionPush());

            // 发起流式发送：中途断网 -> 宽限窗口保住 pendingSends -> 重连补帧后无缝返回 ok=true！
            ExecutorService pool = Executors.newSingleThreadExecutor();
            Future<ExoStreamHub.StreamSendResult> sendFuture = pool.submit(() ->
                    engine.sendSessionMessageAndWait("codex", "s-1", "C:/Work/Demo",
                            "跨断连测试", "text", null, "Codex", 10_000L));

            ExoStreamHub.StreamSendResult res = sendFuture.get(10, TimeUnit.SECONDS);
            assertTrue("Reconnect replay MUST complete pending send cleanly", res.ok);
            assertFalse("Reconnect replay MUST NOT be outcomeUnknown", res.outcomeUnknown);
            assertEquals("断线前第一段，重连后补齐第二段。", res.reply);
            assertTrue(secondConnectedLatch.await(5, TimeUnit.SECONDS));

            // 校验超期孤儿补帧完整透传 OrphanReplayListener
            assertTrue("Orphan delta must be delivered", orphanDeltaLatch.await(5, TimeUnit.SECONDS));
            assertTrue("Orphan send_ack must be delivered", orphanAckLatch.await(5, TimeUnit.SECONDS));
            assertEquals("迟到的增量", orphanDeltaText.get());
            assertEquals("antigravity|ag-9|D-999|true|迟到但完整落盘的回答", orphanAckSummary.get());

            serverStop.set(true);
            engine.stopAndFallback(false);
            assertFalse(engine.hasActiveRoomPush());
            assertFalse(engine.hasActiveSessionPush());
            pool.shutdownNow();
        }
    }

    // ==================== 5. 超时预算校准 + CommandCoordinator 异步 queued 闭环 ====================

    @Test
    public void engineReadTimeoutBudgetExceedsDesktopSyncLimitForCriticalSendPosts() {
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;

        assertEquals(26_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_USB, "POST", "/api/exoskeleton/mobile/chat", 0));
        assertEquals(26_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_LAN, "POST", "/api/exoskeleton/mobile/chat", 0));
        assertEquals(32_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_REMOTE, "POST", "/api/exoskeleton/mobile/chat", 0));

        assertEquals(26_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_LAN, "POST", ProjectRoomClient.PATH, 0));
        assertEquals(32_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_REMOTE, "POST", ProjectRoomClient.PATH, 0));
        assertEquals(32_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_REMOTE, "POST", ProjectRoomClient.THOUGHT_PATH, 0));

        // 只读 GET 维持原有快捷超时
        assertEquals(12_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_USB, "GET", "/api/exoskeleton/mobile/status", 0));
        assertEquals(15_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_LAN, "GET", "/api/exoskeleton/mobile/status", 0));
        assertEquals(22_000, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_REMOTE, "GET", "/api/exoskeleton/mobile/status", 0));

        // 测试覆写优先级保持最高
        ExoRemoteClient.testEngineReadTimeoutMsOverride = 1234;
        assertEquals(1234, ExoRemoteClient.resolveEngineReadTimeoutMs(
                ExoHostProfileStore.CHANNEL_REMOTE, "POST", "/api/exoskeleton/mobile/chat", 0));
    }

    @Test
    public void commandCoordinatorQueuedReplyTrackerWakesOnSessionPushAndCleansUpListener() throws Exception {
        // 5a. 解析器单测
        CommandCoordinator.QueuedReplyPollResult pPartial = CommandCoordinator.parseQueuedReceiptResponse(
                new JSONObject().put("ok", true).put("requestId", "r1").put("deliveryId", "d1")
                        .put("state", "in_progress").put("partial", true).put("reply", "半截"),
                "r1", "d1");
        assertFalse(pPartial.completed);
        assertFalse(pPartial.failed);

        CommandCoordinator.QueuedReplyPollResult pDone = CommandCoordinator.parseQueuedReceiptResponse(
                new JSONObject().put("ok", true).put("requestId", "r1").put("deliveryId", "d1")
                        .put("state", "replied").put("completed", true).put("reply", "最终完整结论"),
                "r1", "d1");
        assertTrue(pDone.completed);
        assertEquals("最终完整结论", pDone.reply);

        CommandCoordinator.QueuedReplyPollResult pMismatch = CommandCoordinator.parseQueuedReceiptResponse(
                new JSONObject().put("ok", true).put("requestId", "r-other").put("deliveryId", "d1")
                        .put("state", "replied").put("completed", true).put("reply", "串话回复"),
                "r1", "d1");
        assertFalse(pMismatch.completed);

        // 5b. 推送即时唤醒：设置极长轮询间隔 5000ms，但 60ms 后下推 session.reply_ready 必须在 1 秒内完成回调并注销监听器！
        CopyOnWriteArrayList<ExoStreamHub.SessionUpdateListener> listeners = new CopyOnWriteArrayList<>();
        CommandCoordinator.SessionPushRegistrar registrar = new CommandCoordinator.SessionPushRegistrar() {
            @Override public void register(ExoStreamHub.SessionUpdateListener listener) { listeners.add(listener); }
            @Override public void unregister(ExoStreamHub.SessionUpdateListener listener) { listeners.remove(listener); }
            @Override public boolean isPushActive() { return true; }
        };

        AtomicBoolean serverReady = new AtomicBoolean(false);
        AtomicInteger fetchCalls = new AtomicInteger(0);
        CountDownLatch replyLatch = new CountDownLatch(1);
        AtomicReference<String> arrivedReply = new AtomicReference<>();

        CommandCoordinator.QueuedReplyTracker tracker = new CommandCoordinator.QueuedReplyTracker(
                "antigravity", "sess-q1", "C:/Work/Demo", "req-q1", "del-q1",
                10_000L, 5_000L, 5_000L, 15_000L,
                registrar,
                (hId, sId, ws, reqId, delId) -> {
                    fetchCalls.incrementAndGet();
                    return serverReady.get()
                            ? CommandCoordinator.QueuedReplyPollResult.completed("异步排队回复已送达！", "replied")
                            : CommandCoordinator.QueuedReplyPollResult.pending("queued");
                },
                new CommandCoordinator.QueuedReplyCallback() {
                    @Override public void onReplyArrived(String replyText, String state) {
                        arrivedReply.set(replyText);
                        replyLatch.countDown();
                    }
                    @Override public void onFailed(String errorText) {
                        fail("Should not fail: " + errorText);
                    }
                },
                null);

        tracker.start();
        assertEquals(1, listeners.size());

        Thread.sleep(60L);
        serverReady.set(true);
        for (ExoStreamHub.SessionUpdateListener l : listeners) {
            l.onSessionUpdated("antigravity", "sess-q1", "del-q1", "req-q1", "replied");
        }

        assertTrue("SessionUpdateListener push must wake tracker immediately",
                replyLatch.await(2, TimeUnit.SECONDS));
        assertEquals("异步排队回复已送达！", arrivedReply.get());
        assertTrue(fetchCalls.get() >= 1);
        assertTrue("Tracker must unregister SessionUpdateListener after completion", listeners.isEmpty());
        assertTrue(tracker.isFinished());

        // 5c. 无推送时自动到期并清理监听器
        CountDownLatch expiredLatch = new CountDownLatch(1);
        CommandCoordinator.QueuedReplyTracker expiringTracker = new CommandCoordinator.QueuedReplyTracker(
                "codex", "sess-q2", "", "req-q2", "del-q2",
                250L, 80L, 80L, 80L,
                registrar,
                (hId, sId, ws, reqId, delId) -> CommandCoordinator.QueuedReplyPollResult.pending("queued"),
                new CommandCoordinator.QueuedReplyCallback() {
                    @Override public void onReplyArrived(String replyText, String state) { fail("unexpected reply"); }
                    @Override public void onFailed(String errorText) { fail("unexpected fail"); }
                    @Override public void onExpired() { expiredLatch.countDown(); }
                },
                null);
        expiringTracker.start();
        assertTrue("Bounded tracker must expire cleanly", expiredLatch.await(2, TimeUnit.SECONDS));
        assertTrue("Expired tracker must unregister listener", listeners.isEmpty());
    }

    // ==================== 6. pendingSync 待同步气泡毕业淘汰（杜绝双重气泡 + 无损继承回执 + 保留真连发） ====================

    @Test
    public void mergeServerPageEvictsGraduatedPendingSyncAndPreservesReceiptAndRealDuplicateSends() throws Exception {
        RemoteCodexChat.Target target = new RemoteCodexChat.Target(
                "antigravity", "00e8a448-c559-476b-b87d-788fa365d3fa", "C:/repo/chemsmith", "Chemdraw 化学引擎");
        RemoteConversationState state = new RemoteConversationState();
        state.switchHost("antigravity");
        state.choose(target);

        java.util.LinkedHashMap<String, RemoteCodexChat.Message> store = new java.util.LinkedHashMap<>();
        String bodyText = "注意，不要随便打补丁，要找出问题在哪，然后用我们的设计哲学去思考";

        // 场景 A（精确复现真机双气泡）：第 1 帧先拿到前序回答 + pendingSync 临时占位
        JSONObject poll1Json = new JSONObject()
                .put("ok", true).put("hostId", "antigravity")
                .put("sessionId", target.session).put("workspaceDir", target.workspace)
                .put("receiptSupported", true)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "step-37200").put("role", "assistant")
                                .put("phase", "final_answer").put("text", "继续等待其余 5 路回报齐了统一汇总开工。"))
                        .put(new JSONObject().put("id", "pending-hash-1").put("role", "user")
                                .put("phase", "user").put("text", bodyText)
                                .put("requestId", "req-37210").put("deliveryId", "SD-37210")
                                .put("pendingSync", true)));
        RemoteCodexChat.Page poll1 = new RemoteCodexChat.Page(target, poll1Json);
        assertEquals(2, poll1.messages.size());
        assertTrue(poll1.messages.get(1).pendingSync);

        RemoteConversationState.OptimisticTurn opt = state.beginOptimisticAt(
                target, "req-37210", bodyText, Collections.emptyList(), 1, "step-37200", false, 1000L);
        state.markOptimisticSentAt(target, opt.localId, "req-37210", "SD-37210", false, "", 1500L);

        assertTrue(RemoteConversationState.mergeServerPage(store, poll1.messages, false, false));
        assertEquals(2, store.size());
        assertTrue(store.containsKey("pending-hash-1"));

        // 第 2 帧：原生 transcript.jsonl 落盘，桌面端停发 pending-hash-1，改为返回原生 step-37210（无 deliveryId）+ 助手回答
        JSONObject poll2Json = new JSONObject()
                .put("ok", true).put("hostId", "antigravity")
                .put("sessionId", target.session).put("workspaceDir", target.workspace)
                .put("receiptSupported", true)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "step-37200").put("role", "assistant")
                                .put("phase", "final_answer").put("text", "继续等待其余 5 路回报齐了统一汇总开工。"))
                        .put(new JSONObject().put("id", "step-37210").put("role", "user")
                                .put("phase", "user").put("text", bodyText))
                        .put(new JSONObject().put("id", "step-37211").put("role", "assistant")
                                .put("phase", "final_answer").put("text", "明白，牢记这条红线。")));
        RemoteCodexChat.Page poll2 = new RemoteCodexChat.Page(target, poll2Json);
        assertTrue(RemoteConversationState.mergeServerPage(store, poll2.messages, false, true));

        assertFalse("Graduated pendingSync placeholder MUST be evicted from store",
                store.containsKey("pending-hash-1"));
        assertEquals(Arrays.asList("step-37200", "step-37210", "step-37211"), new ArrayList<>(store.keySet()));
        RemoteCodexChat.Message graduatedNative = store.get("step-37210");
        assertNotNull(graduatedNative);
        assertFalse(graduatedNative.pendingSync);
        assertEquals("Native row must inherit deliveryId for receipt lookup", "SD-37210", graduatedNative.deliveryId);
        assertEquals("Native row must inherit requestId for optimistic linkage", "req-37210", graduatedNative.requestId);

        RemoteConversationState.MergedTimeline tl = state.mergeTimelineAt(target, store.values(), null, 5000L);
        assertEquals("Timeline must have exactly 3 items (1 prev reply + 1 user bubble + 1 new reply)",
                3, tl.items.size());
        assertEquals("step-37210", tl.items.get(1).message.id);
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, opt.status);

        // 场景 B：兼容旧版未带 pendingSync 标记的占位条目，通过窗口锚点自动驱逐并无损过继
        java.util.LinkedHashMap<String, RemoteCodexChat.Message> legacyStore = new java.util.LinkedHashMap<>();
        RemoteCodexChat.Message anchor = new RemoteCodexChat.Message("m-anchor", "assistant", "final_answer", "上轮完成", "反重力");
        RemoteCodexChat.Message legacyPending = new RemoteCodexChat.Message(
                "legacy-pending-id", "user", "user", "按设计哲学重构", "反重力", "req-leg", "SD-leg");
        RemoteConversationState.mergeServerPage(legacyStore, Arrays.asList(anchor, legacyPending), false, false);
        RemoteCodexChat.Message nativeRow = new RemoteCodexChat.Message("m-native", "user", "user", "按设计哲学重构", "反重力");
        assertTrue(RemoteConversationState.mergeServerPage(legacyStore, Arrays.asList(anchor, nativeRow), false, true));
        assertEquals(Arrays.asList("m-anchor", "m-native"), new ArrayList<>(legacyStore.keySet()));
        assertEquals("SD-leg", legacyStore.get("m-native").deliveryId);

        // 场景 C：空会话首条消息 pendingSync -> 落盘为原生消息（无前序锚点），同样精准淘汰不重复
        java.util.LinkedHashMap<String, RemoteCodexChat.Message> emptyStore = new java.util.LinkedHashMap<>();
        RemoteCodexChat.Message firstPending = new RemoteCodexChat.Message(
                "pending-first", "user", "user", "第一句话", "反重力", "req-first", "SD-first",
                Collections.emptyList(), true);
        RemoteConversationState.mergeServerPage(emptyStore, Collections.singletonList(firstPending), false, false);
        RemoteCodexChat.Message firstNative = new RemoteCodexChat.Message("native-first", "user", "user", "第一句话", "反重力");
        assertTrue(RemoteConversationState.mergeServerPage(emptyStore, Collections.singletonList(firstNative), false, false));
        assertEquals(Collections.singletonList("native-first"), new ArrayList<>(emptyStore.keySet()));
        assertEquals("SD-first", emptyStore.get("native-first").deliveryId);

        // 场景 D：用户真正先后连发两条内容一模一样的「继续」（服务端同时返回两个独立原生 ID）绝不能误删
        java.util.LinkedHashMap<String, RemoteCodexChat.Message> dupStore = new java.util.LinkedHashMap<>();
        RemoteCodexChat.Message real1 = new RemoteCodexChat.Message("step-100", "user", "user", "继续", "反重力");
        RemoteCodexChat.Message rep1 = new RemoteCodexChat.Message("step-101", "assistant", "final_answer", "第一步好了", "反重力");
        RemoteCodexChat.Message real2 = new RemoteCodexChat.Message("step-102", "user", "user", "继续", "反重力");
        RemoteConversationState.mergeServerPage(dupStore, Arrays.asList(real1, rep1), false, false);
        RemoteConversationState.mergeServerPage(dupStore, Arrays.asList(real1, rep1, real2), false, false);
        assertEquals(Arrays.asList("step-100", "step-101", "step-102"), new ArrayList<>(dupStore.keySet()));
    }

    // ==================== 内部测试桩辅助 ====================

    private static String readHttpHeaderBlock(BufferedInputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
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
        for (String line : block.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase(name)) {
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

    private static void sendS2c(OutputStream out, byte[] s2cKey, long seq, String deviceId, JSONObject frame) throws Exception {
        JSONObject env = ExoE2eeStreamClient.encryptStreamRawBytes(
                s2cKey, ExoE2eeStreamClient.DIR_S2C, seq, deviceId,
                frame.toString().getBytes(StandardCharsets.UTF_8), null);
        ExoE2eeStreamClient.writeWsFrame(
                out, ExoE2eeStreamClient.OPCODE_TEXT,
                env.toString().getBytes(StandardCharsets.UTF_8), false);
    }
}
