package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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
        assertEquals(1, pruned);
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

        // 3. 零彩色 Emoji 守卫（覆盖本次改动的全部会话与侧栏视图组件）
        assertFalse(MonoIcons.containsColorEmoji(paneSrc));
        assertFalse(MonoIcons.containsColorEmoji(roomSrc));
        assertFalse(MonoIcons.containsColorEmoji(drawerSrc));
    }
}
