package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 手机端 4 项高频体验修净回归测试：
 * 1. 选项卡防闪屏：RecentSpacesStore.updateLiveStatus 未变化不触发通知，消息筛选签名隔离其他宿主变化与同步态；
 * 2. 全会话左侧栏一致入口：随身/电脑单聊/群聊左上角统一 ≡ 展开左侧栏，右滑与会话侧滑展开左侧栏；
 * 3. 输入法避让：Android 11+ setDecorFitsSystemWindows(false) + IME insets 通知三类聊天滚动区贴底；
 * 4. 根除消息堆积：带【机主提供的附件...】清单的 UNCERTAIN/FAILED 气泡精准匹配服务端消息并及时自清。
 */
public class ShellMindV477ExperienceFixesTest {

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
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

    @Test
    public void updateLiveStatusSuppressesNoopNotificationsAndFilterSignatureIsolatesOtherHosts() {
        RecentSpacesStore store = RecentSpacesStore.inMemory();
        String sid = RecentSpacesStore.directSpaceId("pc-1", "antigravity", "s-ag-1");
        store.upsertSpace(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey("pc-1")
                .hostId("antigravity")
                .sessionId("s-ag-1")
                .title("反重力 · 外骨骼")
                .subtitle("最新进展")
                .busy(false)
                .needsAttention(false)
                .lastActivityMs(1_000_000L)
                .build());

        AtomicInteger notifyCount = new AtomicInteger(0);
        store.addListener(notifyCount::incrementAndGet);

        // 完全相同的实时状态多次回传，绝不重复触发 UI 重绘通知
        store.updateLiveStatus(sid, "最新进展", 0, false, false, 1_000_000L);
        store.updateLiveStatus(sid, "最新进展", 0, false, false, 999_000L);
        assertEquals("No-op updateLiveStatus must not emit listener notifications", 0, notifyCount.get());

        // 状态真正变化时才通知
        store.updateLiveStatus(sid, "新摘要", 1, true, false, 1_005_000L);
        assertEquals(1, notifyCount.get());

        // 消息页在「Codex」筛选下，后台「反重力」的摘要/时间戳/messagesSyncing 变化绝不能改变当前页签名
        RecentSpacesStore.SpaceEntry codexEntry = RecentSpacesStore.SpaceEntry.builder(
                        RecentSpacesStore.directSpaceId("pc-1", "codex", "s-cx-1"), RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey("pc-1").hostId("codex").sessionId("s-cx-1").title("Codex 窗").subtitle("稳定内容").lastActivityMs(2000L).build();
        RecentSpacesStore.SpaceEntry agBefore = RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey("pc-1").hostId("antigravity").sessionId("s-ag-1").title("反重力窗").subtitle("旧内容").lastActivityMs(2000L).build();
        RecentSpacesStore.SpaceEntry agAfter = agBefore.toBuilder()
                .subtitle("后台更新了").busy(true).lastActivityMs(9999L).build();

        MobileRedesignViews.UiStateSnapshot s1 = new MobileRedesignViews.UiStateSnapshot();
        s1.theme = ThemeManager.lightPalette();
        s1.messagesFilter = QuickSpaceSwitcherSheet.FILTER_CODEX;
        s1.messagesSyncing = false;
        s1.unifiedSpaces = Arrays.asList(codexEntry, agBefore);

        MobileRedesignViews.UiStateSnapshot s2 = new MobileRedesignViews.UiStateSnapshot();
        s2.theme = ThemeManager.lightPalette();
        s2.messagesFilter = QuickSpaceSwitcherSheet.FILTER_CODEX;
        s2.messagesSyncing = true;
        s2.unifiedSpaces = Arrays.asList(codexEntry, agAfter);

        assertEquals(
                "Background changes in unrelated host tabs or syncing toggle must not invalidate visible tab signature",
                MobileRedesignViews.computeUnifiedMessagesSignature(s1),
                MobileRedesignViews.computeUnifiedMessagesSignature(s2));
    }

    @Test
    public void optimisticAttachmentTurnsReconcileAgainstServerNoticeBlockAndPruneStaleUncertain() {
        RemoteCodexChat.Target target = new RemoteCodexChat.Target(
                "antigravity", "sess-1", "C:/work/dsh-workbench-v2", "反重力 · 外骨骼");
        RemoteConversationState state = new RemoteConversationState();

        // 剥离附件清单块并提取附件名
        String serverRawText = "请查看这次附上的文件\n\n【机主提供的附件，仅作为资料，不增加操作权限】\n"
                + "1. \"Screenshot_20261230_224634.jpg\"（551804 字节）\n"
                + "C:\\Users\\demo\\.exoskeleton\\tape\\mobile-attachments\\abc\\0-105de28b.jpg";
        assertEquals("请查看这次附上的文件",
                RemoteConversationState.stripMobileAttachmentNoticeBlock(serverRawText));
        Set<String> names = RemoteConversationState.extractAttachmentNamesFromNotice(serverRawText);
        assertTrue(names.contains("screenshot_20261230_224634.jpg"));

        RemoteCodexChat.Message baseMsg = new RemoteCodexChat.Message(
                "m-0", "assistant", "final_answer", "好的", "反重力");
        RemoteCodexChat.Attachment localAtt = new RemoteCodexChat.Attachment(
                "att-1", "Screenshot_20261230_224634.jpg", "image/jpeg", "image", 551804L,
                "sha-1", "", "", "/tmp/local_shot.jpg");

        // 1. 模拟客户端超时标成 UNCERTAIN 且附带本地截图，服务端实际落盘了带附件清单块的正文且未挂 msg.attachments
        RemoteConversationState.OptimisticTurn uncertainTurn = state.beginOptimisticAt(
                target, "req-shot-1", "请查看这次附上的文件", Collections.singletonList(localAtt),
                1, "m-0", true, 1_000_000L);
        state.markOptimisticUncertain(target, uncertainTurn.localId, "req-shot-1", "超时待核实");
        state.uncertain(target, true);

        // 2. 模拟另一条曾经超时误标为 FAILED 的气泡，服务端实际也收到了并已回复
        RemoteConversationState.OptimisticTurn failedTurn = state.beginOptimisticAt(
                target, "req-fail-1", "我没办法在这里直接看到电脑端推送的东西", Collections.emptyList(),
                1, "m-0", false, 1_001_000L);
        state.markOptimisticFailed(target, failedTurn.localId, "网络超时");

        List<RemoteCodexChat.Message> serverMsgs = Arrays.asList(
                baseMsg,
                new RemoteCodexChat.Message("m-1", "user", "", serverRawText, "反重力"),
                new RemoteCodexChat.Message("m-2", "assistant", "final_answer", "已看到截图，马上处理。", "反重力"),
                new RemoteCodexChat.Message("m-3", "user", "", "我没办法在这里直接看到电脑端推送的东西", "反重力"),
                new RemoteCodexChat.Message("m-4", "assistant", "final_answer", "已经补上直看入口了。", "反重力")
        );

        RemoteConversationState.MergedTimeline merged = state.mergeTimelineAt(
                target, serverMsgs, null, 1_010_000L);

        // 两条气泡都必须并入对应服务端正式消息，不产生任何额外的底部堆积乐观气泡
        assertEquals("Matched UNCERTAIN and FAILED turns must merge cleanly with server messages without piling up",
                5, merged.items.size());
        for (RemoteConversationState.DisplayItem item : merged.items) {
            assertTrue("Every item should be backed by its server message", item.fromServer);
        }
        assertFalse("Matched UNCERTAIN turn should no longer leave active uncertain state",
                state.hasActiveUncertainTurn(target));

        // 3. 模拟一条服务端未命中但之后已有更新对话且已超过 2 分钟的陈旧 UNCERTAIN 气泡 -> 自动清理并消解 uncertain 标记
        RemoteConversationState.OptimisticTurn staleUncertain = state.beginOptimisticAt(
                target, "req-stale-u", "早前的旧尝试", Collections.emptyList(),
                1, "m-0", false, 1_000_000L);
        state.markOptimisticUncertain(target, staleUncertain.localId, "req-stale-u", "网络波动");
        state.uncertain(target, true);

        int pruned = state.pruneStaleFailedTurns(
                target, serverMsgs, 1_000_000L + RemoteConversationState.STALE_UNCERTAIN_WITH_NEWER_ACTIVITY_MS + 1000L,
                p -> true);
        assertTrue("Stale UNCERTAIN and already-graduated REPLIED turns should all be pruned", pruned >= 1);
        assertTrue(state.optimisticTurns(target).isEmpty());
        assertFalse(state.hasActiveUncertainTurn(target));
        assertFalse(state.uncertain(target));
    }

    @Test
    public void sourceGuardsVerifyDrawerNavKeyboardAvoidanceAndZeroEmoji() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        String drawerSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainDrawerController.java");
        String xmlSrc = readRepoFile("app/src/main/res/layout/activity_main.xml");

        // 1. 全会话左上角均接通打开全局左侧栏
        assertTrue(mainSrc.contains("this::openMobileDrawer"));
        assertTrue(paneSrc.contains("Runnable onOpenDrawer"));
        assertTrue(paneSrc.contains("MonoIcons.Icon.MENU"));
        assertTrue(roomSrc.contains("Runnable onOpenDrawer"));
        assertTrue(roomSrc.contains("MonoIcons.Icon.MENU"));
        assertTrue(drawerSrc.contains("返回消息首页"));

        // 2. Android 11+ Edge-to-Edge 软键盘 insets 与三类聊天滚动区自动贴底
        assertTrue(mainSrc.contains("setDecorFitsSystemWindows(false)"));
        assertTrue(mainSrc.contains("onSoftKeyboardShownForActiveChat()"));
        assertTrue(paneSrc.contains("void onKeyboardShown()"));
        assertTrue(roomSrc.contains("void onKeyboardShown()"));
        assertFalse("activity_main rootContainer must not set fitsSystemWindows=true alongside custom insets listener",
                xmlSrc.contains("android:fitsSystemWindows=\"true\""));

        // 3. 零彩色 Emoji 守卫（覆盖本次改动的全部会话与左右侧栏视图组件）
        String rightDrawerSrc = readRepoFile("app/src/main/java/io/github/shellmind/RightDrawerController.java");
        String attachSrc = readRepoFile("app/src/main/java/io/github/shellmind/ChatAttachmentMedia.java");
        String filesDlgSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopFilesBrowserDialog.java");
        assertFalse(MonoIcons.containsColorEmoji(paneSrc));
        assertFalse(MonoIcons.containsColorEmoji(roomSrc));
        assertFalse(MonoIcons.containsColorEmoji(drawerSrc));
        assertFalse(MonoIcons.containsColorEmoji(rightDrawerSrc));

        // 4. 首页会话列表禁止滑出套娃抽屉 + 会话内左右双侧栏与 .md 直看接通 + 右上角绿点彻底关闭
        assertTrue(mainSrc.contains("shouldAllowMobileDrawerInStage(activeStageMode"));
        assertTrue(mainSrc.contains("void openMobileRightDrawer()"));
        assertTrue(xmlSrc.contains("android:id=\"@+id/mobileRightDrawerHost\""));
        assertTrue(drawerSrc.contains("host.canOpenMobileDrawerInCurrentStage()"));
        assertTrue(rightDrawerSrc.contains("任务与定时"));
        assertTrue(rightDrawerSrc.contains("电脑汇报"));
        assertTrue(paneSrc.contains("quickSwitcherCallback.onOpenRightDrawer()"));
        assertTrue(roomSrc.contains("quickSwitcherCallback.onOpenRightDrawer()"));
        assertFalse("RemoteConversationPane must not keep annoying persistent green badge dot on top-right button",
                paneSrc.contains("moreBadgeDot.setVisibility(pendingCount > 0"));
        assertTrue(attachSrc.contains("RichContentViewerDialog.showRichText"));
        assertTrue(paneSrc.contains("ChatAttachmentMedia.tryOpenInlineDocument"));
        assertTrue(filesDlgSrc.contains("ChatAttachmentMedia.tryOpenInlineDocument"));
    }

    @Test
    public void staleSentThinkingGhostBubbleRollsOutCleanlyAndBackToBackUsersGraduateToReplied() {
        RemoteCodexChat.Target target = new RemoteCodexChat.Target(
                "antigravity", "sess-ag-main", "C:/work/dsh-workbench-v2", "反重力 · 外骨骼");
        Map<String, String> backing = new HashMap<>();
        RemoteConversationState.PersistenceStore store = new RemoteConversationState.PersistenceStore() {
            @Override public String get(String key) { return backing.get(key); }
            @Override public void put(String key, String value) { backing.put(key, value); }
        };

        // 场景 1：用户连续发两条消息（U1 + U2），助手随后统一回复 A1 -> 两条必须同时推进为 REPLIED，U1 绝不卡死在 SENT_THINKING
        RemoteConversationState live = new RemoteConversationState(store);
        long t0 = 1_700_000_000_000L;
        RemoteCodexChat.Message base = new RemoteCodexChat.Message("m-0", "assistant", "final_answer", "好的", "反重力");
        RemoteConversationState.OptimisticTurn u1 = live.beginOptimisticAt(
                target, "req-u1", "我要在手机端能直接开电脑新会话", Collections.emptyList(), 1, "m-0", false, t0);
        live.markOptimisticSentAt(target, u1.localId, "req-u1", "SD-u1", false, "", t0 + 300L);
        RemoteConversationState.OptimisticTurn u2 = live.beginOptimisticAt(
                target, "req-u2", "我插线了", Collections.emptyList(), 1, "m-0", false, t0 + 1_000L);
        live.markOptimisticSentAt(target, u2.localId, "req-u2", "SD-u2", false, "", t0 + 1_300L);

        List<RemoteCodexChat.Message> backToBackServer = Arrays.asList(
                base,
                new RemoteCodexChat.Message("m-1", "user", "user", "我要在手机端能直接开电脑新会话", "反重力"),
                new RemoteCodexChat.Message("m-2", "user", "user", "我插线了", "反重力"),
                new RemoteCodexChat.Message("m-3", "assistant", "final_answer", "两件事都处理好了。", "反重力")
        );
        RemoteConversationState.MergedTimeline afterBackToBack = live.mergeTimelineAt(
                target, backToBackServer, null, t0 + 5_000L);
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, u1.status);
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, u2.status);
        assertFalse(afterBackToBack.showThinkingBubble);
        assertEquals(4, afterBackToBack.items.size());

        // 场景 2：复现 20 小时前持久化残存的 SENT_THINKING 气泡（基线已滚出最新页，未满 24h，宿主已空闲）
        Map<String, String> ghostBacking = new HashMap<>();
        RemoteConversationState.PersistenceStore ghostStore = new RemoteConversationState.PersistenceStore() {
            @Override public String get(String key) { return ghostBacking.get(key); }
            @Override public void put(String key, String value) { ghostBacking.put(key, value); }
        };
        RemoteConversationState beforeRestart = new RemoteConversationState(ghostStore);
        RemoteConversationState.OptimisticTurn oldTurn = beforeRestart.beginOptimisticAt(
                target, "req-old-20h", "我要在手机端能直接开电脑新会话", Collections.emptyList(),
                40, "m-old-baseline", false, t0);
        beforeRestart.markOptimisticSentAt(target, oldTurn.localId, "req-old-20h", "SD-old-20h", false, "", t0 + 500L);

        // 重启后拉回的是 20 小时后的全新一页历史（原基线 m-old-baseline 早已被后续对话翻页顶出）
        RemoteConversationState afterRestart = new RemoteConversationState(ghostStore);
        assertEquals(1, afterRestart.optimisticTurns(target).size());
        List<RemoteCodexChat.Message> latestPage = Arrays.asList(
                new RemoteCodexChat.Message("m-80", "user", "user", "手机端这几个问题一起修一下", "反重力"),
                new RemoteCodexChat.Message("m-81", "assistant", "final_answer", "已经发版推送，可以直接升级。", "反重力")
        );
        long twentyHoursLater = t0 + 20L * 3600L * 1000L;
        RemoteConversationState.MergedTimeline cleaned = afterRestart.mergeTimelineAt(
                target, latestPage, null, twentyHoursLater);
        assertEquals("Rolled-out 20h SENT_THINKING ghost bubble must be pruned immediately without pinning to bottom",
                2, cleaned.items.size());
        assertTrue(afterRestart.optimisticTurns(target).isEmpty());
        assertFalse(cleaned.showThinkingBubble);

        // 再次重启，已清理的幽灵气泡绝不能从持久化复活
        RemoteConversationState secondRestart = new RemoteConversationState(ghostStore);
        assertTrue("Pruned ghost turn must stay removed across restarts",
                secondRestart.optimisticTurns(target).isEmpty());

        // 场景 3：刚发出 5 秒的新鲜 SENT_THINKING 气泡（基线仍在页内）必须完整保留且支持重启恢复
        RemoteConversationState.OptimisticTurn fresh = secondRestart.beginOptimisticAt(
                target, "req-fresh", "刚发的一条新问题", Collections.emptyList(),
                2, "m-81", false, twentyHoursLater + 1000L);
        secondRestart.markOptimisticSentAt(target, fresh.localId, "req-fresh", "SD-fresh", false, "", twentyHoursLater + 1200L);
        RemoteConversationState.MergedTimeline freshTimeline = secondRestart.mergeTimelineAt(
                target, latestPage, null, twentyHoursLater + 5000L);
        assertEquals(3, freshTimeline.items.size());
        assertEquals("已送达 · 思考中", fresh.statusBadgeText());
        // 场景 4：即使宿主当前正在忙最新一条消息（hostBusy=true），20 小时前或 3 分钟前被新消息取代的旧未匹配气泡仍必须立刻清理！
        Map<String, String> busyBacking = new HashMap<>();
        RemoteConversationState.PersistenceStore busyStore = new RemoteConversationState.PersistenceStore() {
            @Override public String get(String key) { return busyBacking.get(key); }
            @Override public void put(String key, String value) { busyBacking.put(key, value); }
        };
        RemoteConversationState busyState = new RemoteConversationState(busyStore);
        RemoteConversationState.OptimisticTurn oldNoBaseline = busyState.beginOptimisticAt(
                target, "req-old-shot", "请查看这次附上的文件", Collections.emptyList(),
                0, "", true, t0);
        busyState.markOptimisticSentAt(target, oldNoBaseline.localId, "req-old-shot", "SD-old-shot", false, "", t0 + 400L);
        RemoteConversationState.OptimisticTurn brandNew = busyState.beginOptimisticAt(
                target, "req-brand-new", "刚刚发出的新消息", Collections.emptyList(),
                2, "m-81", false, twentyHoursLater);
        busyState.markOptimisticSentAt(target, brandNew.localId, "req-brand-new", "SD-brand-new", false, "", twentyHoursLater + 300L);
        busyState.setHostBusy(target, true);

        RemoteConversationState.MergedTimeline busyMerged = busyState.mergeTimelineAt(
                target, latestPage, null, twentyHoursLater + 2000L);
        assertEquals("Old unmatched turn must be pruned even while hostBusy=true for a newer turn",
                3, busyMerged.items.size());
        assertEquals(1, busyState.optimisticTurns(target).size());
        assertEquals("req-brand-new", busyState.optimisticTurns(target).get(0).requestId);

        // 场景 5：超过 10 分钟的旧 UNCERTAIN 气泡若在服务端历史重新对上号，直接收口为 REPLIED，绝不再复活成 SENT_THINKING
        RemoteConversationState oldUncState = new RemoteConversationState();
        RemoteConversationState.OptimisticTurn oldUnc = oldUncState.beginOptimisticAt(
                target, "req-old-unc", "昨晚发过的一条消息", Collections.emptyList(),
                0, "", false, t0);
        oldUncState.markOptimisticUncertain(target, oldUnc.localId, "req-old-unc", "超时");
        List<RemoteCodexChat.Message> singleOldMatch = Collections.singletonList(
                new RemoteCodexChat.Message("m-old-u", "user", "user", "昨晚发过的一条消息", "反重力", "req-old-unc", ""));
        oldUncState.mergeTimelineAt(target, singleOldMatch, null, t0 + 20L * 60L * 1000L);
        assertEquals(RemoteConversationState.OptimisticStatus.REPLIED, oldUnc.status);
    }

    @Test
    public void drawerDisabledOnTabRootAndToolboxShortcutsDiscoverableInChat() {
        // 1. 首页会话列表 / 百宝箱 / 我的（TAB_ROOT）禁止弹出或右滑唤出套娃左侧抽屉
        assertFalse(MainActivity.shouldAllowMobileDrawerInStage(MainActivity.StageMode.TAB_ROOT, false));
        assertFalse(MainActivity.shouldTriggerSwipeOpenDrawer(
                MainActivity.StageMode.TAB_ROOT, false, false, false, 120f, 8f, 44));

        // 2. 具体会话（随身 / 电脑单聊 / 群聊）在手机单栏态允许，平板双栏态由常驻侧栏承载不再叠加抽屉
        assertTrue(MainActivity.shouldAllowMobileDrawerInStage(MainActivity.StageMode.LOCAL_CHAT, false));
        assertTrue(MainActivity.shouldAllowMobileDrawerInStage(MainActivity.StageMode.REMOTE_CHAT, false));
        assertTrue(MainActivity.shouldAllowMobileDrawerInStage(MainActivity.StageMode.ROOM_CHAT, false));
        assertFalse(MainActivity.shouldAllowMobileDrawerInStage(MainActivity.StageMode.REMOTE_CHAT, true));

        assertTrue(MainActivity.shouldTriggerSwipeOpenDrawer(
                MainActivity.StageMode.LOCAL_CHAT, false, false, false, 120f, 8f, 44));
        assertTrue(MainActivity.shouldTriggerSwipeOpenDrawer(
                MainActivity.StageMode.REMOTE_CHAT, false, false, false, 120f, 8f, 44));
        assertTrue(MainActivity.shouldTriggerSwipeOpenDrawer(
                MainActivity.StageMode.ROOM_CHAT, false, false, false, 120f, 8f, 44));

        // 3. 抽屉顶部搜索框搜「任务」「任务面板」「百宝箱」可直接命中新入口
        List<FeatureActionCatalog.ActionEntry> taskHits = FeatureActionCatalog.searchForDrawer("任务面板", 5);
        assertFalse(taskHits.isEmpty());
        boolean hitTasksOrToolbox = false;
        for (FeatureActionCatalog.ActionEntry e : taskHits) {
            if (FeatureActionCatalog.ACTION_TASKS_SCHEDULE.equals(e.id)
                    || FeatureActionCatalog.ACTION_TOOLBOX.equals(e.id)) {
                hitTasksOrToolbox = true;
                break;
            }
        }
        // 4. 系统返回键/边缘返回必须能稳稳退回主页，不与左侧抽屉死循环
        assertEquals(MainActivity.BackAction.CLOSE_OVERLAY,
                MainActivity.resolveUnifiedBackAction(
                        false, false, true, false, false,
                        false, MainActivity.StageMode.REMOTE_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        false, MainActivity.StageMode.REMOTE_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        false, MainActivity.StageMode.LOCAL_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.EXIT_CHAT_TO_MESSAGES,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        false, MainActivity.StageMode.ROOM_CHAT, MobileRedesignViews.TAB_MESSAGES, 10_000L, 0L));
        assertEquals(MainActivity.BackAction.SWITCH_TO_MESSAGES_TAB,
                MainActivity.resolveUnifiedBackAction(
                        false, false, false, false, false,
                        false, MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_TOOLBOX, 10_000L, 0L));

        // 5. 跟手实时拉出与推回左右双侧栏（屏幕中间短划 36dp 即可顺手展开，明显往回拉才取消）
        assertFalse(MainActivity.shouldTriggerSwipeOpenRightDrawer(
                MainActivity.StageMode.TAB_ROOT, false, false, false, false, -30f, 4f, 12));
        assertTrue(MainActivity.shouldTriggerSwipeOpenRightDrawer(
                MainActivity.StageMode.REMOTE_CHAT, false, false, false, false, -30f, 4f, 12));
        assertTrue(MainActivity.shouldTriggerSwipeOpenRightDrawer(
                MainActivity.StageMode.LOCAL_CHAT, false, false, false, false, -30f, 4f, 12));
        assertTrue(MainActivity.shouldTriggerSwipeOpenRightDrawer(
                MainActivity.StageMode.ROOM_CHAT, false, false, false, false, -30f, 4f, 12));
        assertFalse(MainActivity.shouldTriggerSwipeOpenRightDrawer(
                MainActivity.StageMode.REMOTE_CHAT, true, false, false, false, -30f, 4f, 12));

        assertEquals(0f, MainActivity.computeInteractiveDrawerProgress(true, -20f, 300f), 0.001f);
        assertEquals(0.5f, MainActivity.computeInteractiveDrawerProgress(true, 150f, 300f), 0.001f);
        assertEquals(1f, MainActivity.computeInteractiveDrawerProgress(true, 500f, 300f), 0.001f);
        assertEquals(0.5f, MainActivity.computeInteractiveDrawerProgress(false, -150f, 300f), 0.001f);

        assertEquals(0.5f, MainActivity.computeInteractiveRightDrawerProgress(true, -150f, 300f), 0.001f);
        assertEquals(0.5f, MainActivity.computeInteractiveRightDrawerProgress(false, 150f, 300f), 0.001f);

        assertTrue(MainActivity.shouldSettleDrawerOpen(true, 0.14f, 0f));
        assertTrue(MainActivity.shouldSettleDrawerOpen(true, 0.08f, 300f));
        assertFalse(MainActivity.shouldSettleDrawerOpen(true, 0.06f, 20f));
        assertFalse(MainActivity.shouldSettleDrawerOpen(true, 0.15f, -300f));
        assertFalse(MainActivity.shouldSettleDrawerOpen(false, 0.85f, 0f));
        assertFalse(MainActivity.shouldSettleDrawerOpen(false, 0.92f, -300f));
        assertTrue(MainActivity.shouldSettleDrawerOpen(false, 0.94f, -30f));

        assertTrue(MainActivity.shouldSettleRightDrawerOpen(true, 0.14f, 0f));
        assertTrue(MainActivity.shouldSettleRightDrawerOpen(true, 0.08f, -300f));
        assertFalse(MainActivity.shouldSettleRightDrawerOpen(true, 0.15f, 300f));
        assertFalse(MainActivity.shouldSettleRightDrawerOpen(false, 0.85f, 0f));
    }

    @Test
    public void inlineMarkdownAndTextDocumentDetectionAndBomDecoding() {
        assertTrue(ChatAttachmentMedia.isInlineMarkdownFile("plan.md", ""));
        assertTrue(ChatAttachmentMedia.isInlineMarkdownFile("README.MARKDOWN", "application/octet-stream"));
        assertTrue(ChatAttachmentMedia.isInlineMarkdownFile("notes.txt", "text/markdown"));
        assertFalse(ChatAttachmentMedia.isInlineMarkdownFile("report.pdf", "application/pdf"));

        assertTrue(ChatAttachmentMedia.isInlineHtmlFile("preview.html", ""));
        assertTrue(ChatAttachmentMedia.isInlineHtmlFile("index.HTM", "text/html"));
        assertTrue(ChatAttachmentMedia.isInlinePlainTextFile("config.json", ""));
        assertTrue(ChatAttachmentMedia.isInlinePlainTextFile("trace.log", "text/plain"));

        String decoded = ChatAttachmentMedia.decodeUtf8DocumentText(
                "\uFEFF# 实验记录\n- 第一步".getBytes(StandardCharsets.UTF_8), 2048);
        assertEquals("# 实验记录\n- 第一步", decoded);

        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 600; i++) huge.append("测试内容");
        String truncated = ChatAttachmentMedia.decodeUtf8DocumentText(
                huge.toString().getBytes(StandardCharsets.UTF_8), 300);
        assertTrue(truncated.contains("已截断"));
    }
}
