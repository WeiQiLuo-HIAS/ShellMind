package io.github.shellmind;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ShellMind（随身外骨骼）双账本记忆体系 (Dual-Ledger Memory Vault)：
 * 1. 瞬态跑腿账本 PocketLedger (pocket_ledger.json)：专存快递取件码、临时房间号、一次性待办（active/done/expired + TTL），绝不污染长期记忆；
 * 2. 长期做梦知识库 (USER.md + journal.jsonl + Android 原生 SQLite FTS5 全文检索引擎)：
 *    - 会话首轮冻结 USER.md 快照（<= 2000 字符），保证 96%+ KV Cache 命中率；
 *    - 仅在发生真实人类纠偏、偏好声明或跑通新经验时增量写入（无纠偏零写入）；
 * 3. 零开销脉搏钩子 TemporalPulse：无外部新事件时严格返回 "" (0 字节)，有中途插话或紧急事件时仅挂载在末尾消息。
 */
public class DualMemoryVault {

    private static final String POCKET_FILE = "pocket_ledger.json";
    private static final String MEM_DIR = "memory";
    private static final String USER_MD_FILE = "USER.md";
    private static final String JOURNAL_FILE = "journal.jsonl";
    private static final String STALE_CARDS_FILE = "memory_stale.json";
    private static final String REMOTE_CACHE_FILE = "remote_memory_cards_cache.json";
    private static final String FTS_DB_NAME = "shellmind_memory_fts.db";

    public static final class MemoryCard {
        public final String id;
        public final String text;
        public final String category;
        public final String source; // "local" | "desktop"
        public final boolean stale;
        public final long updatedAt;
        public final String remotePath; // 桌面外置皮层相对路径（如 cortex/domains/foo.md），本地卡片为空

        public MemoryCard(String id, String text, String category, String source, boolean stale, long updatedAt) {
            this(id, text, category, source, stale, updatedAt, inferRemotePath(id, source));
        }

        public MemoryCard(
                String id,
                String text,
                String category,
                String source,
                boolean stale,
                long updatedAt,
                String remotePath
        ) {
            this.id = id != null ? id.trim() : "";
            this.text = text != null ? text.trim() : "";
            this.category = (category != null && !category.trim().isEmpty()) ? category.trim() : "个人习惯";
            this.source = (source != null && !source.trim().isEmpty()) ? source.trim() : "local";
            this.stale = stale;
            this.updatedAt = updatedAt;
            String cleanPath = remotePath != null ? remotePath.trim() : "";
            if (cleanPath.isEmpty()) {
                cleanPath = inferRemotePath(this.id, this.source);
            }
            this.remotePath = cleanPath;
        }

        private static String inferRemotePath(String id, String source) {
            String cleanId = id != null ? id.trim() : "";
            if ("desktop".equalsIgnoreCase(source) && cleanId.startsWith("cortex/")) {
                return cleanId;
            }
            return "";
        }

        public boolean isDesktopCortexCard() {
            return "desktop".equalsIgnoreCase(source)
                    && remotePath != null
                    && remotePath.startsWith("cortex/");
        }

        public MemoryCard withStale(boolean newStale, long newUpdatedAt) {
            return new MemoryCard(id, text, category, source, newStale, newUpdatedAt, remotePath);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                if (!remotePath.isEmpty()) {
                    o.put("path", remotePath);
                }
                o.put("text", text);
                o.put("category", category);
                o.put("source", source);
                o.put("stale", stale);
                o.put("updatedAt", updatedAt);
            } catch (Throwable ignored) {}
            return o;
        }
    }
    static final String DEFAULT_USER_MD = "";

    private static final String LEGACY_PRESET_USER_MD = "# 个人偏好与习惯\n"
            + "- 回答尽量简明扼要，先给结论再列要点\n"
            + "- 查出行路线优先考虑地铁和高铁\n"
            + "- 推荐餐厅时避开太辣的菜";

    private static volatile String frozenUserMarkdown;
    private static volatile boolean ftsNativeReady = true;
    private static volatile int ftsEngineMode = 0; // 0=未探测, 1=FTS4, 2=FALLBACK
    private static volatile String ftsTableName = "memory_fts4";
    private static volatile String ftsEngineLabel = "FTS4 (unicode61)";
    private static final Deque<String> PENDING_PULSES = new ArrayDeque<>();
    private static final AtomicLong POCKET_SEQ = new AtomicLong(0L);

    private static long nextPocketId(JSONArray existing) {
        long maxExisting = 0L;
        if (existing != null) {
            for (int i = 0; i < existing.length(); i++) {
                JSONObject it = existing.optJSONObject(i);
                if (it != null) {
                    long curId = it.optLong("id", 0L);
                    if (curId > maxExisting) maxExisting = curId;
                }
            }
        }
        long candidate = Math.max(System.currentTimeMillis(), maxExisting + 1L);
        while (true) {
            long prev = POCKET_SEQ.get();
            long next = Math.max(candidate, prev + 1L);
            if (POCKET_SEQ.compareAndSet(prev, next)) {
                return next;
            }
        }
    }

    // ==================== 1. 一本多相瞬态跑腿账本 (PocketLedger) ====================

    public static synchronized JSONArray loadPocketItems(Context ctx, boolean onlyActive) {
        File f = new File(ctx.getFilesDir(), POCKET_FILE);
        JSONArray all = new JSONArray();
        if (f.exists() && f.length() > 2) {
            try (FileInputStream fis = new FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                int n = fis.read(buf);
                if (n > 0) {
                    all = new JSONArray(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
        }

        long now = System.currentTimeMillis();
        boolean dirty = false;
        JSONArray filtered = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item == null) continue;
            String st = item.optString("status", "active");
            long ttlAt = item.optLong("ttlAt", 0);
            if ("active".equals(st) && ttlAt > 0 && now > ttlAt) {
                try {
                    item.put("status", "expired");
                    dirty = true;
                    st = "expired";
                } catch (Exception ignored) {}
            }
            if (!onlyActive || "active".equals(st)) {
                filtered.put(item);
            }
        }
        if (dirty) {
            savePocketArrayQuietly(ctx, all);
        }
        return filtered;
    }

    public static synchronized JSONObject addPocketItem(
            Context ctx,
            String lens,
            String topic,
            String note,
            int ttlHours
    ) {
        JSONArray all = loadPocketItems(ctx, false);
        // 去重：若已有相同 topic 且处于 active 状态则直接刷新备注与过期时间
        long now = System.currentTimeMillis();
        long ttlAt = now + Math.max(1, ttlHours) * 3600_000L;
        for (int i = 0; i < all.length(); i++) {
            JSONObject cur = all.optJSONObject(i);
            if (cur != null && "active".equals(cur.optString("status"))
                    && topic.equalsIgnoreCase(cur.optString("topic"))) {
                try {
                    cur.put("note", note);
                    cur.put("ttlAt", ttlAt);
                    savePocketArrayQuietly(ctx, all);
                    return cur;
                } catch (Exception ignored) {}
            }
        }

        JSONObject entry = new JSONObject();
        try {
            entry.put("id", nextPocketId(all));
            entry.put("lens", lens != null && !lens.isEmpty() ? lens : "errand");
            entry.put("topic", topic);
            entry.put("note", note != null ? note : "");
            entry.put("status", "active");
            entry.put("createdAt", now);
            entry.put("ttlAt", ttlAt);
        } catch (Exception ignored) {}

        JSONArray updated = new JSONArray();
        updated.put(entry);
        for (int i = 0; i < Math.min(all.length(), 49); i++) {
            updated.put(all.opt(i));
        }
        savePocketArrayQuietly(ctx, updated);
        return entry;
    }

    public static synchronized boolean markPocketDone(Context ctx, String idOrKeyword) {
        if (idOrKeyword == null || idOrKeyword.trim().isEmpty()) return false;
        String q = idOrKeyword.trim();
        JSONArray all = loadPocketItems(ctx, false);
        boolean hit = false;
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item == null) continue;
            if (q.equals(item.optString("id"))
                    || ("active".equals(item.optString("status"))
                        && (item.optString("topic").contains(q) || item.optString("note").contains(q)))) {
                try {
                    item.put("status", "done");
                    hit = true;
                } catch (Exception ignored) {}
            }
        }
        if (hit) savePocketArrayQuietly(ctx, all);
        return hit;
    }

    public static synchronized boolean updatePocketItem(
            Context ctx,
            long id,
            String newTopic,
            String newNote
    ) {
        if (ctx == null) return false;
        JSONArray all = loadPocketItems(ctx, false);
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item == null) continue;
            long itemId = item.optLong("id", -1L);
            long createdAt = item.optLong("createdAt", -1L);
            String idStr = item.optString("id", "");
            if (itemId == id || createdAt == id || String.valueOf(id).equals(idStr)) {
                try {
                    if (newTopic != null) item.put("topic", newTopic.trim());
                    if (newNote != null) item.put("note", newNote.trim());
                    savePocketArrayQuietly(ctx, all);
                    return true;
                } catch (Exception ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    public static synchronized boolean updatePocketItem(
            Context ctx,
            String id,
            String newTopic,
            String newNote
    ) {
        if (ctx == null || id == null || id.trim().isEmpty()) return false;
        String cleanId = id.trim();
        JSONArray all = loadPocketItems(ctx, false);
        for (int i = 0; i < all.length(); i++) {
            JSONObject item = all.optJSONObject(i);
            if (item == null) continue;
            if (cleanId.equals(item.optString("id", ""))) {
                try {
                    if (newTopic != null) item.put("topic", newTopic.trim());
                    if (newNote != null) item.put("note", newNote.trim());
                    savePocketArrayQuietly(ctx, all);
                    return true;
                } catch (Exception ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    public static synchronized String buildActivePocketPromptSummary(Context ctx, int maxItems) {
        if (ctx == null) return "";
        return buildActivePocketPromptSummary(loadPocketItems(ctx, true), maxItems);
    }

    static String buildActivePocketPromptSummary(JSONArray activeItems, int maxItems) {
        if (activeItems == null || activeItems.length() == 0) return "";
        int limit = Math.max(1, Math.min(20, maxItems));
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < activeItems.length(); i++) {
            JSONObject item = activeItems.optJSONObject(i);
            if (item == null) continue;
            if (!"active".equals(item.optString("status", "active"))) continue;
            String topic = item.optString("topic", "").trim();
            String note = item.optString("note", "").trim();
            if (topic.isEmpty() && note.isEmpty()) continue;
            list.add(item);
        }
        if (list.isEmpty()) return "";
        list.sort((a, b) -> Long.compare(b.optLong("createdAt", 0L), a.optLong("createdAt", 0L)));
        StringBuilder sb = new StringBuilder();
        int count = Math.min(limit, list.size());
        for (int i = 0; i < count; i++) {
            JSONObject item = list.get(i);
            String topic = item.optString("topic", "").trim();
            String note = item.optString("note", "").trim();
            sb.append("- ");
            if (!topic.isEmpty() && !note.isEmpty() && !note.equals(topic)) {
                if (note.startsWith(topic)) {
                    sb.append(note);
                } else {
                    sb.append(topic).append("：").append(note);
                }
            } else {
                sb.append(!note.isEmpty() ? note : topic);
            }
            if (i + 1 < count) sb.append('\n');
        }
        return sb.toString();
    }

    private static void savePocketArrayQuietly(Context ctx, JSONArray arr) {
        try (FileOutputStream fos = new FileOutputStream(new File(ctx.getFilesDir(), POCKET_FILE))) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    // ==================== 2. 长期做梦知识库 (USER.md + journal.jsonl + SQLite FTS5) ====================

    private static File ensureMemDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), MEM_DIR);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static boolean isLegacyPresetUserMd(String content) {
        if (content == null) return true;
        String trimmed = content.trim();
        if (trimmed.isEmpty()) return true;
        String norm = trimmed.replace("\r\n", "\n");
        return norm.equals(LEGACY_PRESET_USER_MD)
                || norm.startsWith("# 用户画像与长期习惯 (USER.md)\n- 进度汇报铁律")
                || norm.startsWith("# USER.md — 机主偏好与本机长期经验\n- 进度汇报铁律");
    }

    public static synchronized String readUserMarkdown(Context ctx) {
        File f = new File(ensureMemDir(ctx), USER_MD_FILE);
        if (!f.exists()) {
            return "";
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 8192)];
            int n = fis.read(buf);
            String cur = n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "";
            if (isLegacyPresetUserMd(cur)) {
                writeUserMarkdown(ctx, "");
                return "";
            }
            return cur;
        } catch (Throwable t) {
            return "";
        }
    }

    public static synchronized void writeUserMarkdown(Context ctx, String content) {
        if (content == null) content = "";
        String bounded = content.length() > 2000 ? content.substring(0, 2000) : content;
        File f = new File(ensureMemDir(ctx), USER_MD_FILE);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(bounded.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
        if (bounded.trim().isEmpty()) {
            deleteFromFtsQuietly(ctx, "user_md");
        } else {
            indexIntoFts(ctx, "user_md", "preference", "机主长期偏好 USER.md", bounded);
        }
        resetFrozenSessionCache();
    }

    /**
     * 过滤掉已在 memory_stale.json 中标记为过时的 USER.md 条目，确保注入给模型的长期偏好均为当前生效规则。
     */
    static String filterActiveUserMarkdown(String userMd, Set<String> staleKeys) {
        if (userMd == null || userMd.trim().isEmpty()) return "";
        if (staleKeys == null || staleKeys.isEmpty()) return userMd;

        String[] lines = userMd.split("\\r?\\n", -1);
        List<String> kept = new ArrayList<>();
        int idx = 1;
        int keptBullets = 0;
        boolean hadAnyBullet = false;

        for (String line : lines) {
            String t = line != null ? line.trim() : "";
            if (t.startsWith("- ") || t.startsWith("* ")) {
                String content = t.substring(2).trim();
                if (!content.isEmpty()) {
                    String pureContent = content;
                    if (pureContent.startsWith("[")) {
                        int close = pureContent.indexOf(']');
                        if (close > 1 && close < 14) {
                            pureContent = pureContent.substring(close + 1).trim();
                        }
                    }
                    if (!pureContent.isEmpty()) {
                        hadAnyBullet = true;
                        String id = "local_pref_" + idx++;
                        String key = computeMemoryCardKey(id, pureContent);
                        boolean stale = staleKeys.contains(key) || staleKeys.contains("id:" + id);
                        if (stale) {
                            continue;
                        }
                        keptBullets++;
                    }
                }
            }
            kept.add(line != null ? line : "");
        }

        if (hadAnyBullet && keptBullets == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(kept.get(i));
        }
        return sb.toString().trim();
    }

    static synchronized String getFilteredUserMarkdownFromDir(File memDir, String rawUserMd) {
        if (rawUserMd == null || rawUserMd.trim().isEmpty()) return "";
        Set<String> staleKeys = loadStaleKeys(memDir);
        return filterActiveUserMarkdown(rawUserMd, staleKeys);
    }

    public static synchronized String getFrozenUserMarkdown(Context ctx) {
        if (frozenUserMarkdown == null) {
            if (ctx == null) return "";
            String raw = readUserMarkdown(ctx);
            frozenUserMarkdown = getFilteredUserMarkdownFromDir(ensureMemDir(ctx), raw);
        }
        return frozenUserMarkdown;
    }

    public static synchronized void resetFrozenSessionCache() {
        frozenUserMarkdown = null;
    }

    /**
     * 水位线增量做梦归档：仅在发生真实人类纠偏、偏好声明或新避坑经验时写入 journal.jsonl 与 FTS5 索引
     */
    public static synchronized String appendDreamingMemory(
            Context ctx,
            String kind,
            String title,
            String body,
            boolean alsoPinToUserMd
    ) {
        if (body == null || body.trim().isEmpty()) return "空记忆已跳过";
        String docId = "mem_" + System.currentTimeMillis();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date());

        try {
            JSONObject lineObj = new JSONObject();
            lineObj.put("id", docId);
            lineObj.put("ts", ts);
            lineObj.put("kind", kind != null ? kind : "experience");
            lineObj.put("title", title != null ? title : "");
            lineObj.put("body", body.trim());

            File jf = new File(ensureMemDir(ctx), JOURNAL_FILE);
            try (FileOutputStream fos = new FileOutputStream(jf, true)) {
                fos.write((lineObj.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}

        indexIntoFts(ctx, docId, kind != null ? kind : "experience",
                title != null ? title : "经验记录", body.trim());

        if (alsoPinToUserMd) {
            String cur = readUserMarkdown(ctx).trim();
            if (cur.isEmpty()) {
                cur = "# 个人偏好与习惯";
            }
            String bullet = "\n- [" + (title != null && !title.isEmpty() ? title : "偏好") + "] " + body.trim();
            if (!cur.contains(body.trim())) {
                String merged = cur + bullet;
                if (merged.length() > 2000) {
                    merged = merged.substring(merged.length() - 2000);
                }
                writeUserMarkdown(ctx, merged + "\n");
            }
        }
        return "已归档至长期记忆库 (" + docId + ", FTS=" + ftsEngineLabel + ")";
    }

    private static synchronized SQLiteDatabase openMemoryDb(Context ctx) {
        SQLiteDatabase db = ctx.openOrCreateDatabase(FTS_DB_NAME, Context.MODE_PRIVATE, null);
        // 直接使用全 Android 版本内置的 FTS4 (unicode61)，避免向未编译 FTS5 的系统 SQLite 发起建表导致 logcat 刷报错
        if (ftsEngineMode != 2) {
            try {
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts4 USING fts4("
                        + "doc_id, kind, title, body, updated_at, tokenize=unicode61);");
                ftsEngineMode = 1;
                ftsNativeReady = true;
                ftsTableName = "memory_fts4";
                ftsEngineLabel = "FTS4 (unicode61)";
                return db;
            } catch (Throwable fts4Err) {
                ftsEngineMode = 2;
            }
        }
        ftsNativeReady = false;
        ftsTableName = "memory_fallback";
        ftsEngineLabel = "LIKE-Fallback";
        db.execSQL("CREATE TABLE IF NOT EXISTS memory_fallback ("
                + "doc_id TEXT PRIMARY KEY, kind TEXT, title TEXT, body TEXT, updated_at TEXT);");
        return db;
    }

    private static synchronized void deleteFromFtsQuietly(Context ctx, String docId) {
        if (ctx == null || docId == null || docId.isEmpty()) return;
        SQLiteDatabase db = null;
        try {
            db = openMemoryDb(ctx);
            db.execSQL("DELETE FROM " + ftsTableName + " WHERE doc_id = ?", new Object[]{docId});
        } catch (Throwable ignored) {
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    private static synchronized void indexIntoFts(Context ctx, String docId, String kind, String title, String body) {
        SQLiteDatabase db = null;
        try {
            db = openMemoryDb(ctx);
            String nowStr = String.valueOf(System.currentTimeMillis());
            if (ftsNativeReady) {
                db.execSQL("DELETE FROM " + ftsTableName + " WHERE doc_id = ?", new Object[]{docId});
                db.execSQL("INSERT INTO " + ftsTableName + "(doc_id, kind, title, body, updated_at) VALUES(?,?,?,?,?)",
                        new Object[]{docId, kind, title, body, nowStr});
            } else {
                db.execSQL("INSERT OR REPLACE INTO memory_fallback(doc_id, kind, title, body, updated_at) VALUES(?,?,?,?,?)",
                        new Object[]{docId, kind, title, body, nowStr});
            }
        } catch (Throwable ignored) {
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    static String buildFtsPrefixQuery(String rawQuery) {
        if (rawQuery == null) return "";
        String cleaned = rawQuery.trim().replace("\"", "").replace("*", "");
        return cleaned.isEmpty() ? "" : ("\"" + cleaned + "\"*");
    }

    public static synchronized JSONArray searchMemoryFts(Context ctx, String query, int limit) {
        JSONArray results = new JSONArray();
        if (query == null || query.trim().isEmpty()) return results;
        String q = query.trim();
        int max = Math.max(1, Math.min(20, limit));
        SQLiteDatabase db = null;
        Cursor c = null;
        try {
            db = openMemoryDb(ctx);
            if (ftsNativeReady) {
                String safeMatch = buildFtsPrefixQuery(q);
                if (!safeMatch.isEmpty()) {
                    try {
                        c = db.rawQuery("SELECT doc_id, kind, title, body FROM " + ftsTableName
                                        + " WHERE " + ftsTableName + " MATCH ? LIMIT ?",
                                new String[]{safeMatch, String.valueOf(max)});
                    } catch (Throwable ignored) {}
                }
                if (c == null || c.getCount() == 0) {
                    if (c != null) c.close();
                    String like = "%" + q + "%";
                    c = db.rawQuery("SELECT doc_id, kind, title, body FROM " + ftsTableName
                                    + " WHERE title LIKE ? OR body LIKE ? LIMIT ?",
                            new String[]{like, like, String.valueOf(max)});
                }
            } else {
                String like = "%" + q + "%";
                c = db.rawQuery("SELECT doc_id, kind, title, body FROM memory_fallback WHERE title LIKE ? OR body LIKE ? LIMIT ?",
                        new String[]{like, like, String.valueOf(max)});
            }

            while (c != null && c.moveToNext()) {
                JSONObject hit = new JSONObject();
                hit.put("id", c.getString(0));
                hit.put("kind", c.getString(1));
                hit.put("title", c.getString(2));
                hit.put("body", c.getString(3));
                results.put(hit);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
        return results;
    }

    public static synchronized boolean isFtsSupported(Context ctx) {
        return isFts5Supported(ctx);
    }

    public static synchronized boolean isFts5Supported(Context ctx) {
        SQLiteDatabase db = null;
        try {
            db = openMemoryDb(ctx);
            return ftsNativeReady;
        } catch (Throwable t) {
            return false;
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    public static synchronized String getFtsEngineLabel(Context ctx) {
        isFts5Supported(ctx);
        return ftsEngineLabel;
    }

    // ==================== 3. 零开销尾部时间脉搏 (TemporalPulse) ====================

    public static synchronized void enqueuePulse(String eventNote) {
        if (eventNote == null || eventNote.trim().isEmpty()) return;
        while (PENDING_PULSES.size() >= 8) PENDING_PULSES.pollFirst();
        PENDING_PULSES.addLast(eventNote.trim());
    }

    /**
     * 无新人类插话或异步事件时严格返回 "" (0 字节)，绝不破坏云端历史前缀缓存
     */
    public static synchronized String drainTailPulseBlock() {
        if (PENDING_PULSES.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n<sync-pulse>\n");
        while (!PENDING_PULSES.isEmpty()) {
            sb.append("- ").append(PENDING_PULSES.pollFirst()).append('\n');
        }
        sb.append("</sync-pulse>");
        return sb.toString();
    }

    // ==================== 4. 外置皮层人话记忆卡片与双向同步标过时 ====================

    public static String computeMemoryCardKey(String id, String text) {
        String cleanText = text != null ? text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") : "";
        if (!cleanText.isEmpty()) return "txt:" + cleanText;
        String cleanId = id != null ? id.trim() : "";
        return cleanId.isEmpty() ? "" : ("id:" + cleanId);
    }

    private static Set<String> loadStaleKeys(File memDir) {
        Set<String> keys = new LinkedHashSet<>();
        if (memDir == null) return keys;
        File f = new File(memDir, STALE_CARDS_FILE);
        if (!f.exists() || f.length() <= 2) return keys;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 65536)];
            int n = fis.read(buf);
            if (n > 0) {
                JSONArray arr = new JSONArray(new String(buf, 0, n, StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty()) keys.add(k);
                }
            }
        } catch (Throwable ignored) {}
        return keys;
    }

    private static void saveStaleKeys(File memDir, Set<String> keys) {
        if (memDir == null) return;
        if (!memDir.exists()) memDir.mkdirs();
        JSONArray arr = new JSONArray();
        for (String k : keys) arr.put(k);
        try (FileOutputStream fos = new FileOutputStream(new File(memDir, STALE_CARDS_FILE))) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static synchronized List<MemoryCard> loadHumanMemoryCards(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        return loadHumanMemoryCardsFromDir(ensureMemDir(ctx), readUserMarkdown(ctx));
    }

    static synchronized List<MemoryCard> loadHumanMemoryCardsFromDir(File memDir, String userMd) {
        Map<String, MemoryCard> map = new LinkedHashMap<>();
        Set<String> staleKeys = loadStaleKeys(memDir);
        long now = System.currentTimeMillis();

        // 1. 解析 USER.md 列表项
        if (userMd != null && !userMd.trim().isEmpty()) {
            int idx = 1;
            for (String line : userMd.split("\\r?\\n")) {
                String t = line != null ? line.trim() : "";
                if (!t.startsWith("- ") && !t.startsWith("* ")) continue;
                String content = t.substring(2).trim();
                if (content.isEmpty()) continue;
                String category = "个人习惯";
                if (content.startsWith("[")) {
                    int close = content.indexOf(']');
                    if (close > 1 && close < 14) {
                        category = content.substring(1, close).trim();
                        content = content.substring(close + 1).trim();
                    }
                }
                if (content.isEmpty()) continue;
                String id = "local_pref_" + idx++;
                String key = computeMemoryCardKey(id, content);
                boolean stale = staleKeys.contains(key) || staleKeys.contains("id:" + id);
                map.put(key, new MemoryCard(id, content, category, "local", stale, now));
            }
        }

        // 2. 解析 journal.jsonl 增量经验条目
        if (memDir != null) {
            File jf = new File(memDir, JOURNAL_FILE);
            if (jf.exists() && jf.length() > 2) {
                try (FileInputStream fis = new FileInputStream(jf)) {
                    byte[] buf = new byte[(int) Math.min(jf.length(), 262144)];
                    int n = fis.read(buf);
                    if (n > 0) {
                        String raw = new String(buf, 0, n, StandardCharsets.UTF_8);
                        String[] lines = raw.split("\\r?\\n");
                        for (int i = lines.length - 1; i >= 0 && map.size() < 40; i--) {
                            String l = lines[i] != null ? lines[i].trim() : "";
                            if (l.isEmpty()) continue;
                            try {
                                JSONObject obj = new JSONObject(l);
                                String id = obj.optString("id", "journal_" + i).trim();
                                String body = obj.optString("body", "").trim();
                                String title = obj.optString("title", "").trim();
                                String kind = obj.optString("kind", "").trim();
                                if (body.isEmpty()) continue;
                                String cat = !title.isEmpty() ? title : ("preference".equals(kind) ? "个人习惯" : "记下的事");
                                String key = computeMemoryCardKey(id, body);
                                if (!map.containsKey(key)) {
                                    boolean stale = staleKeys.contains(key) || staleKeys.contains("id:" + id);
                                    map.put(key, new MemoryCard(id, body, cat, "local", stale, now));
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        return new ArrayList<>(map.values());
    }

    public static synchronized boolean markMemoryCardStale(
            Context ctx, String cardId, String cardText, boolean stale
    ) {
        if (ctx == null) return false;
        boolean changed = markMemoryCardStaleInDir(ensureMemDir(ctx), cardId, cardText, stale);
        resetFrozenSessionCache();
        return changed;
    }

    static synchronized boolean markMemoryCardStaleInDir(
            File memDir, String cardId, String cardText, boolean stale
    ) {
        if (memDir == null) return false;
        String txtKey = computeMemoryCardKey(cardId, cardText);
        String idKey = (cardId != null && !cardId.trim().isEmpty()) ? ("id:" + cardId.trim()) : "";
        if (txtKey.isEmpty() && idKey.isEmpty()) return false;
        Set<String> keys = loadStaleKeys(memDir);
        boolean changed;
        if (stale) {
            changed = (!txtKey.isEmpty() && keys.add(txtKey)) | (!idKey.isEmpty() && keys.add(idKey));
        } else {
            changed = (!txtKey.isEmpty() && keys.remove(txtKey)) | (!idKey.isEmpty() && keys.remove(idKey));
        }
        saveStaleKeys(memDir, keys);
        return changed;
    }

    private static final Pattern ISO_FRACTION_PATTERN = Pattern.compile("\\.(\\d+)");
    private static final Pattern ISO_TZ_COLON_PATTERN = Pattern.compile("([+-]\\d{2}):(\\d{2})$");

    /**
     * 解析桌面外置皮层 `/api/exoskeleton/memory/cards` 返回的 JSON（纯 JVM 可单测）。
     * 优先解析顶层平铺数组（cards / items / memories / data）；若不存在或为空，
     * 自动回退遍历合并分组字段（canon / domains / playbooks / archive，其中 archive 默认 stale=true）。
     */
    public static List<MemoryCard> parseRemoteMemoryCardsJson(String rawJson) {
        List<MemoryCard> out = new ArrayList<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        try {
            String trimmed = rawJson.trim();
            Set<String> seenKeys = new LinkedHashSet<>();
            if (trimmed.startsWith("[")) {
                appendParsedRemoteCards(new JSONArray(trimmed), "电脑记忆", false, out, seenKeys);
                return out;
            }
            JSONObject obj = new JSONObject(trimmed);
            JSONArray topArr = firstNonEmptyJsonArray(
                    obj.optJSONArray("cards"),
                    obj.optJSONArray("items"),
                    obj.optJSONArray("memories"),
                    obj.optJSONArray("data")
            );
            if (topArr != null) {
                appendParsedRemoteCards(topArr, "电脑记忆", false, out, seenKeys);
                return out;
            }
            // 回退遍历合并分组结构
            appendParsedRemoteCards(obj.optJSONArray("canon"), "核心原则", false, out, seenKeys);
            appendParsedRemoteCards(obj.optJSONArray("domains"), "领域知识", false, out, seenKeys);
            appendParsedRemoteCards(obj.optJSONArray("playbooks"), "经验做法", false, out, seenKeys);
            appendParsedRemoteCards(obj.optJSONArray("archive"), "已归档", true, out, seenKeys);
        } catch (Throwable ignored) {}
        return out;
    }

    private static JSONArray firstNonEmptyJsonArray(JSONArray... candidates) {
        if (candidates == null) return null;
        for (JSONArray arr : candidates) {
            if (arr != null && arr.length() > 0) return arr;
        }
        return null;
    }

    private static void appendParsedRemoteCards(
            JSONArray arr,
            String defaultCategory,
            boolean defaultStale,
            List<MemoryCard> out,
            Set<String> seenKeys
    ) {
        if (arr == null || arr.length() == 0) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject c = arr.optJSONObject(i);
            if (c == null) continue;
            String pathField = c.optString("path", "").trim();
            String rawId = c.optString("id", c.optString("cardId", "")).trim();
            String remotePath = !pathField.isEmpty()
                    ? pathField
                    : (rawId.startsWith("cortex/") ? rawId : "");
            String id = !pathField.isEmpty()
                    ? pathField
                    : (!rawId.isEmpty() ? rawId : ("desk_" + out.size() + "_" + i));

            String displayText = buildRemoteCardDisplayText(c);
            if (displayText.isEmpty()) continue;

            String cat = normalizeRemoteCategory(c, defaultCategory);
            String status = c.optString("status", "").trim().toLowerCase(Locale.ROOT);
            boolean statusStale = "stale".equals(status)
                    || "archived".equals(status)
                    || "obsolete".equals(status);
            boolean pathArchive = remotePath.startsWith("cortex/archive/");
            boolean stale = defaultStale
                    || statusStale
                    || pathArchive
                    || c.optBoolean("stale", false)
                    || c.optBoolean("obsolete", false);

            long updatedAt = parseRemoteUpdatedAtMs(c);
            String dedupKey = !remotePath.isEmpty()
                    ? ("path:" + remotePath)
                    : computeMemoryCardKey(id, displayText);
            if (!dedupKey.isEmpty() && !seenKeys.add(dedupKey)) {
                continue;
            }
            out.add(new MemoryCard(id, displayText, cat, "desktop", stale, updatedAt, remotePath));
        }
    }

    private static String buildRemoteCardDisplayText(JSONObject c) {
        String title = c.optString("title", "").trim();
        String summary = c.optString("summary", "").trim();
        String textField = c.optString("text", "").trim();
        String contentField = c.optString("content", "").trim();
        String bodyField = c.optString("body", "").trim();

        String detail = !summary.isEmpty() ? summary
                : (!textField.isEmpty() ? textField
                : (!contentField.isEmpty() ? contentField : bodyField));

        if (!title.isEmpty() && detail.equals(title)) {
            if (!textField.isEmpty() && !textField.equals(title)) {
                detail = textField;
            } else if (!contentField.isEmpty() && !contentField.equals(title)) {
                detail = contentField;
            } else if (!bodyField.isEmpty() && !bodyField.equals(title)) {
                detail = bodyField;
            }
        }

        if (!title.isEmpty() && !detail.isEmpty() && !detail.equals(title) && !detail.startsWith(title)) {
            return title + "\n" + detail;
        }
        return !detail.isEmpty() ? detail : title;
    }

    private static String normalizeRemoteCategory(JSONObject c, String defaultCategory) {
        String raw = c.optString("category",
                c.optString("tag", c.optString("kind", ""))).trim();
        String domain = c.optString("domain", "").trim();
        String low = raw.toLowerCase(Locale.ROOT);
        if ("canon".equals(low)) return "核心原则";
        if ("domain".equals(low) || "domains".equals(low)) {
            return !domain.isEmpty() ? domain : "领域知识";
        }
        if ("playbook".equals(low) || "playbooks".equals(low)) return "经验做法";
        if ("archive".equals(low) || "archived".equals(low)) return "已归档";
        if (!raw.isEmpty()) return raw;
        if (!domain.isEmpty()) return domain;
        return (defaultCategory != null && !defaultCategory.isEmpty()) ? defaultCategory : "电脑记忆";
    }

    static long parseRemoteUpdatedAtMs(JSONObject c) {
        if (c != null) {
            long ms = c.optLong("updatedAtMs", 0L);
            if (ms > 0L) return ms;
            Object raw = c.opt("updatedAt");
            if (raw == null || JSONObject.NULL.equals(raw)) {
                raw = c.opt("ts");
            }
            if (raw instanceof Number) {
                long v = ((Number) raw).longValue();
                if (v > 0L) return v;
            } else if (raw instanceof String) {
                long parsed = parseTimestampStringMs((String) raw);
                if (parsed > 0L) return parsed;
            }
        }
        return System.currentTimeMillis();
    }

    static long parseTimestampStringMs(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim();
        if (s.isEmpty()) return -1L;
        if (s.matches("^\\d{10,16}$")) {
            try {
                long v = Long.parseLong(s);
                if (v > 0L) return v;
            } catch (NumberFormatException ignored) {}
        }
        // 将 ISO-8601 小数秒规范化为精确 3 位毫秒，防止微秒/1位毫秒被 SimpleDateFormat 误解析
        String norm = s;
        Matcher fm = ISO_FRACTION_PATTERN.matcher(norm);
        if (fm.find()) {
            String frac = fm.group(1);
            String ms3 = frac.length() >= 3
                    ? frac.substring(0, 3)
                    : (frac + "000").substring(0, 3);
            norm = norm.substring(0, fm.start()) + "." + ms3 + norm.substring(fm.end());
        }
        String[] patterns;
        boolean hasOffset = false;
        if (norm.endsWith("Z") || norm.endsWith("z")) {
            norm = norm.substring(0, norm.length() - 1) + "Z";
            patterns = new String[]{
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss'Z'"
            };
        } else if (ISO_TZ_COLON_PATTERN.matcher(norm).find()) {
            norm = ISO_TZ_COLON_PATTERN.matcher(norm).replaceFirst("$1$2");
            hasOffset = true;
            patterns = new String[]{
                    "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
                    "yyyy-MM-dd'T'HH:mm:ssZ"
            };
        } else if (norm.matches(".*[+-]\\d{4}$")) {
            hasOffset = true;
            patterns = new String[]{
                    "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
                    "yyyy-MM-dd'T'HH:mm:ssZ"
            };
        } else {
            patterns = new String[]{
                    "yyyy-MM-dd'T'HH:mm:ss.SSS",
                    "yyyy-MM-dd'T'HH:mm:ss",
                    "yyyy-MM-dd HH:mm:ss"
            };
        }
        for (String pat : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(pat, Locale.ROOT);
                sdf.setLenient(false);
                if (!hasOffset) {
                    sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                }
                Date d = sdf.parse(norm);
                if (d != null && d.getTime() > 0L) {
                    return d.getTime();
                }
            } catch (Throwable ignored) {}
        }
        return -1L;
    }

    /**
     * 合并本地与电脑外置皮层记忆卡片（优先保留最新/远端记录并按文本规范化去重）。
     */
    public static List<MemoryCard> mergeLocalAndRemoteCards(
            List<MemoryCard> localCards,
            List<MemoryCard> remoteCards
    ) {
        Map<String, MemoryCard> merged = new LinkedHashMap<>();
        if (remoteCards != null) {
            for (MemoryCard c : remoteCards) {
                if (c == null || c.text.isEmpty()) continue;
                String key = computeMemoryCardKey(c.id, c.text);
                if (!key.isEmpty()) merged.put(key, c);
            }
        }
        if (localCards != null) {
            for (MemoryCard c : localCards) {
                if (c == null || c.text.isEmpty()) continue;
                String key = computeMemoryCardKey(c.id, c.text);
                if (key.isEmpty()) continue;
                MemoryCard existing = merged.get(key);
                if (existing == null) {
                    merged.put(key, c);
                } else if (c.stale && !existing.stale) {
                    // 本地已标过时则以本地最新人工操作为准，同时保留远端 remotePath
                    merged.put(key, existing.withStale(true, Math.max(existing.updatedAt, c.updatedAt)));
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    public static synchronized void saveCachedRemoteMemoryCards(Context ctx, List<MemoryCard> cards) {
        if (ctx == null) return;
        saveCachedRemoteMemoryCardsToDir(ensureMemDir(ctx), cards);
    }

    static synchronized void saveCachedRemoteMemoryCardsToDir(File memDir, List<MemoryCard> cards) {
        if (memDir == null) return;
        if (!memDir.exists()) memDir.mkdirs();
        JSONArray arr = new JSONArray();
        if (cards != null) {
            int limit = Math.min(cards.size(), 80);
            for (int i = 0; i < limit; i++) {
                MemoryCard c = cards.get(i);
                if (c == null || c.text.isEmpty()) continue;
                arr.put(c.toJson());
            }
        }
        try (FileOutputStream fos = new FileOutputStream(new File(memDir, REMOTE_CACHE_FILE))) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static synchronized List<MemoryCard> loadCachedRemoteMemoryCards(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        return loadCachedRemoteMemoryCardsFromDir(ensureMemDir(ctx));
    }

    static synchronized List<MemoryCard> loadCachedRemoteMemoryCardsFromDir(File memDir) {
        List<MemoryCard> out = new ArrayList<>();
        if (memDir == null) return out;
        File f = new File(memDir, REMOTE_CACHE_FILE);
        if (!f.exists() || f.length() <= 2) return out;
        Set<String> staleKeys = loadStaleKeys(memDir);
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 262144)];
            int n = fis.read(buf);
            if (n > 0) {
                JSONArray arr = new JSONArray(new String(buf, 0, n, StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    String path = o.optString("path", "").trim();
                    String text = o.optString("text", "").trim();
                    if (text.isEmpty()) continue;
                    String category = o.optString("category", "电脑记忆").trim();
                    String source = o.optString("source", "desktop").trim();
                    long updatedAt = o.optLong("updatedAt", System.currentTimeMillis());
                    String key = computeMemoryCardKey(id, text);
                    boolean stale = o.optBoolean("stale", false)
                            || staleKeys.contains(key)
                            || (!id.isEmpty() && staleKeys.contains("id:" + id))
                            || (!path.isEmpty() && staleKeys.contains("id:" + path));
                    out.add(new MemoryCard(id, text, category, source, stale, updatedAt, path));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /**
     * 找出与当前消息语境最相关的活跃记忆条目（供回复消息右下角「参考了 N 条记忆」脚印展示）。
     */
    public static List<MemoryCard> matchReferencedCards(
            List<MemoryCard> allCards,
            String messageText,
            int maxCount
    ) {
        List<MemoryCard> out = new ArrayList<>();
        if (allCards == null || allCards.isEmpty() || messageText == null || messageText.trim().isEmpty()) {
            return out;
        }
        String lowMsg = messageText.toLowerCase(Locale.ROOT);
        int limit = Math.max(1, Math.min(5, maxCount));
        for (MemoryCard c : allCards) {
            if (c == null || c.stale || c.text.isEmpty()) continue;
            if (hasSemanticOverlap(lowMsg, c.text.toLowerCase(Locale.ROOT))) {
                out.add(c);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    private static boolean hasSemanticOverlap(String msg, String cardText) {
        // 检查连续 2 字中文片段或 >=3 字母英文词重叠
        String clean = cardText.replaceAll("[\\s\\p{Punct}，。、：；！？（）()【】]+", " ").trim();
        for (String token : clean.split("\\s+")) {
            if (token.length() >= 3 && token.matches("[a-z0-9_\\-]+") && msg.contains(token)) {
                return true;
            }
            if (token.length() >= 2 && !token.matches("[a-z0-9_\\-]+")) {
                for (int i = 0; i <= token.length() - 2; i++) {
                    String bi = token.substring(i, i + 2);
                    if (isStopBigram(bi)) continue;
                    if (msg.contains(bi)) return true;
                }
            }
        }
        return false;
    }

    private static boolean isStopBigram(String bi) {
        return "优先".equals(bi) || "默认".equals(bi) || "尽量".equals(bi)
                || "不要".equals(bi) || "保留".equals(bi) || "支持".equals(bi)
                || "可以".equals(bi) || "使用".equals(bi) || "时候".equals(bi);
    }

    /**
     * 将已同步的桌面外置皮层活跃卡片格式化为精简冻结提示词块（过滤已标过时条目，上限 maxChars 字符）。
     */
    public static String buildDesktopCortexPromptBlock(List<MemoryCard> desktopCards, int maxChars) {
        if (desktopCards == null || desktopCards.isEmpty()) return "";
        int limit = Math.max(200, Math.min(4000, maxChars));
        StringBuilder sb = new StringBuilder();
        for (MemoryCard c : desktopCards) {
            if (c == null || c.stale || c.text.isEmpty()) continue;
            String flat = MonoIcons.stripColorEmoji(c.text)
                    .replace('\r', ' ')
                    .replace('\n', ' ')
                    .replaceAll("\\s+", " ")
                    .trim();
            if (flat.isEmpty()) continue;
            if (flat.length() > 220) {
                flat = flat.substring(0, 219).trim() + "…";
            }
            String cat = (c.category != null && !c.category.trim().isEmpty())
                    ? MonoIcons.stripColorEmoji(c.category).trim()
                    : "桌面记忆";
            String line = "- [" + cat + "] " + flat;
            if (sb.length() + line.length() + 1 > limit) {
                break;
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    /**
     * 单真值记忆源选择（纯函数，纯 JVM 可单测）：
     * - 当已绑定主机且本地已有桌面外置皮层镜像卡片时，严格以桌面外置皮层现行认知作为唯一记忆源，绝不同时拼接旧手机私有 USER.md；
     * - 仅在未绑定主机或纯离线且尚无桌面镜像卡片时，回退使用本机 USER.md 只读缓存。
     */
    static String resolveSingleTruthMemoryPromptBlock(
            boolean hostBound,
            List<MemoryCard> cachedDesktopCards,
            String frozenLocalUserMd
    ) {
        boolean hasDesktopMirror = hostBound && cachedDesktopCards != null && !cachedDesktopCards.isEmpty();
        if (hasDesktopMirror) {
            String desktopBlock = buildDesktopCortexPromptBlock(cachedDesktopCards, 2000);
            if (desktopBlock.isEmpty()) {
                return "";
            }
            return "### 桌面外置皮层现行认知（唯一记忆源）\n" + desktopBlock + "\n";
        }
        if (frozenLocalUserMd != null && !frozenLocalUserMd.trim().isEmpty()) {
            return "### 机主长期偏好快照 (USER.md，本地只读缓存)\n" + frozenLocalUserMd.trim() + "\n";
        }
        return "";
    }

    public static synchronized String resolveSingleTruthMemoryPromptBlock(Context ctx, boolean hostBound) {
        if (ctx == null) return "";
        List<MemoryCard> desktopMirror = hostBound ? loadCachedRemoteMemoryCards(ctx) : java.util.Collections.emptyList();
        String localUserMd = (hostBound && !desktopMirror.isEmpty()) ? "" : getFrozenUserMarkdown(ctx);
        return resolveSingleTruthMemoryPromptBlock(hostBound, desktopMirror, localUserMd);
    }
}
