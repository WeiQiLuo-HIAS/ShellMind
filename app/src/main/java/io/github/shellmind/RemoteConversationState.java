package io.github.shellmind;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static io.github.shellmind.RemoteCodexChat.*;

/** Only the current activity keeps drafts in memory by default; optional persistence keeps unconfirmed optimistic turns and drafts across restarts. */
final class RemoteConversationState {

    static final long POLL_FAST_MS = 2500L;
    static final long POLL_IDLE_MS = 6500L;
    static final long FAST_POLL_MAX_WINDOW_MS = 600_000L;
    static final long STALE_FAILED_PRUNE_MS = 30L * 60L * 1000L;
    static final long STALE_FAILED_WITH_NEWER_ACTIVITY_MS = 5L * 60L * 1000L;
    static final long STALE_UNCERTAIN_WITH_NEWER_ACTIVITY_MS = 2L * 60L * 1000L;
    static final long STALE_SENT_THINKING_SUPERSEDED_MS = 2L * 60L * 1000L;
    static final long STALE_SENT_THINKING_IDLE_MS = FAST_POLL_MAX_WINDOW_MS;
    static final long STALE_SENT_THINKING_HARD_UNMATCHED_MS = 15L * 60L * 1000L;
    static final long ZOMBIE_OPTIMISTIC_MAX_AGE_MS = 24L * 3600L * 1000L;
    static final int MESSAGE_CACHE_MAX_SESSIONS = 8;
    static final int PERSISTED_PAGE_CACHE_MAX_SESSIONS = 12;
    private static final int PERSISTED_PAGE_MAX_MESSAGES = 40;
    private static final int MAX_OPTIMISTIC_PER_SESSION = 30;
    private static final String PERSIST_KEY_SNAPSHOT = "remote_conv_state_v1";
    private static final String PERSIST_KEY_PAGE_CACHE = "remote_conv_page_cache_v1";

    interface PersistenceStore {
        String get(String key);
        void put(String key, String value);
    }

    static final class CachedSessionSnapshot {
        final List<Message> messages;
        final int scrollY;
        final long lastLoadedMs;

        CachedSessionSnapshot(List<Message> messages, int scrollY, long lastLoadedMs) {
            this.messages = messages == null || messages.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(messages));
            this.scrollY = Math.max(0, scrollY);
            this.lastLoadedMs = Math.max(0L, lastLoadedMs);
        }
    }

    enum OptimisticStatus {
        SENDING,
        SENT_THINKING,
        REPLIED,
        ENDED,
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
        boolean serverReplySignaled;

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
            this.serverReplySignaled = false;
        }

        JSONObject toPersistJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("localId", localId);
                o.put("targetKey", targetKey);
                o.put("requestId", requestId);
                o.put("deliveryId", deliveryId);
                o.put("text", text);
                o.put("baselineServerCount", baselineServerCount);
                o.put("baselineLastServerId", baselineLastServerId);
                o.put("hasMaterials", hasMaterials);
                o.put("createdAtMs", createdAtMs);
                o.put("sentAtMs", sentAtMs);
                o.put("status", status != null ? status.name() : OptimisticStatus.UNCERTAIN.name());
                o.put("errorDetail", errorDetail);
                o.put("inlineReply", inlineReply);
                o.put("matchedServerUser", matchedServerUser);
                o.put("matchedServerMessageId", matchedServerMessageId);
                o.put("serverReplySignaled", serverReplySignaled);
                if (attachments != null && !attachments.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (Attachment a : attachments) {
                        if (a == null) continue;
                        JSONObject ao = new JSONObject();
                        ao.put("attachmentId", a.attachmentId);
                        ao.put("name", a.name);
                        ao.put("kind", a.kind);
                        ao.put("mimeType", a.mimeType);
                        ao.put("sizeBytes", a.sizeBytes);
                        ao.put("mediaToken", a.mediaToken);
                        ao.put("sha256", a.sha256);
                        ao.put("localPath", a.localPath);
                        ao.put("remoteUrl", a.remoteUrl);
                        arr.put(ao);
                    }
                    o.put("attachments", arr);
                }
            } catch (Throwable ignored) {}
            return o;
        }

        static OptimisticTurn fromPersistJson(JSONObject o) {
            if (o == null) return null;
            String localId = cleanText(o.optString("localId", ""));
            String targetKey = o.optString("targetKey", "");
            if (localId.isEmpty() || targetKey.isEmpty()) return null;
            List<Attachment> atts = new ArrayList<>();
            JSONArray arr = o.optJSONArray("attachments");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                Attachment a = Attachment.fromJson(arr.optJSONObject(i));
                if (a != null) atts.add(a);
            }
            OptimisticTurn turn = new OptimisticTurn(
                    localId,
                    targetKey,
                    o.optString("requestId", ""),
                    o.optString("text", ""),
                    atts,
                    o.optInt("baselineServerCount", 0),
                    o.optString("baselineLastServerId", ""),
                    o.optBoolean("hasMaterials", false),
                    o.optLong("createdAtMs", 0L)
            );
            turn.deliveryId = cleanText(o.optString("deliveryId", ""));
            turn.sentAtMs = Math.max(0L, o.optLong("sentAtMs", 0L));
            turn.errorDetail = cleanText(o.optString("errorDetail", ""));
            turn.inlineReply = o.optString("inlineReply", "");
            turn.matchedServerUser = o.optBoolean("matchedServerUser", false);
            turn.matchedServerMessageId = cleanText(o.optString("matchedServerMessageId", ""));
            turn.serverReplySignaled = o.optBoolean("serverReplySignaled", false);
            String rawStatus = cleanText(o.optString("status", ""));
            OptimisticStatus parsed;
            try {
                parsed = OptimisticStatus.valueOf(rawStatus);
            } catch (Throwable ignored) {
                parsed = OptimisticStatus.UNCERTAIN;
            }
            // 进程重启后尚未收到发送回包的 SENDING 回合转为 UNCERTAIN，提醒核对而非永久卡在发送中
            if (parsed == OptimisticStatus.SENDING) {
                turn.status = OptimisticStatus.UNCERTAIN;
                if (turn.errorDetail.isEmpty()) {
                    turn.errorDetail = "上次发送状态待核实 · 点此核对";
                }
            } else {
                turn.status = parsed;
            }
            return turn;
        }

        String statusBadgeText() {
            switch (status) {
                case SENDING:
                    return !progressText.isEmpty() ? progressText : "发送中…";
                case SENT_THINKING:
                    return "已送达 · 思考中";
                case REPLIED:
                    return (inlineReply.isEmpty() && !progressText.isEmpty()) ? progressText : "已回复";
                case ENDED:
                    return !errorDetail.isEmpty() ? errorDetail : "本轮未继续";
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
        final Message collapsedCommentary;
        final boolean commentaryAlmostIdentical;

        private DisplayItem(
                Message message,
                OptimisticTurn optimistic,
                boolean fromServer,
                Message collapsedCommentary,
                boolean commentaryAlmostIdentical
        ) {
            this.message = message;
            this.optimistic = optimistic;
            this.fromServer = fromServer;
            this.collapsedCommentary = collapsedCommentary;
            this.commentaryAlmostIdentical = commentaryAlmostIdentical;
        }

        static DisplayItem server(Message msg, OptimisticTurn linked) {
            return new DisplayItem(msg, linked, true, null, false);
        }

        static DisplayItem server(Message msg, OptimisticTurn linked, Message collapsedCommentary, boolean almostIdentical) {
            return new DisplayItem(msg, linked, true, collapsedCommentary, almostIdentical);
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
            return new DisplayItem(msg, turn, false, null, false);
        }

        static DisplayItem inlineAssistantReply(OptimisticTurn turn, String hostName) {
            Message msg = new Message(
                    turn.localId + ":reply",
                    "assistant",
                    "final_answer",
                    turn.inlineReply,
                    hostName
            );
            return new DisplayItem(msg, turn, false, null, false);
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
    private final Map<String, Boolean> hostBusyByTarget = new HashMap<>();
    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, CachedSessionSnapshot> messageCacheLru =
            new LinkedHashMap<String, CachedSessionSnapshot>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedSessionSnapshot> eldest) {
                    return size() > MESSAGE_CACHE_MAX_SESSIONS;
                }
            };
    private final LinkedHashMap<String, CachedSessionSnapshot> persistedPageCacheLru =
            new LinkedHashMap<String, CachedSessionSnapshot>(20, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedSessionSnapshot> eldest) {
                    return size() > PERSISTED_PAGE_CACHE_MAX_SESSIONS;
                }
            };
    private PersistenceStore persistenceStore;
    private boolean disposed;

    RemoteConversationState() {
        this((PersistenceStore) null);
    }

    RemoteConversationState(SharedPreferences prefs) {
        this(prefs != null ? wrapPrefs(prefs) : null);
    }

    RemoteConversationState(PersistenceStore store) {
        if (store != null) {
            attachPersistence(store);
        }
    }

    void attachPersistence(SharedPreferences prefs) {
        attachPersistence(prefs != null ? wrapPrefs(prefs) : null);
    }

    void attachPersistence(PersistenceStore store) {
        this.persistenceStore = store;
        if (store != null) {
            restoreFromPersistence();
        }
    }

    private static PersistenceStore wrapPrefs(SharedPreferences prefs) {
        return new PersistenceStore() {
            @Override
            public String get(String key) {
                return prefs.getString(key, "");
            }

            @Override
            public void put(String key, String value) {
                prefs.edit().putString(key, value).apply();
            }
        };
    }

    // ================= 内存热缓存 LRU（最近 8 个会话） =================

    void putCachedMessages(String targetKey, List<Message> list) {
        putCachedMessagesAt(targetKey, list, System.currentTimeMillis());
    }

    /**
     * 手机端新建电脑 AI 会话成功后，立即将开场白（以及若服务端同步返回的 reply）写入会话缓存，
     * 使用 pendingSync=true 确保进入会话秒见首句，且服务端正式历史拉回时平滑替换零重影。
     */
    void seedCreatedDesktopSession(CreatedDesktopSession created, String initialPrompt) {
        if (created == null || created.target == null || !created.target.ready()) return;
        Target target = created.target;
        String prompt = initialPrompt == null ? "" : initialPrompt.trim();
        String seedBase = !created.requestId.isEmpty() ? created.requestId : UUID.randomUUID().toString();
        List<Message> seeded = new ArrayList<>(2);
        if (!prompt.isEmpty()) {
            seeded.add(new Message(
                    "created-u-" + seedBase,
                    "user",
                    "user",
                    prompt,
                    target.hostName(),
                    created.requestId,
                    created.deliveryId,
                    Collections.emptyList(),
                    true,
                    null));
        }
        if (!created.reply.isEmpty()) {
            seeded.add(new Message(
                    "created-a-" + seedBase,
                    "assistant",
                    "final_answer",
                    created.reply,
                    target.hostName(),
                    created.requestId,
                    created.deliveryId,
                    Collections.emptyList(),
                    true,
                    null));
        }
        if (!seeded.isEmpty()) {
            putCachedMessages(target.key(), seeded);
        }
        if (!created.completed && created.reply.isEmpty()) {
            setHostBusy(target, true);
            if (!prompt.isEmpty()) {
                OptimisticTurn turn = beginOptimistic(
                        target, created.requestId, prompt, Collections.emptyList(), 0, "", false);
                markOptimisticSent(target, turn.localId, created.requestId, created.deliveryId, false, "");
            }
        } else {
            setHostBusy(target, false);
        }
    }

    void putCachedMessagesAt(String targetKey, List<Message> list, long nowMs) {
        if (targetKey == null || targetKey.isEmpty()) return;
        long ts = nowMs > 0L ? nowMs : System.currentTimeMillis();
        boolean shouldPersistPage = false;
        synchronized (cacheLock) {
            CachedSessionSnapshot prev = messageCacheLru.get(targetKey);
            int scrollY = prev != null ? prev.scrollY : 0;
            CachedSessionSnapshot snap = new CachedSessionSnapshot(list, scrollY, ts);
            messageCacheLru.put(targetKey, snap);
            if (list != null && !list.isEmpty()) {
                List<Message> tail = list.size() > PERSISTED_PAGE_MAX_MESSAGES
                        ? list.subList(list.size() - PERSISTED_PAGE_MAX_MESSAGES, list.size())
                        : list;
                persistedPageCacheLru.put(targetKey, new CachedSessionSnapshot(tail, scrollY, ts));
                shouldPersistPage = true;
            }
        }
        if (shouldPersistPage) {
            persistPageCache();
        }
    }

    List<Message> getPersistedPageMessages(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return Collections.emptyList();
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = persistedPageCacheLru.get(targetKey);
            return snap != null ? snap.messages : Collections.emptyList();
        }
    }

    boolean hasPersistedPageMessages(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return false;
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = persistedPageCacheLru.get(targetKey);
            return snap != null && !snap.messages.isEmpty();
        }
    }

    int persistedPageCacheCount() {
        synchronized (cacheLock) {
            return persistedPageCacheLru.size();
        }
    }

    /** 优先命中内存热缓存，未命中时自动读取本地持久化最近一页缓存并回填，保证二次进入 0ms 秒开。 */
    List<Message> getBestCachedMessages(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return Collections.emptyList();
        synchronized (cacheLock) {
            CachedSessionSnapshot mem = messageCacheLru.get(targetKey);
            if (mem != null && !mem.messages.isEmpty()) {
                return mem.messages;
            }
            CachedSessionSnapshot disk = persistedPageCacheLru.get(targetKey);
            if (disk != null && !disk.messages.isEmpty()) {
                messageCacheLru.put(targetKey, disk);
                return disk.messages;
            }
            return Collections.emptyList();
        }
    }

    List<Message> getCachedMessages(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return Collections.emptyList();
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = messageCacheLru.get(targetKey);
            return snap != null ? snap.messages : Collections.emptyList();
        }
    }

    boolean hasCachedMessages(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return false;
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = messageCacheLru.get(targetKey);
            return snap != null && snap.lastLoadedMs > 0L;
        }
    }

    long getCachedMessagesLoadedAtMs(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return 0L;
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = messageCacheLru.get(targetKey);
            return snap != null ? snap.lastLoadedMs : 0L;
        }
    }

    void saveScrollY(String targetKey, int y) {
        if (targetKey == null || targetKey.isEmpty()) return;
        int safeY = Math.max(0, y);
        synchronized (cacheLock) {
            CachedSessionSnapshot prev = messageCacheLru.get(targetKey);
            List<Message> msgs = prev != null ? prev.messages : Collections.emptyList();
            long loadedAt = prev != null ? prev.lastLoadedMs : 0L;
            messageCacheLru.put(targetKey, new CachedSessionSnapshot(msgs, safeY, loadedAt));
        }
    }

    int getScrollY(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return 0;
        synchronized (cacheLock) {
            CachedSessionSnapshot snap = messageCacheLru.get(targetKey);
            return snap != null ? snap.scrollY : 0;
        }
    }

    void clearMessageCache() {
        synchronized (cacheLock) {
            messageCacheLru.clear();
            persistedPageCacheLru.clear();
        }
        persistPageCache();
    }

    int cachedSessionCount() {
        synchronized (cacheLock) {
            return messageCacheLru.size();
        }
    }

    void setHostBusy(Target target, boolean busy) {
        if (target == null) return;
        if (busy) hostBusyByTarget.put(target.key(), true);
        else hostBusyByTarget.remove(target.key());
    }

    boolean isHostBusy(Target target) {
        return target != null && Boolean.TRUE.equals(hostBusyByTarget.get(target.key()));
    }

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
        persistState();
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
        persistState();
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
        persistState();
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
        persistState();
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
            persistState();
        }
    }

    void updateOptimisticAttachments(Target target, String localId, List<Attachment> persisted) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn != null && persisted != null && !persisted.isEmpty()) {
            turn.attachments = Collections.unmodifiableList(new ArrayList<>(persisted));
            persistState();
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
        persistState();
    }

    void markOptimisticUncertain(Target target, String localId, String requestId, String detail) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        String cleanReq = cleanText(requestId);
        if (!cleanReq.isEmpty()) turn.requestId = cleanReq;
        turn.progressText = "";
        turn.errorDetail = cleanText(detail);
        turn.status = OptimisticStatus.UNCERTAIN;
        persistState();
    }

    void markOptimisticEnded(
            Target target,
            String localId,
            String requestId,
            String deliveryId,
            String detailText
    ) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        String cleanReq = cleanText(requestId);
        String cleanDel = cleanText(deliveryId);
        if (!cleanReq.isEmpty()) turn.requestId = cleanReq;
        if (!cleanDel.isEmpty()) turn.deliveryId = cleanDel;
        turn.progressText = "";
        turn.errorDetail = sanitizeStatusText(detailText);
        turn.status = OptimisticStatus.ENDED;
        setHostBusy(target, false);
        persistState();
    }

    void markOptimisticFailed(Target target, String localId, String detail) {
        OptimisticTurn turn = findOptimistic(target, localId);
        if (turn == null) return;
        turn.progressText = "";
        turn.errorDetail = cleanText(detail);
        turn.status = OptimisticStatus.FAILED;
        persistState();
    }

    void applyReceiptUpdate(Target target, Receipt receipt) {
        if (target == null || receipt == null || receipt.requestId.isEmpty()) return;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null) return;
        boolean changed = false;
        for (OptimisticTurn turn : list) {
            if (receipt.requestId.equals(turn.requestId)
                    || (!receipt.deliveryId.isEmpty() && receipt.deliveryId.equals(turn.deliveryId))) {
                if (!receipt.deliveryId.isEmpty()) turn.deliveryId = receipt.deliveryId;
                if (receipt.completed || "completed_no_reply".equals(receipt.state) || "done".equals(receipt.state)) {
                    turn.status = OptimisticStatus.REPLIED;
                    turn.serverReplySignaled = true;
                    if (!receipt.reply.isEmpty()) {
                        turn.inlineReply = receipt.reply;
                        turn.progressText = "";
                    } else {
                        turn.progressText = "本轮已结束";
                    }
                    setHostBusy(target, false);
                } else if ("failed".equals(receipt.state) || "rejected".equals(receipt.state)) {
                    boolean delivered = !receipt.deliveryId.isEmpty() || !turn.deliveryId.isEmpty();
                    turn.progressText = "";
                    turn.status = delivered ? OptimisticStatus.ENDED : OptimisticStatus.FAILED;
                    turn.errorDetail = receipt.title();
                    setHostBusy(target, false);
                } else if (receipt.accepted() && turn.status != OptimisticStatus.REPLIED
                        && turn.status != OptimisticStatus.ENDED) {
                    turn.status = OptimisticStatus.SENT_THINKING;
                    if (turn.sentAtMs == 0L) turn.sentAtMs = System.currentTimeMillis();
                }
                changed = true;
                break;
            }
        }
        if (changed) persistState();
    }

    /**
     * 接入服务端实时 session.updated / session.reply_ready 推送：
     * - 精确按 deliveryId / requestId 推进匹配乐观回合，并联动 hostBusy 态；
     * - 避免长耗时任务在 180s 后被提前退出快轮询，也避免误判未回复消息为 REPLIED。
     */
    boolean applySessionUpdate(Target target, String deliveryId, String requestId, String state) {
        if (target == null) return false;
        String cleanDel = cleanText(deliveryId);
        String cleanReq = cleanText(requestId);
        String normState = cleanText(state).toLowerCase(Locale.ROOT);
        boolean isBusyState = normState.contains("running") || normState.contains("working")
                || normState.contains("thinking") || normState.contains("in_progress")
                || "queued".equals(normState) || "accepted".equals(normState)
                || "delivered".equals(normState) || "acknowledged".equals(normState);
        boolean isRepliedState = "replied".equals(normState) || "completed".equals(normState)
                || "reply_ready".equals(normState) || "done".equals(normState)
                || "completed_no_reply".equals(normState);
        boolean isNoReplyTerminal = "completed_no_reply".equals(normState) || "done".equals(normState);
        boolean isFailedState = "failed".equals(normState) || "rejected".equals(normState)
                || "error".equals(normState);

        if (isBusyState) {
            setHostBusy(target, true);
        } else if (isRepliedState || isFailedState || "idle".equals(normState)) {
            setHostBusy(target, false);
        }

        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null || list.isEmpty()) return isBusyState || isRepliedState || isFailedState;
        boolean matched = false;
        for (OptimisticTurn turn : list) {
            boolean delMatch = !cleanDel.isEmpty() && cleanDel.equals(turn.deliveryId);
            boolean reqMatch = !cleanReq.isEmpty() && cleanReq.equals(turn.requestId);
            if (!delMatch && !reqMatch) continue;
            matched = true;
            if (!cleanDel.isEmpty() && turn.deliveryId.isEmpty()) turn.deliveryId = cleanDel;
            if (isRepliedState) {
                if (turn.status != OptimisticStatus.ENDED) {
                    turn.serverReplySignaled = true;
                    if (isNoReplyTerminal && turn.status == OptimisticStatus.SENT_THINKING) {
                        turn.status = OptimisticStatus.REPLIED;
                        if (turn.progressText.isEmpty()) turn.progressText = "本轮已结束";
                    }
                }
            } else if (isFailedState) {
                boolean delivered = !turn.deliveryId.isEmpty() || !cleanDel.isEmpty();
                turn.progressText = "";
                turn.status = delivered ? OptimisticStatus.ENDED : OptimisticStatus.FAILED;
                if (turn.errorDetail.isEmpty()) {
                    turn.errorDetail = delivered ? "原对话未能完成这次处理" : "电脑未能完成这次请求";
                }
            } else if (isBusyState && turn.status != OptimisticStatus.REPLIED
                    && turn.status != OptimisticStatus.ENDED) {
                turn.status = OptimisticStatus.SENT_THINKING;
                if (turn.sentAtMs == 0L) turn.sentAtMs = System.currentTimeMillis();
            }
            break;
        }
        if (matched) persistState();
        return matched;
    }

    boolean removeOptimistic(Target target, String localId) {
        if (target == null || localId == null) return false;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null) return false;
        boolean removed = list.removeIf(t -> localId.equals(t.localId));
        if (removed) persistState();
        return removed;
    }

    /**
     * 手动删除一条发送失败或待核实的本地乐观气泡：立即从内存队列与磁盘持久化状态中清除。
     */
    boolean dismissFailedOptimistic(Target target, String localId) {
        boolean removed = removeOptimistic(target, localId);
        if (target != null && !hasActiveUncertainTurn(target)) {
            uncertain(target, false);
        }
        return removed;
    }

    boolean hasActiveUncertainTurn(Target target) {
        if (target == null) return false;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null || list.isEmpty()) return false;
        for (OptimisticTurn turn : list) {
            if (turn != null && turn.status == OptimisticStatus.UNCERTAIN && !turn.matchedServerUser) {
                return true;
            }
        }
        return false;
    }

    static boolean hasNewerUserOrFinalReplyAfterTurn(List<Message> serverList, OptimisticTurn turn) {
        if (serverList == null || serverList.isEmpty() || turn == null) return false;
        int startIdx;
        if (!turn.baselineLastServerId.isEmpty() && findExactBaselineAnchorIndex(serverList, turn) < 0) {
            // 原发送基线消息已被后续更长的历史顶出当前最新页，当前页内容均晚于原基线
            startIdx = 0;
        } else {
            startIdx = resolveBaselineStartIndex(serverList, turn);
        }
        if (startIdx >= serverList.size()) return false;
        for (int i = startIdx; i < serverList.size(); i++) {
            Message m = serverList.get(i);
            if (m == null) continue;
            if ("user".equals(m.role) || ("assistant".equals(m.role) && "final_answer".equals(m.phase))) {
                return true;
            }
        }
        return false;
    }

    private static final Predicate<String> DEFAULT_LOCAL_FILE_EXISTS = path -> {
        if (path == null || path.trim().isEmpty()) return false;
        try {
            File f = new File(path.trim());
            return f.isFile() && f.length() > 0L;
        } catch (Throwable ignored) {
            return false;
        }
    };

    static boolean hasNewerServerActivityAfterTurn(List<Message> serverList, OptimisticTurn turn) {
        if (serverList == null || serverList.isEmpty() || turn == null) return false;
        if (!turn.baselineLastServerId.isEmpty()) {
            int anchorIdx = findExactBaselineAnchorIndex(serverList, turn);
            if (anchorIdx >= 0) {
                return anchorIdx < serverList.size() - 1;
            }
            // 原发送基线消息已被更新的服务端历史顶出当前最新窗口
            return true;
        }
        return serverList.size() > turn.baselineServerCount;
    }

    static boolean areLocalMaterialAttachmentsExpired(OptimisticTurn turn, Predicate<String> fileExistsCheck) {
        if (turn == null || !turn.hasMaterials) return false;
        Predicate<String> check = fileExistsCheck != null ? fileExistsCheck : DEFAULT_LOCAL_FILE_EXISTS;
        if (turn.attachments == null || turn.attachments.isEmpty()) {
            return true;
        }
        for (Attachment att : turn.attachments) {
            if (att != null && att.localPath != null && !att.localPath.trim().isEmpty()
                    && check.test(att.localPath.trim())) {
                return false;
            }
        }
        return true;
    }

    int pruneStaleFailedTurns(Target target, List<Message> serverList, long nowMs) {
        return pruneStaleFailedTurns(target, serverList, nowMs, DEFAULT_LOCAL_FILE_EXISTS);
    }

    /**
     * 自动清理陈旧、已无法重试、已滑出最新页或已被后续新对话取代的本地乐观气泡：
     * 1. 已匹配过服务端历史但在最新非空页中已滚出（matchedServerUser 且未命中）：非 FAILED 立即清理，禁止翻页复活；
     * 2. SENT_THINKING / SENDING：基线已滚出最新页（>=2 分钟或宿主空闲）、或 >=2 分钟且有新对话且宿主空闲、
     *    或距送达 >=10 分钟且宿主空闲（与顶栏空闲判据对齐）、或超过 24 小时僵尸气泡；
     * 3. REPLIED / ENDED：滚出最新页、被新对话取代、已无待展示内联回复或超过 10 分钟空闲即清理；
     * 4. UNCERTAIN：距今 >=2 分钟且有更新服务端活动/滚出最新页，或超过 24 小时僵尸气泡；
     * 5. FAILED：距今 >=30 分钟且有更新服务端活动，或本地附件已失效且草稿箱未附着新文件，或超过 24 小时僵尸气泡；
     * 刚刚发出/失败/待确认的新鲜气泡仍完整保留，保证 0 闪烁与一键重试。
     */
    int pruneStaleFailedTurns(
            Target target,
            List<Message> serverList,
            long nowMs,
            Predicate<String> fileExistsCheck
    ) {
        return pruneStaleUnmatchedTurns(target, serverList, Collections.emptySet(), false, nowMs, fileExistsCheck);
    }

    private int pruneStaleUnmatchedTurns(
            Target target,
            List<Message> serverList,
            Set<String> matchedTurnIds,
            boolean matchingEvaluated,
            long nowMs,
            Predicate<String> fileExistsCheck
    ) {
        if (target == null) return 0;
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null || list.isEmpty()) return 0;
        boolean draftAttached = attached(target);
        boolean hostBusy = isHostBusy(target);
        boolean hasServerWindow = serverList != null && !serverList.isEmpty();
        long newestOptimisticCreatedAtMs = 0L;
        for (OptimisticTurn t : list) {
            if (t != null && t.createdAtMs > newestOptimisticCreatedAtMs) {
                newestOptimisticCreatedAtMs = t.createdAtMs;
            }
        }
        int pruned = 0;
        Iterator<OptimisticTurn> it = list.iterator();
        while (it.hasNext()) {
            OptimisticTurn turn = it.next();
            if (turn == null) continue;
            if (matchedTurnIds != null && matchedTurnIds.contains(turn.localId)) continue;
            long ageMs = (nowMs > 0L && turn.createdAtMs > 0L && nowMs >= turn.createdAtMs)
                    ? (nowMs - turn.createdAtMs)
                    : 0L;
            long refMs = turn.sentAtMs > 0L ? turn.sentAtMs : turn.createdAtMs;
            long idleAgeMs = (nowMs > 0L && refMs > 0L && nowMs >= refMs)
                    ? (nowMs - refMs)
                    : ageMs;
            boolean zombie = ageMs >= ZOMBIE_OPTIMISTIC_MAX_AGE_MS;
            boolean newerServer = hasNewerServerActivityAfterTurn(serverList, turn);
            boolean newerConversation = hasNewerUserOrFinalReplyAfterTurn(serverList, turn);
            boolean hasNewerOptimistic = turn.createdAtMs > 0L
                    && newestOptimisticCreatedAtMs > turn.createdAtMs + 5_000L;
            boolean baselineRolledOut = hasServerWindow
                    && !turn.baselineLastServerId.isEmpty()
                    && findExactBaselineAnchorIndex(serverList, turn) < 0;
            boolean expiredAttachments = !draftAttached
                    && areLocalMaterialAttachmentsExpired(turn, fileExistsCheck);

            boolean shouldPrune = false;
            if (matchingEvaluated && hasServerWindow && turn.matchedServerUser
                    && turn.status != OptimisticStatus.FAILED) {
                shouldPrune = true;
            } else if (turn.status == OptimisticStatus.FAILED) {
                boolean staleWithNewerMessages = ageMs >= STALE_FAILED_PRUNE_MS && newerServer;
                shouldPrune = staleWithNewerMessages || expiredAttachments || zombie;
            } else if (turn.status == OptimisticStatus.UNCERTAIN) {
                boolean supersededUncertain = ageMs >= STALE_UNCERTAIN_WITH_NEWER_ACTIVITY_MS
                        && (newerConversation || newerServer || baselineRolledOut || hasNewerOptimistic);
                shouldPrune = supersededUncertain || zombie;
            } else if (turn.status == OptimisticStatus.REPLIED) {
                shouldPrune = (hasServerWindow && (turn.inlineReply.isEmpty()
                        || ageMs >= STALE_SENT_THINKING_SUPERSEDED_MS
                        || newerServer
                        || baselineRolledOut)) || zombie;
            } else if (turn.status == OptimisticStatus.ENDED) {
                boolean supersededEnded = ageMs >= STALE_SENT_THINKING_SUPERSEDED_MS
                        && (newerConversation || newerServer || hasNewerOptimistic);
                shouldPrune = baselineRolledOut || supersededEnded
                        || idleAgeMs >= STALE_SENT_THINKING_IDLE_MS || zombie;
            } else if (turn.status == OptimisticStatus.SENDING || turn.status == OptimisticStatus.SENT_THINKING) {
                // 不受 hostBusy 阻挡：当前宿主正在忙最新消息绝不能保活几分钟或几小时前的未匹配老幽灵气泡
                boolean rolledOutStale = baselineRolledOut
                        && (ageMs >= STALE_SENT_THINKING_SUPERSEDED_MS || !hostBusy || newerServer || hasNewerOptimistic);
                boolean supersededThinking = ageMs >= STALE_SENT_THINKING_SUPERSEDED_MS
                        && (newerConversation || newerServer || hasNewerOptimistic);
                boolean idleExpired = idleAgeMs >= STALE_SENT_THINKING_IDLE_MS && !hostBusy;
                boolean hardUnmatchedExpired = idleAgeMs >= STALE_SENT_THINKING_HARD_UNMATCHED_MS;
                shouldPrune = rolledOutStale || supersededThinking || idleExpired || hardUnmatchedExpired || zombie;
            }
            if (shouldPrune) {
                it.remove();
                pruned++;
            }
        }
        if (pruned > 0) {
            if (!hasActiveUncertainTurn(target)) {
                uncertain(target, false);
            }
            persistState();
        }
        return pruned;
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
        boolean hostBusy = isHostBusy(target);
        List<OptimisticTurn> list = optimisticByTarget.get(target.key());
        if (list == null || list.isEmpty()) return false;
        for (OptimisticTurn turn : list) {
            if (turn.status == OptimisticStatus.SENT_THINKING) {
                long ref = turn.sentAtMs > 0L ? turn.sentAtMs : turn.createdAtMs;
                long elapsed = (nowMs > 0L && ref > 0L && nowMs >= ref) ? (nowMs - ref) : 0L;
                if (!turn.matchedServerUser && elapsed >= STALE_SENT_THINKING_HARD_UNMATCHED_MS) {
                    continue;
                }
                if (hostBusy || (elapsed <= FAST_POLL_MAX_WINDOW_MS)) {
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
        List<Message> sanitizedIncoming = collapseSamePagePendingDuplicates(incoming);
        Set<String> incomingIds = new HashSet<>();
        for (Message raw : sanitizedIncoming) {
            if (raw != null && !raw.id.isEmpty()) {
                incomingIds.add(raw.id);
            }
        }

        // 1. 找出本次最新页覆盖窗口起点（store 中第一个在 incoming 里出现的非 pendingSync 锚点）
        List<String> existingKeys = new ArrayList<>(store.keySet());
        int windowAnchorIdx = -1;
        for (int i = 0; i < existingKeys.size(); i++) {
            String key = existingKeys.get(i);
            Message old = store.get(key);
            if (old != null && !old.pendingSync && incomingIds.contains(key)) {
                windowAnchorIdx = i;
                break;
            }
        }

        // 2. 驱逐已被服务端最新页毕业替换的待同步占位气泡（100% 保留用户真连发的独立原生 ID）
        List<Message> graduatedProvisionals = new ArrayList<>();
        for (int i = 0; i < existingKeys.size(); i++) {
            String key = existingKeys.get(i);
            Message old = store.get(key);
            if (old == null || incomingIds.contains(key)) continue;
            boolean explicitPending = old.pendingSync;
            boolean legacyWindowProvisional = !explicitPending
                    && windowAnchorIdx >= 0
                    && i > windowAnchorIdx
                    && "user".equals(old.role)
                    && hasMatchingNewNativeUser(old, sanitizedIncoming, store);
            if (explicitPending || legacyWindowProvisional) {
                graduatedProvisionals.add(old);
                store.remove(key);
                changed = true;
            }
        }

        boolean[] usedGraduated = new boolean[graduatedProvisionals.size()];
        for (Message raw : sanitizedIncoming) {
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
                if (!next.pendingSync && "user".equals(next.role) && !graduatedProvisionals.isEmpty()) {
                    Message inherited = consumeMatchingGraduated(next, graduatedProvisionals, usedGraduated);
                    if (inherited != null) {
                        next = next.withInheritedReceipt(inherited.requestId, inherited.deliveryId, inherited.attachments);
                    }
                }
                changed = true;
            }
            store.put(next.id, next);
        }
        return changed;
    }

    /**
     * 消化服务端同一页内同时下发的 pendingSync 占位用户消息与正式落盘原生用户消息
     * （例如前者无时间前缀、后者带「来自手机 · 2026-04-12 14:35」时间前缀），彻底根除双绿气泡。
     */
    static List<Message> collapseSamePagePendingDuplicates(List<Message> incoming) {
        if (incoming == null || incoming.size() < 2) {
            return incoming == null ? Collections.emptyList() : incoming;
        }
        List<Message> nativeUsers = new ArrayList<>();
        for (Message m : incoming) {
            if (m != null && !m.pendingSync && "user".equals(m.role)) {
                nativeUsers.add(m);
            }
        }
        if (nativeUsers.isEmpty()) {
            return incoming;
        }
        Map<String, Message> inheritedByNativeId = new HashMap<>();
        Set<Integer> dropIndices = new HashSet<>();
        for (int i = 0; i < incoming.size(); i++) {
            Message cand = incoming.get(i);
            if (cand == null || !cand.pendingSync || !"user".equals(cand.role)) continue;
            for (Message nativeMsg : nativeUsers) {
                if (matchesProvisionalToNative(cand, nativeMsg)) {
                    dropIndices.add(i);
                    Message prevMerged = inheritedByNativeId.getOrDefault(nativeMsg.id, nativeMsg);
                    inheritedByNativeId.put(
                            nativeMsg.id,
                            prevMerged.withInheritedReceipt(cand.requestId, cand.deliveryId, cand.attachments));
                    break;
                }
            }
        }
        if (dropIndices.isEmpty()) {
            return incoming;
        }
        List<Message> out = new ArrayList<>(incoming.size() - dropIndices.size());
        for (int i = 0; i < incoming.size(); i++) {
            if (dropIndices.contains(i)) continue;
            Message m = incoming.get(i);
            if (m != null && !m.id.isEmpty() && inheritedByNativeId.containsKey(m.id)) {
                out.add(inheritedByNativeId.get(m.id));
            } else {
                out.add(m);
            }
        }
        return out;
    }

    private static boolean hasMatchingNewNativeUser(
            Message candidate,
            List<Message> incoming,
            java.util.LinkedHashMap<String, Message> store
    ) {
        if (candidate == null || incoming == null) return false;
        for (Message raw : incoming) {
            if (raw == null || raw.id.isEmpty() || raw.pendingSync || !"user".equals(raw.role)) continue;
            if (store.containsKey(raw.id)) continue;
            if (matchesProvisionalToNative(candidate, raw)) return true;
        }
        return false;
    }

    private static Message consumeMatchingGraduated(
            Message nativeMsg,
            List<Message> graduated,
            boolean[] used
    ) {
        for (int i = 0; i < graduated.size(); i++) {
            if (used[i]) continue;
            Message prev = graduated.get(i);
            if (matchesProvisionalToNative(prev, nativeMsg)) {
                used[i] = true;
                return prev;
            }
        }
        return null;
    }

    private static boolean matchesProvisionalToNative(Message provisional, Message nativeMsg) {
        if (provisional == null || nativeMsg == null) return false;
        if (!"user".equals(provisional.role) || !"user".equals(nativeMsg.role)) return false;
        if (!provisional.deliveryId.isEmpty() && provisional.deliveryId.equals(nativeMsg.deliveryId)) return true;
        if (!provisional.requestId.isEmpty() && provisional.requestId.equals(nativeMsg.requestId)) return true;
        String provNorm = normalizeForMatch(stripMobileAttachmentNoticeBlock(stripRelayHeaderPrefix(provisional.text)));
        String nativeNorm = normalizeForMatch(stripMobileAttachmentNoticeBlock(stripRelayHeaderPrefix(nativeMsg.text)));
        if (!provNorm.isEmpty() && provNorm.equals(nativeNorm)) return true;
        if (!provNorm.isEmpty() && !nativeNorm.isEmpty()) {
            int minPrefix = Math.min(40, Math.min(provNorm.length(), nativeNorm.length()));
            if (minPrefix >= 12 && (provNorm.startsWith(nativeNorm) || nativeNorm.startsWith(provNorm))) {
                return true;
            }
        }
        Set<String> nativeNoticeNames = extractAttachmentNamesFromNotice(nativeMsg.text);
        if (!provisional.attachments.isEmpty()) {
            if (!nativeMsg.attachments.isEmpty()
                    && provisional.attachments.size() == nativeMsg.attachments.size()) {
                for (Attachment pa : provisional.attachments) {
                    for (Attachment na : nativeMsg.attachments) {
                        if (!pa.name.isEmpty() && pa.name.equalsIgnoreCase(na.name)) return true;
                    }
                }
            }
            if (!nativeNoticeNames.isEmpty()) {
                for (Attachment pa : provisional.attachments) {
                    if (!pa.name.isEmpty() && nativeNoticeNames.contains(pa.name.toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean sameMessageSnapshot(Message a, Message b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (!a.id.equals(b.id) || !a.role.equals(b.role) || !a.phase.equals(b.phase)
                || !a.text.equals(b.text) || !a.deliveryId.equals(b.deliveryId)
                || !a.requestId.equals(b.requestId) || a.pendingSync != b.pendingSync
                || a.attachments.size() != b.attachments.size()) {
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
        List<Message> serverList = collapseSamePagePendingDuplicates(new ArrayList<>(dedupedServer.values()));
        List<OptimisticTurn> turns = target == null
                ? Collections.emptyList()
                : optimisticByTarget.getOrDefault(target.key(), Collections.emptyList());

        Map<Integer, OptimisticTurn> serverIdxToTurn = new HashMap<>();
        Set<String> matchedTurnIds = new HashSet<>();
        boolean statusChanged = false;

        // 第一轮：按 requestId / deliveryId 精确匹配（覆盖 UNCERTAIN 与客户端超时误标为 FAILED 但服务端已实收的回合）
        for (OptimisticTurn turn : turns) {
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
                    if (!turn.matchedServerUser || !msg.id.equals(turn.matchedServerMessageId)) {
                        turn.matchedServerUser = true;
                        turn.matchedServerMessageId = msg.id;
                        statusChanged = true;
                    }
                    break;
                }
            }
        }

        // 第二轮：对尚未按 ID 命中的乐观回合，在发送基线之后的新用户消息里按正文与附件区块智能匹配
        for (OptimisticTurn turn : turns) {
            if (matchedTurnIds.contains(turn.localId)) continue;
            int startIdx = resolveBaselineStartIndex(serverList, turn);
            if (startIdx >= serverList.size()) continue;
            String turnNorm = normalizeForMatch(stripMobileAttachmentNoticeBlock(turn.text));
            for (int i = startIdx; i < serverList.size(); i++) {
                if (serverIdxToTurn.containsKey(i)) continue;
                Message msg = serverList.get(i);
                if (!"user".equals(msg.role)) continue;
                if (matchesOptimisticMessage(turn, turnNorm, msg)) {
                    serverIdxToTurn.put(i, turn);
                    matchedTurnIds.add(turn.localId);
                    if (!turn.matchedServerUser || !msg.id.equals(turn.matchedServerMessageId)) {
                        turn.matchedServerUser = true;
                        turn.matchedServerMessageId = msg.id;
                        statusChanged = true;
                    }
                    break;
                }
            }
        }

        List<DisplayItem> display = new ArrayList<>(serverList.size() + turns.size());
        boolean anyTurnJustReplied = false;
        for (int i = 0; i < serverList.size(); i++) {
            Message msg = serverList.get(i);
            OptimisticTurn linked = serverIdxToTurn.get(i);
            if (linked != null) {
                if (!linked.attachments.isEmpty()) {
                    msg = msg.withAttachments(linked.attachments);
                }
                if (!linked.requestId.isEmpty() || !linked.deliveryId.isEmpty()) {
                    msg = msg.withInheritedReceipt(linked.requestId, linked.deliveryId, null);
                }
                if (linked.status == OptimisticStatus.SENT_THINKING
                        || linked.status == OptimisticStatus.UNCERTAIN
                        || linked.status == OptimisticStatus.FAILED) {
                    long linkedAgeMs = (nowMs > 0L && linked.createdAtMs > 0L && nowMs >= linked.createdAtMs)
                            ? (nowMs - linked.createdAtMs)
                            : 0L;
                    if (hasAssistantFinalReplyAfter(serverList, i)) {
                        linked.status = OptimisticStatus.REPLIED;
                        linked.errorDetail = "";
                        statusChanged = true;
                        anyTurnJustReplied = true;
                    } else if (linked.status == OptimisticStatus.UNCERTAIN
                            || linked.status == OptimisticStatus.FAILED) {
                        // 超过 10 分钟的旧消息重新与服务端对上号时直接标为历史已落地，绝不再复活成「思考中」
                        linked.status = linkedAgeMs >= STALE_SENT_THINKING_IDLE_MS
                                ? OptimisticStatus.REPLIED
                                : OptimisticStatus.SENT_THINKING;
                        linked.errorDetail = "";
                        statusChanged = true;
                    } else if (linked.status == OptimisticStatus.SENT_THINKING
                            && linkedAgeMs >= STALE_SENT_THINKING_HARD_UNMATCHED_MS
                            && !isHostBusy(target)) {
                        linked.status = OptimisticStatus.REPLIED;
                        statusChanged = true;
                    }
                }
                display.add(DisplayItem.server(msg, linked));
            } else {
                if ("user".equals(msg.role) && attachmentStore != null && target != null) {
                    String cleaned = normalizeForMatch(msg.text);
                    List<Attachment> localAtts = attachmentStore.lookup(
                            target, msg.requestId, msg.deliveryId, cleaned);
                    if (!localAtts.isEmpty()) {
                        msg = msg.withAttachments(localAtts);
                    }
                }
                display.add(DisplayItem.server(msg, null));
            }
        }

        // 先清理未被本次服务端历史认领的陈旧/滚出页乐观气泡，再追加真正待保留的乐观气泡
        if (target != null && !serverList.isEmpty()) {
            pruneStaleUnmatchedTurns(target, serverList, matchedTurnIds, true, nowMs, DEFAULT_LOCAL_FILE_EXISTS);
            turns = optimisticByTarget.getOrDefault(target.key(), Collections.emptyList());
        }
        // 追加尚未在服务端历史中出现的乐观气泡，保证 0 闪烁、不蒸发；
        // 严禁仅因 baselineServerCount 错位把旧历史的 assistant final_answer 误判为新回复！
        String hostName = target != null ? target.hostName() : "";
        for (OptimisticTurn turn : turns) {
            if (matchedTurnIds.contains(turn.localId)) continue;
            if (turn.status == OptimisticStatus.SENT_THINKING) {
                if (hasMatchingAssistantFinalReplyById(serverList, turn)) {
                    turn.status = OptimisticStatus.REPLIED;
                    statusChanged = true;
                    anyTurnJustReplied = true;
                } else if (turn.serverReplySignaled) {
                    int anchorIdx = findExactBaselineAnchorIndex(serverList, turn);
                    if (anchorIdx >= 0 && hasAssistantFinalReplyAfter(serverList, anchorIdx)) {
                        turn.status = OptimisticStatus.REPLIED;
                        statusChanged = true;
                        anyTurnJustReplied = true;
                    }
                }
            }
            display.add(DisplayItem.optimisticUser(turn, hostName));
            if (turn.status == OptimisticStatus.REPLIED && !turn.inlineReply.isEmpty()
                    && !serverTailContainsReply(serverList, turn.inlineReply)) {
                display.add(DisplayItem.inlineAssistantReply(turn, hostName));
            }
        }
        if (anyTurnJustReplied && target != null && !hasPendingSentThinkingTurn(turns)) {
            setHostBusy(target, false);
        }
        if (statusChanged) {
            persistState();
        }

        List<DisplayItem> dedupedDisplay = collapseRedundantCommentaryItems(display);
        boolean thinking = hasThinkingTurnAt(target, nowMs);
        return new MergedTimeline(dedupedDisplay, thinking, thinking);
    }

    private static boolean hasPendingSentThinkingTurn(List<OptimisticTurn> turns) {
        if (turns == null) return false;
        for (OptimisticTurn t : turns) {
            if (t != null && t.status == OptimisticStatus.SENT_THINKING) return true;
        }
        return false;
    }

    /**
     * 消除 Codex 双气泡复读：相邻两条助手消息前一条为 commentary（工作进展）且与紧随其后的
     * final_answer 高度重合时，自动折叠合并为一条正式回复，不让人类读两遍。
     */
    static List<DisplayItem> collapseRedundantCommentaryItems(List<DisplayItem> items) {
        if (items == null || items.size() < 2) {
            return items == null ? Collections.emptyList() : items;
        }
        List<DisplayItem> out = new ArrayList<>(items.size());
        int i = 0;
        while (i < items.size()) {
            DisplayItem cur = items.get(i);
            if (cur != null && i + 1 < items.size()) {
                DisplayItem next = items.get(i + 1);
                if (next != null && cur.fromServer && next.fromServer
                        && isRedundantCommentary(cur.message, next.message)) {
                    double score = commentaryOverlapScore(cur.message, next.message);
                    out.add(DisplayItem.server(next.message, next.optimistic, cur.message, score >= 0.90));
                    i += 2;
                    continue;
                }
            }
            out.add(cur);
            i++;
        }
        return out;
    }

    static boolean isRedundantCommentary(Message commentary, Message finalReply) {
        return commentaryOverlapScore(commentary, finalReply) >= 0.72;
    }

    static double commentaryOverlapScore(Message commentary, Message finalReply) {
        if (commentary == null || finalReply == null) return 0.0;
        if (commentary.isInternalRelay() || finalReply.isInternalRelay()) return 0.0;
        if (!"assistant".equals(commentary.role) || !"commentary".equals(commentary.phase)) return 0.0;
        if (!"assistant".equals(finalReply.role) || !"final_answer".equals(finalReply.phase)) return 0.0;
        if (!commentary.attachments.isEmpty()) return 0.0;
        String cNorm = normalizeForSimilarity(commentary.text);
        String fNorm = normalizeForSimilarity(finalReply.text);
        if (cNorm.isEmpty() || fNorm.isEmpty()) return 0.0;
        if (cNorm.equals(fNorm)) return 1.0;
        int minLen = Math.min(cNorm.length(), fNorm.length());
        int maxLen = Math.max(cNorm.length(), fNorm.length());
        if (minLen >= 10 && (fNorm.contains(cNorm) || cNorm.contains(fNorm))) {
            double ratio = (double) minLen / (double) maxLen;
            if (fNorm.contains(cNorm)) {
                return Math.max(0.92, ratio);
            }
            if (ratio >= 0.55) {
                return Math.max(0.85, ratio);
            }
        }
        if (cNorm.length() < 12 || fNorm.length() < 12) return 0.0;
        Set<String> cBigrams = charBigrams(cNorm);
        Set<String> fBigrams = charBigrams(fNorm);
        if (cBigrams.isEmpty() || fBigrams.isEmpty()) return 0.0;
        int overlap = 0;
        for (String g : cBigrams) {
            if (fBigrams.contains(g)) overlap++;
        }
        // containment：commentary 中有多少比例已经被 final_answer 完整说出
        return (double) overlap / (double) cBigrams.size();
    }

    private static String normalizeForSimilarity(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = MarkdownRenderer.toPlainSummary(raw);
        if (s.isEmpty()) s = raw;
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s`*_#>~|\\-—·•.,，。！？?!:：;；()（）\\[\\]{}\"']+", "");
    }

    private static Set<String> charBigrams(String s) {
        Set<String> grams = new HashSet<>();
        if (s == null || s.length() < 2) return grams;
        for (int i = 0; i < s.length() - 1; i++) {
            grams.add(s.substring(i, i + 2));
        }
        return grams;
    }

    private static int findExactBaselineAnchorIndex(List<Message> serverList, OptimisticTurn turn) {
        if (serverList == null || turn == null || turn.baselineLastServerId.isEmpty()) return -1;
        for (int i = serverList.size() - 1; i >= 0; i--) {
            if (turn.baselineLastServerId.equals(serverList.get(i).id)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasMatchingAssistantFinalReplyById(List<Message> serverList, OptimisticTurn turn) {
        if (serverList == null || turn == null) return false;
        if (turn.deliveryId.isEmpty() && turn.requestId.isEmpty()) return false;
        for (int i = serverList.size() - 1; i >= 0; i--) {
            Message m = serverList.get(i);
            if (!"assistant".equals(m.role) || !"final_answer".equals(m.phase)) continue;
            boolean delMatch = !turn.deliveryId.isEmpty() && turn.deliveryId.equals(m.deliveryId);
            boolean reqMatch = !turn.requestId.isEmpty() && turn.requestId.equals(m.requestId);
            if (delMatch || reqMatch) return true;
        }
        return false;
    }

    private void persistState() {
        PersistenceStore store = this.persistenceStore;
        if (store == null) return;
        try {
            JSONObject root = new JSONObject();
            JSONObject draftsObj = new JSONObject();
            for (Map.Entry<String, String> e : drafts.entrySet()) {
                if (e.getKey() != null && !e.getKey().isEmpty()
                        && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    draftsObj.put(e.getKey(), e.getValue());
                }
            }
            root.put("drafts", draftsObj);

            JSONArray turnsArr = new JSONArray();
            for (List<OptimisticTurn> list : optimisticByTarget.values()) {
                if (list == null) continue;
                for (OptimisticTurn turn : list) {
                    if (turn == null || turn.status == OptimisticStatus.REPLIED) continue;
                    turnsArr.put(turn.toPersistJson());
                }
            }
            root.put("optimisticTurns", turnsArr);
            store.put(PERSIST_KEY_SNAPSHOT, root.toString());
        } catch (Throwable ignored) {}
    }

    private void persistPageCache() {
        PersistenceStore store = this.persistenceStore;
        if (store == null) return;
        try {
            JSONArray sessionsArr = new JSONArray();
            synchronized (cacheLock) {
                for (Map.Entry<String, CachedSessionSnapshot> e : persistedPageCacheLru.entrySet()) {
                    if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null || e.getValue().messages.isEmpty()) {
                        continue;
                    }
                    JSONObject so = new JSONObject();
                    so.put("k", e.getKey());
                    so.put("y", e.getValue().scrollY);
                    so.put("t", e.getValue().lastLoadedMs);
                    JSONArray msgArr = new JSONArray();
                    for (Message m : e.getValue().messages) {
                        if (m != null) msgArr.put(m.toCacheJson());
                    }
                    so.put("m", msgArr);
                    sessionsArr.put(so);
                }
            }
            JSONObject root = new JSONObject();
            root.put("sessions", sessionsArr);
            store.put(PERSIST_KEY_PAGE_CACHE, root.toString());
        } catch (Throwable ignored) {}
    }

    private void restorePageCacheFromPersistence() {
        PersistenceStore store = this.persistenceStore;
        if (store == null) return;
        String raw = store.get(PERSIST_KEY_PAGE_CACHE);
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray sessionsArr = root.optJSONArray("sessions");
            if (sessionsArr == null) return;
            synchronized (cacheLock) {
                for (int i = 0; i < sessionsArr.length(); i++) {
                    JSONObject so = sessionsArr.optJSONObject(i);
                    if (so == null) continue;
                    String key = so.optString("k", "");
                    if (key.isEmpty()) continue;
                    int scrollY = Math.max(0, so.optInt("y", 0));
                    long ts = Math.max(0L, so.optLong("t", 0L));
                    JSONArray msgArr = so.optJSONArray("m");
                    if (msgArr == null || msgArr.length() == 0) continue;
                    List<Message> restored = new ArrayList<>(msgArr.length());
                    for (int j = 0; j < msgArr.length(); j++) {
                        Message m = Message.fromCacheJson(msgArr.optJSONObject(j));
                        if (m != null) restored.add(m);
                    }
                    if (!restored.isEmpty()) {
                        persistedPageCacheLru.put(key, new CachedSessionSnapshot(restored, scrollY, ts));
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void restoreFromPersistence() {
        restorePageCacheFromPersistence();
        PersistenceStore store = this.persistenceStore;
        if (store == null) return;
        String raw = store.get(PERSIST_KEY_SNAPSHOT);
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject draftsObj = root.optJSONObject("drafts");
            if (draftsObj != null) {
                java.util.Iterator<String> it = draftsObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = draftsObj.optString(k, "");
                    if (k != null && !k.isEmpty() && !v.trim().isEmpty() && !drafts.containsKey(k)) {
                        drafts.put(k, v);
                    }
                }
            }
            JSONArray turnsArr = root.optJSONArray("optimisticTurns");
            if (turnsArr != null) {
                for (int i = 0; i < turnsArr.length(); i++) {
                    OptimisticTurn turn = OptimisticTurn.fromPersistJson(turnsArr.optJSONObject(i));
                    if (turn == null || turn.status == OptimisticStatus.REPLIED) continue;
                    List<OptimisticTurn> list = optimisticByTarget.computeIfAbsent(turn.targetKey, k -> new ArrayList<>());
                    boolean dup = false;
                    for (OptimisticTurn existing : list) {
                        if (existing.localId.equals(turn.localId)
                                || (!turn.requestId.isEmpty() && turn.requestId.equals(existing.requestId))) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        list.add(turn);
                        while (list.size() > MAX_OPTIMISTIC_PER_SESSION) {
                            list.remove(0);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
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

    /**
     * 剥离外骨骼投递附件时附加到用户消息末尾的「【机主提供的附件...】」资料清单，
     * 避免手机本地纯正文/默认提示语无法与服务端落盘消息对齐导致气泡堆积。
     */
    static String stripMobileAttachmentNoticeBlock(String text) {
        if (text == null || text.isEmpty()) return "";
        int idx = text.indexOf("【机主提供的附件");
        if (idx < 0) idx = text.indexOf("【附件");
        if (idx < 0) idx = text.indexOf("[Attachments]");
        if (idx < 0) return text;
        return text.substring(0, idx).trim();
    }

    static Set<String> extractAttachmentNamesFromNotice(String text) {
        if (text == null || text.isEmpty()) return Collections.emptySet();
        int idx = text.indexOf("【机主提供的附件");
        if (idx < 0) idx = text.indexOf("【附件");
        if (idx < 0) return Collections.emptySet();
        String tail = text.substring(idx);
        Set<String> names = new HashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"([^\"\\r\\n]{1,180})\"")
                .matcher(tail);
        while (m.find()) {
            String n = m.group(1);
            if (n != null && !n.trim().isEmpty()) {
                names.add(n.trim().toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static boolean matchesOptimisticMessage(OptimisticTurn turn, String turnNorm, Message msg) {
        String rawWithoutRelay = stripRelayHeaderPrefix(msg.text);
        String strippedMsgText = stripMobileAttachmentNoticeBlock(rawWithoutRelay);
        String msgNorm = normalizeForMatch(strippedMsgText);
        if (!turnNorm.isEmpty() && turnNorm.equals(msgNorm)) {
            return true;
        }
        boolean msgHasNoticeBlock = strippedMsgText.length() < rawWithoutRelay.trim().length();
        Set<String> noticeNames = msgHasNoticeBlock
                ? extractAttachmentNamesFromNotice(rawWithoutRelay)
                : Collections.emptySet();
        // 纯附件、带附件清单段落或默认说明文案匹配
        if (!turn.attachments.isEmpty()) {
            if (!noticeNames.isEmpty()) {
                for (Attachment ta : turn.attachments) {
                    if (!ta.name.isEmpty() && noticeNames.contains(ta.name.toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
            if (!msg.attachments.isEmpty()) {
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
            if (msgHasNoticeBlock) {
                boolean textCompatible = turnNorm.equals(msgNorm)
                        || (turnNorm.equals(ConversationMaterials.DEFAULT_TEXT) && (msgNorm.isEmpty() || msgNorm.equals(ConversationMaterials.DEFAULT_TEXT)))
                        || (turnNorm.isEmpty() && msgNorm.equals(ConversationMaterials.DEFAULT_TEXT));
                if (textCompatible) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasAssistantFinalReplyAfter(List<Message> serverList, int userIndex) {
        int start = Math.max(0, userIndex + 1);
        for (int j = start; j < serverList.size(); j++) {
            Message m = serverList.get(j);
            if (m == null || m.isInternalRelay()) {
                continue;
            }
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
        return normalizeUserTextForDedup(text);
    }
}
