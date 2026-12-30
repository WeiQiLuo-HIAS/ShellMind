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

public class FirstUnavailableAndUnknownStateTest {
    private static final long NOW = 1_700_000_000_000L;
    private static final String REQ = "fixture-request";
    private static final String DEL = "SD-fixture";
    private static final String ANSWER = "Recovered fixture answer.";
    private static final Target TARGET = new Target("codex", "fixture-session", "C:/fixture/project", "Fixture");
    private static final ExoHostProfileStore.HostProfile HOST = new ExoHostProfileStore.HostProfile(
            "fixture", "Test", "", Collections.emptyList(), Collections.emptyList(),
            "fixture-token", "", "fixture-key", "auto");
    private static final String PAIR = RemoteTurnStore.pairKey(HOST);

    private static final class Memory implements RemoteTurnStore.Values {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public String get(String key) {
            return values.getOrDefault(key, "");
        }

        @Override
        public boolean put(String key, String value) {
            values.put(key, value);
            return true;
        }
    }

    private static JSONObject codexFrame(String state, String reply, boolean unavailable) throws Exception {
        JSONObject frame = new JSONObject()
                .put("ok", true)
                .put("hostId", TARGET.hostId)
                .put("sessionId", TARGET.session)
                .put("conversationId", TARGET.session)
                .put("workspaceDir", TARGET.workspace)
                .put("requestId", REQ)
                .put("deliveryId", DEL)
                .put("state", state)
                .put("deliveryStatus", state)
                .put("completed", "replied".equals(state) || "completed_no_reply".equals(state))
                .put("partial", false)
                .put("queued", false)
                .put("reply", reply);
        if (unavailable) {
            frame.put("replyUnavailable", true);
        }
        return frame;
    }

    private static Receipt receive(RemoteTurnStore store, Receipt route, String state,
                                   String reply, boolean unavailable) throws Exception {
        JSONObject frame = codexFrame(state, reply, unavailable);
        Receipt parsed = RemoteCodexChat.read(TARGET, route, frame);
        assertTrue("Expected proof to verify fixture state=" + state,
                RemoteCodexChat.proof(TARGET, route, frame, parsed));
        assertEquals(reply, parsed.reply);
        return store.update(TARGET, parsed);
    }

    @Test
    public void firstUnavailableSurvivesReopenRecoversAndRejectsDamagedConfirmedRecord() throws Exception {
        Memory memory = new Memory();
        RemoteTurnStore store = new RemoteTurnStore(memory, HOST);
        TurnReplyIndex index = new TurnReplyIndex(memory, PAIR);

        Receipt pending = store.reserve(TARGET, REQ, "Fixture question", 0);
        index.track(TARGET, REQ, "", NOW);
        Receipt sent = receive(store, pending, "in_progress", "", false);
        assertFalse(sent.replyUnavailable);

        Receipt missing = receive(store, sent, "replied", "", true);
        assertTrue(missing.completed);
        assertTrue(missing.replyUnavailable);
        assertTrue(missing.reply.isEmpty());

        Entry first = store.list(TARGET).get(0);
        assertTrue(first.replyHash.isEmpty());
        assertTrue(first.route.replyUnavailable);
        assertTrue(first.json().optBoolean("replyUnavailable", false));
        assertNull(index.finish(TARGET, missing, false, NOW + 100));

        // 重开 store 与 index，不再保留内存中的 Receipt
        RemoteTurnStore reopened = new RemoteTurnStore(memory, HOST);
        TurnReplyIndex reloaded = new TurnReplyIndex(memory, PAIR);
        assertNotNull(reloaded.take(NOW + 31_000, ""));
        Ref ref = reloaded.get(TurnReplyIndex.token(PAIR, TARGET, REQ));
        assertNotNull(ref);
        ref.verify(TARGET, "", PAIR);

        Receipt indexed = ref.original(reopened.list(TARGET)).route;
        assertTrue(indexed.replyUnavailable);
        JSONObject query = RemoteCodexChat.body(TARGET, indexed, null, "");
        assertEquals("receipt", query.getString("action"));
        assertEquals(REQ, query.getString("requestId"));
        assertEquals(DEL, query.getString("deliveryId"));

        // 后台恢复到真实正文：清除 replyUnavailable 并写入 replyHash，仅发一次通知
        Receipt restored = receive(reopened, indexed, "replied", ANSWER, false);
        assertFalse(restored.replyUnavailable);
        assertEquals(ANSWER, restored.reply);

        Entry saved = reopened.list(TARGET).get(0);
        assertFalse(saved.route.replyUnavailable);
        assertFalse(saved.json().has("replyUnavailable"));
        assertEquals(RemoteTurnStore.hash(ANSWER), saved.replyHash);
        assertNotNull(reloaded.finish(TARGET, restored, false, NOW + 32_000));

        // 恢复后再次收到缺文/空正文，绝不降级成 replyUnavailable=true
        Receipt downgraded = reopened.update(TARGET, new Receipt(
                REQ, DEL, "replied", "", true, true, false, "", true));
        assertFalse(downgraded.replyUnavailable);
        assertEquals(RemoteTurnStore.hash(ANSWER), reopened.list(TARGET).get(0).replyHash);

        // 重放同一回复保持静默，且不再触发后台查收
        TurnReplyIndex again = new TurnReplyIndex(memory, PAIR);
        Receipt original = ref.original(reopened.list(TARGET)).route;
        Receipt replay = receive(reopened, original, "replied", ANSWER, false);
        assertNull(again.finish(TARGET, replay, false, NOW + 33_000));
        assertNull(again.take(NOW + 120_000, ""));

        // 普通已确认记录损坏清掉 answer，不仅与首次缺文序列化不同，而且必须被 original() 拒绝
        JSONObject damaged = saved.json().put("answer", "");
        assertTrue(first.json().has("replyUnavailable"));
        assertFalse(damaged.has("replyUnavailable"));
        assertFalse(first.json().toString().equals(damaged.toString()));
        try {
            ref.original(Collections.singletonList(Entry.parse(damaged)));
            fail("Expected confirmed record with cleared answer hash to be rejected");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    @Test
    public void proofAndEntryParseAndOriginalEnforceStrictReplyUnavailableInvariants() throws Exception {
        Receipt route = Receipt.pending(REQ, DEL);

        // 有非空正文时即使回包夹带 replyUnavailable=true，read() 也必须置 replyUnavailable=false
        JSONObject frameWithBodyAndFlag = codexFrame("replied", ANSWER, true);
        Receipt parsedBody = RemoteCodexChat.read(TARGET, route, frameWithBodyAndFlag);
        assertFalse(parsedBody.replyUnavailable);
        assertTrue(RemoteCodexChat.proof(TARGET, route, frameWithBodyAndFlag, parsedBody));

        // proof() 拒绝非空正文却标 replyUnavailable=true 的 Receipt
        Receipt bogusBodyFlag = new Receipt(REQ, DEL, "replied", ANSWER, true, true, false, "", true);
        assertFalse(RemoteCodexChat.proof(TARGET, route, frameWithBodyAndFlag, bogusBodyFlag));

        // proof() 拒绝 replyUnavailable=true 但 frame 未给 Boolean.TRUE
        JSONObject frameNoFlag = codexFrame("replied", "", false);
        Receipt bogusMissing = new Receipt(REQ, DEL, "replied", "", true, true, false, "", true);
        assertFalse(RemoteCodexChat.proof(TARGET, route, frameNoFlag, bogusMissing));
        assertFalse(RemoteCodexChat.proof(TARGET, route, frameNoFlag.put("replyUnavailable", "true"), bogusMissing));

        // proof() 拒绝未完成或非 replied 态带 replyUnavailable=true
        JSONObject inProgFrame = codexFrame("in_progress", "", true);
        Receipt bogusInProg = new Receipt(REQ, DEL, "in_progress", "", false, false, false, "", true);
        assertFalse(RemoteCodexChat.proof(TARGET, route, inProgFrame, bogusInProg));

        // Entry.parse() 对非法类型的 replyUnavailable 必须抛异常
        Entry validEntry = new Entry(
                new Receipt(REQ, DEL, "replied", "", true, true, false, "", true),
                NOW, RemoteTurnStore.hash("q"), 0, "");
        for (Object badValue : Arrays.asList("true", 1, JSONObject.NULL)) {
            JSONObject badJson = validEntry.json().put("replyUnavailable", badValue);
            try {
                Entry.parse(badJson);
                fail("Expected Entry.parse to reject replyUnavailable=" + badValue);
            } catch (Exception expected) {
                // expected
            }
        }

        // TurnReplyIndex.Ref.original() 边界校验
        Ref ref = new Ref(TARGET, REQ, TurnReplyIndex.token(PAIR, TARGET, REQ), RemoteTurnStore.hash(""), NOW);
        String msgHash = RemoteTurnStore.hash("q");
        String ansHash = RemoteTurnStore.hash(ANSWER);

        // 1) completed_no_reply 且 !replyUnavailable 且空摘要 -> 放行
        Entry noReplyOk = new Entry(new Receipt(REQ, DEL, "completed_no_reply", "", true, true, false, "", false),
                NOW, msgHash, 0, "");
        assertEquals(noReplyOk, ref.original(Collections.singletonList(noReplyOk)));

        // 2) completed_no_reply 带 replyUnavailable=true 或带非空摘要 -> 拒绝
        Entry noReplyBadFlag = new Entry(new Receipt(REQ, DEL, "completed_no_reply", "", true, true, false, "", true),
                NOW, msgHash, 0, "");
        Entry noReplyBadHash = new Entry(new Receipt(REQ, DEL, "completed_no_reply", "", true, true, false, "", false),
                NOW, msgHash, 0, ansHash);
        // 3) replied + replyUnavailable=true 却带非空摘要 -> 拒绝
        Entry missingWithHash = new Entry(new Receipt(REQ, DEL, "replied", "", true, true, false, "", true),
                NOW, msgHash, 0, ansHash);
        // 4) 未完成却带 replyUnavailable=true -> 拒绝
        Entry incompleteBadFlag = new Entry(new Receipt(REQ, DEL, "in_progress", "", false, false, false, "", true),
                NOW, msgHash, 0, "");

        for (Entry invalid : Arrays.asList(noReplyBadFlag, noReplyBadHash, missingWithHash, incompleteBadFlag)) {
            try {
                ref.original(Collections.singletonList(invalid));
                fail("Expected Ref.original to reject invalid entry state=" + invalid.route.state
                        + " replyUnavailable=" + invalid.route.replyUnavailable
                        + " replyHash=" + invalid.replyHash);
            } catch (IllegalStateException expected) {
                // expected
            }
        }
    }

    @Test
    public void unknownRunStateIsNotTreatedAsConfirmedIdle() {
        assertTrue(RemoteCodexChat.isUnknownState("RUN_STATE_UNKNOWN"));
        assertTrue(RemoteCodexChat.isUnknownState("UNKNOWN"));
        assertTrue(RemoteCodexChat.isUnknownState("run_state_unknown"));
        assertFalse(RemoteCodexChat.isUnknownState("RUN_STATE_IDLE"));
        assertFalse(RemoteCodexChat.isUnknownState("RUN_STATE_RUNNING"));
        assertFalse(RemoteCodexChat.isUnknownState(""));
        assertFalse(RemoteCodexChat.isUnknownState(null));

        assertEquals("待核实", RemoteCodexChat.formatStateLabel("RUN_STATE_UNKNOWN"));
        assertEquals("待核实", RemoteCodexChat.formatStateLabel("UNKNOWN"));
        assertEquals("运行中", RemoteCodexChat.formatStateLabel("RUN_STATE_RUNNING"));
        assertEquals("待确认", RemoteCodexChat.formatStateLabel("RUN_STATE_WAITING"));
        assertEquals("空闲", RemoteCodexChat.formatStateLabel("RUN_STATE_IDLE"));

        // mergeCatalogRunState：UNKNOWN 不覆盖已有确定状态，空/本就 UNKNOWN 时记录，确定状态正常更新
        assertEquals("RUN_STATE_RUNNING",
                RemoteConversationPane.mergeCatalogRunState("RUN_STATE_RUNNING", "RUN_STATE_UNKNOWN"));
        assertEquals("RUN_STATE_WAITING",
                RemoteConversationPane.mergeCatalogRunState("RUN_STATE_WAITING", "UNKNOWN"));
        assertEquals("RUN_STATE_UNKNOWN",
                RemoteConversationPane.mergeCatalogRunState("", "RUN_STATE_UNKNOWN"));
        assertEquals("RUN_STATE_UNKNOWN",
                RemoteConversationPane.mergeCatalogRunState("UNKNOWN", "RUN_STATE_UNKNOWN"));
        assertEquals("RUN_STATE_IDLE",
                RemoteConversationPane.mergeCatalogRunState("RUN_STATE_UNKNOWN", "RUN_STATE_IDLE"));
        assertEquals("RUN_STATE_RUNNING",
                RemoteConversationPane.mergeCatalogRunState("RUN_STATE_IDLE", "RUN_STATE_RUNNING"));

        // resolveLiveHeaderStateWord：UNKNOWN 且无终态回复且未 thinking/hostBusy 时，即便 historyLoaded=true 也返回「待核实」
        Target unknownTarget = new Target("codex", "s1", "C:/proj", "T", "RUN_STATE_UNKNOWN", "", "", "");
        Message userMsg = new Message("m1", "user", "user", "hello", "Codex");
        Message finalAns = new Message("m2", "assistant", "final_answer", "done", "Codex");

        assertEquals("待核实", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, false, false, true, "RUN_STATE_UNKNOWN", Collections.singletonList(userMsg)));
        assertEquals("待核实", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, false, false, false, "RUN_STATE_UNKNOWN", Collections.emptyList()));
        assertEquals("空闲", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, false, false, true, "RUN_STATE_UNKNOWN", Arrays.asList(userMsg, finalAns)));
        assertEquals("思考中", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, true, false, true, "RUN_STATE_UNKNOWN", Collections.singletonList(userMsg)));
        assertEquals("思考中", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, false, true, true, "RUN_STATE_UNKNOWN", Collections.singletonList(userMsg)));
        assertEquals("空闲", RemoteConversationPane.resolveLiveHeaderStateWord(
                unknownTarget, false, false, true, "RUN_STATE_IDLE", Collections.singletonList(userMsg)));
    }

    @Test
    public void uiFixesAutoRefreshOnPairingAndShortenedMeSubtitle() throws Exception {
        Path root = Paths.get("src/main/java/io/github/shellmind");
        if (!Files.exists(root)) {
            root = Paths.get("app/src/main/java/io/github/shellmind");
        }
        String viewsSrc = new String(Files.readAllBytes(root.resolve("MobileRedesignViews.java")),
                StandardCharsets.UTF_8);
        assertTrue(viewsSrc.contains("你的随身 AI 助理 · 独立可用，连电脑更强"));
        assertFalse(viewsSrc.contains("你的随身 AI 手机助理 · 独立可用，连电脑更强"));

        String pairSrc = new String(Files.readAllBytes(root.resolve("PairConnectDialogController.java")),
                StandardCharsets.UTF_8);
        int sixIdx = pairSrc.indexOf("void submitDesktopSixDigitCodeAsync");
        assertTrue(sixIdx > 0);
        int nextIdx = pairSrc.indexOf("boolean importExoPairUriAndConnect", sixIdx);
        assertTrue(nextIdx > sixIdx);
        String sixBody = pairSrc.substring(sixIdx, nextIdx);
        assertTrue("6 位码配对成功后必须自动触发会话列表与群聊刷新",
                sixBody.contains("host.warmupAllSpacesInBackgroundAsync(true)"));
    }
}
