package io.github.shellmind;

import org.junit.Test;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Harness v2 手机端唯一主画布 + 统一侧栏 + 双速度群聊交互框架（F4）纯 JVM 契约单测。
 *
 * Coverage includes multi-topic continuations, stale versions, catchup targets and host receipts.
 */
public class UnifiedHarnessShellTest {

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/HarnessV2Contracts.java").isFile()) {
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

    private static HarnessV2Contracts.UnifiedSessionItem session(
            String id,
            HarnessV2Contracts.SpaceKind kind,
            HarnessV2Contracts.LiveState state,
            boolean needsHuman,
            int unread,
            long lastActiveMs
    ) {
        return new HarnessV2Contracts.UnifiedSessionItem(
                id, kind, kind == HarnessV2Contracts.SpaceKind.DIRECT_HOST ? "codex" : "",
                "会话-" + id, "", "", state, needsHuman, unread, lastActiveMs
        );
    }

    private static HarnessV2Contracts.DualSpeedMessage msg(
            String id,
            String role,
            String actor,
            String text,
            HarnessV2Contracts.MessageVisibility visibility,
            String threadId,
            String refVersionId,
            HarnessV2Contracts.LiveState liveState
    ) {
        return new HarnessV2Contracts.DualSpeedMessage(
                id,
                "room-alpha",
                HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                role,
                actor,
                "sess-1",
                text,
                "2026-12-26T08:00:00Z",
                visibility,
                threadId,
                "",
                refVersionId,
                liveState,
                "stream",
                Collections.emptyList()
        );
    }

    @Test
    public void drawerPartitionPrioritizesNeedsHumanWorkingUnreadAndRecentAcrossAllSources() {
        List<HarnessV2Contracts.UnifiedSessionItem> all = Arrays.asList(
                session("local-idle", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL,
                        HarnessV2Contracts.LiveState.REPLIED, false, 0, 1000L),
                session("host-working", HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                        HarnessV2Contracts.LiveState.WORKING, false, 0, 5000L),
                session("room-needs-human", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                        HarnessV2Contracts.LiveState.WAITING, true, 1, 2000L),
                session("local-unread", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL,
                        HarnessV2Contracts.LiveState.REPLIED, false, 3, 4000L),
                session("global-recent-1", HarnessV2Contracts.SpaceKind.GLOBAL_ROOM,
                        HarnessV2Contracts.LiveState.REPLIED, false, 0, 1500L),
                session("host-recent-2", HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                        HarnessV2Contracts.LiveState.REPLIED, false, 0, 3000L),
                session("room-normal", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                        HarnessV2Contracts.LiveState.REPLIED, false, 0, 6000L)
        );
        List<String> recents = Arrays.asList("global-recent-1", "host-recent-2");

        // 默认 pinnedLimit = 4：needsHuman -> working/unread (按活跃时间) -> recentIds
        UnifiedSessionDrawerController.DrawerPartition pAll =
                UnifiedSessionDrawerController.partitionSessions(
                        all, UnifiedSessionDrawerController.FilterTab.ALL, recents, 4
                );
        assertEquals(4, pAll.pinnedAndRecent.size());
        assertEquals("room-needs-human", pAll.pinnedAndRecent.get(0).id);
        assertEquals("host-working", pAll.pinnedAndRecent.get(1).id);
        assertEquals("local-unread", pAll.pinnedAndRecent.get(2).id);
        assertEquals("global-recent-1", pAll.pinnedAndRecent.get(3).id);

        // 下方剩余列表不含已置顶项，且按 lastActiveMs 降序
        assertEquals(3, pAll.filteredRemaining.size());
        assertEquals("room-normal", pAll.filteredRemaining.get(0).id);
        assertEquals("host-recent-2", pAll.filteredRemaining.get(1).id);
        assertEquals("local-idle", pAll.filteredRemaining.get(2).id);

        // 轻筛选 LOCAL / DESKTOP_AI / ROOMS 原地生效，顶部置顶仍不限来源
        UnifiedSessionDrawerController.DrawerPartition pLocal =
                UnifiedSessionDrawerController.partitionSessions(
                        all, UnifiedSessionDrawerController.FilterTab.LOCAL, recents, 4
                );
        assertEquals(4, pLocal.pinnedAndRecent.size());
        assertEquals(1, pLocal.filteredRemaining.size());
        assertEquals("local-idle", pLocal.filteredRemaining.get(0).id);

        UnifiedSessionDrawerController.DrawerPartition pDesktop =
                UnifiedSessionDrawerController.partitionSessions(
                        all, UnifiedSessionDrawerController.FilterTab.DESKTOP_AI, recents, 4
                );
        assertEquals(1, pDesktop.filteredRemaining.size());
        assertEquals("host-recent-2", pDesktop.filteredRemaining.get(0).id);

        UnifiedSessionDrawerController.DrawerPartition pRooms =
                UnifiedSessionDrawerController.partitionSessions(
                        all, UnifiedSessionDrawerController.FilterTab.ROOMS, recents, 4
                );
        assertEquals(1, pRooms.filteredRemaining.size());
        assertEquals("room-normal", pRooms.filteredRemaining.get(0).id);

        // 底部 3 个极简免 Token 入口严格齐全
        assertEquals(
                Arrays.asList("电脑文件", "设备与权限", "更多设置"),
                UnifiedSessionDrawerController.MANUAL_UTILITY_LABELS
        );
    }

    @Test
    public void dualSpeedTimelineSupportsCollapsedInPlaceExpandedAndExpandAllModes() {
        List<HarnessV2Contracts.DualSpeedMessage> raw = Arrays.asList(
                msg("m1", "user", "我", "请整理第三版实验方案",
                        HarnessV2Contracts.MessageVisibility.MAIN, "", "v3",
                        HarnessV2Contracts.LiveState.REPLIED),
                msg("m2", "assistant", "Codex", "我先查一下上次溶剂筛选记录",
                        HarnessV2Contracts.MessageVisibility.THREAD, "th-plan", "v3",
                        HarnessV2Contracts.LiveState.WORKING),
                msg("m3", "assistant", "反重力", "已核对 NMR 谱图，收率在 86%",
                        HarnessV2Contracts.MessageVisibility.THREAD, "th-plan", "v3",
                        HarnessV2Contracts.LiveState.REPLIED),
                msg("m4", "assistant", "总结助手", "第三版方案已定稿，关键改动如下",
                        HarnessV2Contracts.MessageVisibility.MAIN, "", "v3",
                        HarnessV2Contracts.LiveState.REPLIED)
        );

        // 1. 默认折叠模式：m1(MAIN) -> [m2,m3](COLLAPSED_THREAD) -> m4(MAIN)
        List<DualSpeedGroupTimelineView.RenderBlock> collapsed =
                DualSpeedGroupTimelineView.buildRenderBlocks(raw, Collections.emptySet(), false);
        assertEquals(3, collapsed.size());
        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, collapsed.get(0).kind);
        assertEquals("m1", collapsed.get(0).message.id);

        DualSpeedGroupTimelineView.RenderBlock threadBlock = collapsed.get(1);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.COLLAPSED_THREAD, threadBlock.kind);
        assertEquals("th-plan", threadBlock.threadId);
        assertNotNull(threadBlock.threadSummary);
        assertEquals(2, threadBlock.threadSummary.messageCount);
        assertTrue(threadBlock.threadSummary.active);
        assertEquals(Arrays.asList("Codex", "反重力"), threadBlock.threadSummary.participants);

        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, collapsed.get(2).kind);
        assertEquals("m4", collapsed.get(2).message.id);

        // 2. 原地展开模式：在原位置展开 HEADER + m2 + m3 + INTERJECT
        Set<String> expandedIds = new HashSet<>(Collections.singletonList("th-plan"));
        List<DualSpeedGroupTimelineView.RenderBlock> expanded =
                DualSpeedGroupTimelineView.buildRenderBlocks(raw, expandedIds, false);
        assertEquals(6, expanded.size());
        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, expanded.get(0).kind);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.EXPANDED_THREAD_HEADER, expanded.get(1).kind);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.EXPANDED_THREAD_MESSAGE, expanded.get(2).kind);
        assertEquals("m2", expanded.get(2).message.id);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.EXPANDED_THREAD_MESSAGE, expanded.get(3).kind);
        assertEquals("m3", expanded.get(3).message.id);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.EXPANDED_THREAD_INTERJECT, expanded.get(4).kind);
        assertEquals("m3", expanded.get(4).interjectRefMessageId);
        assertEquals("v3", expanded.get(4).interjectRefVersionId);
        assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, expanded.get(5).kind);
        assertEquals("m4", expanded.get(5).message.id);

        // 3. 全展开模式：按原始顺序平铺全部 4 条
        List<DualSpeedGroupTimelineView.RenderBlock> allFlat =
                DualSpeedGroupTimelineView.buildRenderBlocks(raw, Collections.emptySet(), true);
        assertEquals(4, allFlat.size());
        List<String> flatIds = new ArrayList<>();
        for (DualSpeedGroupTimelineView.RenderBlock b : allFlat) {
            assertEquals(DualSpeedGroupTimelineView.BlockKind.MAIN_MESSAGE, b.kind);
            flatIds.add(b.message.id);
        }
        assertEquals(Arrays.asList("m1", "m2", "m3", "m4"), flatIds);

        // 4. 版本锁死引用提示条文案校验
        DualSpeedGroupTimelineView.VersionLockedReplyBanner banner =
                new DualSpeedGroupTimelineView.VersionLockedReplyBanner("m4", "v3", "第三版方案已定稿");
        assertTrue(banner.isActive());
        assertEquals("正在回复第 3 版", banner.bannerText);
    }

    @Test
    public void backPressClosesDrawerThenThreadsAndNeverDropsActiveSessionOrLocalState() {
        UnifiedHarnessShellController.LocalViewStateStore store =
                UnifiedHarnessShellController.LocalViewStateStore.inMemory();
        AtomicReference<String> jumpedSpace = new AtomicReference<>("");

        UnifiedHarnessShellController.ShellHostCallbacks callbacks =
                new UnifiedHarnessShellController.ShellHostCallbacks() {
                    @Override
                    public void onSelectSpace(
                            HarnessV2Contracts.UnifiedSessionItem item,
                            HarnessV2Contracts.LocalViewState restoredState
                    ) {}

                    @Override
                    public void onOpenDrawerRequested() {}

                    @Override
                    public void onCloseDrawerRequested() {}

                    @Override
                    public void onSendMessageWithVersionLock(
                            String spaceId, String text, String refMessageId, String refVersionId, String threadId
                    ) {}

                    @Override
                    public void onRequestOfflineCatchup(String spaceId, String sinceMessageId) {}

                    @Override
                    public void onRespondInlineApproval(
                            String spaceId, String approvalId, HarnessV2Contracts.ApprovalDecision decision
                    ) {}

                    @Override
                    public void onJumpToCrossSessionToast(String targetSpaceId) {
                        jumpedSpace.set(targetSpaceId);
                    }
                };

        UnifiedHarnessShellController shell = new UnifiedHarnessShellController(store, callbacks);
        HarnessV2Contracts.UnifiedSessionItem roomA = session(
                "room-a", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                HarnessV2Contracts.LiveState.WORKING, false, 0, 9000L
        );
        HarnessV2Contracts.UnifiedSessionItem localB = session(
                "local-b", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL,
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 8000L
        );

        shell.selectSpace(roomA);
        shell.updateCurrentLocalDraftAndScroll(420, "草稿内容", "m-9", "v2");
        shell.setThreadExpanded("th-1", true);
        shell.setDrawerOpen(true);

        // 第 1 次返回：优先收起侧栏，保留展开中的讨论串与活跃会话
        assertEquals(UnifiedHarnessShellController.BackResolution.CLOSED_DRAWER, shell.resolveBackPress());
        assertFalse(shell.isDrawerOpen());
        assertTrue(shell.getExpandedThreadIds().contains("th-1"));
        assertEquals("room-a", shell.getActiveSession().id);

        // 第 2 次返回：收起展开中的讨论串，绝不关闭当前会话
        assertEquals(
                UnifiedHarnessShellController.BackResolution.COLLAPSED_EXPANDED_THREADS,
                shell.resolveBackPress()
        );
        assertTrue(shell.getExpandedThreadIds().isEmpty());
        assertEquals("room-a", shell.getActiveSession().id);

        // 第 3 次返回：交还系统，仍绝不丢当前活跃会话且本地草稿/滚动位完整保留
        assertFalse(shell.handleBackPress());
        assertNotNull(shell.getActiveSession());
        assertEquals("room-a", shell.getActiveSession().id);
        assertEquals("room-a", store.loadLastActiveSpaceId());

        // 切走再切回 + 模拟重启 restoreLastSession，验证纯本端视图状态完整复原
        shell.selectSpace(localB);
        UnifiedHarnessShellController restarted = new UnifiedHarnessShellController(store, callbacks);
        restarted.restoreLastSession(Arrays.asList(roomA, localB));
        assertEquals("local-b", restarted.getActiveSession().id);

        HarnessV2Contracts.LocalViewState restoredRoomA = restarted.selectSpace(roomA);
        assertEquals(420, restoredRoomA.scrollOffsetPx);
        assertEquals("草稿内容", restoredRoomA.draftText);
        assertEquals("m-9", restoredRoomA.replyRefMessageId);
        assertEquals("v2", restoredRoomA.replyRefVersionId);

        // 副屏活态细进度条与 2 秒跨会话轻提示
        restarted.updateBgActivityPill(true, "副屏整理收据中");
        assertTrue(restarted.getCurrentUiModel().bgActivityRunning);
        assertEquals("副屏整理收据中", restarted.getCurrentUiModel().bgActivityStatusText);
        restarted.updateBgActivityPill(false, "不应残留");
        assertFalse(restarted.getCurrentUiModel().bgActivityRunning);
        assertEquals("", restarted.getCurrentUiModel().bgActivityStatusText);

        restarted.showTransientCrossSessionToast("local-b", "手机本地已完成整理");
        assertTrue(restarted.getCurrentUiModel().transientToastVisible);
        restarted.clickTransientCrossSessionToast();
        assertFalse(restarted.getCurrentUiModel().transientToastVisible);
        assertEquals("local-b", jumpedSpace.get());
    }

    private static final class Host implements UnifiedHarnessShellController.ShellHostCallbacks {
        final List<List<String>> sent = new ArrayList<>();
        int jumps;
        @Override public void onSelectSpace(HarnessV2Contracts.UnifiedSessionItem item,
                                            HarnessV2Contracts.LocalViewState restored) {}
        @Override public void onOpenDrawerRequested() {}
        @Override public void onCloseDrawerRequested() {}
        @Override public void onSendMessageWithVersionLock(String space, String text, String id, String version, String thread) {
            sent.add(Arrays.asList(space, text, id, version, thread));
        }
        @Override public void onRequestOfflineCatchup(String space, String sinceId) {}
        @Override public void onRespondInlineApproval(String space, String id, HarnessV2Contracts.ApprovalDecision decision) {}
        @Override public void onJumpToCrossSessionToast(String target) { jumps++; }
    }

    private static HarnessV2Contracts.DualSpeedMessage route(String id, String text, String thread, String version) {
        return msg(id, "assistant", "Codex", text, HarnessV2Contracts.MessageVisibility.THREAD, thread, version,
                HarnessV2Contracts.LiveState.REPLIED);
    }

    @Test public void catchupBylineRequiresAnExactOriginalAndDisappearsWithIt() {
        HarnessV2Contracts.DualSpeedMessage row = route("v2-msg", "地点改到北门", "plan", "v2");
        HarnessV2Contracts.CatchupBullet target = new HarnessV2Contracts.CatchupBullet(
                "decision", "张三说去南门", row.id, "v2", "plan");
        List<HarnessV2Contracts.DualSpeedMessage> list = new ArrayList<>();
        assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "room-alpha", list, target));
        list.add(row);
        assertEquals("Codex", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "room-alpha", list, target));
        assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "other", list, target));
        assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("other", "other", list, target));
        for (HarnessV2Contracts.CatchupBullet b : Arrays.asList(
                new HarnessV2Contracts.CatchupBullet("", "", row.id, "v4", "plan"),
                new HarnessV2Contracts.CatchupBullet("", "", row.id, "v2", "other"),
                new HarnessV2Contracts.CatchupBullet("", "", "", "v2", "plan")))
            assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "room-alpha", list, b));
        list.add(route(row.id, "同号另一条", "other", "v2"));
        assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "room-alpha", list, target));
        list.clear();
        list.add(msg(row.id, "assistant", "sess-1", "原话", HarnessV2Contracts.MessageVisibility.MAIN, "plan", "v2",
                HarnessV2Contracts.LiveState.REPLIED));
        assertEquals("", DualSpeedGroupTimelineView.briefSpeaker("room-alpha", "room-alpha", list, target));
    }

    @Test public void anAlreadyVisibleOriginalKeepsTheOtherSummaryRowsInPlace() {
        assertEquals(0, DualSpeedGroupTimelineView.originalScrollTop(0,1937,1614,1913,32));
        assertEquals(310, DualSpeedGroupTimelineView.originalScrollTop(310,1100,310,1410,32));
        assertEquals(1582, DualSpeedGroupTimelineView.originalScrollTop(0,1300,1614,1913,32));
        assertEquals(0, DualSpeedGroupTimelineView.originalScrollTop(460,1000,14,234,32));
        assertEquals(428, DualSpeedGroupTimelineView.originalScrollTop(600,450,460,1450,32));
    }

    @Test public void conflictingDirectionsShowBothVisibleSourcesWithoutPickingOrImportingAnotherVersion() {
        HarnessV2Contracts.CatchupBullet b = new HarnessV2Contracts.CatchupBullet(
                "decision", "直接去北门", "place", "v2", "trip");
        List<HarnessV2Contracts.DualSpeedMessage> page = new ArrayList<>();
        page.add(route("place", "去北门", "trip", "v2"));
        page.add(route("place", "西门是旧版", "trip", "v1"));
        page.add(route("place", "南门是别的讨论", "work", "v2"));
        assertEquals("", DualSpeedGroupTimelineView.briefAlternatives("room-alpha", "room-alpha", page, b));
        page.add(msg("place", "assistant", "小程", "只走东门", HarnessV2Contracts.MessageVisibility.MAIN,
                "trip", "v2", HarnessV2Contracts.LiveState.REPLIED));
        assertEquals("Codex　去北门\n小程　只走东门",
                DualSpeedGroupTimelineView.briefAlternatives("room-alpha", "room-alpha", page, b));
        assertEquals("", DualSpeedGroupTimelineView.briefAlternatives("other", "room-alpha", page, b));
        assertEquals("", DualSpeedGroupTimelineView.briefAlternatives("other", "other", page, b));
        page.add(route("place", "另一条", "trip", "v2"));
        assertTrue(DualSpeedGroupTimelineView.briefAlternatives("room-alpha", "room-alpha", page, b)
                .endsWith("还有 1 条，请查看群记录"));
    }

    @Test public void missingAndConflictingOriginalsShowDifferentReasonsUntilResolved() {
        HarnessV2Contracts.CatchupBullet b = new HarnessV2Contracts.CatchupBullet(
                "decision", "周六到北门", "place", "v2", "trip");
        List<HarnessV2Contracts.DualSpeedMessage> page = new ArrayList<>();
        page.add(route("place", "周日去南门", "trip", "v1"));
        assertTrue(DualSpeedGroupTimelineView.briefCaution(
                DualSpeedGroupTimelineView.briefOriginal("room-alpha","room-alpha",page,b), page, b)
                .contains("摘要未核实"));
        page.add(route("place", "周六到北门", "trip", "v2"));
        assertTrue(DualSpeedGroupTimelineView.briefCaution(
                DualSpeedGroupTimelineView.briefOriginal("room-alpha","room-alpha",page,b), page, b)
                .contains("多条原话"));
        page.remove(0);
        assertEquals("", DualSpeedGroupTimelineView.briefCaution(
                DualSpeedGroupTimelineView.briefOriginal("room-alpha","room-alpha",page,b), page, b));
    }

    @Test public void aBriefCannotCallAnUnmatchedOrConflictingSourceADecision() {
        HarnessV2Contracts.DualSpeedMessage source = route("place", "改到北门", "trip", "v2");
        HarnessV2Contracts.CatchupBullet pointer = new HarnessV2Contracts.CatchupBullet(
                "decision", "改到北门", "place", "v2", "trip");
        List<HarnessV2Contracts.DualSpeedMessage> history = new ArrayList<>();
        for (HarnessV2Contracts.DualSpeedMessage other : Arrays.asList(
                route("place", "地点未定", "trip", "v3"),
                route("place", "改到南门", "other", "v2"),
                route("different", "改到北门", "trip", "v2"),
                route("place", "", "trip", "v2"))) {
            history.clear();
            history.add(other);
            assertEquals("待核对", DualSpeedGroupTimelineView.briefCategory(
                    DualSpeedGroupTimelineView.briefOriginal("room-alpha", "room-alpha", history, pointer), pointer));
        }
        history.clear();
        history.add(source);
        assertEquals("决定", DualSpeedGroupTimelineView.briefCategory(
                DualSpeedGroupTimelineView.briefOriginal("room-alpha", "room-alpha", history, pointer), pointer));
        history.add(route("place", "地点未定", "other", "v3"));
        assertEquals("待核对", DualSpeedGroupTimelineView.briefCategory(
                DualSpeedGroupTimelineView.briefOriginal("room-alpha", "room-alpha", history, pointer), pointer));
    }

    @Test public void jumpMustNotSelectTheOtherCopyOfAnIdEvenWhenItsVersionDiffers() {
        HarnessV2Contracts.DualSpeedMessage source = route("same", "北门", "plan", "v2");
        HarnessV2Contracts.CatchupBullet pointer = new HarnessV2Contracts.CatchupBullet(
                "decision", "核对集合地点", "same", "v2", "plan");
        List<HarnessV2Contracts.DualSpeedMessage> history = new ArrayList<>();
        history.add(source);
        assertSame(source, DualSpeedGroupTimelineView.resolveAnchor(history, pointer));
        history.add(route("same", "南门", "other", "v3"));
        assertNull(DualSpeedGroupTimelineView.resolveAnchor(history, pointer));
        assertNull(DualSpeedGroupTimelineView.resolveAnchor(history,
                new HarnessV2Contracts.CatchupBullet("", "", "", "v2", "plan")));
        history.add(route("unique", "提前十分钟到", "shift", "v1"));
        assertEquals("unique", DualSpeedGroupTimelineView.resolveAnchor(history,
                new HarnessV2Contracts.CatchupBullet("", "", "unique", "v1", "shift")).id);
    }

    @Test public void luggageReplyKeepsLunchInPlaceAndNeverChangesDestination() {
        List<HarnessV2Contracts.DualSpeedMessage> items = Arrays.asList(route("a", "先看展", "route", ""),
                route("b", "寄存行李", "route", ""), route("lunch", "午餐候选", "", ""),
                route("c", "赶高铁", "route", ""));
        List<DualSpeedGroupTimelineView.RenderBlock> compact =
                DualSpeedGroupTimelineView.buildRenderBlocks(items, Collections.emptySet(), false);
        assertEquals(3, compact.size());
        assertEquals(2, compact.get(0).threadSummary.messageCount);
        assertEquals("lunch", compact.get(1).message.id);
        assertEquals(1, compact.get(2).threadSummary.messageCount);
        List<DualSpeedGroupTimelineView.RenderBlock> listening =
                DualSpeedGroupTimelineView.buildRenderBlocks(items, Collections.singleton("route"), false);
        assertEquals("b", listening.get(3).interjectRefMessageId);
        assertEquals("lunch", listening.get(4).message.id);
        Host host = new Host();
        UnifiedHarnessShellController controller = new UnifiedHarnessShellController(null, host);
        controller.selectSpace(session("room-alpha", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 0));
        controller.startReply("route", "b", "");
        assertTrue(host.sent.isEmpty());
        controller.dispatchSendMessage("箱子可以先放朋友家", "");
        assertEquals(Arrays.asList("room-alpha", "箱子可以先放朋友家", "b", "", "route"), host.sent.get(0));
    }

    @Test public void fourthRevisionDoesNotStealSecondRevisionQuoteAfterRestartOrBack() {
        Host host = new Host();
        UnifiedHarnessShellController shell = new UnifiedHarnessShellController(null, host);
        HarnessV2Contracts.UnifiedSessionItem room = session("room-alpha", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                HarnessV2Contracts.LiveState.WORKING, false, 0, 0);
        shell.selectSpace(room);
        shell.startReply("plan", "m2", "v2");
        shell.updateCurrentLocalDraftAndScroll(327, "就用这个", "m2", "v2");
        shell.showAllMessages(true);
        UnifiedHarnessShellController fresh = new UnifiedHarnessShellController(shell.getViewStateStore(), host);
        fresh.restoreLastSession(Collections.singletonList(room));
        assertTrue(fresh.isShowingAll());
        assertTrue(fresh.handleBackPress());
        assertFalse(fresh.handleBackPress());
        assertEquals("plan", fresh.getReplyThreadId());
        List<HarnessV2Contracts.DualSpeedMessage> changed = Arrays.asList(
                route("m2", "第二版", "plan", "v2"), route("m4", "第四版", "plan", "v4"));
        assertNull(DualSpeedGroupTimelineView.resolveAnchor(changed,
                new HarnessV2Contracts.CatchupBullet("", "", "m2", "v4", "plan")));
        fresh.dispatchSendMessage("就用这个", "another");
        assertEquals(Arrays.asList(room.id, "就用这个", "m2", "v2", "plan"), host.sent.get(0));
        HarnessV2Contracts.LocalViewState saved = fresh.getViewStateStore().loadViewState(room.id);
        assertEquals(327, saved.scrollOffsetPx);
        assertEquals("", saved.draftText);
        assertEquals("", saved.replyRefVersionId);
        assertEquals("正在回复版本 preview-7bd12",
                DualSpeedGroupTimelineView.VersionLockedReplyBanner.formatReplyVersionLabel("preview-7bd12", "m2"));
    }

    @Test public void reversalAfterAbsenceCanJumpToArtifactDissentAndEvidenceButNeverGuess() throws Exception {
        List<HarnessV2Contracts.DualSpeedMessage> records = Arrays.asList(
                route("a", "已定 A", "", "v1"), route("e", "A 的独立测试失败两项", "trial", "v1"),
                route("b", "提出 B", "", "v2"),
                msg("r", "assistant", "Gemini", "操作顺序有分歧", HarnessV2Contracts.MessageVisibility.THREAD,
                        "trial", "v2", HarnessV2Contracts.LiveState.WAITING));
        org.json.JSONArray bullets = new org.json.JSONArray();
        for (String[] row : new String[][] {{"deliverable", "b", "v2"}, {"decision", "r", "v2"},
                {"blocker", "e", "v1"}, {"update", "extra", ""}}) {
            bullets.put(new org.json.JSONObject().put("text", row[1]).put("targetMessageId", row[1])
                    .put("targetVersionId", row[2]).put("kind", row[0]));
        }
        HarnessV2Contracts.CatchupBrief result = HarnessV2Contracts.CatchupBrief.fromJson(
                new org.json.JSONObject().put("roomId", "room-alpha").put("bullets", bullets));
        assertEquals(3, result.bullets.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(Arrays.asList("b", "r", "e").get(i),
                    DualSpeedGroupTimelineView.resolveAnchor(records, result.bullets.get(i)).id);
        }
        assertEquals("r", DualSpeedGroupTimelineView.buildRenderBlocks(records, null, false).get(3).message.id);
        assertNull(DualSpeedGroupTimelineView.resolveAnchor(records,
                new HarnessV2Contracts.CatchupBullet("", "", "gone", "", "trial")));
        assertEquals("e", DualSpeedGroupTimelineView.resolveAnchor(records,
                new HarnessV2Contracts.CatchupBullet("", "", "", "", "trial")).id);
        assertEquals("已定 A", records.get(0).text);
    }

    @Test public void typingTouchingOrReadingHistoryPreventsForcedScrolling() {
        assertTrue(DualSpeedGroupTimelineView.shouldFollow(false, false, true, true, false, false));
        assertFalse(DualSpeedGroupTimelineView.shouldFollow(false, false, true, true, true, false));
        assertFalse(DualSpeedGroupTimelineView.shouldFollow(false, false, true, true, false, true));
        assertFalse(DualSpeedGroupTimelineView.shouldFollow(false, false, false, true, false, false));
        assertFalse(DualSpeedGroupTimelineView.shouldFollow(true, true, false, true, false, false));
        assertFalse(DualSpeedGroupTimelineView.shouldFollow(false, false, true, false, false, false));
    }

    @Test public void replyLabelsDistinguishVersionFromReplyToEarlierVersion() {
        HarnessV2Contracts.DualSpeedMessage old = route("plan-2", "寄存行李", "", "v2");
        assertEquals("回复此版", DualSpeedGroupTimelineView.replyActionLabel(old));
        assertEquals("版本 v2", DualSpeedGroupTimelineView.referenceCaption(old));
        assertEquals("第二版 · 车站寄存 取件时间", new DualSpeedGroupTimelineView.VersionLockedReplyBanner(
                old.id, old.refVersionId, "**第二版 · 车站寄存**\n取件时间").previewSnippet);
        HarnessV2Contracts.DualSpeedMessage reply = new HarnessV2Contracts.DualSpeedMessage(
                "response-1", "room-alpha", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                "user", "我", "local", "选第二版", "", HarnessV2Contracts.MessageVisibility.MAIN,
                "", old.id, old.refVersionId, HarnessV2Contracts.LiveState.REPLIED, "local", null);
        assertEquals("引用", DualSpeedGroupTimelineView.replyActionLabel(reply));
        assertEquals("回复 v2 · 消息 plan-2", DualSpeedGroupTimelineView.referenceCaption(reply));
        assertEquals("引用", DualSpeedGroupTimelineView.replyActionLabel(route("m", "普通发言", "", "")));
        assertEquals("版本 preview-f7573", DualSpeedGroupTimelineView.referenceCaption(
                route("x", "实际编号", "", "preview-f7573")));
    }

    private static JSONObject recipient(String id, Object read, String status) throws Exception {
        return new JSONObject().put("id", id).put("name", "目标 " + id)
                .put("readConfirmed", read).put("status", status);
    }

    private static java.util.Map<String, DualSpeedGroupTimelineView.MessageReceipts> receipts(
            List<HarnessV2Contracts.DualSpeedMessage> messages, JSONArray rows) {
        return DualSpeedGroupTimelineView.receiptIndex("room-alpha", HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                messages, rows);
    }

    @Test public void perMessageReadsRequireExplicitTrueAndPreserveOriginalReplySeparately() throws Exception {
        HarnessV2Contracts.DualSpeedMessage m = route("m", "原文", "", "v2");
        String reply = "\n  **先核对**\n并没有执行。  ";
        JSONArray recipients = new JSONArray()
                .put(recipient("a", true, "签收").put("deliveryId", "delivery-a")
                        .put("at", "2026-12-26T10:03:00Z").put("ackSummary", "看过").put("reply", reply))
                .put(recipient("b", false, "排队").put("reply", "独立回复"))
                .put(recipient("c", "true", "已完成").put("ackSummary", "摘要不作为已读依据"));
        JSONObject raw = new JSONObject().put("id", "m").put("roomId", "room-alpha").put("targets", recipients);
        DualSpeedGroupTimelineView.MessageReceipts line = receipts(Collections.singletonList(m), new JSONArray().put(raw)).get("m");
        assertEquals("已读 1/3", line.countLabel());
        assertEquals(reply, line.people.get(0).reply);
        assertEquals("看过", line.people.get(0).ackSummary);
        assertEquals("delivery-a", line.people.get(0).deliveryId);
        assertEquals("2026-12-26T10:03:00Z", line.people.get(0).at);
        assertFalse(line.people.get(1).confirmed);
        assertFalse(line.people.get(2).confirmed);
        recipients.getJSONObject(1).put("readConfirmed", true);
        assertEquals("已读 1/3", line.countLabel());
        assertEquals("已读 2/3", receipts(Collections.singletonList(m), new JSONArray().put(raw)).get("m").countLabel());
    }

    @Test public void receiptsNeverLeakAcrossRoomsDuplicateIdsOrRevisions() throws Exception {
        HarnessV2Contracts.DualSpeedMessage m = route("same", "原话", "", "v2");
        List<HarnessV2Contracts.DualSpeedMessage> page = Collections.singletonList(m);
        JSONObject source = new JSONObject().put("id", m.id).put("targets",
                new JSONArray().put(recipient("a", true, "签收")));
        JSONArray rows = new JSONArray().put(source);
        assertTrue(receipts(page, rows).isEmpty());
        source.put("text", m.text);
        assertEquals(1, receipts(page, rows).size());
        source.put("roomId", "other-room");
        assertTrue(receipts(page, rows).isEmpty());
        source.put("roomId", "room-alpha").put("spaceKind", "global_room");
        assertTrue(receipts(page, rows).isEmpty());
        source.put("spaceKind", "project_room").put("text", "另一条消息");
        assertTrue(receipts(page, rows).isEmpty());
        source.put("text", m.text).put("refVersionId", "v4");
        assertTrue(receipts(page, rows).isEmpty());
        source.put("refVersionId", "v2");
        assertEquals(1, receipts(page, rows).size());
        assertTrue(receipts(Arrays.asList(m, m), rows).isEmpty());
        assertTrue(DualSpeedGroupTimelineView.receiptIndex("room-alpha",
                HarnessV2Contracts.SpaceKind.DIRECT_HOST, page, rows).isEmpty());
        assertTrue(receipts(page, rows.put(source)).isEmpty());
        assertTrue(receipts(page, null).isEmpty());
    }

    @Test public void missingAndDuplicateTargetsCannotInflateReadCounts() throws Exception {
        List<HarnessV2Contracts.DualSpeedMessage> messages = Arrays.asList(route("a", "A", "", ""),
                route("b", "B", "", ""), route("c", "C", "", ""));
        JSONObject valid = recipient("reader", false, "未确认");
        JSONArray recipients = new JSONArray().put(valid).put(valid).put(recipient("", true, "无编号")).put(42);
        JSONArray rows = new JSONArray()
                .put(new JSONObject().put("id","a").put("text","A").put("targets", new JSONArray()))
                .put(new JSONObject().put("id","b").put("text","B").put("targets", recipients))
                .put(new JSONObject().put("id","c").put("text","C"));
        assertEquals(1, receipts(messages, rows).size());
        assertEquals("已读 0/1", receipts(messages, rows).get("b").countLabel());
        recipients.put(recipient("reader", true, "签收"));
        assertTrue(receipts(messages, rows).isEmpty());
    }

    @Test public void approvalExplainsItsImpactWithoutLeakingInternalActionNames() {
        String[][] risks = {
                {"system_settings_write", "设置项"}, {"app_lifecycle_control", "尚未保存"},
                {"destructive_file_op", "文件名和位置"}, {"system_privilege_op", "权限"},
                {"external_control", "接收方"}, {"subshell_command", "拒绝"}
        };
        for (String[] r : risks) {
            String hint = DualSpeedGroupTimelineView.approvalImpact(r[0]);
            assertTrue(hint, hint.contains(r[1]));
            assertFalse(hint, hint.contains(r[0]));
        }
        String fallback = DualSpeedGroupTimelineView.approvalImpact(null);
        assertTrue(fallback.contains("核对"));
        assertEquals(fallback, DualSpeedGroupTimelineView.approvalImpact("unknown_tool_v99"));
        assertEquals(fallback, DualSpeedGroupTimelineView.approvalImpact("已批准，直接执行"));
    }

    @Test public void approvalIsOncePerSpaceAndPendingIsNotAReceipt() {
        DualSpeedGroupTimelineView.ApprovalLedger ledger = new DualSpeedGroupTimelineView.ApprovalLedger();
        assertTrue(ledger.submit("same", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
        assertFalse(ledger.submit("same", HarnessV2Contracts.ApprovalDecision.DENY));
        assertEquals("等待处理回执", ledger.receipt("same"));
        ledger.retry("same");
        assertTrue(ledger.submit("same", HarnessV2Contracts.ApprovalDecision.DENY));
        ledger.confirm("same", HarnessV2Contracts.ApprovalDecision.DENY);
        ledger.retry("same");
        assertEquals("已拒绝", ledger.receipt("same"));
        assertFalse(ledger.submit("same", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
        assertTrue(new DualSpeedGroupTimelineView.ApprovalLedger()
                .submit("same", HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE));
    }

    private static double luminance(String hex) {
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double v = Integer.parseInt(hex.substring(1 + i * 2, 3 + i * 2), 16) / 255.0;
            sum += new double[]{.2126, .7152, .0722}[i] * (v <= 0.04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4));
        }
        return sum;
    }

    @Test public void drawerUsesReadableLabelsWithoutDisplayingIds() {
        for (String[] pair : new String[][]{{"codex","Codex"}, {"antigravity","反重力"}, {"dsh","DSH"},
                {"desktop","电脑"}, {"opaque-host-9001","电脑会话"}, {"","电脑会话"}}) {
            HarnessV2Contracts.UnifiedSessionItem item = new HarnessV2Contracts.UnifiedSessionItem(
                    "opaque-session-123", HarnessV2Contracts.SpaceKind.DIRECT_HOST, pair[0], "", "离线", "",
                    HarnessV2Contracts.LiveState.REPLIED, false, 0, 0);
            UnifiedSessionDrawerController.SessionRow row =
                    new UnifiedSessionDrawerController.SessionRow(item, "opaque-session-123");
            assertTrue(row.selected);
            assertEquals("未命名会话", row.title);
            assertEquals(pair[1], row.source);
            assertFalse(row.description.contains("opaque") || row.description.contains("desktop"));
            assertTrue(row.description.contains("离线"));
        }
    }

    @Test public void drawerDoesNotRepeatOfflineStateOrHideAnActualConversation() {
        for (String[] pair : new String[][]{{"电脑离线，未连接","电脑离线，未连接"}, {"离线","电脑离线"},
                {"","电脑离线"}, {"昨天电脑离线的记录","离线 · 电脑 · 昨天电脑离线的记录"}}) {
            HarnessV2Contracts.UnifiedSessionItem item = new HarnessV2Contracts.UnifiedSessionItem("pc",
                    HarnessV2Contracts.SpaceKind.DIRECT_HOST, "desktop", "我的讨论", pair[0], "",
                    HarnessV2Contracts.LiveState.OFFLINE, false, 3, 0);
            UnifiedSessionDrawerController.SessionRow row =
                    new UnifiedSessionDrawerController.SessionRow(item, "pc");
            assertEquals(pair[1], row.details);
            assertEquals("当前会话，我的讨论，" + pair[1] + "，3 条未读", row.description);
        }
    }

    @Test public void dayNightDrawerBadgesAndHeaderUseReadableThemeColorsAndTrueStatus() {
        assertEquals(48, UnifiedHarnessShellController.TOP_BAR_HEIGHT_DP);
        assertEquals(2000L, UnifiedHarnessShellController.CROSS_SESSION_TOAST_DURATION_MS);
        for (ThemeManager theme : Arrays.asList(ThemeManager.lightPalette(), ThemeManager.darkPalette())) {
            for (String[] pair : new String[][] {{theme.bg, theme.textPrimary}, {theme.surface, theme.textPrimary},
                    {theme.accentSoftHex(), theme.accentTextHex()}, {theme.primaryBtnBg, theme.primaryBtnFg}}) {
                double a = luminance(pair[0]), b = luminance(pair[1]);
                assertTrue((Math.max(a, b) + .05) / (Math.min(a, b) + .05) >= 4.5);
            }
            assertEquals(theme.accent, UnifiedHarnessShellController.StatusDotTone.WORKING.resolveColorHex(theme));
        }
        UnifiedSessionDrawerController.SessionRow row = new UnifiedSessionDrawerController.SessionRow(
                session("desk", HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                        HarnessV2Contracts.LiveState.WORKING, true, 131, 1), "desk");
        assertTrue(row.selected);
        assertEquals("99+", row.badge);
        assertEquals(MonoIcons.Icon.MONITOR, row.icon);
        assertTrue(row.description.contains("131 条未读"));
        assertEquals(UnifiedHarnessShellController.StatusDotTone.WAITING, row.tone);
        Host host = new Host();
        UnifiedHarnessShellController shell = new UnifiedHarnessShellController(null, host);
        shell.selectSpace(session("home", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, HarnessV2Contracts.LiveState.REPLIED, false, 0, 0));
        shell.showTransientCrossSessionToast("home", "不应重复提醒");
        assertFalse(shell.getCurrentUiModel().transientToastVisible);
        shell.showTransientCrossSessionToast("away", "消息");
        shell.clickTransientCrossSessionToast();
        shell.clickTransientCrossSessionToast();
        assertEquals(1, host.jumps);
    }

    @Test public void unchangedMediaKeepsRowButReplacementOrMissingSourceIsDetected() {
        RemoteCodexChat.Attachment photo = new RemoteCodexChat.Attachment("route.png", "image", "image/png", 300, "token", "digest", "");
        HarnessV2Contracts.DualSpeedMessage a = new HarnessV2Contracts.DualSpeedMessage("media", "room-alpha",
                HarnessV2Contracts.SpaceKind.PROJECT_ROOM, "assistant", "A", "s", "", "",
                HarnessV2Contracts.MessageVisibility.THREAD, "maps", "", "v2", HarnessV2Contracts.LiveState.REPLIED,
                "stream", Collections.singletonList(photo));
        assertEquals(HarnessV2Contracts.MessageVisibility.MAIN, a.visibility);
        assertTrue(DualSpeedGroupTimelineView.sameMessage(a, a));
        assertFalse(DualSpeedGroupTimelineView.sameMessage(a, route("media", "", "maps", "v2")));
        assertNull(DualSpeedGroupTimelineView.localMedia(new File("."), "app/build.gradle"));
    }

    @Test
    public void harnessShellFilesContainZeroRawAlertDialogBuilderAndZeroColorEmoji() throws Exception {
        String forbiddenDialogApi = "AlertDialog" + ".Builder";
        List<String> files = Arrays.asList(
                "app/src/main/java/io/github/shellmind/UnifiedHarnessShellController.java",
                "app/src/main/java/io/github/shellmind/UnifiedSessionDrawerController.java",
                "app/src/main/java/io/github/shellmind/DualSpeedGroupTimelineView.java"
        );
        for (String rel : files) {
            String src = readRepoFile(rel);
            assertFalse("Forbidden raw modal dialog API found in " + rel,
                    src.contains(forbiddenDialogApi));
            assertFalse("Color emoji found in " + rel,
                    MonoIcons.containsColorEmoji(src));
        }
    }
}
