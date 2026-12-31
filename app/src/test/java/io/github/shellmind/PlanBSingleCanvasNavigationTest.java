package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * 方案 B（单一主画布 + 统一消息列表 + 聊天内 1 步快切 + 防误滑零丢状态 + 群聊/原会话秒刷上屏）纯 JVM 单元测试：
 * 1. MainActivity 单一主画布嵌入式挂载（零全屏弹窗调用）、4 层统一侧滑返回状态机、退出聊天绝不洗回本地焦点、
 *    欢迎态外收起重复快捷胶囊、跨宿主分桶不互清；
 * 2. RemoteConversationPane 的 loadEpoch + pendingReload 防丢刷新、未订阅 session push 绝不伪降频、
 *    焦点无关轮询（解除 hasWindowFocus 阻断）；
 * 3. ProjectRoomDialog 的发送乐观气泡 + 发前计算 wasAtBottom + 发后必滚底 + 6 群 LRU 热缓存 + 跳过多余 loadProjects +
 *    room.updated 实时刷新；
 * 4. DualSpeedGroupTimelineView 自己刚发消息/参与过的讨论串收到新回复时自动展开不再静默折叠；
 * 5. TurnReplyActivity / DesktopReportActivity 路由回 MainActivity 单主画布，且所有新增代码零彩色 Emoji。
 */
public class PlanBSingleCanvasNavigationTest {

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/MainActivity.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readRepoFile(String relPath) throws Exception {
        File f = new File(resolveRepoRoot(), relPath);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ==================== 1. MainActivity 单一主画布、四层返回、跨宿主分桶 ====================

    @Test
    public void unifiedFourTierBackPressHandlesOverlaysChatsTabsAndDoubleSwipeExit() {
        // 层级 1：任意子浮层打开 -> 先关子浮层
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        true, false, false, false, false,
                        MainActivity.StageMode.REMOTE_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        false, true, false, false, false,
                        MainActivity.StageMode.ROOM_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        false, false, true, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, true, false,
                        MainActivity.StageMode.LOCAL_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, true,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_TOOLBOX, 10_000L, 0L));

        // 层级 2：任一活跃聊天画布（随身 / 电脑原会话 / 群聊）按返回键或全面屏边缘返回均无损回到 Tab 0「消息」主页
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.LOCAL_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.REMOTE_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.ROOM_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        true, MainActivity.StageMode.REMOTE_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));

        // 手机单栏页内右滑展开左侧栏（避开横向滚动区与平板双栏）
        assertTrue(MainActivity.shouldTriggerSwipeOpenDrawer(false, false, false, 90f, 10f, 44));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(true, false, false, 90f, 10f, 44));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(false, true, false, 90f, 10f, 44));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(false, false, true, 90f, 10f, 44));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(false, false, false, -90f, 10f, 44));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(false, false, false, 50f, 80f, 44));

        // 层级 3：百宝箱 / 我的 Tab -> 切回 Tab 0「消息」
        assertEquals(MainActivity.BackAction.SWITCH_TO_MESSAGES_TAB,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_TOOLBOX, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.SWITCH_TO_MESSAGES_TAB,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_ME, 10_000L, 0L));

        // 层级 4：已在 Tab 0「消息」根视图 -> 首次提示，2 秒内再划一次退出，超过 2 秒重新提示
        assertEquals(MainActivity.BackAction.PROMPT_DOUBLE_BACK_EXIT,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_APP,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_MESSAGES, 11_500L, 10_000L));
        assertEquals(MainActivity.BackAction.PROMPT_DOUBLE_BACK_EXIT,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_MESSAGES, 12_500L, 10_000L));

        // 空白欢迎态以外自动收起重复快捷胶囊
        assertTrue(MainActivity.shouldShowAssistantQuickChips(0));
        assertFalse(MainActivity.shouldShowAssistantQuickChips(1));
        assertFalse(MainActivity.shouldShowAssistantQuickChips(12));
    }

    @Test
    public void quickSpaceSwitcherFilteringAndMultiHostBucketsNeverClearEachOther() {
        RecentSpacesStore store = RecentSpacesStore.inMemory();
        String pair = "pc-alpha|key-1";

        RemoteCodexChat.Target agTarget = new RemoteCodexChat.Target(
                "antigravity", "ag-1", "C:/work/proj", "反重力核心重构", "running", "2026-12-29T12:00:00Z", "proj", "重构中");
        RemoteCodexChat.Target codexTarget = new RemoteCodexChat.Target(
                "codex", "cx-1", "C:/work/proj", "Codex 单测补齐", "idle", "2026-12-29T11:50:00Z", "proj", "已通过");

        store.saveHostTargets(pair, "antigravity", Collections.singletonList(agTarget));
        store.saveHostTargets(pair, "codex", Collections.singletonList(codexTarget));

        // 写入 codex 分桶后，antigravity 分桶必须完整保留
        assertEquals(1, store.loadHostTargets(pair, "antigravity").size());
        assertEquals("ag-1", store.loadHostTargets(pair, "antigravity").get(0).session);
        assertEquals(1, store.loadHostTargets(pair, "codex").size());
        assertEquals("cx-1", store.loadHostTargets(pair, "codex").get(0).session);

        // 统一空间筛选与搜索
        RecentSpacesStore.SpaceEntry local = RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.localSpaceId("s1"), RecentSpacesStore.SpaceKind.LOCAL)
                .title("随身助理").pinned(true).lastVisitedMs(1000L).build();
        RecentSpacesStore.SpaceEntry ag = RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.directSpaceId(pair, "antigravity", "ag-1"), RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey(pair).hostId("antigravity").sessionId("ag-1").title("反重力核心重构").lastVisitedMs(2000L).build();
        RecentSpacesStore.SpaceEntry cx = RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.directSpaceId(pair, "codex", "cx-1"), RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey(pair).hostId("codex").sessionId("cx-1").title("Codex 单测补齐").lastVisitedMs(1800L).build();
        RecentSpacesStore.SpaceEntry room = RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.roomSpaceId(pair, "C:/work/proj"), RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                .pairKey(pair).workspaceDir("C:/work/proj").title("项目评审群").lastVisitedMs(2500L).build();

        List<RecentSpacesStore.SpaceEntry> all = Arrays.asList(local, room, ag, cx);
        assertEquals(4, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_ALL, "").size());
        assertEquals(1, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_ROOMS, "").size());
        assertEquals(1, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_ANTIGRAVITY, "").size());
        assertEquals(1, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_CODEX, "").size());
        assertEquals(1, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_LOCAL, "").size());
        assertEquals(1, QuickSpaceSwitcherSheet.filterSpaces(all, QuickSpaceSwitcherSheet.FILTER_ALL, "评审").size());

        assertEquals("随身", QuickSpaceSwitcherSheet.badgeLabelFor(local));
        assertEquals("反重力", QuickSpaceSwitcherSheet.badgeLabelFor(ag));
        assertEquals("Codex", QuickSpaceSwitcherSheet.badgeLabelFor(cx));
        assertEquals("群聊", QuickSpaceSwitcherSheet.badgeLabelFor(room));
    }

    // ==================== 2. RemoteConversationPane 防丢刷新、防伪降频、焦点无关轮询 ====================

    @Test
    public void remotePaneReloadCoordinatorNeverDropsReloadWhileInFlightAndDiscardsStaleEpochs() {
        RemoteConversationPane.ReloadCoordinator coord = new RemoteConversationPane.ReloadCoordinator();

        // 第 1 轮在途拉取启动
        int ep1 = coord.tryBeginLoad(false, false);
        assertEquals(0, ep1);
        assertTrue(coord.isLoading());

        // 期间用户发消息完成触发 load(false, true) -> 绝不丢弃，而是标记 pendingReload = true
        int blocked = coord.tryBeginLoad(false, true);
        assertEquals(-1, blocked);
        assertTrue(coord.hasPendingReload());

        // 第 1 轮完成 -> 立即返回 true 提示马上补拉一轮
        assertTrue(coord.finishLoadAndShouldReplay(ep1));
        assertTrue(coord.consumePendingManual());
        assertFalse(coord.isLoading());
        assertFalse(coord.hasPendingReload());

        // 补拉第 2 轮途中用户切换会话或发新消息 -> bumpEpoch 使旧快照失效
        int ep2 = coord.tryBeginLoad(false, true);
        assertEquals(0, ep2);
        int nextEp = coord.bumpEpoch();
        assertEquals(1, nextEp);
        assertFalse("Old request snapshot must be rejected once epoch advances", coord.isEpochCurrent(ep2));
        assertFalse(coord.finishLoadAndShouldReplay(ep2));
        assertTrue(coord.isEpochCurrent(nextEp));
    }

    @Test
    public void remotePaneOnlySlowsFallbackPollWhenSessionPushIsTrulyActiveAndIgnoresWindowFocus() {
        // 即使 WS 连着，但服务端未真正开启 session push 时，绝不能把唯一依赖的 HTTP 轮询伪降频到 8s/20s
        assertFalse(RemoteConversationPane.shouldSlowDownFallbackPoll(true, false));
        assertFalse(RemoteConversationPane.shouldSlowDownFallbackPoll(false, true));
        assertTrue(RemoteConversationPane.shouldSlowDownFallbackPoll(true, true));

        // 未启用 session push -> 维持 2.5s 快速轮询
        long delayWithoutPush = RemoteConversationPane.computeAdaptivePollDelayMs(
                RemoteConversationState.POLL_FAST_MS,
                RemoteConversationPane.shouldSlowDownFallbackPoll(true, false),
                true);
        assertEquals(RemoteConversationState.POLL_FAST_MS, delayWithoutPush);

        // 仅绑定 active && hostResumed，彻底解除 hasWindowFocus 拦截
        assertTrue(RemoteConversationPane.shouldPollRemoteSession(true, true));
        assertFalse(RemoteConversationPane.shouldPollRemoteSession(true, false));
        assertFalse(RemoteConversationPane.shouldPollRemoteSession(false, true));
    }

    // ==================== 3. ProjectRoomDialog 乐观上屏、必滚底、LRU 缓存、实时推送 ====================

    @Test
    public void roomScrollDecisionLruCachePreloadResolutionAndPollTimingWorkReliably() throws Exception {
        // 1. 滚底判定：发后必滚底、贴底时收新消息必滚底、翻历史时绝不强拉、翻旧页绝不滚底
        assertTrue(ProjectRoomDialog.shouldScrollToBottomAfterMerge(false, false, true, false));
        assertTrue(ProjectRoomDialog.shouldScrollToBottomAfterMerge(false, true, false, false));
        assertTrue(ProjectRoomDialog.shouldScrollToBottomAfterMerge(false, false, false, true));
        assertFalse("User reading history must not be yanked back to bottom",
                ProjectRoomDialog.shouldScrollToBottomAfterMerge(false, false, false, false));
        assertFalse("Loading older page must preserve scroll position",
                ProjectRoomDialog.shouldScrollToBottomAfterMerge(true, true, true, true));

        // 2. 群聊轮询不再依赖 hasWindowFocus，且按 roomPush 动态调整间隔
        assertTrue(ProjectRoomDialog.shouldPollRoom(true, true, false));
        assertFalse(ProjectRoomDialog.shouldPollRoom(true, false, false));
        assertFalse(ProjectRoomDialog.shouldPollRoom(true, true, true));
        assertEquals(3500L, ProjectRoomDialog.computeRoomPollDelayMs(false));
        assertEquals(8000L, ProjectRoomDialog.computeRoomPollDelayMs(true));

        // 3. 命中预加载/热缓存直接返回 Project，跳过多余 loadProjects()
        ProjectRoomClient.Project p1 = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "C:\\Work\\Alpha").put("title", "Alpha 群"));
        ProjectRoomClient.Project p2 = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "@all").put("title", "全员大群"));
        ProjectRoomClient.Project resolved = ProjectRoomDialog.resolvePreloadedProject(
                null, "c:/work/alpha/", Arrays.asList(p1, p2));
        assertNotNull(resolved);
        assertEquals("C:\\Work\\Alpha", resolved.dir);

        // 4. 有界 LRU Feed 热缓存（最多 6 个群）
        ProjectRoomDialog.RoomFeedLruCache cache = new ProjectRoomDialog.RoomFeedLruCache(
                ProjectRoomDialog.FEED_CACHE_MAX_ROOMS);
        for (int i = 1; i <= 8; i++) {
            ProjectRoomClient.Feed f = new ProjectRoomClient.Feed();
            f.addOptimisticMessage("m-" + i, "req-" + i, "消息 " + i, Collections.emptyList(), "2026-12-29T12:00:00Z");
            cache.put("pair|room-" + i, f);
        }
        assertEquals(6, cache.size());
        assertNull("Oldest rooms beyond LRU cap 6 must be evicted", cache.get("pair|room-1"));
        assertNull(cache.get("pair|room-2"));
        ProjectRoomClient.Feed hot = cache.get("pair|room-8");
        assertNotNull(hot);
        assertEquals(1, hot.messages.size());
    }

    // ==================== 4. DualSpeedGroupTimelineView 讨论串新回复自动显形 ====================

    @Test
    public void activeUserThreadRepliesAutoExpandInsteadOfSilentCollapse() {
        HarnessV2Contracts.DualSpeedMessage userMsg = new HarnessV2Contracts.DualSpeedMessage(
                "m-user-1", "room-1", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                "user", "我", "owner", "帮我评审这个方案", "2026-12-29T12:00:00Z",
                HarnessV2Contracts.MessageVisibility.THREAD, "thread-review", "", "",
                HarnessV2Contracts.LiveState.REPLIED, "room", Collections.emptyList());

        HarnessV2Contracts.DualSpeedMessage aiReply = new HarnessV2Contracts.DualSpeedMessage(
                "m-ai-2", "room-1", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                "assistant", "反重力", "antigravity:s1", "这个方案有两个关键优化点", "2026-12-29T12:00:05Z",
                HarnessV2Contracts.MessageVisibility.THREAD, "thread-review", "m-user-1", "",
                HarnessV2Contracts.LiveState.REPLIED, "room", Collections.emptyList());

        HarnessV2Contracts.DualSpeedMessage otherThreadMsg = new HarnessV2Contracts.DualSpeedMessage(
                "m-other-3", "room-1", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                "assistant", "Codex", "codex:s2", "旁路讨论记录", "2026-12-29T12:00:06Z",
                HarnessV2Contracts.MessageVisibility.THREAD, "thread-unrelated", "", "",
                HarnessV2Contracts.LiveState.REPLIED, "room", Collections.emptyList());

        List<HarnessV2Contracts.DualSpeedMessage> msgs = Arrays.asList(userMsg, aiReply, otherThreadMsg);
        Set<String> participated = new LinkedHashSet<>(Collections.singletonList("m-user-1"));
        Set<String> prevIds = new LinkedHashSet<>(Collections.singletonList("m-user-1"));

        // 用户参与的讨论串收到 AI 新回复 -> 必须自动展开
        Set<String> autoExpand = DualSpeedGroupTimelineView.collectAutoExpandThreadsForActiveReplies(
                msgs, participated, prevIds, Collections.emptySet());
        assertTrue("Thread with new reply to user's message must auto-expand",
                autoExpand.contains("thread-review"));
        assertFalse("Unrelated thread should remain collapsed",
                autoExpand.contains("thread-unrelated"));

        // 自动展开后投影结果必须是 EXPANDED_THREAD_MESSAGE 而非被静默吞在 COLLAPSED_THREAD
        List<DualSpeedGroupTimelineView.RenderBlock> blocks =
                DualSpeedGroupTimelineView.buildRenderBlocks(msgs, autoExpand, false);
        boolean aiVisibleExpanded = false;
        for (DualSpeedGroupTimelineView.RenderBlock b : blocks) {
            if (b.kind == DualSpeedGroupTimelineView.BlockKind.EXPANDED_THREAD_MESSAGE
                    && b.message != null && "m-ai-2".equals(b.message.id)) {
                aiVisibleExpanded = true;
                break;
            }
        }
        assertTrue("AI reply inside active thread must render expanded, never silently hidden", aiVisibleExpanded);

        // 若用户显式手动点过收起，尊重手动收起并用 freshReplyThreads 高亮提示
        Set<String> autoWhenManualCollapsed = DualSpeedGroupTimelineView.collectAutoExpandThreadsForActiveReplies(
                msgs, participated, prevIds, Collections.singleton("thread-review"));
        assertFalse(autoWhenManualCollapsed.contains("thread-review"));
        Set<String> freshThreads = DualSpeedGroupTimelineView.findThreadsWithFreshReplies(msgs, prevIds);
        assertTrue(freshThreads.contains("thread-review"));
        assertTrue(freshThreads.contains("thread-unrelated"));
    }

    // ==================== 5. 源码架构硬门禁（零全屏弹窗、无洗焦点、无窄边冲突、零彩色 Emoji） ====================

    @Test
    public void singleCanvasWiringSourceGuardsAndZeroColorEmoji() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String xmlSrc = readRepoFile("app/src/main/res/layout/activity_main.xml");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        String switcherSrc = readRepoFile("app/src/main/java/io/github/shellmind/QuickSpaceSwitcherSheet.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        String replySrc = readRepoFile("app/src/main/java/io/github/shellmind/TurnReplyActivity.java");
        String reportSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopReportActivity.java");

        // 1. 单一主画布 XML 与嵌入式挂载（MainActivity 零全屏弹窗 .open / dlg.show）
        assertTrue(xmlSrc.contains("android:id=\"@+id/activeChatStageHost\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/btnBackToInbox\""));
        assertTrue(mainSrc.contains("pane.attachEmbedded("));
        assertTrue(mainSrc.contains("room.attachEmbedded("));
        assertFalse("MainActivity must no longer call restoreUnifiedShellFocusToActiveLocalSession",
                mainSrc.contains("restoreUnifiedShellFocusToActiveLocalSession"));
        assertFalse("MainActivity must not open fullscreen ProjectRoomDialog via .show()",
                mainSrc.contains("room.show();")
                        || java.util.regex.Pattern.compile("new\\s+ProjectRoomDialog\\s*\\([^;]*\\)\\s*\\.show\\s*\\(")
                                .matcher(mainSrc).find());
        assertFalse("MainActivity must not open fullscreen RemoteConversationPane via .open(",
                mainSrc.contains("pane.open(")
                        || java.util.regex.Pattern.compile("new\\s+RemoteConversationPane\\s*\\([^;]*\\)\\s*\\.open\\s*\\(")
                                .matcher(mainSrc).find());
        assertTrue("MainActivity must wire Android 13+ OnBackInvokedCallback",
                mainSrc.contains("registerOnBackInvokedCallback"));
        assertTrue("MainActivity must wire unified 4-tier back press handler",
                mainSrc.contains("handleUnifiedBackPress()"));
        assertTrue("MainActivity must warmup multi-host buckets in background",
                mainSrc.contains("warmupAllSpacesInBackgroundAsync("));

        // 2. RemoteConversationPane 实时推送、防伪降频、解除 hasWindowFocus 轮询拦截
        assertTrue(paneSrc.contains("ExoStreamHub.addSessionUpdateListener("));
        assertTrue(paneSrc.contains("ExoStreamHub.removeSessionUpdateListener("));
        assertTrue(paneSrc.contains("ExoStreamHub.hasActiveSessionPush()"));
        assertTrue(paneSrc.contains("void attachEmbedded("));
        assertTrue(paneSrc.contains("void detachEmbedded("));
        assertFalse("RemoteConversationPane polling must not be gated by root.hasWindowFocus()",
                paneSrc.contains("root.hasWindowFocus()"));

        // 3. ProjectRoomDialog 乐观上屏、实时推送、解除 hasWindowFocus 拦截
        assertTrue(roomSrc.contains("void attachEmbedded("));
        assertTrue(roomSrc.contains("void detachEmbedded("));
        assertTrue(roomSrc.contains("feed.addOptimisticMessageWithAttachments("));
        assertTrue(roomSrc.contains("feed.reconcileOptimisticWithServer("));
        assertTrue(roomSrc.contains("feed.markOptimisticFailed("));
        assertTrue(roomSrc.contains("ExoStreamHub.addRoomUpdateListener("));
        assertTrue(roomSrc.contains("ExoStreamHub.removeRoomUpdateListener("));
        assertFalse("ProjectRoomDialog must not gate polling or member click on root.hasWindowFocus()",
                roomSrc.contains("root.hasWindowFocus()"));

        // 4. TurnReplyActivity 与 DesktopReportActivity 路由回 MainActivity 单一主画布
        assertTrue(replySrc.contains("MainActivity.createOpenDirectSessionIntent("));
        assertTrue(replySrc.contains("MainActivity.createOpenRoomIntent("));
        assertTrue(reportSrc.contains("MainActivity.createOpenDirectSessionIntent("));
        assertTrue(reportSrc.contains("MainActivity.createOpenRoomIntent("));

        // 5. 零彩色 Emoji 守卫
        assertFalse("QuickSpaceSwitcherSheet.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(switcherSrc));
        assertFalse("MobileRedesignViews.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(viewsSrc));
        assertFalse("ProjectRoomDialog.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(roomSrc));

        // 6. 实机走查 v4.6.0 修净源码守卫：
        // - ProjectRoomDialog / RemoteConversationPane 呼出快切面板统一走 MainActivity 合并快照或 buildMergedSpacesForSwitcher
        assertTrue(roomSrc.contains("buildUnifiedMessagesEntriesSnapshot()"));
        assertTrue(roomSrc.contains("QuickSpaceSwitcherSheet.buildMergedSpacesForSwitcher("));
        assertTrue(paneSrc.contains("buildUnifiedMessagesEntriesSnapshot()"));
        assertTrue(paneSrc.contains("QuickSpaceSwitcherSheet.buildMergedSpacesForSwitcher("));
        // - 冷启动 restoreOrSyncUnifiedShellSession 静默同步不抢切 LOCAL_CHAT
        int syncIdx = mainSrc.indexOf("private void restoreOrSyncUnifiedShellSession()");
        assertTrue(syncIdx > 0);
        int syncEnd = mainSrc.indexOf("private void restoreLocalViewStateIntoMainCanvas", syncIdx);
        assertTrue(syncEnd > syncIdx);
        String syncBody = mainSrc.substring(syncIdx, syncEnd);
        assertTrue("Cold-start restoreOrSyncUnifiedShellSession must stay silent via runInsideRoomDialogSpaceSync",
                syncBody.contains("runInsideRoomDialogSpaceSync("));
        // - addBubble 自动清欢迎引导卡，防止与对话消息上下打架
        int addBubbleMethodIdx = mainSrc.indexOf("void addBubble(String sender, String text, boolean isUser)");
        assertTrue(addBubbleMethodIdx > 0);
        int bubbleIdx = mainSrc.indexOf("final List<HarnessSessionStore.Attachment> attachments", addBubbleMethodIdx);
        assertTrue(bubbleIdx > addBubbleMethodIdx);
        String bubbleHead = mainSrc.substring(bubbleIdx, Math.min(mainSrc.length(), bubbleIdx + 240));
        assertTrue("addBubble must remove stale welcome_card before appending real message bubbles",
                bubbleHead.contains("removeWelcomeCardIfPresent()"));
        // - 「我的」页路线文案不含括号内部枚举黑话
        assertFalse("MobileRedesignViews must not show (local_only) to end users",
                viewsSrc.contains("（local_only）") || viewsSrc.contains("(local_only)"));
        assertFalse("MobileRedesignViews must not show (prefer_exo) to end users",
                viewsSrc.contains("（prefer_exo）") || viewsSrc.contains("(prefer_exo)"));
        assertFalse("MobileRedesignViews must not show (auto) to end users",
                viewsSrc.contains("（auto）") || viewsSrc.contains("(auto)"));
    }

    // ==================== 6. v4.6.0 实机走查 5 项体验细节修净回归测试 ====================

    @Test
    public void quickSwitcherMergesDirectHostBucketsAndShowsDynamicDshFilter() throws Exception {
        RecentSpacesStore store = RecentSpacesStore.inMemory();
        String pairKey = "pc-alpha";

        // 写入本地随身助理与已访问过的项目群
        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.localSpaceId("local-1"), RecentSpacesStore.SpaceKind.LOCAL)
                .sessionId("local-1")
                .title("随身助理")
                .pinned(true)
                .lastActivityMs(1000L)
                .build());
        store.saveRoomProjects(pairKey, Arrays.asList(
                new ProjectRoomClient.Project(new JSONObject().put("workspaceDir", "@all").put("title", "全员活跃大群")),
                new ProjectRoomClient.Project(new JSONObject().put("workspaceDir", "D:/work/demo-project-alpha").put("title", "demo-project-alpha"))
        ));
        // 写入 DSH 与反重力分桶电脑原会话（此前尚未单独点开访问过，仅存在分桶热缓存）
        store.saveHostTargets(pairKey, "dsh", Arrays.asList(
                new RemoteCodexChat.Target("dsh", "dsh-qa-peer-1", "D:/work/demo-project-alpha", "前端体验联调助手"),
                new RemoteCodexChat.Target("dsh", "dsh-qa-peer-2", "D:/work/demo-project-alpha", "测试巡检助手")
        ));
        store.saveHostTargets(pairKey, "antigravity", Collections.singletonList(
                new RemoteCodexChat.Target("antigravity", "ag-sess-9", "D:/work/demo-project-alpha", "反重力代码审查")
        ));

        List<RecentSpacesStore.SpaceEntry> merged = QuickSpaceSwitcherSheet.buildMergedSpacesForSwitcher(store, pairKey);
        boolean foundDsh1 = false;
        boolean foundDsh2 = false;
        boolean foundAg = false;
        boolean foundRoom = false;
        boolean foundLocal = false;
        for (RecentSpacesStore.SpaceEntry e : merged) {
            if ("dsh-qa-peer-1".equals(e.sessionId)) foundDsh1 = true;
            if ("dsh-qa-peer-2".equals(e.sessionId)) foundDsh2 = true;
            if ("ag-sess-9".equals(e.sessionId)) foundAg = true;
            if ("D:/work/demo-project-alpha".equals(e.workspaceDir)
                    && e.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM) foundRoom = true;
            if (e.spaceKind == RecentSpacesStore.SpaceKind.LOCAL) foundLocal = true;
        }
        assertTrue("Switcher must include DSH session 1 from host bucket", foundDsh1);
        assertTrue("Switcher must include DSH session 2 from host bucket", foundDsh2);
        assertTrue("Switcher must include Antigravity session from host bucket", foundAg);
        assertTrue("Switcher must include project room from room cache", foundRoom);
        assertTrue("Switcher must include local assistant", foundLocal);

        // 存在 DSH 会话时，筛选胶囊必须动态出现 DSH
        List<String[]> withDshFilters = QuickSpaceSwitcherSheet.buildFilterOptions(merged);
        boolean hasDshPill = false;
        for (String[] opt : withDshFilters) {
            if ("dsh".equals(opt[0]) && "DSH".equals(opt[1])) {
                hasDshPill = true;
                break;
            }
        }
        assertTrue("Filter options must dynamically include DSH when DSH sessions exist", hasDshPill);
        List<RecentSpacesStore.SpaceEntry> dshOnly = QuickSpaceSwitcherSheet.filterSpaces(merged, "dsh", "");
        assertEquals(2, dshOnly.size());

        // 不存在 DSH 会话时保持精简 5 颗基础胶囊
        List<RecentSpacesStore.SpaceEntry> noDsh = QuickSpaceSwitcherSheet.filterSpaces(merged, "local", "");
        List<String[]> withoutDshFilters = QuickSpaceSwitcherSheet.buildFilterOptions(noDsh);
        assertEquals(5, withoutDshFilters.size());
    }

    @Test
    public void groupSenderCleaningStripsTruncatedDshSessionIdsWithoutHurtingHumanNames() {
        assertEquals("DSH · 前端体验联调助手",
                DualSpeedGroupTimelineView.cleanHumanParticipantName("DSH · 前端体验联调助手 · dsh-qa-p...er-1"));
        assertEquals("DSH · 测试巡检助手",
                DualSpeedGroupTimelineView.cleanHumanParticipantName("DSH · 测试巡检助手 · dsh-qa-p…er-2"));
        assertEquals("DSH · 前端体验联调助手",
                DualSpeedGroupTimelineView.cleanHumanParticipantName("DSH · 前端体验联调助手 · dsh-qa-peer-1"));
        assertEquals("反重力 · 代码审查",
                DualSpeedGroupTimelineView.cleanHumanParticipantName("反重力 · 代码审查 · 9f2a...c81d"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("dsh-qa-p...er-1"));
        assertTrue(DualSpeedGroupTimelineView.isSystemGeneratedCode("dsh-qa-peer-1"));

        // 正常模型名与中文组合不受影响
        assertEquals("DSH · Codex", DualSpeedGroupTimelineView.cleanHumanParticipantName("DSH · Codex"));
        assertEquals("Claude 3.5 Sonnet", DualSpeedGroupTimelineView.cleanHumanParticipantName("Claude 3.5 Sonnet"));
        assertEquals("GPT-4o", DualSpeedGroupTimelineView.cleanHumanParticipantName("GPT-4o"));
    }

    @Test
    public void bgStealthBannerAndInputHintsMatchPolishedTruthfulCopy() {
        // 权限就绪（hubAlive / bgDisplayReady）但既未创建虚拟副屏也没有在跑后台任务 -> 绝不虚报运行中
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(false, false));
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(true, true, false));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(true, false));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(false, true));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(false, false, true));

        // 输入框提示语单行防折行 & 电脑自动态自然表达
        assertEquals("接入 AI，或直接试试离线功能…", MainActivity.INPUT_HINT_NEED_AI_OR_OFFLINE);
        assertEquals("给电脑助手发消息…", MainActivity.formatDesktopRouteInputHint("自动"));
        assertEquals("给电脑助手发消息…", MainActivity.formatDesktopRouteInputHint("自动分派"));
        assertEquals("给电脑助手发消息…", MainActivity.formatDesktopRouteInputHint(""));
        assertEquals("给 反重力 发消息…", MainActivity.formatDesktopRouteInputHint("反重力"));
    }

    // ==================== 7. 真机线上问题防回归：严禁 MainActivity 穿透锁屏 & 手机本地对话全入口可删 ====================

    @Test
    public void mainActivityNeverShowsWhenLockedAndLocalSessionDeletionIsFullyWired() throws Exception {
        String manifestSrc = readRepoFile("app/src/main/AndroidManifest.xml");
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String switcherSrc = readRepoFile("app/src/main/java/io/github/shellmind/QuickSpaceSwitcherSheet.java");
        String drawerCtrlSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainDrawerController.java");
        String unifiedDrawerSrc = readRepoFile("app/src/main/java/io/github/shellmind/UnifiedSessionDrawerController.java");
        String pocketCtrlSrc = readRepoFile("app/src/main/java/io/github/shellmind/PocketAndMemoryDialogController.java");

        // 1. AndroidManifest.xml 中 .MainActivity 严禁声明 showWhenLocked / turnScreenOn，避免后台锁屏后主界面盖住锁屏
        int mainActStart = manifestSrc.indexOf("android:name=\".MainActivity\"");
        assertTrue("MainActivity declaration must exist in AndroidManifest.xml", mainActStart > 0);
        int mainActTagEnd = manifestSrc.indexOf('>', mainActStart);
        assertTrue(mainActTagEnd > mainActStart);
        String mainActOpenTag = manifestSrc.substring(mainActStart, mainActTagEnd + 1);
        assertFalse("MainActivity must NOT declare android:showWhenLocked=\"true\"",
                mainActOpenTag.contains("android:showWhenLocked=\"true\""));
        assertFalse("MainActivity must NOT declare android:turnScreenOn=\"true\"",
                mainActOpenTag.contains("android:turnScreenOn=\"true\""));
        assertFalse("MainActivity must NOT call setShowWhenLocked(true)",
                mainSrc.contains("setShowWhenLocked(true)"));
        assertFalse("MainActivity must NOT use FLAG_SHOW_WHEN_LOCKED",
                mainSrc.contains("FLAG_SHOW_WHEN_LOCKED"));

        // 2. Tab 0 统一消息列表必须遍历全部手机本地会话，而非仅显示当前 1 条
        int snapStart = mainSrc.indexOf("List<RecentSpacesStore.SpaceEntry> buildUnifiedMessagesEntriesSnapshot()");
        assertTrue(snapStart > 0);
        int snapEnd = mainSrc.indexOf("private MobileRedesignViews.UiStateSnapshot buildRedesignStateSnapshot()", snapStart);
        assertTrue(snapEnd > snapStart);
        String snapBody = mainSrc.substring(snapStart, snapEnd);
        assertTrue("buildUnifiedMessagesEntriesSnapshot must enumerate HarnessSessionStore.listSessions(this)",
                snapBody.contains("HarnessSessionStore.listSessions(this)"));

        // 3. 长按本地 LOCAL 会话提供完整管理菜单：置顶、重命名、清空聊天记录、删除此对话
        int menuStart = mainSrc.indexOf("void showSpaceLongPressMenuDialog(RecentSpacesStore.SpaceEntry entry)");
        assertTrue(menuStart > 0);
        int menuEnd = mainSrc.indexOf("private int countActivePocketItems()", menuStart);
        assertTrue(menuEnd > menuStart);
        String menuBody = mainSrc.substring(menuStart, menuEnd);
        assertTrue(menuBody.contains("\"重命名对话\""));
        assertTrue(menuBody.contains("\"清空聊天记录\""));
        assertTrue(menuBody.contains("\"删除此对话\""));
        assertTrue("Local session rename must invoke HarnessSessionStore.renameSession",
                mainSrc.contains("HarnessSessionStore.renameSession(MainActivity.this,"));
        assertTrue("Local session clear must invoke HarnessSessionStore.clearSessionMessages",
                mainSrc.contains("HarnessSessionStore.clearSessionMessages(MainActivity.this,"));
        assertTrue("Local session delete must invoke HarnessSessionStore.deleteSession",
                mainSrc.contains("HarnessSessionStore.deleteSession(this, targetId)"));
        assertTrue("Local session delete must remove deleted spaceId from RecentSpacesStore",
                mainSrc.contains("store.remove(deletedSpaceId)"));

        // 4. 快切面板、左抽屉与会话管理弹窗全入口贯通长按与删除能力
        assertTrue(switcherSrc.contains("void onLongPressSpace("));
        assertTrue(switcherSrc.contains("void onManageLocalSessions("));
        assertTrue(switcherSrc.contains("\"管理本机对话\""));
        assertTrue(unifiedDrawerSrc.contains("void onSessionLongClicked("));
        assertTrue(unifiedDrawerSrc.contains("setOnLongClickListener("));
        assertTrue(drawerCtrlSrc.contains("showUnifiedDrawerSessionLongPressMenu("));
        assertTrue(drawerCtrlSrc.contains("showSessionManagerDialog()"));
        assertTrue(pocketCtrlSrc.contains("confirmAndDeleteLocalSession("));

        // 5. 零彩色 Emoji 守卫
        assertFalse(MonoIcons.containsColorEmoji(switcherSrc));
        assertFalse(MonoIcons.containsColorEmoji(drawerCtrlSrc));
        assertFalse(MonoIcons.containsColorEmoji(unifiedDrawerSrc));
        assertFalse(MonoIcons.containsColorEmoji(pocketCtrlSrc));
    }
}
