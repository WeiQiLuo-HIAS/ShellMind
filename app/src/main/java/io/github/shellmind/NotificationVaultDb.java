package io.github.shellmind;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本地 SQLite 7 天通知聚合库与结构化信息卡片持久化引擎 (NotificationVaultDb)：
 * 1. 自动保留最近 7 天通知记录，超过 7 天自动清理，避免本地库无限膨胀；
 * 2. 按「应用 + 会话」聚合未读消息，附带重点标注与 Smart Reply 3 选 1 建议；
 * 3. 持久化全部自动捕获的结构化卡片（快递取件码、外卖取餐码、电影/演出取票码、
 *    高铁车次与座位、航班号与登机口、账单消费与收入金额），支持去重更新、查账汇总与核销完成；
 * 4. 内置 {@link VaultStore} 抽象，Android 真机走原生 SQLite，纯 JVM 单元测试可直连内存存储实现 100% 覆盖。
 */
public final class NotificationVaultDb {

    public static final String DB_NAME = "shellmind_notif_vault.db";
    public static final int DB_VERSION = 1;
    public static final long RETENTION_MS = 7L * 24L * 3600L * 1000L;
    private static final long PRUNE_INTERVAL_MS = 60L * 60L * 1000L;

    static final String SQL_CREATE_NOTIFICATIONS =
            "CREATE TABLE IF NOT EXISTS notifications ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "notif_key TEXT,"
                    + "pkg TEXT NOT NULL,"
                    + "app_name TEXT,"
                    + "conv_key TEXT NOT NULL,"
                    + "conv_title TEXT,"
                    + "sender TEXT,"
                    + "body TEXT NOT NULL,"
                    + "full_text TEXT,"
                    + "can_reply INTEGER DEFAULT 0,"
                    + "unread INTEGER DEFAULT 1,"
                    + "is_important INTEGER DEFAULT 0,"
                    + "posted_at INTEGER NOT NULL,"
                    + "created_at INTEGER NOT NULL"
                    + ");";

    static final String SQL_CREATE_CARDS =
            "CREATE TABLE IF NOT EXISTS extracted_cards ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "dedup_key TEXT UNIQUE NOT NULL,"
                    + "card_type TEXT NOT NULL,"
                    + "primary_code TEXT NOT NULL,"
                    + "title TEXT NOT NULL,"
                    + "summary TEXT,"
                    + "raw_snippet TEXT,"
                    + "pkg TEXT,"
                    + "sender TEXT,"
                    + "amount REAL DEFAULT 0,"
                    + "direction TEXT,"
                    + "meta_json TEXT,"
                    + "status TEXT DEFAULT 'active',"
                    + "created_at INTEGER NOT NULL,"
                    + "expires_at INTEGER NOT NULL"
                    + ");";

    public static final class NotificationRecord {
        public final long id;
        public final String notifKey;
        public final String packageName;
        public final String appName;
        public final String convKey;
        public final String convTitle;
        public final String sender;
        public final String body;
        public final String fullText;
        public final boolean canReply;
        public final boolean unread;
        public final boolean important;
        public final long postedAt;

        public NotificationRecord(
                long id,
                String notifKey,
                String packageName,
                String appName,
                String convKey,
                String convTitle,
                String sender,
                String body,
                String fullText,
                boolean canReply,
                boolean unread,
                boolean important,
                long postedAt
        ) {
            this.id = id;
            this.notifKey = notifKey != null ? notifKey : "";
            this.packageName = packageName != null ? packageName : "";
            this.appName = (appName != null && !appName.isEmpty())
                    ? appName
                    : NotificationInfoExtractor.getFriendlyAppName(this.packageName);
            this.convKey = convKey != null ? convKey : "";
            this.convTitle = convTitle != null ? convTitle : "";
            this.sender = sender != null ? sender : "";
            this.body = body != null ? body : "";
            this.fullText = fullText != null ? fullText : this.body;
            this.canReply = canReply;
            this.unread = unread;
            this.important = important;
            this.postedAt = postedAt;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("key", notifKey);
                o.put("pkg", packageName);
                o.put("appName", appName);
                o.put("convKey", convKey);
                o.put("convTitle", convTitle);
                o.put("sender", sender);
                o.put("body", body);
                o.put("fullText", fullText);
                o.put("canReply", canReply);
                o.put("unread", unread);
                o.put("important", important);
                o.put("postedAt", postedAt);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    public static final class ConversationGroup {
        public final String packageName;
        public final String appName;
        public final String convKey;
        public final String convTitle;
        public final int unreadCount;
        public final int importantCount;
        public final long latestPostedAt;
        public final boolean canReply;
        public final String latestPreview;
        public final List<NotificationRecord> messages;
        public final List<String> smartReplies;

        public ConversationGroup(
                String packageName,
                String appName,
                String convKey,
                String convTitle,
                int unreadCount,
                int importantCount,
                long latestPostedAt,
                boolean canReply,
                String latestPreview,
                List<NotificationRecord> messages,
                List<String> smartReplies
        ) {
            this.packageName = packageName;
            this.appName = appName;
            this.convKey = convKey;
            this.convTitle = convTitle;
            this.unreadCount = unreadCount;
            this.importantCount = importantCount;
            this.latestPostedAt = latestPostedAt;
            this.canReply = canReply;
            this.latestPreview = latestPreview;
            this.messages = messages;
            this.smartReplies = smartReplies;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("pkg", packageName);
                o.put("appName", appName);
                o.put("convKey", convKey);
                o.put("convTitle", convTitle);
                o.put("unreadCount", unreadCount);
                o.put("importantCount", importantCount);
                o.put("latestPostedAt", latestPostedAt);
                o.put("canReply", canReply);
                o.put("latestPreview", latestPreview);
                JSONArray replies = new JSONArray();
                for (String r : smartReplies) replies.put(r);
                o.put("smartReplies", replies);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    public static final class SpendingSummary {
        public final double totalExpense;
        public final double totalIncome;
        public final int expenseCount;
        public final int incomeCount;

        public SpendingSummary(double totalExpense, double totalIncome, int expenseCount, int incomeCount) {
            this.totalExpense = totalExpense;
            this.totalIncome = totalIncome;
            this.expenseCount = expenseCount;
            this.incomeCount = incomeCount;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("totalExpense", Math.round(totalExpense * 100.0) / 100.0);
                o.put("totalIncome", Math.round(totalIncome * 100.0) / 100.0);
                o.put("expenseCount", expenseCount);
                o.put("incomeCount", incomeCount);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    public static final class RecordResult {
        public final NotificationRecord notification;
        public final List<NotificationInfoExtractor.ExtractedCard> extractedCards;

        public RecordResult(NotificationRecord notification,
                            List<NotificationInfoExtractor.ExtractedCard> extractedCards) {
            this.notification = notification;
            this.extractedCards = extractedCards != null ? extractedCards : Collections.emptyList();
        }
    }

    public interface VaultStore {
        NotificationRecord insertNotification(
                String notifKey,
                String pkg,
                String appName,
                String convKey,
                String convTitle,
                String sender,
                String body,
                String fullText,
                boolean canReply,
                boolean important,
                long postedAt
        );

        void upsertCard(NotificationInfoExtractor.ExtractedCard card);

        int pruneOlderThan(long cutoffMs, long nowMs);

        List<NotificationRecord> listNotifications(long sinceMs, boolean onlyUnread, int limit);

        List<NotificationInfoExtractor.ExtractedCard> listCards(
                NotificationInfoExtractor.CardType typeOrNull,
                boolean onlyActive,
                int limit,
                long nowMs
        );

        int markConversationRead(String pkg, String convKey);

        int markNotificationKeyRead(String notifKey);

        int markAllRead();

        boolean markCardDone(String dedupKeyOrCode);
    }

    private static volatile NotificationVaultDb sharedInstance;

    private final VaultStore store;
    private volatile long lastPruneAtMs = 0L;

    public NotificationVaultDb(VaultStore store) {
        this.store = store != null ? store : new InMemoryVaultStore();
    }

    public static NotificationVaultDb getInstance(Context ctx) {
        if (sharedInstance != null) return sharedInstance;
        synchronized (NotificationVaultDb.class) {
            if (sharedInstance == null) {
                VaultStore backend = null;
                if (ctx != null) {
                    try {
                        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                        SqliteVaultStore sql = new SqliteVaultStore(app);
                        // 探测真机 SQLite 可用性（在 JVM stub 环境自动平滑降级到内存实现）
                        if (sql.isWritable()) {
                            backend = sql;
                        }
                    } catch (Throwable ignored) {}
                }
                sharedInstance = new NotificationVaultDb(backend != null ? backend : new InMemoryVaultStore());
            }
            return sharedInstance;
        }
    }

    public static NotificationVaultDb createInMemoryForTest() {
        return new NotificationVaultDb(new InMemoryVaultStore());
    }

    /**
     * 写入一条新通知并自动执行 6 类信息捕手提取与卡片持久化，同时按节流自动清理 7 天前旧数据。
     */
    public synchronized RecordResult recordNotification(
            String notifKey,
            String pkg,
            String convTitle,
            String sender,
            String previewText,
            String fullText,
            boolean canReply,
            long postedAt
    ) {
        long ts = postedAt > 0L ? postedAt : System.currentTimeMillis();
        maybePrune(ts);

        String cleanPkg = pkg != null ? pkg.trim() : "";
        String appName = NotificationInfoExtractor.getFriendlyAppName(cleanPkg);
        String cleanConv = (convTitle != null && !convTitle.trim().isEmpty())
                ? convTitle.trim()
                : appName;
        String cleanSender = (sender != null && !sender.trim().isEmpty()) ? sender.trim() : cleanConv;
        String cleanFull = (fullText != null && !fullText.trim().isEmpty())
                ? fullText.trim()
                : (previewText != null ? previewText.trim() : "");
        String cleanBody = (previewText != null && !previewText.trim().isEmpty())
                ? previewText.trim()
                : (cleanFull.length() > 160 ? cleanFull.substring(0, 160) : cleanFull);

        List<NotificationInfoExtractor.ExtractedCard> cards =
                NotificationInfoExtractor.extractAll(cleanPkg, cleanConv, cleanFull, ts);
        boolean important = !cards.isEmpty() || NotificationInfoExtractor.isImportantNotification(cleanConv, cleanFull);

        String convKey = buildConversationKey(cleanPkg, cleanConv);
        NotificationRecord rec = store.insertNotification(
                notifKey != null ? notifKey : "",
                cleanPkg,
                appName,
                convKey,
                cleanConv,
                cleanSender,
                cleanBody,
                cleanFull,
                canReply,
                important,
                ts
        );

        for (NotificationInfoExtractor.ExtractedCard card : cards) {
            store.upsertCard(card);
        }
        return new RecordResult(rec, cards);
    }

    public synchronized int pruneExpired(long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        lastPruneAtMs = now;
        return store.pruneOlderThan(now - RETENTION_MS, now);
    }

    private void maybePrune(long nowMs) {
        if (lastPruneAtMs == 0L || Math.abs(nowMs - lastPruneAtMs) >= PRUNE_INTERVAL_MS) {
            pruneExpired(nowMs);
        }
    }

    public synchronized List<NotificationRecord> getRecentNotifications(int limit, long sinceMs) {
        int cap = Math.max(1, Math.min(200, limit));
        return store.listNotifications(sinceMs, false, cap);
    }

    /**
     * 按「应用 + 会话」聚合所有未读通知，返回排序后的会话组与 3 选 1 快捷回复建议。
     */
    public synchronized List<ConversationGroup> getUnreadConversations(String pkgFilter, int limit) {
        List<NotificationRecord> unreadList = store.listNotifications(0L, true, 300);
        Map<String, List<NotificationRecord>> buckets = new LinkedHashMap<>();
        String filter = pkgFilter != null ? pkgFilter.trim() : "";

        for (NotificationRecord r : unreadList) {
            if (!filter.isEmpty() && !filter.equals(r.packageName)) continue;
            buckets.computeIfAbsent(r.convKey, k -> new ArrayList<>()).add(r);
        }

        List<ConversationGroup> groups = new ArrayList<>();
        for (List<NotificationRecord> msgs : buckets.values()) {
            msgs.sort(Comparator.comparingLong(a -> a.postedAt));
            NotificationRecord latest = msgs.get(msgs.size() - 1);
            int imp = 0;
            boolean canReply = false;
            String bestText = latest.fullText;
            for (NotificationRecord m : msgs) {
                if (m.important) {
                    imp++;
                    bestText = m.fullText;
                }
                if (m.canReply) canReply = true;
            }
            String preview = bestText.length() > 100 ? bestText.substring(0, 99) + "…" : bestText;
            List<String> replies = NotificationInfoExtractor.suggestSmartReplies(
                    latest.packageName, latest.convTitle, bestText);
            groups.add(new ConversationGroup(
                    latest.packageName,
                    latest.appName,
                    latest.convKey,
                    latest.convTitle,
                    msgs.size(),
                    imp,
                    latest.postedAt,
                    canReply,
                    preview,
                    Collections.unmodifiableList(msgs),
                    replies
            ));
        }

        groups.sort((a, b) -> {
            int impCmp = Integer.compare(b.importantCount, a.importantCount);
            if (impCmp != 0) return impCmp;
            return Long.compare(b.latestPostedAt, a.latestPostedAt);
        });

        int cap = Math.max(1, Math.min(50, limit));
        if (groups.size() > cap) {
            return new ArrayList<>(groups.subList(0, cap));
        }
        return groups;
    }

    /**
     * 按应用聚合未读数统计（返回 Map: appName -> unreadCount）。
     */
    public synchronized Map<String, Integer> getUnreadCountByApp() {
        List<NotificationRecord> unreadList = store.listNotifications(0L, true, 500);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (NotificationRecord r : unreadList) {
            counts.put(r.appName, counts.getOrDefault(r.appName, 0) + 1);
        }
        return counts;
    }

    public synchronized int markConversationRead(String pkg, String convTitleOrKey) {
        if (convTitleOrKey == null || convTitleOrKey.trim().isEmpty()) return 0;
        String key = convTitleOrKey.contains("|")
                ? convTitleOrKey.trim()
                : buildConversationKey(pkg, convTitleOrKey);
        return store.markConversationRead(pkg != null ? pkg.trim() : "", key);
    }

    public synchronized int markNotificationKeyRead(String notifKey) {
        if (notifKey == null || notifKey.trim().isEmpty()) return 0;
        return store.markNotificationKeyRead(notifKey.trim());
    }

    public synchronized int markAllRead() {
        return store.markAllRead();
    }

    public synchronized List<NotificationInfoExtractor.ExtractedCard> queryCards(
            NotificationInfoExtractor.CardType typeOrNull,
            boolean onlyActive,
            int limit,
            long nowMs
    ) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        int cap = Math.max(1, Math.min(100, limit));
        return store.listCards(typeOrNull, onlyActive, cap, now);
    }

    public synchronized boolean markCardDone(String dedupKeyOrCode) {
        if (dedupKeyOrCode == null || dedupKeyOrCode.trim().isEmpty()) return false;
        return store.markCardDone(dedupKeyOrCode.trim());
    }

    public synchronized SpendingSummary getSpendingSummary(long sinceMs, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        List<NotificationInfoExtractor.ExtractedCard> bills =
                store.listCards(NotificationInfoExtractor.CardType.BILL, false, 200, now);
        double expense = 0.0;
        double income = 0.0;
        int expCnt = 0;
        int incCnt = 0;
        for (NotificationInfoExtractor.ExtractedCard c : bills) {
            if (c.timestamp < sinceMs || c.timestamp > now) continue;
            if ("income".equalsIgnoreCase(c.direction)) {
                income += c.amount;
                incCnt++;
            } else {
                expense += c.amount;
                expCnt++;
            }
        }
        return new SpendingSummary(expense, income, expCnt, incCnt);
    }

    /**
     * 生成高可读中文「重要通知与结构化信息简报」（供每日定时简报与 AI 工具复用）。
     */
    public synchronized String buildHumanBriefText(long sinceMs, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        List<NotificationInfoExtractor.ExtractedCard> activeCards = queryCards(null, true, 20, now);
        List<NotificationRecord> recent = store.listNotifications(sinceMs, false, 120);
        SpendingSummary spending = getSpendingSummary(sinceMs, now);

        List<NotificationInfoExtractor.ExtractedCard> pickups = new ArrayList<>();
        List<NotificationInfoExtractor.ExtractedCard> foods = new ArrayList<>();
        List<NotificationInfoExtractor.ExtractedCard> tickets = new ArrayList<>();
        List<NotificationInfoExtractor.ExtractedCard> trips = new ArrayList<>();

        for (NotificationInfoExtractor.ExtractedCard c : activeCards) {
            if (c.cardType == NotificationInfoExtractor.CardType.PICKUP) pickups.add(c);
            else if (c.cardType == NotificationInfoExtractor.CardType.FOOD_ORDER) foods.add(c);
            else if (c.cardType == NotificationInfoExtractor.CardType.TICKET) tickets.add(c);
            else if (c.cardType == NotificationInfoExtractor.CardType.TRAIN
                    || c.cardType == NotificationInfoExtractor.CardType.FLIGHT) trips.add(c);
        }

        List<NotificationInfoExtractor.MessageSample> unreadSamples = new ArrayList<>();
        for (NotificationRecord r : recent) {
            if (r.unread) {
                unreadSamples.add(new NotificationInfoExtractor.MessageSample(
                        r.packageName, r.appName, r.convTitle, r.sender, r.body, r.postedAt, r.canReply));
            }
        }
        NotificationInfoExtractor.UnreadSummary unreadSummary =
                NotificationInfoExtractor.buildUnreadSummary(unreadSamples, 5);

        StringBuilder sb = new StringBuilder();
        if (!pickups.isEmpty()) {
            sb.append("待取快递（").append(pickups.size()).append("）：");
            for (int i = 0; i < Math.min(4, pickups.size()); i++) {
                if (i > 0) sb.append("；");
                sb.append(pickups.get(i).primaryCode);
            }
            sb.append('\n');
        }
        if (!foods.isEmpty()) {
            sb.append("取餐码（").append(foods.size()).append("）：");
            for (int i = 0; i < Math.min(3, foods.size()); i++) {
                if (i > 0) sb.append("；");
                sb.append(foods.get(i).title);
            }
            sb.append('\n');
        }
        if (!tickets.isEmpty()) {
            sb.append("取票码（").append(tickets.size()).append("）：");
            for (int i = 0; i < Math.min(3, tickets.size()); i++) {
                if (i > 0) sb.append("；");
                sb.append(tickets.get(i).primaryCode);
            }
            sb.append('\n');
        }
        if (!trips.isEmpty()) {
            sb.append("行程提醒：");
            for (int i = 0; i < Math.min(3, trips.size()); i++) {
                if (i > 0) sb.append("；");
                sb.append(trips.get(i).summary);
            }
            sb.append('\n');
        }
        if (spending.expenseCount > 0 || spending.incomeCount > 0) {
            sb.append("近期账单：");
            if (spending.expenseCount > 0) {
                sb.append(String.format(Locale.ROOT, "支出 ¥%.2f（%d笔）",
                        spending.totalExpense, spending.expenseCount));
            }
            if (spending.incomeCount > 0) {
                if (spending.expenseCount > 0) sb.append("，");
                sb.append(String.format(Locale.ROOT, "收入 ¥%.2f（%d笔）",
                        spending.totalIncome, spending.incomeCount));
            }
            sb.append('\n');
        }
        if (unreadSummary.totalMessages > 0) {
            sb.append(unreadSummary.briefText);
        }

        String out = sb.toString().trim();
        if (out.isEmpty()) {
            return "近期暂无待处理的重要通知、取件码或行程提醒。";
        }
        return out;
    }

    /**
     * 生成完整结构化总览 JSON（供 UI / CommandCoordinator / 桌面协同读取）。
     */
    public synchronized JSONObject buildDigestJson(long sinceMs, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        JSONObject out = new JSONObject();
        try {
            List<ConversationGroup> convs = getUnreadConversations(null, 15);
            JSONArray convArr = new JSONArray();
            int totalUnread = 0;
            for (ConversationGroup g : convs) {
                totalUnread += g.unreadCount;
                convArr.put(g.toJson());
            }

            List<NotificationInfoExtractor.ExtractedCard> cards = queryCards(null, true, 30, now);
            JSONArray cardArr = new JSONArray();
            for (NotificationInfoExtractor.ExtractedCard c : cards) {
                cardArr.put(c.toJson());
            }

            out.put("retentionDays", 7);
            out.put("totalUnread", totalUnread);
            out.put("unreadConversations", convArr);
            out.put("activeCards", cardArr);
            out.put("spending", getSpendingSummary(sinceMs, now).toJson());
            out.put("briefText", buildHumanBriefText(sinceMs, now));
        } catch (Throwable ignored) {}
        return out;
    }

    public static String buildConversationKey(String pkg, String convTitle) {
        String p = pkg != null ? pkg.trim() : "";
        String t = convTitle != null ? convTitle.trim() : "";
        return p + "|" + t;
    }

    // ==================== 1. Android 原生 SQLite 存储引擎 ====================

    private static final class SqliteVaultStore extends SQLiteOpenHelper implements VaultStore {

        SqliteVaultStore(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        boolean isWritable() {
            try {
                SQLiteDatabase db = getWritableDatabase();
                return db != null && db.isOpen();
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL(SQL_CREATE_NOTIFICATIONS);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_notif_posted_at ON notifications(posted_at);");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_notif_pkg_conv ON notifications(pkg, conv_key);");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_notif_unread ON notifications(unread, posted_at);");

            db.execSQL(SQL_CREATE_CARDS);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_type_status ON extracted_cards(card_type, status);");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_created_at ON extracted_cards(created_at);");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_expires_at ON extracted_cards(expires_at);");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            onCreate(db);
        }

        @Override
        public NotificationRecord insertNotification(
                String notifKey, String pkg, String appName, String convKey, String convTitle,
                String sender, String body, String fullText, boolean canReply, boolean important, long postedAt
        ) {
            SQLiteDatabase db = getWritableDatabase();
            long id = -1L;
            if (db != null) {
                ContentValues cv = new ContentValues();
                cv.put("notif_key", notifKey);
                cv.put("pkg", pkg);
                cv.put("app_name", appName);
                cv.put("conv_key", convKey);
                cv.put("conv_title", convTitle);
                cv.put("sender", sender);
                cv.put("body", body);
                cv.put("full_text", fullText);
                cv.put("can_reply", canReply ? 1 : 0);
                cv.put("unread", 1);
                cv.put("is_important", important ? 1 : 0);
                cv.put("posted_at", postedAt);
                cv.put("created_at", System.currentTimeMillis());
                id = db.insert("notifications", null, cv);
            }
            return new NotificationRecord(id, notifKey, pkg, appName, convKey, convTitle,
                    sender, body, fullText, canReply, true, important, postedAt);
        }

        @Override
        public void upsertCard(NotificationInfoExtractor.ExtractedCard card) {
            if (card == null) return;
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return;
            ContentValues cv = new ContentValues();
            cv.put("dedup_key", card.dedupKey);
            cv.put("card_type", card.cardType.key);
            cv.put("primary_code", card.primaryCode);
            cv.put("title", card.title);
            cv.put("summary", card.summary);
            cv.put("raw_snippet", card.rawSnippet);
            cv.put("pkg", card.packageName);
            cv.put("sender", card.senderTitle);
            cv.put("amount", card.amount);
            cv.put("direction", card.direction);
            cv.put("meta_json", card.metadata.toString());
            cv.put("status", card.status);
            cv.put("created_at", card.timestamp);
            cv.put("expires_at", card.expiresAt);
            db.insertWithOnConflict("extracted_cards", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }

        @Override
        public int pruneOlderThan(long cutoffMs, long nowMs) {
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return 0;
            int delNotifs = db.delete("notifications", "posted_at < ?", new String[]{String.valueOf(cutoffMs)});
            // 标记超过 expires_at 的卡片为 expired，并清理超过 7 天的卡片
            ContentValues expireCv = new ContentValues();
            expireCv.put("status", "expired");
            db.update("extracted_cards", expireCv, "status = 'active' AND expires_at > 0 AND expires_at < ?",
                    new String[]{String.valueOf(nowMs)});
            int delCards = db.delete("extracted_cards", "created_at < ?", new String[]{String.valueOf(cutoffMs)});
            return delNotifs + delCards;
        }

        @Override
        public List<NotificationRecord> listNotifications(long sinceMs, boolean onlyUnread, int limit) {
            List<NotificationRecord> out = new ArrayList<>();
            SQLiteDatabase db = getReadableDatabase();
            if (db == null) return out;

            StringBuilder where = new StringBuilder("1=1");
            List<String> args = new ArrayList<>();
            if (sinceMs > 0L) {
                where.append(" AND posted_at >= ?");
                args.add(String.valueOf(sinceMs));
            }
            if (onlyUnread) {
                where.append(" AND unread = 1");
            }

            Cursor c = null;
            try {
                c = db.query("notifications",
                        new String[]{"id", "notif_key", "pkg", "app_name", "conv_key", "conv_title",
                                "sender", "body", "full_text", "can_reply", "unread", "is_important", "posted_at"},
                        where.toString(),
                        args.toArray(new String[0]),
                        null, null, "posted_at DESC", String.valueOf(limit));
                while (c != null && c.moveToNext()) {
                    out.add(new NotificationRecord(
                            c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                            c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                            c.getString(8), c.getInt(9) == 1, c.getInt(10) == 1,
                            c.getInt(11) == 1, c.getLong(12)
                    ));
                }
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
            }
            return out;
        }

        @Override
        public List<NotificationInfoExtractor.ExtractedCard> listCards(
                NotificationInfoExtractor.CardType typeOrNull, boolean onlyActive, int limit, long nowMs
        ) {
            List<NotificationInfoExtractor.ExtractedCard> out = new ArrayList<>();
            SQLiteDatabase db = getReadableDatabase();
            if (db == null) return out;

            StringBuilder where = new StringBuilder("1=1");
            List<String> args = new ArrayList<>();
            if (typeOrNull != null) {
                where.append(" AND card_type = ?");
                args.add(typeOrNull.key);
            }
            if (onlyActive) {
                where.append(" AND status = 'active' AND (expires_at <= 0 OR expires_at >= ?)");
                args.add(String.valueOf(nowMs));
            }

            Cursor c = null;
            try {
                c = db.query("extracted_cards",
                        new String[]{"dedup_key", "card_type", "primary_code", "title", "summary",
                                "raw_snippet", "pkg", "sender", "amount", "direction", "meta_json",
                                "status", "created_at", "expires_at"},
                        where.toString(),
                        args.toArray(new String[0]),
                        null, null, "created_at DESC", String.valueOf(limit));
                while (c != null && c.moveToNext()) {
                    NotificationInfoExtractor.CardType type =
                            NotificationInfoExtractor.CardType.fromKey(c.getString(1));
                    if (type == null) continue;
                    JSONObject meta = new JSONObject();
                    try {
                        String rawMeta = c.getString(10);
                        if (rawMeta != null && !rawMeta.isEmpty()) meta = new JSONObject(rawMeta);
                    } catch (Throwable ignored) {}
                    out.add(new NotificationInfoExtractor.ExtractedCard(
                            c.getString(0), type, c.getString(2), c.getString(3),
                            c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                            c.getDouble(8), c.getString(9), meta,
                            c.getLong(12), c.getLong(13), c.getString(11)
                    ));
                }
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
            }
            return out;
        }

        @Override
        public int markConversationRead(String pkg, String convKey) {
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return 0;
            ContentValues cv = new ContentValues();
            cv.put("unread", 0);
            if (pkg != null && !pkg.isEmpty()) {
                return db.update("notifications", cv, "unread = 1 AND pkg = ? AND conv_key = ?",
                        new String[]{pkg, convKey});
            }
            return db.update("notifications", cv, "unread = 1 AND conv_key = ?", new String[]{convKey});
        }

        @Override
        public int markNotificationKeyRead(String notifKey) {
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return 0;
            ContentValues cv = new ContentValues();
            cv.put("unread", 0);
            return db.update("notifications", cv, "unread = 1 AND notif_key = ?", new String[]{notifKey});
        }

        @Override
        public int markAllRead() {
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return 0;
            ContentValues cv = new ContentValues();
            cv.put("unread", 0);
            return db.update("notifications", cv, "unread = 1", null);
        }

        @Override
        public boolean markCardDone(String dedupKeyOrCode) {
            SQLiteDatabase db = getWritableDatabase();
            if (db == null) return false;
            ContentValues cv = new ContentValues();
            cv.put("status", "done");
            int rows = db.update("extracted_cards", cv,
                    "status = 'active' AND (dedup_key = ? OR primary_code = ?)",
                    new String[]{dedupKeyOrCode, dedupKeyOrCode});
            return rows > 0;
        }
    }

    // ==================== 2. 纯内存对等存储引擎（单测与降级兜底） ====================

    public static final class InMemoryVaultStore implements VaultStore {
        private long nextId = 1L;
        private final List<NotificationRecord> notifications = new ArrayList<>();
        private final Map<String, NotificationInfoExtractor.ExtractedCard> cards = new LinkedHashMap<>();

        @Override
        public NotificationRecord insertNotification(
                String notifKey, String pkg, String appName, String convKey, String convTitle,
                String sender, String body, String fullText, boolean canReply, boolean important, long postedAt
        ) {
            NotificationRecord rec = new NotificationRecord(
                    nextId++, notifKey, pkg, appName, convKey, convTitle,
                    sender, body, fullText, canReply, true, important, postedAt);
            notifications.add(rec);
            return rec;
        }

        @Override
        public void upsertCard(NotificationInfoExtractor.ExtractedCard card) {
            if (card == null) return;
            cards.put(card.dedupKey, card);
        }

        @Override
        public int pruneOlderThan(long cutoffMs, long nowMs) {
            int removed = 0;
            Iterator<NotificationRecord> it = notifications.iterator();
            while (it.hasNext()) {
                if (it.next().postedAt < cutoffMs) {
                    it.remove();
                    removed++;
                }
            }
            Iterator<Map.Entry<String, NotificationInfoExtractor.ExtractedCard>> cit = cards.entrySet().iterator();
            while (cit.hasNext()) {
                Map.Entry<String, NotificationInfoExtractor.ExtractedCard> entry = cit.next();
                NotificationInfoExtractor.ExtractedCard c = entry.getValue();
                if (c.timestamp < cutoffMs) {
                    cit.remove();
                    removed++;
                } else if ("active".equals(c.status) && c.expiresAt > 0L && c.expiresAt < nowMs) {
                    entry.setValue(new NotificationInfoExtractor.ExtractedCard(
                            c.dedupKey, c.cardType, c.primaryCode, c.title, c.summary, c.rawSnippet,
                            c.packageName, c.senderTitle, c.amount, c.direction, c.metadata,
                            c.timestamp, c.expiresAt, "expired"));
                }
            }
            return removed;
        }

        @Override
        public List<NotificationRecord> listNotifications(long sinceMs, boolean onlyUnread, int limit) {
            List<NotificationRecord> filtered = new ArrayList<>();
            for (NotificationRecord r : notifications) {
                if (sinceMs > 0L && r.postedAt < sinceMs) continue;
                if (onlyUnread && !r.unread) continue;
                filtered.add(r);
            }
            filtered.sort((a, b) -> Long.compare(b.postedAt, a.postedAt));
            if (filtered.size() > limit) {
                return new ArrayList<>(filtered.subList(0, limit));
            }
            return filtered;
        }

        @Override
        public List<NotificationInfoExtractor.ExtractedCard> listCards(
                NotificationInfoExtractor.CardType typeOrNull, boolean onlyActive, int limit, long nowMs
        ) {
            List<NotificationInfoExtractor.ExtractedCard> filtered = new ArrayList<>();
            for (NotificationInfoExtractor.ExtractedCard c : cards.values()) {
                if (typeOrNull != null && c.cardType != typeOrNull) continue;
                if (onlyActive) {
                    if (!"active".equals(c.status)) continue;
                    if (c.expiresAt > 0L && c.expiresAt < nowMs) continue;
                }
                filtered.add(c);
            }
            filtered.sort((a, b) -> Long.compare(b.timestamp, a.timestamp));
            if (filtered.size() > limit) {
                return new ArrayList<>(filtered.subList(0, limit));
            }
            return filtered;
        }

        @Override
        public int markConversationRead(String pkg, String convKey) {
            int updated = 0;
            for (int i = 0; i < notifications.size(); i++) {
                NotificationRecord r = notifications.get(i);
                if (!r.unread) continue;
                boolean pkgMatch = pkg == null || pkg.isEmpty() || pkg.equals(r.packageName);
                if (pkgMatch && convKey.equals(r.convKey)) {
                    notifications.set(i, markReadCopy(r));
                    updated++;
                }
            }
            return updated;
        }

        @Override
        public int markNotificationKeyRead(String notifKey) {
            int updated = 0;
            for (int i = 0; i < notifications.size(); i++) {
                NotificationRecord r = notifications.get(i);
                if (r.unread && notifKey.equals(r.notifKey)) {
                    notifications.set(i, markReadCopy(r));
                    updated++;
                }
            }
            return updated;
        }

        @Override
        public int markAllRead() {
            int updated = 0;
            for (int i = 0; i < notifications.size(); i++) {
                NotificationRecord r = notifications.get(i);
                if (r.unread) {
                    notifications.set(i, markReadCopy(r));
                    updated++;
                }
            }
            return updated;
        }

        @Override
        public boolean markCardDone(String dedupKeyOrCode) {
            boolean hit = false;
            for (Map.Entry<String, NotificationInfoExtractor.ExtractedCard> e : cards.entrySet()) {
                NotificationInfoExtractor.ExtractedCard c = e.getValue();
                if ("active".equals(c.status)
                        && (dedupKeyOrCode.equalsIgnoreCase(c.dedupKey)
                        || dedupKeyOrCode.equalsIgnoreCase(c.primaryCode))) {
                    e.setValue(new NotificationInfoExtractor.ExtractedCard(
                            c.dedupKey, c.cardType, c.primaryCode, c.title, c.summary, c.rawSnippet,
                            c.packageName, c.senderTitle, c.amount, c.direction, c.metadata,
                            c.timestamp, c.expiresAt, "done"));
                    hit = true;
                }
            }
            return hit;
        }

        private static NotificationRecord markReadCopy(NotificationRecord r) {
            return new NotificationRecord(
                    r.id, r.notifKey, r.packageName, r.appName, r.convKey, r.convTitle,
                    r.sender, r.body, r.fullText, r.canReply, false, r.important, r.postedAt);
        }
    }
}
