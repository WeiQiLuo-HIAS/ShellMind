package io.github.shellmind;

import static io.github.shellmind.RemoteCodexChat.Message;
import static io.github.shellmind.RemoteCodexChat.Receipt;
import static io.github.shellmind.RemoteCodexChat.Target;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.shellmind.RemoteConversationState.MergedTimeline;
import io.github.shellmind.RemoteConversationState.OptimisticStatus;
import io.github.shellmind.RemoteConversationState.OptimisticTurn;
import io.github.shellmind.RemoteTurnStore.Entry;
import io.github.shellmind.TurnReplyIndex.Ref;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;

public class CodexStoppedAndFailedTurnTest {
    private static final long NOW = 1_710_000_000_000L;
    private static final Target TARGET = new Target("codex", "codex-stop-sess", "C:/work/proj", "Codex");
    private static final ExoHostProfileStore.HostProfile HOST = new ExoHostProfileStore.HostProfile(
            "pc-stop", "WorkPC", "", Collections.emptyList(), Collections.emptyList(),
            "tok-stop", "", "e2ee-stop", "auto");
    private static final String PAIR = RemoteTurnStore.pairKey(HOST);

    private static final class MemoryValues implements RemoteTurnStore.Values {
        final Map<String, String> map = new HashMap<>();

        @Override
        public String get(String key) {
            return map.getOrDefault(key, "");
        }

        @Override
        public boolean put(String key, String value) {
            map.put(key, value);
            return true;
        }
    }

    private static final class MemoryPersist implements RemoteConversationState.PersistenceStore {
        final Map<String, String> map = new HashMap<>();

        @Override
        public String get(String key) {
            return map.getOrDefault(key, "");
        }

        @Override
        public void put(String key, String value) {
            map.put(key, value);
        }
    }

    private static JSONObject failedFrame(String reqId, String delId, String reason, String statusText) throws Exception {
        JSONObject frame = new JSONObject()
                .put("ok", true)
                .put("hostId", "codex")
                .put("sessionId", TARGET.session)
                .put("conversationId", TARGET.session)
                .put("workspaceDir", TARGET.workspace)
                .put("requestId", reqId)
                .put("deliveryId", delId)
                .put("state", "failed")
                .put("deliveryStatus", "failed")
                .put("completed", false)
                .put("queued", false)
                .put("partial", false)
                .put("reply", "");
        if (reason != null) frame.put("reason", reason);
        if (statusText != null) frame.put("statusText", statusText);
        return frame;
    }

    private static JSONObject progressFrame(String reqId, String delId) throws Exception {
        return new JSONObject()
                .put("ok", true)
                .put("hostId", "codex")
                .put("sessionId", TARGET.session)
                .put("conversationId", TARGET.session)
                .put("workspaceDir", TARGET.workspace)
                .put("requestId", reqId)
                .put("deliveryId", delId)
                .put("state", "in_progress")
                .put("deliveryStatus", "sent_live")
                .put("completed", false)
                .put("queued", false)
                .put("partial", false)
                .put("reply", "");
    }

    private static JSONObject repliedFrame(String reqId, String delId, String reply) throws Exception {
        return new JSONObject()
                .put("ok", true)
                .put("hostId", "codex")
                .put("sessionId", TARGET.session)
                .put("conversationId", TARGET.session)
                .put("workspaceDir", TARGET.workspace)
                .put("requestId", reqId)
                .put("deliveryId", delId)
                .put("state", "replied")
                .put("deliveryStatus", "replied")
                .put("completed", true)
                .put("queued", false)
                .put("partial", false)
                .put("reply", reply);
    }

    @Test
    public void turnInterruptedAndTurnFailedSettleImmediatelyWithoutNotificationAndKeepStatusText() throws Exception {
        MemoryValues memory = new MemoryValues();
        RemoteTurnStore store = new RemoteTurnStore(memory, HOST);
        TurnReplyIndex index = new TurnReplyIndex(memory, PAIR);

        // 1) turn_interrupted：带显式 statusText（并验证控制字符剔除）
        String req1 = "req-interrupted";
        String del1 = "SD-int-1";
        Receipt pending1 = store.reserve(TARGET, req1, "帮我跑一个耗时分析", 0);
        index.track(TARGET, req1, "", NOW);
        Receipt inProg1 = RemoteCodexChat.read(TARGET, pending1, progressFrame(req1, del1));
        store.update(TARGET, inProg1);

        JSONObject stopFrame = failedFrame(req1, del1, "turn_interrupted", "电脑端已手动停止本次处理\r\n")
                .put("reply", "不应被当作回复的脏内容");
        Receipt stopped = RemoteCodexChat.read(TARGET, inProg1, stopFrame);
        assertEquals("failed", stopped.state);
        assertTrue(stopped.terminal);
        assertFalse(stopped.completed);
        assertFalse(stopped.replyUnavailable);
        assertEquals("", stopped.reply);
        assertEquals("电脑端已手动停止本次处理", stopped.statusText);
        assertEquals("电脑端已手动停止本次处理", stopped.title());
        assertTrue(RemoteCodexChat.proof(TARGET, inProg1, stopFrame, stopped));

        Receipt saved1 = store.update(TARGET, stopped);
        assertEquals(stopped, saved1);
        assertNull("停止终态不应弹出答复通知", index.finish(TARGET, stopped, false, NOW + 1000));

        Ref ref1 = index.get(TurnReplyIndex.token(PAIR, TARGET, req1));
        assertNotNull(ref1);
        assertTrue("后台追踪必须立刻关闭", ref1.closed);
        assertFalse("不得标记为有答复", ref1.answer);
        assertNull("关闭后不再被后台轮询调度", index.take(NOW + 60_000, ""));

        // 2) turn_failed：statusText 为空时按 reason 给兜底文案
        String req2 = "req-failed";
        String del2 = "SD-fail-2";
        Receipt pending2 = store.reserve(TARGET, req2, "执行脚本并汇总", 0);
        index.track(TARGET, req2, "", NOW + 2000);
        JSONObject failFrame = failedFrame(req2, del2, "turn_failed", "");
        Receipt failed = RemoteCodexChat.read(TARGET, pending2, failFrame);
        assertEquals("failed", failed.state);
        assertTrue(failed.terminal);
        assertFalse(failed.completed);
        assertFalse(failed.replyUnavailable);
        assertEquals("", failed.reply);
        assertEquals("原对话执行失败", failed.statusText);
        assertEquals("原对话执行失败", failed.title());
        assertTrue(RemoteCodexChat.proof(TARGET, pending2, failFrame, failed));

        store.update(TARGET, failed);
        assertNull("执行失败终态不应弹出答复通知", index.finish(TARGET, failed, false, NOW + 3000));
        Ref ref2 = index.get(TurnReplyIndex.token(PAIR, TARGET, req2));
        assertNotNull(ref2);
        assertTrue(ref2.closed);
        assertFalse(ref2.answer);
        assertNull(index.take(NOW + 120_000, ""));

        // 3) turn_interrupted 无 statusText 兜底 & 超长 statusText 截断 <= 80
        JSONObject fallbackInt = failedFrame(req1, del1, "turn_interrupted", null);
        assertEquals("原对话已停止本次处理", RemoteCodexChat.read(TARGET, inProg1, fallbackInt).title());
        String veryLong = "很长的状态说明".repeat(20);
        Receipt truncated = RemoteCodexChat.read(TARGET, inProg1, failedFrame(req1, del1, "turn_failed", veryLong));
        assertTrue(truncated.statusText.length() <= 80);

        // 4) 落盘数据绝不含对话正文，但保留了 statusText
        for (String v : memory.map.values()) {
            assertFalse(v.contains("帮我跑一个耗时分析"));
            assertFalse(v.contains("不应被当作回复的脏内容"));
        }
        Entry persisted1 = store.list(TARGET).get(1);
        assertEquals(req1, persisted1.route.requestId);
        assertEquals("电脑端已手动停止本次处理", persisted1.route.statusText);
        assertEquals("电脑端已手动停止本次处理", persisted1.json().getString("statusText"));

        // 5) proof() 严格拒绝非法 failed/rejected 构造
        Receipt badCompleted = new Receipt(req1, del1, "failed", "", true, true, false, "", false, "err");
        Receipt badUnavailable = new Receipt(req1, del1, "failed", "", false, true, false, "", true, "err");
        Receipt badWithReply = new Receipt(req1, del1, "failed", "dirty", false, true, false, "", false, "err");
        Receipt badNonTerminal = new Receipt(req1, del1, "failed", "", false, false, false, "", false, "err");
        assertFalse(RemoteCodexChat.proof(TARGET, inProg1, stopFrame, badCompleted));
        assertFalse(RemoteCodexChat.proof(TARGET, inProg1, stopFrame, badUnavailable));
        assertFalse(RemoteCodexChat.proof(TARGET, inProg1, stopFrame, badWithReply));
        assertFalse(RemoteCodexChat.proof(TARGET, inProg1, stopFrame, badNonTerminal));
        assertFalse(RemoteCodexChat.proof(TARGET, inProg1,
                failedFrame(req1, del1, "turn_interrupted", "ok").put("deliveryStatus", ""), stopped));
    }

    @Test
    public void reopenAndNextRoundKeepOldStoppedTurnIntactWithoutRevivalOrInterference() throws Exception {
        MemoryValues memory = new MemoryValues();
        RemoteTurnStore store = new RemoteTurnStore(memory, HOST);
        TurnReplyIndex index = new TurnReplyIndex(memory, PAIR);

        // 第一轮：无 statusText 先落盘 failed，再补存一次 statusText
        String reqOld = "req-round-1";
        String delOld = "SD-round-1";
        Receipt p1 = store.reserve(TARGET, reqOld, "第一轮问题", 0);
        index.track(TARGET, reqOld, "", NOW);
        Receipt bareFailed = RemoteCodexChat.read(TARGET, p1, failedFrame(reqOld, delOld, "", ""));
        assertEquals("", bareFailed.statusText);
        assertEquals("原对话未能完成这次处理", bareFailed.title());
        store.update(TARGET, bareFailed);

        Receipt enrichedFailed = RemoteCodexChat.read(TARGET, bareFailed,
                failedFrame(reqOld, delOld, "turn_interrupted", "原对话已停止本次处理"));
        Receipt afterEnrich = store.update(TARGET, enrichedFailed);
        assertEquals("原对话已停止本次处理", afterEnrich.statusText);
        assertNull(index.finish(TARGET, afterEnrich, false, NOW + 1000));

        // 模拟 App 重开（仅保留持久化存储，不留内存对象）
        RemoteTurnStore reopenedStore = new RemoteTurnStore(memory, HOST);
        TurnReplyIndex reopenedIndex = new TurnReplyIndex(memory, PAIR);

        Ref oldRef = reopenedIndex.get(TurnReplyIndex.token(PAIR, TARGET, reqOld));
        assertNotNull(oldRef);
        assertTrue(oldRef.closed);
        Entry oldEntry = oldRef.original(reopenedStore.list(TARGET));
        assertEquals(reqOld, oldEntry.route.requestId);
        assertEquals(delOld, oldEntry.route.deliveryId);
        assertEquals("failed", oldEntry.route.state);
        assertTrue(oldEntry.route.terminal);
        assertFalse(oldEntry.route.completed);
        assertFalse(oldEntry.route.replyUnavailable);
        assertEquals("原对话已停止本次处理", oldEntry.route.statusText);
        assertEquals("原对话已停止本次处理", oldEntry.route.title());

        // 迟到的进行中或答复包绝不能把已停止的旧号复活
        Receipt lateProgress = RemoteCodexChat.read(TARGET, oldEntry.route, progressFrame(reqOld, delOld));
        Receipt afterLateProg = reopenedStore.update(TARGET, lateProgress);
        assertEquals("failed", afterLateProg.state);
        assertTrue(afterLateProg.terminal);
        assertEquals("原对话已停止本次处理", afterLateProg.statusText);

        Receipt lateReply = RemoteCodexChat.read(TARGET, oldEntry.route, repliedFrame(reqOld, delOld, "迟到答复"));
        Receipt afterLateReply = reopenedStore.update(TARGET, lateReply);
        assertEquals("failed", afterLateReply.state);
        assertFalse(afterLateReply.completed);
        assertEquals("原对话已停止本次处理", afterLateReply.statusText);

        // 第二轮新消息开工：旧号不干扰新号，新号正常后台轮询与回复通知
        String reqNew = "req-round-2";
        String delNew = "SD-round-2";
        Receipt p2 = reopenedStore.reserve(TARGET, reqNew, "第二轮新问题", 0);
        reopenedIndex.track(TARGET, reqNew, "", NOW + 10_000);
        reopenedStore.update(TARGET, RemoteCodexChat.read(TARGET, p2, progressFrame(reqNew, delNew)));

        Ref taken = reopenedIndex.take(NOW + 45_000, "");
        assertNotNull(taken);
        assertEquals("后台轮询只能挑中第二轮新号，绝不能复活旧号", reqNew, taken.request);

        // 第二轮进行中及答复后，回看旧号依然稳定可读且保留 statusText
        Entry oldAgain = oldRef.original(reopenedStore.list(TARGET));
        assertEquals("原对话已停止本次处理", oldAgain.route.statusText);

        JSONObject reply2Frame = repliedFrame(reqNew, delNew, "第二轮正式答复");
        Receipt reply2 = RemoteCodexChat.read(TARGET, p2, reply2Frame);
        assertTrue(RemoteCodexChat.proof(TARGET, p2, reply2Frame, reply2));
        reopenedStore.update(TARGET, reply2);
        assertNotNull("第二轮正式答复应正常产生一次通知",
                reopenedIndex.finish(TARGET, reply2, false, NOW + 50_000));
        assertNull(reopenedIndex.take(NOW + 200_000, ""));

        // 第二轮正式答复的 JSON 不含 statusText
        Entry newSaved = reopenedStore.list(TARGET).get(0);
        assertEquals(reqNew, newSaved.route.requestId);
        assertFalse(newSaved.json().has("statusText"));

        // Entry.parse 校验非法 statusText 类型、超长和控制字符
        Entry validFailed = reopenedStore.list(TARGET).get(1);
        for (Object bad : Arrays.asList(123, true, JSONObject.NULL, "a".repeat(81), "bad\nline", "bad\u0007bell")) {
            JSONObject broken = validFailed.json().put("statusText", bad);
            try {
                Entry.parse(broken);
                fail("Expected Entry.parse to reject statusText=" + bad);
            } catch (Exception expected) {
                // expected
            }
        }
    }

    @Test
    public void conversationStateUsesEndedForDeliveredFailuresAndKeepsFailedForUndelivered() throws Exception {
        MemoryPersist persist = new MemoryPersist();
        RemoteConversationState state = new RemoteConversationState(persist);
        state.switchHost("codex");
        state.choose(TARGET);

        Message oldUser = new Message("m-1", "user", "user", "老问题", "Codex");
        Message oldAns = new Message("m-2", "assistant", "final_answer", "老回答", "Codex");
        List<Message> baseline = Arrays.asList(oldUser, oldAns);

        // 1) 已送达拿到 deliveryId 后，收到 failed 回执 -> ENDED（非 FAILED），停止思考与快轮询，不提示重发
        OptimisticTurn turn = state.beginOptimisticAt(
                TARGET, "req-stop", "请分析这份日志", Collections.emptyList(),
                baseline.size(), oldAns.id, false, NOW);
        state.markOptimisticSentAt(TARGET, turn.localId, "req-stop", "SD-stop-1", false, "", NOW + 500);
        state.setHostBusy(TARGET, true);
        assertTrue(state.hasThinkingTurnAt(TARGET, NOW + 1000));
        assertEquals(RemoteConversationState.POLL_FAST_MS, state.pollIntervalMsAt(TARGET, NOW + 1000));

        Receipt stopReceipt = RemoteCodexChat.read(TARGET, Receipt.pending("req-stop", "SD-stop-1"),
                failedFrame("req-stop", "SD-stop-1", "turn_interrupted", "原对话已停止本次处理"));
        state.applyReceiptUpdate(TARGET, stopReceipt);

        assertEquals(OptimisticStatus.ENDED, turn.status);
        assertEquals("原对话已停止本次处理", turn.statusBadgeText());
        assertFalse(turn.statusBadgeText().contains("发送失败"));
        assertFalse(turn.statusBadgeText().contains("重试"));
        assertFalse(state.isHostBusy(TARGET));
        assertFalse(state.hasThinkingTurnAt(TARGET, NOW + 2000));
        assertEquals(RemoteConversationState.POLL_IDLE_MS, state.pollIntervalMsAt(TARGET, NOW + 2000));

        // 迟到的进行中回执或运行中推送不能复活 ENDED
        state.applyReceiptUpdate(TARGET, new Receipt("req-stop", "SD-stop-1", "in_progress", "", false, false));
        state.applySessionUpdate(TARGET, "SD-stop-1", "req-stop", "in_progress");
        assertEquals(OptimisticStatus.ENDED, turn.status);

        // 服务端历史出现该用户消息后：mergeTimeline 自动去重合并，不留重影
        Message serverUser = new Message("m-3", "user", "user", "请分析这份日志", "Codex", "req-stop", "SD-stop-1");
        MergedTimeline merged = state.mergeTimelineAt(
                TARGET, Arrays.asList(oldUser, oldAns, serverUser), null, NOW + 3000);
        assertEquals("服务端出现用户消息后必须与 ENDED 乐观气泡合并去重，不留重影", 3, merged.items.size());
        assertTrue(merged.items.get(2).fromServer);
        assertNotNull(merged.items.get(2).optimistic);
        assertEquals(OptimisticStatus.ENDED, merged.items.get(2).optimistic.status);
        assertEquals("原对话已停止本次处理", merged.items.get(2).optimistic.statusBadgeText());
        assertFalse(merged.showThinkingBubble);
        assertFalse(merged.fastPolling);

        // 持久化重启后 ENDED 与文案保持不丢
        RemoteConversationState restored = new RemoteConversationState(persist);
        List<OptimisticTurn> restoredTurns = restored.optimisticTurns(TARGET);
        assertEquals(1, restoredTurns.size());
        assertEquals(OptimisticStatus.ENDED, restoredTurns.get(0).status);
        assertEquals("原对话已停止本次处理", restoredTurns.get(0).statusBadgeText());
        assertFalse(restored.hasThinkingTurnAt(TARGET, NOW + 4000));

        // 2) applySessionUpdate 携带 deliveryId 收到 failed -> ENDED
        OptimisticTurn pushTurn = state.beginOptimisticAt(
                TARGET, "req-push-fail", "第二条测试", Collections.emptyList(),
                3, serverUser.id, false, NOW + 5000);
        state.markOptimisticSentAt(TARGET, pushTurn.localId, "req-push-fail", "SD-push-2", false, "", NOW + 5200);
        state.applySessionUpdate(TARGET, "SD-push-2", "req-push-fail", "failed");
        assertEquals(OptimisticStatus.ENDED, pushTurn.status);
        assertFalse(pushTurn.statusBadgeText().contains("重试"));

        // 3) markOptimisticEnded 直接收口（对应 dispatch 同步返回停止回执）
        OptimisticTurn syncTurn = state.beginOptimisticAt(
                TARGET, "req-sync-stop", "第三条同步停止", Collections.emptyList(),
                3, serverUser.id, false, NOW + 6000);
        state.setHostBusy(TARGET, true);
        state.markOptimisticEnded(TARGET, syncTurn.localId, "req-sync-stop", "SD-sync-3", "原对话执行失败");
        assertEquals(OptimisticStatus.ENDED, syncTurn.status);
        assertEquals("原对话执行失败", syncTurn.statusBadgeText());
        assertFalse(state.isHostBusy(TARGET));
        assertFalse(state.hasThinkingTurnAt(TARGET, NOW + 6500));

        // 4) 真正没送到（无 deliveryId）仍保持 FAILED，保留重试入口
        OptimisticTurn undelivered = state.beginOptimisticAt(
                TARGET, "req-undel", "断网没发出去的消息", Collections.emptyList(),
                3, serverUser.id, false, NOW + 7000);
        state.applyReceiptUpdate(TARGET, new Receipt("req-undel", "", "failed", "", false, true));
        assertEquals(OptimisticStatus.FAILED, undelivered.status);
        assertEquals("发送失败 · 点此重试", undelivered.statusBadgeText());

        OptimisticTurn undeliveredPush = state.beginOptimisticAt(
                TARGET, "req-undel-2", "推送失败且无投递号", Collections.emptyList(),
                3, serverUser.id, false, NOW + 8000);
        state.applySessionUpdate(TARGET, "", "req-undel-2", "failed");
        assertEquals(OptimisticStatus.FAILED, undeliveredPush.status);
        assertEquals("发送失败 · 点此重试", undeliveredPush.statusBadgeText());
    }

    @Test
    public void okFalseAndMissingDeliveryAreStillRejectedByReadAndPaneNeverBindsRetryToEnded() throws Exception {
        Receipt route = Receipt.pending("req-rej", "");
        JSONObject okFalse = failedFrame("req-rej", "SD-rej", "turn_failed", "拒绝").put("ok", false);
        try {
            RemoteCodexChat.read(TARGET, route, okFalse);
            fail("Expected ok=false packet to be rejected");
        } catch (IllegalStateException expected) {
            // expected
        }

        JSONObject noDelivery = failedFrame("req-rej", "", "turn_failed", "无投递号");
        try {
            RemoteCodexChat.read(TARGET, route, noDelivery);
            fail("Expected missing deliveryId packet to be rejected");
        } catch (IllegalStateException expected) {
            // expected
        }

        // UI 代码静态护栏：ENDED 分支绝不绑定 retryFailedOptimistic，且 dispatch 走 markOptimisticEnded
        Path panePath = Paths.get("src/main/java/io/github/shellmind/RemoteConversationPane.java");
        if (!Files.exists(panePath)) {
            panePath = Paths.get("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        }
        String paneSrc = new String(Files.readAllBytes(panePath), StandardCharsets.UTF_8);
        int endedIdx = paneSrc.indexOf("else if (opt.status == RemoteConversationState.OptimisticStatus.ENDED)");
        assertTrue("RemoteConversationPane must handle OptimisticStatus.ENDED badge explicitly", endedIdx > 0);
        int nextBranchIdx = paneSrc.indexOf("else if (opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN)", endedIdx);
        assertTrue(nextBranchIdx > endedIdx);
        String endedBranch = paneSrc.substring(endedIdx, nextBranchIdx);
        assertFalse("ENDED badge must never bind retryFailedOptimistic", endedBranch.contains("retryFailedOptimistic"));
        assertTrue("ENDED badge should use amberTextHex", endedBranch.contains("theme.amberTextHex()"));
        assertTrue("dispatch must call markOptimisticEnded for delivered terminal failure",
                paneSrc.contains("state.markOptimisticEnded(t, opt.localId, sentId, sentDelivery, stopTitle)"));
    }
}
