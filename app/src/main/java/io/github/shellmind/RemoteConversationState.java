package io.github.shellmind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static io.github.shellmind.RemoteCodexChat.*;

/** Only the current activity keeps drafts in memory. Replies are scoped to a desktop, app, project and thread. */
final class RemoteConversationState {

    static final long POLL_FAST_MS = 2500L;
    static final long POLL_IDLE_MS = 6500L;
    private static final long FAST_POLL_MAX_WINDOW_MS = 180_000L;
    private static final int MAX_OPTIMISTIC_PER_SESSION = 30;

    enum OptimisticStatus {
        SENDING,
        SENT_THINKING,
        REPLIED,
        UNCERTAIN,
        FAILED
    }

    static final class OptimisticTurn {
        final String localId;
        final String targetKey;
        final String text;
        List<Attachment> attachments;
        final long createdAtMs;
        final int baselineServerCount;
        final String baselineLastServerId;
        final boolean hasMaterials;

        String requestId;
        String deliveryId;
        OptimisticStatus status;
        String progressText;
        String errorDetail;
        String inlineReply;
        long sentAtMs;
        boolean matchedServerUser;
        String matchedServerMessageId;

        OptimisticTurn(
                String localId,
                String targetKey,
                String requestId,
                String text,
                List<Attachment> attachments,
                int baselineServerCount,
                String baselineLastServerId,
                boolean hasMaterials,
                long createdAtMs
        ) {
            this.localId = localId;
            this.targetKey = targetKey;
            this.requestId = cleanText(requestId);
            this.deliveryId = "";
            this.text = text == null ? "" : text;
            this.attachments = attachments == null || attachments.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(attachments));
            this.baselineServerCount = Math.max(0, baselineServerCount);
            this.baselineLastServerId = cleanText(baselineLastServerId);
            this.hasMaterials = hasMaterials;
            this.createdAtMs = createdAtMs;
            this.status = OptimisticStatus.SENDING;
            this.progressText = "";
            this.errorDetail = "";
            this.inlineReply = "";
            this.matchedServerMessageId = "";
        }

        String statusBadgeText() {
            switch (status) {
                case SENDING:
                    return !progressText.isEmpty() ? progressText : "发送中…";
                case SENT_THINKING:
                    return "已送达 · 思考中";
                case REPLIED:
                    return "已回复";
                case UNCERTAIN:
                    return "状态待核实 · 点此核对";
                case FAILED:
                    return "发送失败 · 点此重试";
                default:
                    return "";
            }
        }
    }

    static final class DisplayItem {
        final Message message;
        final OptimisticTurn optimistic;
        final boolean fromServer;

        private DisplayItem(Message message, OptimisticTurn optimistic, boolean fromServer) {
            this.message = message;
            this.optimistic = optimistic;
            this.fromServer = fromServer;
        }

        static DisplayItem server(Message msg, OptimisticTurn linked) {
            return new DisplayItem(msg, linked, true);
        }

        static DisplayItem optimisticUser(OptimisticTurn turn, String hostName) {
            Message msg = new Message(
                    turn.localId,
                    "user",
                    "user",
                    turn.text,
                    hostName,
                    turn.requestId,
                    turn.deliveryId,
                    turn.attachments
            );
            return new DisplayItem(msg, turn, false);
        }

        static DisplayItem inlineAssistantReply(OptimisticTurn turn, String hostName) {
            Message msg = new Message(
                    turn.localId + ":reply",
                    "assistant",
                    "final_answer",
                    turn.inlineReply,
                    hostName
            );
            return new DisplayItem(msg, turn, false);
        }
    }

    static final class MergedTimeline {
        final List<DisplayItem> items;
        final boolean showThinkingBubble;
        final boolean fastPolling;

        MergedTimeline(List<DisplayItem> items, boolean showThinkingBubble, boolean fastPolling) {
            this.items = Collections.unmodifiableList(items);
            this.showThinkingBubble = showThinkingBubble;
            this.fastPolling = fastPolling;
        }
    }

    private final Map<String, ConversationMaterials.Draft> files = new HashMap<>();
    final ConversationFilePicker picker = new ConversationFilePicker();
    private final Map<String, Boolean> importing = new HashMap<>();
    private final Map<String, List<OptimisticTurn>> optimisticByTarget = new HashMap<>();
    private boolean disposed;

    boolean disposed() { return disposed; }
    boolean reading(Target t) { return importing.containsKey(t.key()); }
    void reading(Target t, boolean value) {
        if (value) importing.put(t.key(), true); else importing.remove(t.key());
    }
    ConversationMaterials.Draft materials(Target t) {
        return files.computeIfAbsent(t.key(), k -> new ConversationMaterials.Draft());
    }
    boolean attached(Target t) {
        ConversationMaterials.Draft draft = files.get(t.key());
        return draft != null && draft.count() > 0;
    }
    void dispose() {
        disposed = true;
        picker.close();
        for (Map.Entry<String, ConversationMaterials.Draft> e : files.entrySet()) {
            if (!submitted.containsKey(e.getKey())) e.getValue().clear();
        }
        close();
    }

    private final Map<String, String> drafts = new HashMap<>();
    private final Map<String, String> selected = new HashMap<>();
    private final Map<String, Boolean> submitted = new HashMap<>();
    private final Map<String, String> updates = new HashMap<>();
    private final Map<String, String> acceptedMaterials = new HashMap<>();

    void accepted(String requestId, String label) {
        int end = label.indexOf(" · 投递号 ");
        if (end > 0) acceptedMaterials.put(requestId, label.substring(0, end));
    }
    String accepted(String requestId) { return acceptedMaterials.getOrDefault(requestId, ""); }

    private final Map<String, Boolean> pending = new HashMap<>();
    // Only remove an uncertain draft after the original request was positively
    // identified. A later edit or replacement file selection belongs to the user.
    private final Map<String, String> awaiting = new HashMap<>();

    void await(Target t, String requestId, String original) {
        if (!requestId.isEmpty() && !original.isEmpty() && original.equals(draft(t))) {
            awaiting.put(t.key(), requestId);
        }
    }

    boolean recovered(Target t, Receipt r) {
        if (busy(t) || !r.accepted() || !r.requestId.equals(awaiting.get(t.key()))) return false;
        awaiting.remove(t.key());
        if (attached(t)) {
            if (!materials(t).isPostedRequest(r.requestId)) return false;
            materials(t).clear();
        }
        drafts.remove(t.key());
        // 同步推进对应乐观回合状态
        List<OptimisticTurn> turns = optimisticByTarget.get(t.key());
        if (turns != null) {
            for (OptimisticTurn turn : turns) {
                if (r.requestId.equals(turn.requestId)) {
                    turn.deliveryId = cleanText(r.deliveryId);
                    if (r.completed) {
                        turn.status = OptimisticStatus.REPLIED;
                        if (!r.reply.isEmpty()) turn.inlineReply = r.reply;
                    } else if (turn.status == OptimisticStatus.UNCERTAIN || turn.status == OptimisticStatus.SENDING) {
                        turn.status = OptimisticStatus.SENT_THINKING;
                        if (turn.sentAtMs == 0L) turn.sentAtMs = System.currentTimeMillis();
                    }
                    break;
                }
            }
        }
        return true;
    }

    void note(Target t, String update) { updates.put(t.key(), update); }
    boolean uncertain(Target t) { return pending.containsKey(t.key()); }
    void uncertain(Target t, boolean value) {
        if (value) pending.put(t.key(), true); else pending.remove(t.key());
    }

    private int revision;
    String host = "";
    Target current;

    int switchHost(String id) {
        if (!supported(id)) throw new IllegalArgumentException("不支持的软件");
        host = id;
        current = null;
        return ++revision;
    }

    int choose(Target t) {
        if (!t.ready() || !host.equals(t.hostId)) throw new IllegalArgumentException("所选会话已变化");
        current = t;
        selected.put(host, t.key());
        return ++revision;
    }

    int revision() { return revision; }
    boolean accepts(int request, Target target) {
        return revision == request && current != null && current.key().equals(target.key());
    }
    boolean selected(Target target) { return target.key().equals(selected.get(target.hostId)); }
    String draft(Target t) { return drafts.getOrDefault(t.key(), ""); }

    void edit(String text) {
        if (current == null) return;
        if (!text.equals(draft(current))) awaiting.remove(current.key());
        if (text.isEmpty()) drafts.remove(current.key());
        else drafts.put(current.key(), text);
    }

    boolean busy(Target t) { return submitted.containsKey(t.key()); }
    String update(Target t) { return updates.getOrDefault(t.key(), ""); }

    boolean submit(Target t) {
        if (!accepts(revision, t) || busy(t)) return false;
        awaiting.remove(t.key());
        submitted.put(t.key(), true);
        updates.put(t.key(), "正在投递到原会话…");
        return true;
    }

    void returned(Target target, String originalDraft, String text, boolean confirmed) {
        submitted.remove(target.key());
        updates.put(target.key(), text);
        if ((confirmed || disposed) && attached(target)) materials(target).clear();
        if (confirmed && draft(target).equals(originalDraft)) drafts.remove(target.key());
    }

    void close() { revision++; current = null; }

    // ================= 乐观气泡状态机与服务端历史平滑融合 =================

    OptimisticTurn beginOptimistic(
            Target target,
            String requestId,
            String text,
            List<Attachment> attachments,
            int baselineServerCount,
            String baselineLastServerId,
            boolean hasMaterials
    ) {
        return beginOptimisticAt(target, requestId, text, attachments,
                baselineServerCount, baselineLastServerId, hasMaterials, System.currentTimeMillis());
    }

    OptimisticTurn beginOptimisticAt(
            Target target,
            String requestId,
            String text,
            List<Attachment> attachments,
            int baselineServerCount,
            String baselineLastServerId,
            boolean hasMaterials,
            long nowMs
    ) {
        List<OptimisticTurn> list = optimisticByTarget.computeIfAbsent(target.key(), k -> new ArrayList<>());
        String localId = "opt-" + UUID.randomUUID().toString();
        OptimisticTurn turn = new OptimisticTurn(
                localId,
                target.key(),
                requestId,
                text,
                attachments,
                baselineServerCount,
                baselineLastServerId,
                hasMaterials,
                nowMs
        );
        list.add(turn);
        while (list.size() > MAX_OPTIMISTIC_PER_SESSION) {
            list.remove(0);
        }
        return turn;
    }

    void updateOptimisticProgress(Target target, String localId, String progressText) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn != null && turn.status == OptimisticStatus.SENDING) {
            turn.progressText = cleanText(progressText);
        }
    }

    void bindOptimisticRequestId(Target target, String localId, String requestId) {
        OptimisticTurn turn = findOptimistic(target, localId);
        String cleanReq = cleanText(requestId);
        if (turn != null && !cleanReq.isEmpty()) {
            turn.requestId = cleanReq;
        }
    }

    void updateOptimisticAttachments(Target target, String localId, List<Attachment> persisted) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn != null && persisted != null && !persisted.isEmpty()) {
            turn.attachments = Collections.unmodifiableList(new ArrayList<>(persisted));
        }
    }

    void markOptimisticSent(
            Target target,
            String localId,
            String requestId,
            String deliveryId,
            boolean completed,
            String inlineReply
    ) {
        markOptimisticSentAt(target, localId, requestId, deliveryId, completed, inlineReply, System.currentTimeMillis());
    }

    void markOptimisticSentAt(
            Target target,
            String localId,
            String requestId,
            String deliveryId,
            boolean completed,
            String inlineReply,
            long nowMs
    ) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        String cleanReq = cleanText(requestId);
        String cleanDel = cleanText(deliveryId);
        if (!cleanReq.isEmpty()) turn.requestId = cleanReq;
        if (!cleanDel.isEmpty()) turn.deliveryId = cleanDel;
        turn.progressText = "";
        turn.errorDetail = "";
        turn.sentAtMs = nowMs;
        if (completed) {
            turn.status = OptimisticStatus.REPLIED;
            if (inlineReply != null && !inlineReply.trim().isEmpty()) {
                turn.inlineReply = inlineReply;
            }
        } else {
            turn.status = OptimisticStatus.SENT_THINKING;
        }
    }

    void markOptimisticUncertain(Target target, String localId, String requestId, String detail) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        String cleanReq = cleanText(requestId);
        if (!cleanReq.isEmpty()) turn.requestId = cleanReq;
        turn.progressText = "";
        turn.errorDetail = cleanText(detail);
        turn.status = OptimisticStatus.UNCERTAIN;
    }

    void markOptimisticFailed(Target target, String localId, String detail) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        turn.progressText = "";
        turn.errorDetail = cleanText(detail);
        turn.status = OptimisticStatus.FAILED;
    }

    void applyReceiptUpdate(Target target, Receipt receipt) {
        if (target == null || receipt == null || receipt.requestId.isEmpty()) return;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null) return;
        for (OptimisticTurn turn : list) {
            if (receipt.requestId.equals(turn.requestId)) {
                if (!receipt.deliveryId.isEmpty()) turn.deliveryId = receipt.deliveryId;
                if (receipt.completed) {
                    turn.status = OptimisticStatus.REPLIED;
                    if (!receipt.reply.isEmpty()) turn.inlineReply = receipt.reply;
                } else if ("failed".equals(receipt.state) || "rejected".equals(receipt.state)) {
                    turn.status = OptimisticStatus.FAILED;
                    turn.errorDetail = receipt.title();
                } else if (receipt.accepted() && turn.status != OptimisticStatus.REPLIED) {
                    turn.status = OptimisticStatus.SENT_THINKING;
                    if (turn.sentAtMs == 0L) turn.sentAtMs = System.currentTimeMillis();
                }
                break;
            }
        }
    }

    boolean removeOptimistic(Target target, String localId) {
        if (target == null || localId == null) return false;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null) return false;
        return list.removeIf(t -> localId.equals(t.localId));
    }

    List<OptimisticTurn> optimisticTurns(Target target) {
        if (target == null) return Collections.emptyList();
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        return list == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(list));
    }

    boolean hasThinkingTurn(Target target) {
        return hasThinkingTurnAt(target, System.currentTimeMillis());
    }

    boolean hasThinkingTurnAt(Target target, long nowMs) {
        if (target == null) return false;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null || list.isEmpty()) return false;
        for (OptimisticTurn turn : list) {
            if (turn.status == OptimisticStatus.SENT_THINKING) {
                long ref = turn.sentAtMs > 0L ? turn.sentAtMs : turn.createdAtMs;
                if (nowMs - ref <= FAST_POLL_MAX_WINDOW_MS) {
                    return true;
                }
            }
        }
        return false;
    }

    long pollIntervalMs(Target target) {
        return pollIntervalMsAt(target, System.currentTimeMillis());
    }

    long pollIntervalMsAt(Target target, long nowMs) {
        return hasThinkingTurnAt(target, nowMs) ? POLL_FAST_MS : POLL_IDLE_MS;
    }

    private OptimisticTurn findOptimistic(Target target, String localId) {
        if (target == null || localId == null || localId.isEmpty()) return null;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null) return null;
        for (OptimisticTurn turn : list) {
            if (localId.equals(turn.localId)) return turn;
        }
        return null;
    }

    /**
     * 将服务端拉回的历史消息与本地乐观回合平滑去重融合：
     * 1. 若服务端已包含对应用户消息，平滑用服务端正式记录替换乐观气泡，并保留挂载的本地图片缩略图与附件卡片；
     * 2. 若匹配消息之后已出现服务端 assistant 正式回复，自动将乐观状态推进为 REPLIED 并停止思考活态；
     * 3. 若服务端历史尚未包含刚发出的消息，乐观气泡稳稳留在末尾，绝不闪烁消失；
     * 4. 普通历史用户消息也会自动按 RemoteAttachmentStore 回查挂载本机持久化缩略图。
     */
    MergedTimeline mergeTimeline(
            Target target,
            Collection<Message> serverMessages,
            RemoteAttachmentStore attachmentStore
    ) {
        return mergeTimelineAt(target, serverMessages, attachmentStore, System.currentTimeMillis());
    }

    /**
     * 服务端分页/续拉幂等合并工具（纯 JVM 可单测）：
     * 1. 按 messageId 原地合并后续修正，保留更完整的附件并按 sha256/mediaToken 去重；
     * 2. 切网按原游标或原消息 ID 重拉时，不会重复落地相同消息或同一张图片，也不会用旧页覆写新修正；
     * 3. 返回本次合并是否产生内容变化。
     */
    static boolean mergeServerPage(
            java.util.LinkedHashMap<String, Message> store,
            List<Message> incoming,
            boolean earlier,
            boolean retainVerifiedOnQuietRefresh
    ) {
        if (store == null || incoming == null || incoming.isEmpty()) return false;
        boolean changed = false;
        if (earlier) {
            java.util.LinkedHashMap<String, Message> reordered = new java.util.LinkedHashMap<>();
            for (Message msg : incoming) {
                if (msg == null || msg.id.isEmpty()) continue;
                Message existing = store.get(msg.id);
                if (existing != null) {
                    Message merged = existing.mergeRevision(msg, true);
                    if (!sameMessageSnapshot(existing, merged)) changed = true;
                    reordered.put(msg.id, merged);
                } else {
                    changed = true;
                    reordered.put(msg.id, msg);
                }
            }
            for (Map.Entry<String, Message> e : store.entrySet()) {
                if (!reordered.containsKey(e.getKey())) {
                    reordered.put(e.getKey(), e.getValue());
                }
            }
            store.clear();
            store.putAll(reordered);
            return changed;
        }
        for (Message raw : incoming) {
            if (raw == null || raw.id.isEmpty()) continue;
            Message old = store.get(raw.id);
            Message next = raw;
            if (old != null) {
                if (retainVerifiedOnQuietRefresh) {
                    next = next.retainVerified(old);
                }
                next = old.mergeRevision(next, false);
                if (!sameMessageSnapshot(old, next)) changed = true;
            } else {
                changed = true;
            }
            store.put(next.id, next);
        }
        return changed;
    }

    private static boolean sameMessageSnapshot(Message a, Message b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (!a.id.equals(b.id) || !a.role.equals(b.role) || !a.phase.equals(b.phase)
                || !a.text.equals(b.text) || !a.deliveryId.equals(b.deliveryId)
                || !a.requestId.equals(b.requestId) || a.attachments.size() != b.attachments.size()) {
            return false;
        }
        for (int i = 0; i < a.attachments.size(); i++) {
            Attachment aa = a.attachments.get(i);
            Attachment ba = b.attachments.get(i);
            if (!aa.sha256.equals(ba.sha256) || !aa.mediaToken.equals(ba.mediaToken)
                    || !aa.localPath.equals(ba.localPath) || !aa.name.equals(ba.name)) {
                return false;
            }
        }
        return true;
    }

    MergedTimeline mergeTimelineAt(
            Target target,
            Collection<Message> serverMessages,
            RemoteAttachmentStore attachmentStore,
            long nowMs
    ) {
        java.util.LinkedHashMap<String, Message> dedupedServer = new java.util.LinkedHashMap<>();
        if (serverMessages != null) {
            for (Message m : serverMessages) {
                if (m == null) continue;
                if (m.id.isEmpty()) {
                    dedupedServer.put("anon-" + dedupedServer.size(), m);
                } else {
                    Message prev = dedupedServer.get(m.id);
                    dedupedServer.put(m.id, prev == null ? m : prev.mergeRevision(m, false));
                }
            }
        }
        List<Message> serverList = new ArrayList<>(dedupedServer.values());
        List<OptimisticTurn> turns = target == null
                ? Collections.emptyList()
                : optimisticByTarget.getOrDefault(target.key(), Collections.emptyList());

        Map<Integer, OptimisticTurn> serverIdxToTurn = new HashMap<>();
        Set<String> matchedTurnIds = new HashSet<>();

        // 第一轮：按 requestId / deliveryId 精确匹配
        for (OptimisticTurn turn : turns) {
            if (turn.status == OptimisticStatus.FAILED) continue;
            if (turn.requestId.isEmpty() && turn.deliveryId.isEmpty()) continue;
            for (int i = 0; i < serverList.size(); i++) {
                if (serverIdxToTurn.containsKey(i)) continue;
                Message msg = serverList.get(i);
                if (!"user".equals(msg.role)) continue;
                boolean reqMatch = !turn.requestId.isEmpty() && turn.requestId.equals(msg.requestId);
                boolean delMatch = !turn.deliveryId.isEmpty() && turn.deliveryId.equals(msg.deliveryId);
                if (reqMatch || delMatch) {
                    serverIdxToTurn.put(i, turn);
                    matchedTurnIds.add(turn.localId);
                    turn.matchedServerUser = true;
                    turn.matchedServerMessageId = msg.id;
                    break;
                }
            }
        }

        // 第二轮：对尚未按 ID 命中的乐观回合，在发送基线之后的新用户消息里按文本/附件智能匹配
        for (OptimisticTurn turn : turns) {
            if (turn.status == OptimisticStatus.FAILED || matchedTurnIds.contains(turn.localId)) continue;
            int startIdx = resolveBaselineStartIndex(serverList, turn);
            if (startIdx >= serverList.size()) continue;
            String turnNorm = normalizeForMatch(turn.text);
            for (int i = startIdx; i < serverList.size(); i++) {
                if (serverIdxToTurn.containsKey(i)) continue;
                Message msg = serverList.get(i);
                if (!"user".equals(msg.role)) continue;
                if (matchesOptimisticMessage(turn, turnNorm, msg)) {
                    serverIdxToTurn.put(i, turn);
                    matchedTurnIds.add(turn.localId);
                    turn.matchedServerUser = true;
                    turn.matchedServerMessageId = msg.id;
                    break;
                }
            }
        }

        List<DisplayItem> display = new ArrayList<>(serverList.size() + turns.size());
        for (int i = 0; i < serverList.size(); i++) {
            Message msg = serverList.get(i);
            OptimisticTurn linked = serverIdxToTurn.get(i);
            if (linked != null) {
                if (!linked.attachments.isEmpty()) {
                    msg = msg.withAttachments(linked.attachments);
                }
                if (linked.status == OptimisticStatus.SENT_THINKING
                        || linked.status == OptimisticStatus.UNCERTAIN) {
                    if (hasAssistantFinalReplyAfter(serverList, i)) {
                        linked.status = OptimisticStatus.REPLIED;
                    }
                }
                display.add(DisplayItem.server(msg, linked));
            } else {
                if ("user".equals(msg.role) && attachmentStore != null && target != null) {
                    String cleaned = stripRelayHeaderPrefix(msg.text);
                    List<Attachment> localAtts = attachmentStore.lookup(
                            target, msg.requestId, msg.deliveryId, cleaned);
                    if (!localAtts.isEmpty()) {
                        msg = msg.withAttachments(localAtts);
                    }
                }
                display.add(DisplayItem.server(msg, null));
            }
        }

        // 追加尚未在服务端历史中出现的乐观气泡，保证 0 闪烁、不蒸发
        String hostName = target != null ? target.hostName() : "";
        for (OptimisticTurn turn : turns) {
            if (matchedTurnIds.contains(turn.localId)) continue;
            // 若未匹配到服务端 user 行，但服务端的基线之后已经出现新的 assistant final_answer，也认为已有回复
            if (turn.status == OptimisticStatus.SENT_THINKING) {
                int startIdx = resolveBaselineStartIndex(serverList, turn);
                if (hasAssistantFinalReplyAfter(serverList, startIdx - 1)) {
                    turn.status = OptimisticStatus.REPLIED;
                }
            }
            display.add(DisplayItem.optimisticUser(turn, hostName));
            if (turn.status == OptimisticStatus.REPLIED && !turn.inlineReply.isEmpty()
                    && !serverTailContainsReply(serverList, turn.inlineReply)) {
                display.add(DisplayItem.inlineAssistantReply(turn, hostName));
            }
        }

        boolean thinking = hasThinkingTurnAt(target, nowMs);
        return new MergedTimeline(display, thinking, thinking);
    }

    private static int resolveBaselineStartIndex(List<Message> serverList, OptimisticTurn turn) {
        if (!turn.baselineLastServerId.isEmpty()) {
            for (int i = serverList.size() - 1; i >= 0; i--) {
                if (turn.baselineLastServerId.equals(serverList.get(i).id)) {
                    return i + 1;
                }
            }
        }
        return Math.min(turn.baselineServerCount, serverList.size());
    }

    private static boolean matchesOptimisticMessage(OptimisticTurn turn, String turnNorm, Message msg) {
        String msgNorm = normalizeForMatch(stripRelayHeaderPrefix(msg.text));
        if (!turnNorm.isEmpty() && turnNorm.equals(msgNorm)) {
            return true;
        }
        // 纯附件或默认说明文案匹配
        if (!turn.attachments.isEmpty() && !msg.attachments.isEmpty()) {
            boolean textCompatible = turnNorm.equals(msgNorm)
                    || (turnNorm.equals(ConversationMaterials.DEFAULT_TEXT) && msgNorm.isEmpty())
                    || (turnNorm.isEmpty() && msgNorm.equals(ConversationMaterials.DEFAULT_TEXT));
            if (textCompatible && turn.attachments.size() == msg.attachments.size()) {
                return true;
            }
            for (Attachment ta : turn.attachments) {
                for (Attachment ma : msg.attachments) {
                    if (!ta.name.isEmpty() && ta.name.equalsIgnoreCase(ma.name)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasAssistantFinalReplyAfter(List<Message> serverList, int userIndex) {
        int start = Math.max(0, userIndex + 1);
        for (int j = start; j < serverList.size(); j++) {
            Message m = serverList.get(j);
            if ("assistant".equals(m.role) && "final_answer".equals(m.phase)) {
                return true;
            }
        }
        return false;
    }

    private static boolean serverTailContainsReply(List<Message> serverList, String inlineReply) {
        String targetNorm = normalizeForMatch(inlineReply);
        if (targetNorm.isEmpty()) return false;
        int start = Math.max(0, serverList.size() - 4);
        for (int i = start; i < serverList.size(); i++) {
            Message m = serverList.get(i);
            if ("assistant".equals(m.role) && targetNorm.equals(normalizeForMatch(m.text))) {
                return true;
            }
        }
        return false;
    }

    static String normalizeForMatch(String text) {
        if (text == null) return "";
        return text.replace("\r\n", "\n").trim();
    }
}
