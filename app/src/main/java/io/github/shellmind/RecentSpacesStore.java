package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 方案 B 单一主画布核心统一账本与轻量热缓存：
 * 1. 持久化管理 4 类平等空间：LOCAL（手机随身助理）、DIRECT_HOST（反重力/Codex/DSH 原会话）、
 *    PROJECT_ROOM（项目群/自建群）、GLOBAL_ROOM（全员大群）；
 * 2. 维护置顶顺序、最近访问/活跃时间、最近活跃与最近离开空间、未读/运行中/待关注态、草稿预览与滚动位；
 * 3. 提供按 pairKey + hostId 分桶的会话目录热缓存（codex / antigravity / dsh 互不清空）与群列表热缓存，
 *    让冷启动与切换空间 0ms 即时可读上次快照。
 */
public final class RecentSpacesStore {

    private static final String PREFS_NAME = "shellmind_recent_spaces_v1";
    private static final String KEY_SPACES = "spaces_v1";
    private static final String KEY_DRAFTS = "drafts_v1";
    private static final String KEY_LAST_ACTIVE = "last_active_space_id";
    private static final String KEY_LAST_EXITED = "last_exited_space_id";
    private static final String KEY_HOST_TARGETS_PREFIX = "host_targets_v1.";
    private static final String KEY_ROOM_PROJECTS_PREFIX = "room_projects_v1.";

    static final int MAX_PERSISTED_SPACES = 120;
    private static final int DRAFT_PREVIEW_MAX_CHARS = 80;

    public enum SpaceKind {
        LOCAL("local"),
        DIRECT_HOST("direct_host"),
        PROJECT_ROOM("project_room"),
        GLOBAL_ROOM("global_room");

        public final String wire;

        SpaceKind(String wire) {
            this.wire = wire;
        }

        public static SpaceKind fromWire(String raw) {
            String s = clean(raw).toLowerCase(Locale.ROOT);
            if ("direct_host".equals(s)) return DIRECT_HOST;
            if ("project_room".equals(s)) return PROJECT_ROOM;
            if ("global_room".equals(s)) return GLOBAL_ROOM;
            if ("local".equals(s) || "direct_local".equals(s)) return LOCAL;
            return LOCAL;
        }

        public HarnessV2Contracts.SpaceKind toHarnessKind() {
            switch (this) {
                case DIRECT_HOST:
                    return HarnessV2Contracts.SpaceKind.DIRECT_HOST;
                case PROJECT_ROOM:
                    return HarnessV2Contracts.SpaceKind.PROJECT_ROOM;
                case GLOBAL_ROOM:
                    return HarnessV2Contracts.SpaceKind.GLOBAL_ROOM;
                case LOCAL:
                default:
                    return HarnessV2Contracts.SpaceKind.DIRECT_LOCAL;
            }
        }

        public static SpaceKind fromHarnessKind(HarnessV2Contracts.SpaceKind kind) {
            if (kind == null) return LOCAL;
            switch (kind) {
                case DIRECT_HOST:
                    return DIRECT_HOST;
                case PROJECT_ROOM:
                    return PROJECT_ROOM;
                case GLOBAL_ROOM:
                    return GLOBAL_ROOM;
                case DIRECT_LOCAL:
                default:
                    return LOCAL;
            }
        }
    }

    public interface Values {
        String get(String key);
        void put(String key, String value);
        void remove(String key);
    }

    public interface Listener {
        void onSpacesChanged();
    }

    public static final class SpaceEntry {
        public final String spaceId;
        public final SpaceKind spaceKind;
        public final String pairKey;
        public final String hostId;
        public final String sessionId;
        public final String workspaceDir;
        public final String title;
        public final String subtitle;
        public final boolean pinned;
        public final long lastVisitedMs;
        public final long lastActivityMs;
        public final int unreadCount;
        public final boolean hasDraft;
        public final String draftPreview;
        public final int scrollY;
        public final String scrollAnchorId;
        public final boolean busy;
        public final boolean needsAttention;

        public SpaceEntry(
                String spaceId,
                SpaceKind spaceKind,
                String pairKey,
                String hostId,
                String sessionId,
                String workspaceDir,
                String title,
                String subtitle,
                boolean pinned,
                long lastVisitedMs,
                long lastActivityMs,
                int unreadCount,
                boolean hasDraft,
                String draftPreview,
                int scrollY,
                String scrollAnchorId,
                boolean busy,
                boolean needsAttention
        ) {
            this.spaceId = clean(spaceId);
            this.spaceKind = spaceKind != null ? spaceKind : SpaceKind.LOCAL;
            this.pairKey = clean(pairKey);
            this.hostId = clean(hostId);
            this.sessionId = clean(sessionId);
            this.workspaceDir = clean(workspaceDir);
            this.title = clean(title);
            this.subtitle = clean(subtitle);
            this.pinned = pinned;
            this.lastVisitedMs = Math.max(0L, lastVisitedMs);
            this.lastActivityMs = Math.max(0L, lastActivityMs);
            this.unreadCount = Math.max(0, unreadCount);
            this.draftPreview = clean(draftPreview);
            this.hasDraft = hasDraft || !this.draftPreview.isEmpty();
            this.scrollY = Math.max(0, scrollY);
            this.scrollAnchorId = clean(scrollAnchorId);
            this.busy = busy;
            this.needsAttention = needsAttention;
        }

        public static Builder builder(String spaceId, SpaceKind kind) {
            return new Builder(spaceId, kind);
        }

        public Builder toBuilder() {
            return new Builder(spaceId, spaceKind)
                    .pairKey(pairKey)
                    .hostId(hostId)
                    .sessionId(sessionId)
                    .workspaceDir(workspaceDir)
                    .title(title)
                    .subtitle(subtitle)
                    .pinned(pinned)
                    .lastVisitedMs(lastVisitedMs)
                    .lastActivityMs(lastActivityMs)
                    .unreadCount(unreadCount)
                    .hasDraft(hasDraft)
                    .draftPreview(draftPreview)
                    .scrollY(scrollY)
                    .scrollAnchorId(scrollAnchorId)
                    .busy(busy)
                    .needsAttention(needsAttention);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("spaceId", spaceId);
                o.put("spaceKind", spaceKind.wire);
                o.put("pairKey", pairKey);
                o.put("hostId", hostId);
                o.put("sessionId", sessionId);
                o.put("workspaceDir", workspaceDir);
                o.put("title", title);
                o.put("subtitle", subtitle);
                o.put("pinned", pinned);
                o.put("lastVisitedMs", lastVisitedMs);
                o.put("lastActivityMs", lastActivityMs);
                o.put("unreadCount", unreadCount);
                o.put("hasDraft", hasDraft);
                o.put("draftPreview", draftPreview);
                o.put("scrollY", scrollY);
                o.put("scrollAnchorId", scrollAnchorId);
                o.put("busy", busy);
                o.put("needsAttention", needsAttention);
            } catch (Throwable ignored) {}
            return o;
        }

        public static SpaceEntry fromJson(JSONObject o) {
            if (o == null) return null;
            String id = clean(o.optString("spaceId", ""));
            if (id.isEmpty()) return null;
            return new SpaceEntry(
                    id,
                    SpaceKind.fromWire(o.optString("spaceKind", "local")),
                    o.optString("pairKey", ""),
                    o.optString("hostId", ""),
                    o.optString("sessionId", ""),
                    o.optString("workspaceDir", ""),
                    o.optString("title", ""),
                    o.optString("subtitle", ""),
                    o.optBoolean("pinned", false),
                    o.optLong("lastVisitedMs", 0L),
                    o.optLong("lastActivityMs", 0L),
                    o.optInt("unreadCount", 0),
                    o.optBoolean("hasDraft", false),
                    o.optString("draftPreview", ""),
                    o.optInt("scrollY", 0),
                    o.optString("scrollAnchorId", ""),
                    o.optBoolean("busy", false),
                    o.optBoolean("needsAttention", false)
            );
        }

        public static final class Builder {
            private final String spaceId;
            private SpaceKind spaceKind;
            private String pairKey = "";
            private String hostId = "";
            private String sessionId = "";
            private String workspaceDir = "";
            private String title = "";
            private String subtitle = "";
            private boolean pinned = false;
            private long lastVisitedMs = 0L;
            private long lastActivityMs = 0L;
            private int unreadCount = 0;
            private boolean hasDraft = false;
            private String draftPreview = "";
            private int scrollY = 0;
            private String scrollAnchorId = "";
            private boolean busy = false;
            private boolean needsAttention = false;

            Builder(String spaceId, SpaceKind spaceKind) {
                this.spaceId = clean(spaceId);
                this.spaceKind = spaceKind != null ? spaceKind : SpaceKind.LOCAL;
            }

            public Builder spaceKind(SpaceKind v) { if (v != null) this.spaceKind = v; return this; }
            public Builder pairKey(String v) { this.pairKey = clean(v); return this; }
            public Builder hostId(String v) { this.hostId = clean(v); return this; }
            public Builder sessionId(String v) { this.sessionId = clean(v); return this; }
            public Builder workspaceDir(String v) { this.workspaceDir = clean(v); return this; }
            public Builder title(String v) { this.title = clean(v); return this; }
            public Builder subtitle(String v) { this.subtitle = clean(v); return this; }
            public Builder pinned(boolean v) { this.pinned = v; return this; }
            public Builder lastVisitedMs(long v) { this.lastVisitedMs = Math.max(0L, v); return this; }
            public Builder lastActivityMs(long v) { this.lastActivityMs = Math.max(0L, v); return this; }
            public Builder unreadCount(int v) { this.unreadCount = Math.max(0, v); return this; }
            public Builder hasDraft(boolean v) { this.hasDraft = v; return this; }
            public Builder draftPreview(String v) { this.draftPreview = clean(v); return this; }
            public Builder scrollY(int v) { this.scrollY = Math.max(0, v); return this; }
            public Builder scrollAnchorId(String v) { this.scrollAnchorId = clean(v); return this; }
            public Builder busy(boolean v) { this.busy = v; return this; }
            public Builder needsAttention(boolean v) { this.needsAttention = v; return this; }

            public SpaceEntry build() {
                return new SpaceEntry(
                        spaceId, spaceKind, pairKey, hostId, sessionId, workspaceDir,
                        title, subtitle, pinned, lastVisitedMs, lastActivityMs,
                        unreadCount, hasDraft, draftPreview, scrollY, scrollAnchorId,
                        busy, needsAttention
                );
            }
        }
    }

    // ==================== 稳定唯一 spaceId 构造工具 ====================

    public static String localSpaceId(String sessionId) {
        String id = clean(sessionId);
        return "local:" + (id.isEmpty() ? "default" : id);
    }

    public static String directSpaceId(String pairKey, String hostId, String sessionId) {
        return "direct:" + clean(pairKey) + ":" + clean(hostId) + ":" + clean(sessionId);
    }

    public static String roomSpaceId(String pairKey, String workspaceDir) {
        String normWs = ProjectRoomClient.normalizeWorkspaceDir(workspaceDir);
        if (normWs.isEmpty()) normWs = "@all";
        return "room:" + clean(pairKey) + ":" + normWs;
    }

    public static String globalRoomSpaceId(String pairKey) {
        return roomSpaceId(pairKey, "@all");
    }

    // ==================== 单例与构造 ====================

    private static final Object GLOBAL_LOCK = new Object();
    private static volatile RecentSpacesStore sGlobalInstance;

    public static RecentSpacesStore global(Context ctx) {
        if (sGlobalInstance != null) return sGlobalInstance;
        synchronized (GLOBAL_LOCK) {
            if (sGlobalInstance == null) {
                if (ctx != null) {
                    Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                    sGlobalInstance = new RecentSpacesStore(app);
                } else {
                    sGlobalInstance = inMemory();
                }
            }
            return sGlobalInstance;
        }
    }

    public static RecentSpacesStore inMemory() {
        return new RecentSpacesStore(new InMemoryValues());
    }

    private final Values values;
    private final Object lock = new Object();
    private final Map<String, SpaceEntry> spaces = new LinkedHashMap<>();
    private final Map<String, String> fullDrafts = new HashMap<>();
    private final Map<String, List<RemoteCodexChat.Target>> hostTargetsCache = new HashMap<>();
    private final Map<String, Long> hostTargetsSavedAt = new HashMap<>();
    private final Map<String, List<ProjectRoomClient.Project>> roomProjectsCache = new HashMap<>();
    private final Map<String, Long> roomProjectsSavedAt = new HashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private String lastActiveSpaceId = "";
    private String lastExitedSpaceId = "";

    public RecentSpacesStore(Context context) {
        this(context != null
                ? (context.getApplicationContext() != null ? context.getApplicationContext() : context)
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                : null);
    }

    public RecentSpacesStore(SharedPreferences prefs) {
        this(prefs != null ? new PrefsValues(prefs) : new InMemoryValues());
    }

    public RecentSpacesStore(Values values) {
        this.values = values != null ? values : new InMemoryValues();
        loadFromStorageLocked();
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    // ==================== 空间账本核心 API ====================

    public SpaceEntry recordVisit(SpaceEntry entry) {
        return recordVisit(entry, System.currentTimeMillis());
    }

    public SpaceEntry recordVisit(
            String spaceId,
            SpaceKind kind,
            String pairKey,
            String hostId,
            String sessionId,
            String workspaceDir,
            String title,
            String subtitle
    ) {
        SpaceEntry entry = SpaceEntry.builder(spaceId, kind)
                .pairKey(pairKey)
                .hostId(hostId)
                .sessionId(sessionId)
                .workspaceDir(workspaceDir)
                .title(title)
                .subtitle(subtitle)
                .build();
        return recordVisit(entry, System.currentTimeMillis());
    }

    public SpaceEntry recordVisit(SpaceEntry entry, long nowMs) {
        if (entry == null || entry.spaceId.isEmpty()) return null;
        long visitTs = nowMs > 0L ? nowMs : System.currentTimeMillis();
        SpaceEntry merged;
        synchronized (lock) {
            SpaceEntry prev = spaces.get(entry.spaceId);
            String fullDraft = fullDrafts.getOrDefault(entry.spaceId, "");
            boolean hasDraft = !fullDraft.isEmpty() || (prev != null ? prev.hasDraft : entry.hasDraft);
            String draftPreview = !fullDraft.isEmpty()
                    ? makeDraftPreview(fullDraft)
                    : (prev != null ? prev.draftPreview : entry.draftPreview);
            if (prev != null) {
                merged = new SpaceEntry(
                        prev.spaceId,
                        entry.spaceKind != null ? entry.spaceKind : prev.spaceKind,
                        !entry.pairKey.isEmpty() ? entry.pairKey : prev.pairKey,
                        !entry.hostId.isEmpty() ? entry.hostId : prev.hostId,
                        !entry.sessionId.isEmpty() ? entry.sessionId : prev.sessionId,
                        !entry.workspaceDir.isEmpty() ? entry.workspaceDir : prev.workspaceDir,
                        !entry.title.isEmpty() ? entry.title : prev.title,
                        !entry.subtitle.isEmpty() ? entry.subtitle : prev.subtitle,
                        prev.pinned || entry.pinned,
                        Math.max(visitTs, entry.lastVisitedMs),
                        Math.max(prev.lastActivityMs, Math.max(entry.lastActivityMs, visitTs)),
                        0,
                        hasDraft,
                        draftPreview,
                        entry.scrollY > 0 ? entry.scrollY : prev.scrollY,
                        !entry.scrollAnchorId.isEmpty() ? entry.scrollAnchorId : prev.scrollAnchorId,
                        prev.busy || entry.busy,
                        prev.needsAttention && !entry.needsAttention ? false : entry.needsAttention
                );
            } else {
                merged = entry.toBuilder()
                        .lastVisitedMs(Math.max(visitTs, entry.lastVisitedMs))
                        .lastActivityMs(Math.max(entry.lastActivityMs, visitTs))
                        .unreadCount(0)
                        .hasDraft(hasDraft)
                        .draftPreview(draftPreview)
                        .build();
            }
            if (!lastActiveSpaceId.isEmpty() && !lastActiveSpaceId.equals(merged.spaceId)) {
                lastExitedSpaceId = lastActiveSpaceId;
            }
            lastActiveSpaceId = merged.spaceId;
            spaces.put(merged.spaceId, merged);
            trimOverflowLocked();
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return merged;
    }

    /** 后台静默同步/补齐空间元数据，不改变 lastActiveSpaceId 与 lastVisitedMs。 */
    public SpaceEntry upsertSpace(SpaceEntry entry) {
        if (entry == null || entry.spaceId.isEmpty()) return null;
        SpaceEntry merged;
        synchronized (lock) {
            SpaceEntry prev = spaces.get(entry.spaceId);
            String fullDraft = fullDrafts.getOrDefault(entry.spaceId, "");
            boolean hasDraft = !fullDraft.isEmpty() || (prev != null ? prev.hasDraft : entry.hasDraft);
            String draftPreview = !fullDraft.isEmpty()
                    ? makeDraftPreview(fullDraft)
                    : (prev != null ? prev.draftPreview : entry.draftPreview);
            if (prev != null) {
                merged = new SpaceEntry(
                        prev.spaceId,
                        entry.spaceKind != null ? entry.spaceKind : prev.spaceKind,
                        !entry.pairKey.isEmpty() ? entry.pairKey : prev.pairKey,
                        !entry.hostId.isEmpty() ? entry.hostId : prev.hostId,
                        !entry.sessionId.isEmpty() ? entry.sessionId : prev.sessionId,
                        !entry.workspaceDir.isEmpty() ? entry.workspaceDir : prev.workspaceDir,
                        !entry.title.isEmpty() ? entry.title : prev.title,
                        !entry.subtitle.isEmpty() ? entry.subtitle : prev.subtitle,
                        prev.pinned || entry.pinned,
                        Math.max(prev.lastVisitedMs, entry.lastVisitedMs),
                        Math.max(prev.lastActivityMs, entry.lastActivityMs),
                        entry.unreadCount,
                        hasDraft,
                        draftPreview,
                        prev.scrollY,
                        prev.scrollAnchorId,
                        entry.busy,
                        entry.needsAttention
                );
            } else {
                merged = entry.toBuilder()
                        .hasDraft(hasDraft)
                        .draftPreview(draftPreview)
                        .build();
            }
            if (prev != null && sameSpaceEntry(prev, merged)) {
                return prev;
            }
            spaces.put(merged.spaceId, merged);
            trimOverflowLocked();
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return merged;
    }

    private static boolean sameSpaceEntry(SpaceEntry a, SpaceEntry b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.spaceKind == b.spaceKind
                && a.pinned == b.pinned
                && a.lastVisitedMs == b.lastVisitedMs
                && a.lastActivityMs == b.lastActivityMs
                && a.unreadCount == b.unreadCount
                && a.hasDraft == b.hasDraft
                && a.scrollY == b.scrollY
                && a.busy == b.busy
                && a.needsAttention == b.needsAttention
                && a.spaceId.equals(b.spaceId)
                && a.pairKey.equals(b.pairKey)
                && a.hostId.equals(b.hostId)
                && a.sessionId.equals(b.sessionId)
                && a.workspaceDir.equals(b.workspaceDir)
                && a.title.equals(b.title)
                && a.subtitle.equals(b.subtitle)
                && a.draftPreview.equals(b.draftPreview)
                && a.scrollAnchorId.equals(b.scrollAnchorId);
    }

    public SpaceEntry getSpace(String spaceId) {
        String id = clean(spaceId);
        if (id.isEmpty()) return null;
        synchronized (lock) {
            return spaces.get(id);
        }
    }

    public SpaceEntry setPinned(String spaceId, boolean pinned) {
        String id = clean(spaceId);
        if (id.isEmpty()) return null;
        SpaceEntry updated;
        synchronized (lock) {
            SpaceEntry prev = spaces.get(id);
            if (prev == null) return null;
            if (prev.pinned == pinned) return prev;
            updated = prev.toBuilder().pinned(pinned).build();
            spaces.put(id, updated);
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return updated;
    }

    public SpaceEntry updateDraft(String spaceId, String draftText) {
        String id = clean(spaceId);
        if (id.isEmpty()) return null;
        String normalizedDraft = draftText == null ? "" : draftText.trim();
        String preview = makeDraftPreview(normalizedDraft);
        boolean hasDraft = !normalizedDraft.isEmpty();
        SpaceEntry updated;
        synchronized (lock) {
            if (hasDraft) {
                fullDrafts.put(id, draftText);
            } else {
                fullDrafts.remove(id);
            }
            persistDraftsLocked();
            SpaceEntry prev = spaces.get(id);
            if (prev == null) return null;
            updated = prev.toBuilder()
                    .hasDraft(hasDraft)
                    .draftPreview(preview)
                    .build();
            spaces.put(id, updated);
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return updated;
    }

    public String getDraftText(String spaceId) {
        String id = clean(spaceId);
        if (id.isEmpty()) return "";
        synchronized (lock) {
            String full = fullDrafts.get(id);
            if (full != null) return full;
            SpaceEntry e = spaces.get(id);
            return e != null && e.hasDraft ? e.draftPreview : "";
        }
    }

    public SpaceEntry updateScroll(String spaceId, int scrollY, String anchorId) {
        String id = clean(spaceId);
        if (id.isEmpty()) return null;
        SpaceEntry updated;
        synchronized (lock) {
            SpaceEntry prev = spaces.get(id);
            if (prev == null) return null;
            int safeY = Math.max(0, scrollY);
            String cleanAnchor = clean(anchorId);
            if (prev.scrollY == safeY && prev.scrollAnchorId.equals(cleanAnchor)) return prev;
            updated = prev.toBuilder()
                    .scrollY(safeY)
                    .scrollAnchorId(cleanAnchor)
                    .build();
            spaces.put(id, updated);
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return updated;
    }

    public SpaceEntry updateLiveStatus(
            String spaceId,
            String subtitle,
            int unread,
            boolean busy,
            boolean needsAttention
    ) {
        return updateLiveStatus(spaceId, subtitle, unread, busy, needsAttention, 0L);
    }

    public SpaceEntry updateLiveStatus(
            String spaceId,
            String subtitle,
            int unread,
            boolean busy,
            boolean needsAttention,
            long activityMs
    ) {
        String id = clean(spaceId);
        if (id.isEmpty()) return null;
        SpaceEntry updated;
        synchronized (lock) {
            SpaceEntry prev = spaces.get(id);
            if (prev == null) return null;
            String nextSubtitle = subtitle != null ? clean(subtitle) : prev.subtitle;
            int nextUnread = unread < 0 ? prev.unreadCount : unread;
            long nextActivity = prev.lastActivityMs;
            if (activityMs > 0L) {
                nextActivity = Math.max(prev.lastActivityMs, activityMs);
            } else if ((!nextSubtitle.isEmpty() && !nextSubtitle.equals(prev.subtitle))
                    || nextUnread > prev.unreadCount
                    || (busy && !prev.busy)
                    || (needsAttention && !prev.needsAttention)) {
                nextActivity = Math.max(prev.lastActivityMs, System.currentTimeMillis());
            }
            updated = prev.toBuilder()
                    .subtitle(nextSubtitle)
                    .unreadCount(nextUnread)
                    .busy(busy)
                    .needsAttention(needsAttention)
                    .lastActivityMs(nextActivity)
                    .build();
            if (sameSpaceEntry(prev, updated)) {
                return prev;
            }
            spaces.put(id, updated);
            persistSpacesAndPointersLocked();
        }
        notifyListeners();
        return updated;
    }

    public SpaceEntry getLastActiveSpace() {
        synchronized (lock) {
            if (lastActiveSpaceId.isEmpty()) return null;
            return spaces.get(lastActiveSpaceId);
        }
    }

    public String getLastActiveSpaceId() {
        synchronized (lock) {
            return lastActiveSpaceId;
        }
    }

    public void setLastActiveSpace(String spaceId) {
        String id = clean(spaceId);
        boolean changed = false;
        synchronized (lock) {
            if (!id.equals(lastActiveSpaceId)) {
                if (!lastActiveSpaceId.isEmpty()) {
                    lastExitedSpaceId = lastActiveSpaceId;
                }
                lastActiveSpaceId = id;
                persistPointersLocked();
                changed = true;
            }
        }
        if (changed) notifyListeners();
    }

    public SpaceEntry getLastExitedSpace() {
        synchronized (lock) {
            if (lastExitedSpaceId.isEmpty() || lastExitedSpaceId.equals(lastActiveSpaceId)) {
                return null;
            }
            return spaces.get(lastExitedSpaceId);
        }
    }

    public SpaceEntry getMostRecentNonLocal() {
        return getMostRecentNonLocal("");
    }

    public SpaceEntry getMostRecentNonLocal(String pairKeyFilter) {
        String filter = clean(pairKeyFilter);
        synchronized (lock) {
            SpaceEntry best = null;
            for (SpaceEntry e : spaces.values()) {
                if (e == null || e.spaceKind == SpaceKind.LOCAL) continue;
                if (!filter.isEmpty() && !filter.equals(e.pairKey)) continue;
                if (best == null) {
                    best = e;
                    continue;
                }
                if (e.lastVisitedMs != best.lastVisitedMs) {
                    if (e.lastVisitedMs > best.lastVisitedMs) best = e;
                } else if (e.lastActivityMs != best.lastActivityMs) {
                    if (e.lastActivityMs > best.lastActivityMs) best = e;
                } else if (e.spaceId.compareTo(best.spaceId) < 0) {
                    best = e;
                }
            }
            return best;
        }
    }

    /**
     * 统一排序规则：
     * 1. 置顶项排最前，置顶项内部按最近活跃（lastActivityMs 降序，平手看 lastVisitedMs）排前；
     * 2. 非置顶项按最近访问（lastVisitedMs 降序，平手看 lastActivityMs）排前；
     * 3. 最后按 spaceId 字典序稳定兜底。
     */
    public List<SpaceEntry> listOrderedSpaces() {
        return listOrderedSpacesForPair("");
    }

    public List<SpaceEntry> listOrderedSpacesForPair(String pairKeyFilter) {
        String filter = clean(pairKeyFilter);
        List<SpaceEntry> out;
        synchronized (lock) {
            out = new ArrayList<>(spaces.size());
            for (SpaceEntry e : spaces.values()) {
                if (e == null) continue;
                if (!filter.isEmpty() && e.spaceKind != SpaceKind.LOCAL
                        && !e.pairKey.isEmpty() && !filter.equals(e.pairKey)) {
                    continue;
                }
                out.add(e);
            }
        }
        out.sort(ORDERED_SPACE_COMPARATOR);
        return Collections.unmodifiableList(out);
    }

    public boolean remove(String spaceId) {
        String id = clean(spaceId);
        if (id.isEmpty()) return false;
        boolean removed;
        synchronized (lock) {
            removed = spaces.remove(id) != null;
            boolean draftRemoved = fullDrafts.remove(id) != null;
            if (id.equals(lastActiveSpaceId)) {
                lastActiveSpaceId = "";
            }
            if (id.equals(lastExitedSpaceId)) {
                lastExitedSpaceId = "";
            }
            if (removed) {
                persistSpacesAndPointersLocked();
            }
            if (draftRemoved) {
                persistDraftsLocked();
            }
        }
        if (removed) notifyListeners();
        return removed;
    }

    // ==================== 按 hostId 分桶的会话目录热缓存 ====================

    public void saveHostTargets(String pairKey, String hostId, List<RemoteCodexChat.Target> targets) {
        saveHostTargetsAt(pairKey, hostId, targets, System.currentTimeMillis());
    }

    public void saveHostTargetsAt(
            String pairKey,
            String hostId,
            List<RemoteCodexChat.Target> targets,
            long savedAtMs
    ) {
        String bucketKey = hostTargetsBucketKey(pairKey, hostId);
        if (bucketKey.isEmpty()) return;
        List<RemoteCodexChat.Target> cleanList = new ArrayList<>();
        if (targets != null) {
            for (RemoteCodexChat.Target t : targets) {
                if (t != null && !t.session.isEmpty()) {
                    cleanList.add(t);
                }
            }
        }
        List<RemoteCodexChat.Target> sorted = RemoteCodexChat.sortTargets(cleanList);
        long ts = savedAtMs > 0L ? savedAtMs : System.currentTimeMillis();
        synchronized (lock) {
            hostTargetsCache.put(bucketKey, Collections.unmodifiableList(sorted));
            hostTargetsSavedAt.put(bucketKey, ts);
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            try {
                root.put("savedAtMs", ts);
                root.put("hostId", clean(hostId));
                for (RemoteCodexChat.Target t : sorted) {
                    JSONObject o = new JSONObject();
                    o.put("hostId", t.hostId);
                    o.put("session", t.session);
                    o.put("workspace", t.workspace);
                    o.put("title", t.fallbackTitle ? "" : t.title);
                    o.put("runState", t.runState);
                    o.put("updatedAt", t.updatedAt);
                    o.put("projectName", t.projectName);
                    o.put("summary", t.summary);
                    arr.put(o);
                }
                root.put("targets", arr);
                values.put(bucketKey, root.toString());
            } catch (Throwable ignored) {}
        }
    }

    public List<RemoteCodexChat.Target> loadHostTargets(String pairKey, String hostId) {
        String bucketKey = hostTargetsBucketKey(pairKey, hostId);
        if (bucketKey.isEmpty()) return Collections.emptyList();
        synchronized (lock) {
            List<RemoteCodexChat.Target> mem = hostTargetsCache.get(bucketKey);
            if (mem != null) return mem;
            String raw = values.get(bucketKey);
            if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
            List<RemoteCodexChat.Target> parsed = new ArrayList<>();
            long savedTs = 0L;
            try {
                JSONObject root = new JSONObject(raw);
                savedTs = root.optLong("savedAtMs", 0L);
                JSONArray arr = root.optJSONArray("targets");
                for (int i = 0; arr != null && i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String h = clean(o.optString("hostId", clean(hostId)));
                    String s = clean(o.optString("session", ""));
                    if (h.isEmpty() || s.isEmpty()) continue;
                    parsed.add(new RemoteCodexChat.Target(
                            h,
                            s,
                            o.optString("workspace", ""),
                            o.optString("title", ""),
                            o.optString("runState", ""),
                            o.optString("updatedAt", ""),
                            o.optString("projectName", ""),
                            o.optString("summary", "")
                    ));
                }
            } catch (Throwable ignored) {
                return Collections.emptyList();
            }
            List<RemoteCodexChat.Target> sorted = Collections.unmodifiableList(RemoteCodexChat.sortTargets(parsed));
            hostTargetsCache.put(bucketKey, sorted);
            if (savedTs > 0L) hostTargetsSavedAt.put(bucketKey, savedTs);
            return sorted;
        }
    }

    public long getHostTargetsSavedAtMs(String pairKey, String hostId) {
        String bucketKey = hostTargetsBucketKey(pairKey, hostId);
        if (bucketKey.isEmpty()) return 0L;
        synchronized (lock) {
            Long cached = hostTargetsSavedAt.get(bucketKey);
            if (cached != null) return cached;
            loadHostTargets(pairKey, hostId);
            return hostTargetsSavedAt.getOrDefault(bucketKey, 0L);
        }
    }

    public void clearHostTargets(String pairKey, String hostId) {
        String bucketKey = hostTargetsBucketKey(pairKey, hostId);
        if (bucketKey.isEmpty()) return;
        synchronized (lock) {
            hostTargetsCache.remove(bucketKey);
            hostTargetsSavedAt.remove(bucketKey);
            values.remove(bucketKey);
        }
    }

    // ==================== 群列表热缓存 ====================

    public void saveRoomProjects(String pairKey, List<ProjectRoomClient.Project> projects) {
        saveRoomProjectsAt(pairKey, projects, System.currentTimeMillis());
    }

    public void saveRoomProjectsAt(
            String pairKey,
            List<ProjectRoomClient.Project> projects,
            long savedAtMs
    ) {
        String bucketKey = roomProjectsBucketKey(pairKey);
        if (bucketKey.isEmpty()) return;
        List<ProjectRoomClient.Project> cleanList = new ArrayList<>();
        if (projects != null) {
            for (ProjectRoomClient.Project p : projects) {
                if (p != null && !p.dir.isEmpty()) {
                    cleanList.add(p);
                }
            }
        }
        long ts = savedAtMs > 0L ? savedAtMs : System.currentTimeMillis();
        synchronized (lock) {
            roomProjectsCache.put(bucketKey, Collections.unmodifiableList(new ArrayList<>(cleanList)));
            roomProjectsSavedAt.put(bucketKey, ts);
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            try {
                root.put("savedAtMs", ts);
                for (ProjectRoomClient.Project p : cleanList) {
                    JSONObject o = new JSONObject();
                    o.put("workspaceDir", p.dir);
                    o.put("title", !p.baseTitle.isEmpty() ? p.baseTitle : p.title);
                    o.put("active", p.active);
                    o.put("isCustomGroup", p.isCustomGroup);
                    o.put("anonymous", p.anonymousMode);
                    o.put("blindFirstRound", p.blindFirstRound);
                    o.put("memberCount", p.memberCount);
                    o.put("activeCount", p.activeCount);
                    o.put("unreadCount", p.unreadCount);
                    o.put("lastPreview", p.lastPreview);
                    if (p.lastAtMs > 0L) {
                        o.put("lastAt", Instant.ofEpochMilli(p.lastAtMs).toString());
                    }
                    arr.put(o);
                }
                root.put("projects", arr);
                values.put(bucketKey, root.toString());
            } catch (Throwable ignored) {}
        }
    }

    public List<ProjectRoomClient.Project> loadRoomProjects(String pairKey) {
        String bucketKey = roomProjectsBucketKey(pairKey);
        if (bucketKey.isEmpty()) return Collections.emptyList();
        synchronized (lock) {
            List<ProjectRoomClient.Project> mem = roomProjectsCache.get(bucketKey);
            if (mem != null) return mem;
            String raw = values.get(bucketKey);
            if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
            try {
                JSONObject root = new JSONObject(raw);
                long savedTs = root.optLong("savedAtMs", 0L);
                List<ProjectRoomClient.Project> parsed = ProjectRoomClient.projects(root);
                List<ProjectRoomClient.Project> unmod = Collections.unmodifiableList(parsed);
                roomProjectsCache.put(bucketKey, unmod);
                if (savedTs > 0L) roomProjectsSavedAt.put(bucketKey, savedTs);
                return unmod;
            } catch (Throwable ignored) {
                return Collections.emptyList();
            }
        }
    }

    public long getRoomProjectsSavedAtMs(String pairKey) {
        String bucketKey = roomProjectsBucketKey(pairKey);
        if (bucketKey.isEmpty()) return 0L;
        synchronized (lock) {
            Long cached = roomProjectsSavedAt.get(bucketKey);
            if (cached != null) return cached;
            loadRoomProjects(pairKey);
            return roomProjectsSavedAt.getOrDefault(bucketKey, 0L);
        }
    }

    public void clearRoomProjects(String pairKey) {
        String bucketKey = roomProjectsBucketKey(pairKey);
        if (bucketKey.isEmpty()) return;
        synchronized (lock) {
            roomProjectsCache.remove(bucketKey);
            roomProjectsSavedAt.remove(bucketKey);
            values.remove(bucketKey);
        }
    }

    // ==================== 内部持久化与排序 ====================

    private static final Comparator<SpaceEntry> ORDERED_SPACE_COMPARATOR = (a, b) -> {
        if (a == b) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        if (a.pinned != b.pinned) {
            return a.pinned ? -1 : 1;
        }
        if (a.pinned) {
            long actA = Math.max(a.lastActivityMs, a.lastVisitedMs);
            long actB = Math.max(b.lastActivityMs, b.lastVisitedMs);
            if (actA != actB) return Long.compare(actB, actA);
            if (a.lastVisitedMs != b.lastVisitedMs) return Long.compare(b.lastVisitedMs, a.lastVisitedMs);
        } else {
            if (a.lastVisitedMs != b.lastVisitedMs) return Long.compare(b.lastVisitedMs, a.lastVisitedMs);
            if (a.lastActivityMs != b.lastActivityMs) return Long.compare(b.lastActivityMs, a.lastActivityMs);
        }
        return a.spaceId.compareTo(b.spaceId);
    };

    private void loadFromStorageLocked() {
        spaces.clear();
        fullDrafts.clear();
        lastActiveSpaceId = clean(values.get(KEY_LAST_ACTIVE));
        lastExitedSpaceId = clean(values.get(KEY_LAST_EXITED));

        String rawDrafts = values.get(KEY_DRAFTS);
        if (rawDrafts != null && !rawDrafts.trim().isEmpty()) {
            try {
                JSONObject obj = new JSONObject(rawDrafts);
                java.util.Iterator<String> it = obj.keys();
                while (it.hasNext()) {
                    String k = clean(it.next());
                    String v = obj.optString(k, "");
                    if (!k.isEmpty() && !v.trim().isEmpty()) {
                        fullDrafts.put(k, v);
                    }
                }
            } catch (Throwable ignored) {}
        }

        String rawSpaces = values.get(KEY_SPACES);
        if (rawSpaces != null && !rawSpaces.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(rawSpaces);
                for (int i = 0; i < arr.length(); i++) {
                    SpaceEntry entry = SpaceEntry.fromJson(arr.optJSONObject(i));
                    if (entry != null && !entry.spaceId.isEmpty()) {
                        spaces.put(entry.spaceId, entry);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void trimOverflowLocked() {
        if (spaces.size() <= MAX_PERSISTED_SPACES) return;
        List<SpaceEntry> ordered = new ArrayList<>(spaces.values());
        ordered.sort(ORDERED_SPACE_COMPARATOR);
        while (ordered.size() > MAX_PERSISTED_SPACES) {
            int dropIdx = -1;
            for (int i = ordered.size() - 1; i >= 0; i--) {
                SpaceEntry candidate = ordered.get(i);
                if (!candidate.pinned && !candidate.spaceId.equals(lastActiveSpaceId)) {
                    dropIdx = i;
                    break;
                }
            }
            if (dropIdx < 0) {
                dropIdx = ordered.size() - 1;
            }
            SpaceEntry dropped = ordered.remove(dropIdx);
            spaces.remove(dropped.spaceId);
            fullDrafts.remove(dropped.spaceId);
        }
    }

    private void persistSpacesAndPointersLocked() {
        JSONArray arr = new JSONArray();
        for (SpaceEntry entry : spaces.values()) {
            if (entry != null && !entry.spaceId.isEmpty()) {
                arr.put(entry.toJson());
            }
        }
        values.put(KEY_SPACES, arr.toString());
        persistPointersLocked();
    }

    private void persistPointersLocked() {
        values.put(KEY_LAST_ACTIVE, lastActiveSpaceId);
        values.put(KEY_LAST_EXITED, lastExitedSpaceId);
    }

    private void persistDraftsLocked() {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, String> e : fullDrafts.entrySet()) {
                if (!e.getKey().isEmpty() && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    obj.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable ignored) {}
        values.put(KEY_DRAFTS, obj.toString());
    }

    private void notifyListeners() {
        for (Listener l : listeners) {
            try {
                l.onSpacesChanged();
            } catch (Exception ignored) {}
        }
    }

    private static String hostTargetsBucketKey(String pairKey, String hostId) {
        String p = clean(pairKey);
        String h = clean(hostId).toLowerCase(Locale.ROOT);
        if (h.isEmpty()) return "";
        return KEY_HOST_TARGETS_PREFIX + (p.isEmpty() ? "default" : p) + "." + h;
    }

    private static String roomProjectsBucketKey(String pairKey) {
        String p = clean(pairKey);
        return KEY_ROOM_PROJECTS_PREFIX + (p.isEmpty() ? "default" : p);
    }

    private static String makeDraftPreview(String raw) {
        String s = clean(raw).replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ");
        if (s.length() <= DRAFT_PREVIEW_MAX_CHARS) return s;
        return s.substring(0, DRAFT_PREVIEW_MAX_CHARS) + "…";
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }

    private static final class PrefsValues implements Values {
        private final SharedPreferences prefs;

        PrefsValues(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public String get(String key) {
            return prefs.getString(key, "");
        }

        @Override
        public void put(String key, String value) {
            prefs.edit().putString(key, value).apply();
        }

        @Override
        public void remove(String key) {
            prefs.edit().remove(key).apply();
        }
    }

    private static final class InMemoryValues implements Values {
        private final Map<String, String> map = new HashMap<>();

        @Override
        public synchronized String get(String key) {
            return map.getOrDefault(key, "");
        }

        @Override
        public synchronized void put(String key, String value) {
            map.put(key, value == null ? "" : value);
        }

        @Override
        public synchronized void remove(String key) {
            map.remove(key);
        }
    }
}
