package io.github.shellmind;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
        public final String sourceRoomId;
        public final String sourceThreadId;
        public final String sourceMessageId;

        public MemoryCard(String id, String text, String category, String source, boolean stale, long updatedAt) {
            this(id, text, category, source, stale, updatedAt, inferRemotePath(id, source), "", "", "");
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
            this(id, text, category, source, stale, updatedAt, remotePath, "", "", "");
        }

        public MemoryCard(
                String id,
                String text,
                String category,
                String source,
                boolean stale,
                long updatedAt,
                String remotePath,
                String sourceRoomId,
                String sourceThreadId,
                String sourceMessageId
        ) {
            this.id = id != null ? id.trim() : "";
            this.text = text != null ? text.trim() : "";
            this.category = localizeCategoryLabel(category, "", "个人习惯");
            this.source = (source != null && !source.trim().isEmpty()) ? source.trim() : "local";
            this.stale = stale;
            this.updatedAt = updatedAt;
            String cleanPath = remotePath != null ? remotePath.trim() : "";
            if (cleanPath.isEmpty()) {
                cleanPath = inferRemotePath(this.id, this.source);
            }
            this.remotePath = cleanPath;
            this.sourceRoomId = sourceRoomId != null ? sourceRoomId.trim() : "";
            this.sourceThreadId = sourceThreadId != null ? sourceThreadId.trim() : "";
            this.sourceMessageId = sourceMessageId != null ? sourceMessageId.trim() : "";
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

        public boolean hasDiscussionSource() {
            return !sourceRoomId.isEmpty() || !sourceThreadId.isEmpty() || !sourceMessageId.isEmpty();
        }

        public String sourceDisplayLabel() {
            if (hasDiscussionSource()) {
                return "来自讨论帖";
            }
            if (isDesktopCortexCard() || "desktop".equalsIgnoreCase(source)) {
                return "电脑同步";
            }
            return "本机";
        }

        public MemoryCard withStale(boolean newStale, long newUpdatedAt) {
            return new MemoryCard(id, text, category, source, newStale, newUpdatedAt,
                    remotePath, sourceRoomId, sourceThreadId, sourceMessageId);
        }

        public MemoryCard withProvenance(String roomId, String threadId, String messageId) {
            String nextRoom = (roomId != null && !roomId.trim().isEmpty()) ? roomId.trim() : this.sourceRoomId;
            String nextThread = (threadId != null && !threadId.trim().isEmpty()) ? threadId.trim() : this.sourceThreadId;
            String nextMsg = (messageId != null && !messageId.trim().isEmpty()) ? messageId.trim() : this.sourceMessageId;
            return new MemoryCard(id, text, category, source, stale, updatedAt,
                    remotePath, nextRoom, nextThread, nextMsg);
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
                if (!sourceRoomId.isEmpty()) o.put("sourceRoomId", sourceRoomId);
                if (!sourceThreadId.isEmpty()) o.put("sourceThreadId", sourceThreadId);
                if (!sourceMessageId.isEmpty()) o.put("sourceMessageId", sourceMessageId);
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
    private static final AtomicLong JOURNAL_SEQ = new AtomicLong(0L);
    private static final int JOURNAL_TAIL_READ_BYTES = 262144;

    static byte[] readAllBytesBounded(File file, int maxBytes) throws IOException {
        if (file == null || !file.exists()) return new byte[0];
        int cap = Math.max(1, maxBytes);
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int total = 0;
            int n;
            while (total < cap && (n = fis.read(chunk, 0, Math.min(chunk.length, cap - total))) != -1) {
                if (n > 0) {
                    bos.write(chunk, 0, n);
                    total += n;
                }
            }
            return bos.toByteArray();
        }
    }

    /**
     * 从文件末尾读取最新 maxBytes 字节的 UTF-8 文本；若文件长度超出 maxBytes，
     * 自动丢弃定位偏移处的首条残行，确保最新写入的 JSONL 记录完整可读。
     */
    static String readTailUtf8(File file, int maxBytes) throws IOException {
        if (file == null || !file.exists()) return "";
        long len = file.length();
        if (len <= 0L) return "";
        int cap = Math.max(1, maxBytes);
        long start = Math.max(0L, len - cap);
        int toRead = (int) (len - start);
        byte[] buf = new byte[toRead];
        int offset = 0;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            while (offset < toRead) {
                int n = raf.read(buf, offset, toRead - offset);
                if (n == -1) break;
                offset += n;
            }
        }
        int validStart = 0;
        if (start > 0L) {
            int firstNl = -1;
            for (int i = 0; i < offset; i++) {
                if (buf[i] == '\n') {
                    firstNl = i;
                    break;
                }
            }
            if (firstNl >= 0 && firstNl + 1 < offset) {
                validStart = firstNl + 1;
            } else if (firstNl >= 0) {
                return "";
            }
        }
        return new String(buf, validStart, Math.max(0, offset - validStart), StandardCharsets.UTF_8);
    }

    /**
     * 基于规范化偏好内容生成稳定唯一 ID（前缀保留 local_pref_），避免行号变动造成过时标记错移。
     */
    static String computeStablePrefId(String content) {
        String norm = content != null ? content.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") : "";
        if (norm.isEmpty()) return "local_pref_empty";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 6 && i < digest.length; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            }
            return "local_pref_" + hex;
        } catch (Throwable ignored) {
            return "local_pref_" + Integer.toHexString(norm.hashCode());
        }
    }

    static String appendUserMdBulletBounded(String currentMd, String bulletLine, int maxChars) {
        int limit = Math.max(200, maxChars);
        String base = currentMd != null ? currentMd.trim() : "";
        String bullet = bulletLine != null ? bulletLine.trim() : "";
        if (base.isEmpty()) base = "# 个人偏好与习惯";
        if (bullet.isEmpty()) return base + "\n";
        List<String> headers = new ArrayList<>();
        List<String> items = new ArrayList<>();
        for (String rawLine : base.split("\\r?\\n")) {
            String t = rawLine != null ? rawLine.trim() : "";
            if (t.isEmpty()) continue;
            if (t.startsWith("- ") || t.startsWith("* ")) {
                items.add(t);
            } else if (items.isEmpty()) {
                headers.add(t);
            } else {
                items.add(t);
            }
        }
        if (headers.isEmpty()) {
            headers.add("# 个人偏好与习惯");
        }
        items.add(bullet);
        StringBuilder headerSb = new StringBuilder();
        for (String h : headers) {
            if (headerSb.length() > 0) headerSb.append('\n');
            headerSb.append(h);
        }
        String headerBlock = headerSb.toString();
        while (items.size() > 1) {
            String candidate = joinHeaderAndItems(headerBlock, items);
            if (candidate.length() <= limit) {
                return candidate + "\n";
            }
            items.remove(0);
        }
        String finalText = joinHeaderAndItems(headerBlock, items);
        if (finalText.length() > limit) {
            finalText = finalText.substring(0, limit);
        }
        return finalText + "\n";
    }

    private static String joinHeaderAndItems(String headerBlock, List<String> items) {
        StringBuilder sb = new StringBuilder(headerBlock);
        for (String item : items) {
            sb.append('\n').append(item);
        }
        return sb.toString();
    }

    public interface VaultChangeListener {
        void onVaultChanged(String scope);
    }

    private static final java.util.concurrent.CopyOnWriteArraySet<VaultChangeListener> CHANGE_LISTENERS =
            new java.util.concurrent.CopyOnWriteArraySet<>();

    public static void addChangeListener(VaultChangeListener listener) {
        if (listener != null) CHANGE_LISTENERS.add(listener);
    }

    public static void removeChangeListener(VaultChangeListener listener) {
        if (listener != null) CHANGE_LISTENERS.remove(listener);
    }

    private static void notifyVaultChanged(String scope) {
        String cleanScope = (scope != null && !scope.trim().isEmpty()) ? scope.trim() : "all";
        for (VaultChangeListener l : CHANGE_LISTENERS) {
            try {
                l.onVaultChanged(cleanScope);
            } catch (Throwable ignored) {}
        }
    }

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
            try {
                byte[] buf = readAllBytesBounded(f, 512 * 1024);
                if (buf.length > 0) {
                    all = new JSONArray(new String(buf, StandardCharsets.UTF_8));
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
        String cleanTopic = topic != null ? topic.trim() : "";
        String cleanNote = note != null ? note.trim() : "";
        if (!cleanTopic.isEmpty() && cleanNote.equalsIgnoreCase(cleanTopic)) {
            cleanNote = "";
        }
        JSONArray all = loadPocketItems(ctx, false);
        // 去重：若已有相同 topic 且处于 active 状态则直接刷新备注与过期时间
        long now = System.currentTimeMillis();
        long ttlAt = now + Math.max(1, ttlHours) * 3600_000L;
        for (int i = 0; i < all.length(); i++) {
            JSONObject cur = all.optJSONObject(i);
            if (cur != null && "active".equals(cur.optString("status"))
                    && cleanTopic.equalsIgnoreCase(cur.optString("topic"))) {
                try {
                    cur.put("note", cleanNote);
                    cur.put("ttlAt", ttlAt);
                    savePocketArrayQuietly(ctx, all);
                    notifyVaultChanged("pocket");
                    return cur;
                } catch (Exception ignored) {}
            }
        }

        JSONObject entry = new JSONObject();
        try {
            entry.put("id", nextPocketId(all));
            entry.put("lens", lens != null && !lens.isEmpty() ? lens : "errand");
            entry.put("topic", cleanTopic);
            entry.put("note", cleanNote);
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
        notifyVaultChanged("pocket");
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
        if (hit) {
            savePocketArrayQuietly(ctx, all);
            notifyVaultChanged("pocket");
        }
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
                    notifyVaultChanged("pocket");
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
                    notifyVaultChanged("pocket");
                    return true;
                } catch (Exception ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * 规范拼接临时备忘/取件码展示文案，自动消除 topic 与 note 相同、前缀截断或包含关系造成的重复拼接。
     */
    public static String formatPocketDisplayLine(String rawTopic, String rawNote, String separator) {
        String topic = rawTopic != null ? rawTopic.trim() : "";
        String note = rawNote != null ? rawNote.trim() : "";
        String sep = separator != null ? separator : " · ";
        if (topic.isEmpty()) return note;
        if (note.isEmpty()) return topic;
        if (note.equalsIgnoreCase(topic)) return topic;
        if (note.startsWith(topic) || note.contains(topic)) return note;
        if (topic.startsWith(note) || topic.contains(note)) return topic;
        return topic + sep + note;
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
            sb.append("- ").append(formatPocketDisplayLine(topic, note, "："));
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
        try {
            byte[] buf = readAllBytesBounded(f, 8192);
            String cur = buf.length > 0 ? new String(buf, StandardCharsets.UTF_8) : "";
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
            String activeForFts = getFilteredUserMarkdownFromDir(ensureMemDir(ctx), bounded);
            if (activeForFts.trim().isEmpty()) {
                deleteFromFtsQuietly(ctx, "user_md");
            } else {
                indexIntoFts(ctx, "user_md", "preference", "机主长期偏好 USER.md", activeForFts);
            }
        }
        resetFrozenSessionCache();
        notifyVaultChanged("memory");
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
                        String id = computeStablePrefId(pureContent);
                        String legacyId = "local_pref_" + idx++;
                        String key = computeMemoryCardKey(id, pureContent);
                        boolean stale = staleKeys.contains(key)
                                || staleKeys.contains("id:" + id)
                                || staleKeys.contains("id:" + legacyId);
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
        return appendDreamingMemory(ctx, kind, title, body, alsoPinToUserMd, "", "", "");
    }

    /**
     * 水位线增量做梦归档（支持附带讨论溯源 sourceRoomId / sourceThreadId / sourceMessageId）。
     */
    public static synchronized String appendDreamingMemory(
            Context ctx,
            String kind,
            String title,
            String body,
            boolean alsoPinToUserMd,
            String sourceRoomId,
            String sourceThreadId,
            String sourceMessageId
    ) {
        if (body == null || body.trim().isEmpty()) return "空记忆已跳过";
        long seq = JOURNAL_SEQ.incrementAndGet();
        String docId = "mem_" + System.currentTimeMillis() + "_" + seq;
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date());
        String cleanRoomId = sourceRoomId != null ? sourceRoomId.trim() : "";
        String cleanThreadId = sourceThreadId != null ? sourceThreadId.trim() : "";
        String cleanMessageId = sourceMessageId != null ? sourceMessageId.trim() : "";

        try {
            JSONObject lineObj = new JSONObject();
            lineObj.put("id", docId);
            lineObj.put("ts", ts);
            lineObj.put("kind", kind != null ? kind : "experience");
            lineObj.put("title", title != null ? title : "");
            lineObj.put("body", body.trim());
            if (!cleanRoomId.isEmpty()) lineObj.put("sourceRoomId", cleanRoomId);
            if (!cleanThreadId.isEmpty()) lineObj.put("sourceThreadId", cleanThreadId);
            if (!cleanMessageId.isEmpty()) lineObj.put("sourceMessageId", cleanMessageId);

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
            String bullet = "- [" + (title != null && !title.isEmpty() ? title : "偏好") + "] " + body.trim();
            if (!cur.contains(body.trim())) {
                String merged = appendUserMdBulletBounded(cur, bullet, 2000);
                writeUserMarkdown(ctx, merged);
            }
        }
        notifyVaultChanged("memory");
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

    private static synchronized void deleteFromFtsByIdOrBodyQuietly(Context ctx, String docId, String bodyText) {
        if (ctx == null) return;
        String cleanId = docId != null ? docId.trim() : "";
        String cleanBody = bodyText != null ? bodyText.trim() : "";
        if (cleanId.isEmpty() && cleanBody.isEmpty()) return;
        SQLiteDatabase db = null;
        try {
            db = openMemoryDb(ctx);
            if (!cleanId.isEmpty()) {
                db.execSQL("DELETE FROM " + ftsTableName + " WHERE doc_id = ?", new Object[]{cleanId});
            }
            if (!cleanBody.isEmpty()) {
                db.execSQL("DELETE FROM " + ftsTableName + " WHERE body = ?", new Object[]{cleanBody});
            }
        } catch (Throwable ignored) {
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    static JSONArray filterStaleSearchHits(JSONArray rawHits, Set<String> staleKeys) {
        JSONArray out = new JSONArray();
        if (rawHits == null) return out;
        for (int i = 0; i < rawHits.length(); i++) {
            JSONObject hit = rawHits.optJSONObject(i);
            if (hit == null) continue;
            if (staleKeys != null && !staleKeys.isEmpty()) {
                String id = hit.optString("id", "").trim();
                String body = hit.optString("body", "").trim();
                String txtKey = computeMemoryCardKey(id, body);
                if ((!txtKey.isEmpty() && staleKeys.contains(txtKey))
                        || (!id.isEmpty() && staleKeys.contains("id:" + id))) {
                    continue;
                }
            }
            out.put(hit);
        }
        return out;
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
        if (ctx != null && results.length() > 0) {
            return filterStaleSearchHits(results, loadStaleKeys(ensureMemDir(ctx)));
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
        try {
            byte[] buf = readAllBytesBounded(f, 256 * 1024);
            if (buf.length > 0) {
                JSONArray arr = new JSONArray(new String(buf, StandardCharsets.UTF_8));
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
                String id = computeStablePrefId(content);
                String legacyId = "local_pref_" + idx++;
                String key = computeMemoryCardKey(id, content);
                boolean stale = staleKeys.contains(key)
                        || staleKeys.contains("id:" + id)
                        || staleKeys.contains("id:" + legacyId);
                map.put(key, new MemoryCard(id, content, category, "local", stale, now));
            }
        }

        // 2. 解析 journal.jsonl 增量经验条目（从文件末尾读取最新 256KB，防止超出 256KB 后新记忆不可见）
        if (memDir != null) {
            File jf = new File(memDir, JOURNAL_FILE);
            if (jf.exists() && jf.length() > 2) {
                try {
                    String raw = readTailUtf8(jf, JOURNAL_TAIL_READ_BYTES);
                    if (!raw.isEmpty()) {
                        String[] lines = raw.split("\\r?\\n");
                        for (int i = lines.length - 1; i >= 0 && map.size() < 40; i--) {
                            String l = lines[i] != null ? lines[i].trim() : "";
                            if (l.isEmpty()) continue;
                            try {
                                JSONObject obj = new JSONObject(l);
                                String body = obj.optString("body", "").trim();
                                String title = obj.optString("title", "").trim();
                                String kind = obj.optString("kind", "").trim();
                                if (body.isEmpty()) continue;
                                String id = obj.optString("id", "").trim();
                                if (id.isEmpty()) {
                                    id = "journal_" + computeStablePrefId(body);
                                }
                                String cat = !title.isEmpty() ? title : ("preference".equals(kind) ? "个人习惯" : "记下的事");
                                String srcRoomId = extractProvenanceField(obj, "sourceRoomId", "roomId");
                                String srcThreadId = extractProvenanceField(obj, "sourceThreadId", "threadId");
                                String srcMessageId = extractProvenanceField(obj, "sourceMessageId", "messageId");
                                String key = computeMemoryCardKey(id, body);
                                if (!map.containsKey(key)) {
                                    boolean stale = staleKeys.contains(key) || staleKeys.contains("id:" + id);
                                    map.put(key, new MemoryCard(id, body, cat, "local", stale, now,
                                            "", srcRoomId, srcThreadId, srcMessageId));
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
        File memDir = ensureMemDir(ctx);
        boolean changed = markMemoryCardStaleInDir(memDir, cardId, cardText, stale);
        syncFtsAfterStaleChange(ctx, memDir, cardId, cardText, stale);
        resetFrozenSessionCache();
        if (changed) notifyVaultChanged("memory");
        return changed;
    }

    private static synchronized void syncFtsAfterStaleChange(
            Context ctx, File memDir, String cardId, String cardText, boolean stale
    ) {
        if (ctx == null) return;
        try {
            if (stale) {
                deleteFromFtsByIdOrBodyQuietly(ctx, cardId, cardText);
            } else {
                String cleanText = cardText != null ? cardText.trim() : "";
                String cleanId = cardId != null ? cardId.trim() : "";
                if (!cleanText.isEmpty() && !cleanId.startsWith("local_pref_")) {
                    String docId = !cleanId.isEmpty() ? cleanId : ("mem_restored_" + computeStablePrefId(cleanText));
                    indexIntoFts(ctx, docId, "experience", "长期记忆", cleanText);
                }
            }
            String rawUserMd = readUserMarkdown(ctx);
            String activeUserMd = getFilteredUserMarkdownFromDir(memDir, rawUserMd);
            if (activeUserMd.trim().isEmpty()) {
                deleteFromFtsQuietly(ctx, "user_md");
            } else {
                indexIntoFts(ctx, "user_md", "preference", "机主长期偏好 USER.md", activeUserMd);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 挑选当前展示给用户的「最近一条」有效记忆卡（优先匹配 journal.jsonl 最新记录，其次取 USER.md 末尾新条目）。
     */
    public static synchronized MemoryCard pickMostRecentActiveCard(Context ctx, List<MemoryCard> activeMem) {
        if (activeMem == null || activeMem.isEmpty()) return null;
        if (ctx != null) {
            File jf = new File(ensureMemDir(ctx), JOURNAL_FILE);
            if (jf.exists() && jf.length() > 2) {
                try {
                    String raw = readTailUtf8(jf, JOURNAL_TAIL_READ_BYTES);
                    if (!raw.isEmpty()) {
                        String[] lines = raw.split("\\r?\\n");
                        for (int i = lines.length - 1; i >= 0; i--) {
                            String l = lines[i] != null ? lines[i].trim() : "";
                            if (l.isEmpty()) continue;
                            try {
                                JSONObject obj = new JSONObject(l);
                                String body = obj.optString("body", "").trim();
                                if (body.isEmpty()) continue;
                                String targetKey = computeMemoryCardKey("", body);
                                for (MemoryCard c : activeMem) {
                                    if (c != null && !c.stale && targetKey.equals(computeMemoryCardKey("", c.text))) {
                                        return c;
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        MemoryCard lastLocalPref = null;
        for (MemoryCard c : activeMem) {
            if (c != null && !c.stale && c.id != null && c.id.startsWith("local_pref_")) {
                lastLocalPref = c;
            }
        }
        return lastLocalPref != null ? lastLocalPref : activeMem.get(0);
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
            String srcRoomId = extractProvenanceField(c, "sourceRoomId", "roomId");
            String srcThreadId = extractProvenanceField(c, "sourceThreadId", "threadId");
            String srcMessageId = extractProvenanceField(c, "sourceMessageId", "messageId");
            String dedupKey = !remotePath.isEmpty()
                    ? ("path:" + remotePath)
                    : computeMemoryCardKey(id, displayText);
            if (!dedupKey.isEmpty() && !seenKeys.add(dedupKey)) {
                continue;
            }
            out.add(new MemoryCard(id, displayText, cat, "desktop", stale, updatedAt,
                    remotePath, srcRoomId, srcThreadId, srcMessageId));
        }
    }

    static String extractProvenanceField(JSONObject obj, String primaryKey, String aliasKey) {
        if (obj == null) return "";
        String val = obj.optString(primaryKey, "").trim();
        if (!val.isEmpty()) return val;
        if (aliasKey != null && !aliasKey.isEmpty()) {
            val = obj.optString(aliasKey, "").trim();
            if (!val.isEmpty()) return val;
        }
        JSONObject prov = obj.optJSONObject("provenance");
        if (prov == null) prov = obj.optJSONObject("sourceMeta");
        if (prov != null) {
            val = prov.optString(primaryKey, "").trim();
            if (!val.isEmpty()) return val;
            if (aliasKey != null && !aliasKey.isEmpty()) {
                val = prov.optString(aliasKey, "").trim();
                if (!val.isEmpty()) return val;
            }
        }
        Object srcObj = obj.opt("source");
        if (srcObj instanceof JSONObject) {
            JSONObject s = (JSONObject) srcObj;
            val = s.optString(primaryKey, "").trim();
            if (!val.isEmpty()) return val;
            if (aliasKey != null && !aliasKey.isEmpty()) {
                val = s.optString(aliasKey, "").trim();
                if (!val.isEmpty()) return val;
            }
        }
        return "";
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

    static String localizeCategoryLabel(String raw, String domain, String defaultCategory) {
        String clean = raw != null ? raw.trim() : "";
        String dom = domain != null ? domain.trim() : "";
        String low = clean.toLowerCase(Locale.ROOT);
        if ("canon".equals(low)) return "核心原则";
        if ("legacy".equals(low) || "migrated".equals(low) || "history".equals(low)) return "历史记忆";
        if ("domain".equals(low) || "domains".equals(low)) {
            return !dom.isEmpty() ? dom : "领域知识";
        }
        if ("playbook".equals(low) || "playbooks".equals(low)) return "经验做法";
        if ("archive".equals(low) || "archived".equals(low)) return "已归档";
        if ("preference".equals(low) || "preferences".equals(low) || "habit".equals(low)) return "个人习惯";
        if ("memory".equals(low) || "memories".equals(low)) return "长期记忆";
        if ("note".equals(low) || "notes".equals(low)) return "记下的事";
        if ("project".equals(low) || "projects".equals(low)) return "项目记录";
        if (!clean.isEmpty()) return clean;
        if (!dom.isEmpty()) return dom;
        return (defaultCategory != null && !defaultCategory.isEmpty()) ? defaultCategory : "电脑记忆";
    }

    private static String normalizeRemoteCategory(JSONObject c, String defaultCategory) {
        String raw = c.optString("category",
                c.optString("tag", c.optString("kind", ""))).trim();
        String domain = c.optString("domain", "").trim();
        return localizeCategoryLabel(raw, domain, defaultCategory);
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
        boolean isUtc = false;
        if (norm.endsWith("Z") || norm.endsWith("z")) {
            norm = norm.substring(0, norm.length() - 1) + "Z";
            isUtc = true;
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
                if (isUtc) {
                    sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                } else if (!hasOffset) {
                    sdf.setTimeZone(TimeZone.getDefault());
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
                } else {
                    MemoryCard updated = existing;
                    if (!existing.hasDiscussionSource() && c.hasDiscussionSource()) {
                        updated = updated.withProvenance(c.sourceRoomId, c.sourceThreadId, c.sourceMessageId);
                    }
                    if (c.stale && !updated.stale) {
                        // 本地已标过时则以本地最新人工操作为准，同时保留远端 remotePath 与讨论溯源
                        updated = updated.withStale(true, Math.max(updated.updatedAt, c.updatedAt));
                    }
                    merged.put(key, updated);
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    public static synchronized void saveCachedRemoteMemoryCards(Context ctx, List<MemoryCard> cards) {
        if (ctx == null) return;
        saveCachedRemoteMemoryCardsToDir(ensureMemDir(ctx), cards);
        notifyVaultChanged("memory");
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
        try {
            byte[] buf = readAllBytesBounded(f, 512 * 1024);
            if (buf.length > 0) {
                JSONArray arr = new JSONArray(new String(buf, StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    String path = o.optString("path", "").trim();
                    String text = o.optString("text", "").trim();
                    if (text.isEmpty()) continue;
                    String category = localizeCategoryLabel(o.optString("category", "电脑记忆"), "", "电脑记忆");
                    String source = o.optString("source", "desktop").trim();
                    long updatedAt = o.optLong("updatedAt", System.currentTimeMillis());
                    String key = computeMemoryCardKey(id, text);
                    boolean stale = o.optBoolean("stale", false)
                            || staleKeys.contains(key)
                            || (!id.isEmpty() && staleKeys.contains("id:" + id))
                            || (!path.isEmpty() && staleKeys.contains("id:" + path));
                    String srcRoomId = extractProvenanceField(o, "sourceRoomId", "roomId");
                    String srcThreadId = extractProvenanceField(o, "sourceThreadId", "threadId");
                    String srcMessageId = extractProvenanceField(o, "sourceMessageId", "messageId");
                    out.add(new MemoryCard(id, text, category, source, stale, updatedAt,
                            path, srcRoomId, srcThreadId, srcMessageId));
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

    /**
     * 移动端知识资产纯本地关键词检索/过滤（零外网依赖、纯 JVM 可单测）：
     * - 支持多词空格 AND 过滤，同时覆盖正文、类别、来源标注（来自讨论帖/电脑同步/本机）及来源房间标识；
     * - 活跃记忆优先于过时记忆，正文前缀或标题直接命中权更高。
     */
    public static List<MemoryCard> filterMemoryCardsByQuery(List<MemoryCard> allCards, String rawQuery) {
        if (allCards == null || allCards.isEmpty()) return new ArrayList<>();
        String query = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            return new ArrayList<>(allCards);
        }
        String[] rawTokens = query.split("\\s+");
        List<String> tokens = new ArrayList<>();
        for (String t : rawTokens) {
            String clean = t != null ? t.trim() : "";
            if (!clean.isEmpty()) tokens.add(clean);
        }
        if (tokens.isEmpty()) {
            return new ArrayList<>(allCards);
        }
        List<MemoryCard> matched = new ArrayList<>();
        Map<MemoryCard, Integer> scores = new LinkedHashMap<>();
        for (MemoryCard card : allCards) {
            if (card == null) continue;
            String hayText = card.text.toLowerCase(Locale.ROOT);
            String hayCat = card.category.toLowerCase(Locale.ROOT);
            String haySource = card.sourceDisplayLabel().toLowerCase(Locale.ROOT);
            String hayRoom = card.sourceRoomId.toLowerCase(Locale.ROOT);
            String combined = hayText + "\n" + hayCat + "\n" + haySource + "\n" + hayRoom;
            boolean allMatched = true;
            int score = card.stale ? 0 : 100;
            for (String tok : tokens) {
                if (!combined.contains(tok)) {
                    allMatched = false;
                    break;
                }
                if (hayText.contains(tok)) score += 30;
                if (hayCat.contains(tok)) score += 15;
                if (haySource.contains(tok)) score += 10;
                if (hayRoom.contains(tok)) score += 8;
            }
            if (allMatched) {
                matched.add(card);
                scores.put(card, score);
            }
        }
        matched.sort((a, b) -> Integer.compare(
                scores.getOrDefault(b, 0),
                scores.getOrDefault(a, 0)));
        return matched;
    }

    /**
     * 结合 Android 原生 SQLite FTS4 索引与内存卡片快照的零外网实时秒搜（在 JVM/无 DB 环境自动无感退化到关键词过滤）。
     */
    public static List<MemoryCard> searchMemoryCardsLocal(
            Context ctx,
            List<MemoryCard> snapshotCards,
            String rawQuery
    ) {
        List<MemoryCard> base = snapshotCards != null ? snapshotCards : new ArrayList<>();
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return new ArrayList<>(base);
        }
        List<MemoryCard> filtered = filterMemoryCardsByQuery(base, query);
        if (ctx == null) {
            return filtered;
        }
        Set<String> ftsHitIds = new LinkedHashSet<>();
        Set<String> ftsHitBodies = new LinkedHashSet<>();
        try {
            JSONArray ftsHits = searchMemoryFts(ctx, query, 20);
            for (int i = 0; i < ftsHits.length(); i++) {
                JSONObject hit = ftsHits.optJSONObject(i);
                if (hit == null) continue;
                String hid = hit.optString("id", "").trim();
                String hbody = hit.optString("body", "").trim();
                if (!hid.isEmpty()) ftsHitIds.add(hid);
                if (!hbody.isEmpty()) ftsHitBodies.add(computeMemoryCardKey(hid, hbody));
            }
        } catch (Throwable ignored) {}
        if (ftsHitIds.isEmpty() && ftsHitBodies.isEmpty()) {
            return filtered;
        }
        LinkedHashMap<String, MemoryCard> combined = new LinkedHashMap<>();
        for (MemoryCard c : filtered) {
            String k = computeMemoryCardKey(c.id, c.text);
            if (!k.isEmpty()) combined.put(k, c);
        }
        for (MemoryCard c : base) {
            if (c == null) continue;
            String k = computeMemoryCardKey(c.id, c.text);
            if (combined.containsKey(k)) continue;
            if ((!c.id.isEmpty() && ftsHitIds.contains(c.id))
                    || (!k.isEmpty() && ftsHitBodies.contains(k))) {
                combined.put(k, c);
            }
        }
        return new ArrayList<>(combined.values());
    }
}
