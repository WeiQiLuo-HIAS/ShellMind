package io.github.shellmind;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实时通知感知、富文本信息自动捕手与免解锁 RemoteInput 秒回服务：
 * 1. 完整提取 EXTRA_BIG_TEXT、EXTRA_MESSAGES（MessagingStyle 多条合并消息）与 EXTRA_TEXT_LINES，
 *    不再漏抓折叠长通知与微信/QQ多条合并消息；
 * 2. 每次收到通知同步写入 7 天本地 SQLite 通知聚合库 {@link NotificationVaultDb}，
 *    并通过 {@link NotificationInfoExtractor} 自动归档 6 类结构化卡片
 *    （快递取件码、外卖取餐码、电影/演出取票码、高铁车次座位、航班号登机口、账单消费金额），
 *    同时兼容同步写入瞬态跑腿账本 {@link DualMemoryVault}；
 * 3. 缓存近期支持直接回复的通知动作（微信/QQ/钉钉/飞书/短信等），提供 3 选 1 Smart Reply 快捷回复建议并直通 RemoteInput 秒回。
 */
public class ShellMindNotificationService extends NotificationListenerService {

    public static class ReplyActionHolder {
        public final String key;
        public final String packageName;
        public final String senderTitle;
        public final String previewText;
        public final PendingIntent pendingIntent;
        public final RemoteInput[] remoteInputs;
        public final long timestamp;

        public ReplyActionHolder(String key, String packageName, String senderTitle, String previewText,
                                 PendingIntent pendingIntent, RemoteInput[] remoteInputs, long timestamp) {
            this.key = key;
            this.packageName = packageName;
            this.senderTitle = senderTitle;
            this.previewText = previewText;
            this.pendingIntent = pendingIntent;
            this.remoteInputs = remoteInputs;
            this.timestamp = timestamp;
        }
    }

    private static volatile ShellMindNotificationService instance;
    private static final Deque<JSONObject> RECENT_NOTIFS = new ArrayDeque<>();
    private static final Map<String, ReplyActionHolder> REPLY_MAP = new ConcurrentHashMap<>();

    static String extractPickupCode(String text) {
        return NotificationInfoExtractor.extractPickupCode(text);
    }

    public static boolean isServiceConnected() {
        return instance != null;
    }

    /**
     * 真实检测是否已获系统「通知使用权（通知读取权限）」。
     */
    public static boolean isNotificationAccessEnabled(android.content.Context ctx) {
        if (isServiceConnected()) return true;
        if (ctx == null) return false;
        try {
            android.content.Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            return PrivilegeSeedManager.isNotificationListenerEnabled(app);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 直达系统「通知读取权限」授权页（用于开启快递取件码自动收集）。
     */
    public static boolean openNotificationAccessSettings(android.content.Context ctx) {
        if (ctx == null) return false;
        try {
            Intent intent = new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {}
        try {
            Intent fallback = new Intent(android.provider.Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(fallback);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        try {
            String key = sbn.getKey();
            if (key != null && !key.isEmpty()) {
                NotificationVaultDb.getInstance(this).markNotificationKeyRead(key);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || !ConfigManager.isPartEnabled(this, "notif-responder")) return;
        String pkg = sbn.getPackageName();
        if ("io.github.shellmind".equals(pkg)) return;

        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;

        String title = extractEffectiveTitle(n.extras);
        String fullText = extractRichTextFromExtras(n.extras);
        if (title.isEmpty() && fullText.isEmpty()) return;

        String previewText = fullText.length() > 160 ? fullText.substring(0, 160) : fullText;
        long postTime = sbn.getPostTime() > 0L ? sbn.getPostTime() : System.currentTimeMillis();
        boolean canReply = extractReplyAction(sbn.getKey(), pkg, title, fullText, n);

        // 1. 同步写入 7 天 SQLite 通知聚合库并触发全类型 6 类信息自动捕手
        List<NotificationInfoExtractor.ExtractedCard> capturedCards = new ArrayList<>();
        try {
            NotificationVaultDb.RecordResult rec = NotificationVaultDb.getInstance(this).recordNotification(
                    sbn.getKey(),
                    pkg,
                    title,
                    extractSenderFromExtras(n.extras, title),
                    previewText,
                    fullText,
                    canReply,
                    postTime
            );
            if (rec != null && rec.extractedCards != null) {
                capturedCards.addAll(rec.extractedCards);
            }
        } catch (Throwable ignored) {}

        // 2. 记录最近 25 条通知摘要（仅驻留本地内存供本机快速查询，含 3 选 1 快捷回复与结构化卡片）
        try {
            JSONObject item = new JSONObject();
            item.put("key", sbn.getKey());
            item.put("pkg", pkg);
            item.put("appName", NotificationInfoExtractor.getFriendlyAppName(pkg));
            item.put("title", title);
            item.put("text", previewText);
            if (!fullText.equals(previewText)) {
                item.put("fullText", fullText.length() > 600 ? fullText.substring(0, 600) : fullText);
            }
            item.put("ts", postTime);
            item.put("canReply", canReply);

            if (canReply || NotificationInfoExtractor.isInstantMessagingPackage(pkg)) {
                JSONArray replies = new JSONArray();
                for (String s : NotificationInfoExtractor.suggestSmartReplies(pkg, title, fullText)) {
                    replies.put(s);
                }
                item.put("smartReplies", replies);
            }
            if (!capturedCards.isEmpty()) {
                JSONArray cardsArr = new JSONArray();
                for (NotificationInfoExtractor.ExtractedCard c : capturedCards) {
                    cardsArr.put(c.toJson());
                }
                item.put("extractedCards", cardsArr);
            }

            synchronized (RECENT_NOTIFS) {
                while (RECENT_NOTIFS.size() >= 25) RECENT_NOTIFS.pollLast();
                RECENT_NOTIFS.push(item);
            }
        } catch (Throwable ignored) {}

        // 3. 同步写入瞬态跑腿账本 PocketLedger（兼容已有取件码展示并扩展取餐/取票/车次/航班）
        if (ConfigManager.isPartEnabled(this, "dual-memory") && !capturedCards.isEmpty()) {
            for (NotificationInfoExtractor.ExtractedCard card : capturedCards) {
                if (card.cardType == NotificationInfoExtractor.CardType.BILL) {
                    // 账单类留存于 NotificationVaultDb 账单表，不刷屏瞬态待办账本
                    continue;
                }
                String topic = card.cardType == NotificationInfoExtractor.CardType.PICKUP
                        ? ("取件码 " + card.primaryCode)
                        : card.title;
                String note = card.rawSnippet.length() > 100
                        ? card.rawSnippet.substring(0, 100)
                        : card.rawSnippet;
                int ttlHours = card.cardType == NotificationInfoExtractor.CardType.PICKUP
                        ? 36
                        : card.cardType.defaultTtlHours;
                DualMemoryVault.addPocketItem(this, card.cardType.pocketLens, topic, note, ttlHours);
                SelfDiagnostics.log("NOTIF_CAPTURE",
                        "auto captured type=" + card.cardType.key + " code=" + card.primaryCode + " from=" + pkg);
            }
        }
    }

    /**
     * 提取折叠长通知与微信/QQ/钉钉/飞书 MessagingStyle 多条合并消息的完整文本。
     */
    static String extractRichTextFromExtras(Bundle extras) {
        if (extras == null) return "";
        String title = charSeqToString(extras.getCharSequence(Notification.EXTRA_TITLE));
        String text = charSeqToString(extras.getCharSequence(Notification.EXTRA_TEXT));
        String bigText = charSeqToString(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));

        List<String> messageLines = new ArrayList<>();
        try {
            Parcelable[] rawMsgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (rawMsgs != null) {
                for (Parcelable p : rawMsgs) {
                    if (!(p instanceof Bundle)) continue;
                    Bundle mb = (Bundle) p;
                    String msgBody = charSeqToString(mb.getCharSequence("text"));
                    if (msgBody.isEmpty()) continue;
                    String sender = extractMessageSender(mb);
                    if (!sender.isEmpty()) {
                        messageLines.add(sender + ": " + msgBody);
                    } else {
                        messageLines.add(msgBody);
                    }
                }
            }
        } catch (Throwable ignored) {}

        List<String> textLines = new ArrayList<>();
        try {
            CharSequence[] rawLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (rawLines != null) {
                for (CharSequence cs : rawLines) {
                    String line = charSeqToString(cs);
                    if (!line.isEmpty()) textLines.add(line);
                }
            }
        } catch (Throwable ignored) {}

        return NotificationInfoExtractor.assembleRichNotificationText(
                title, text, bigText, messageLines, textLines);
    }

    private static String extractEffectiveTitle(Bundle extras) {
        if (extras == null) return "";
        String convTitle = charSeqToString(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (!convTitle.isEmpty()) return convTitle;
        return charSeqToString(extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    private static String extractSenderFromExtras(Bundle extras, String fallback) {
        if (extras == null) return fallback != null ? fallback : "";
        String title = charSeqToString(extras.getCharSequence(Notification.EXTRA_TITLE));
        if (!title.isEmpty()) return title;
        return fallback != null ? fallback : "";
    }

    private static String extractMessageSender(Bundle msgBundle) {
        if (msgBundle == null) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                Parcelable personObj = msgBundle.getParcelable("sender_person");
                if (personObj instanceof Person) {
                    CharSequence name = ((Person) personObj).getName();
                    if (name != null && name.length() > 0) {
                        return name.toString().trim();
                    }
                }
            } catch (Throwable ignored) {}
        }
        return charSeqToString(msgBundle.getCharSequence("sender"));
    }

    private static String charSeqToString(CharSequence cs) {
        return cs != null ? cs.toString().trim() : "";
    }

    private boolean extractReplyAction(String key, String pkg, String title, String text, Notification n) {
        if (n.actions == null) return false;
        for (Notification.Action act : n.actions) {
            if (act == null || act.actionIntent == null) continue;
            RemoteInput[] inputs = act.getRemoteInputs();
            if (inputs != null && inputs.length > 0) {
                ReplyActionHolder holder = new ReplyActionHolder(
                        key, pkg, title, text, act.actionIntent, inputs, System.currentTimeMillis());
                REPLY_MAP.put(key, holder);
                REPLY_MAP.put("LAST:" + pkg, holder);
                if (!title.isEmpty()) {
                    REPLY_MAP.put("SENDER:" + title, holder);
                }
                REPLY_MAP.put("LATEST_ANY", holder);
                return true;
            }
        }
        return false;
    }

    public static final String NOTIF_ACCESS_MISSING_HINT =
            "还没开启通知使用权，请去设置里给 ShellMind 打开通知读取权限";

    public static String getRecentNotificationsOrPermissionHint(android.content.Context ctx) {
        if (ctx != null && !isNotificationAccessEnabled(ctx)) {
            return NOTIF_ACCESS_MISSING_HINT;
        }
        return getRecentNotificationsJson().toString();
    }

    public static JSONArray getRecentNotificationsJson() {
        JSONArray arr = new JSONArray();
        synchronized (RECENT_NOTIFS) {
            for (JSONObject o : RECENT_NOTIFS) arr.put(o);
        }
        return arr;
    }

    /**
     * 获取指定可回复通知目标的 Smart Reply 3 选 1 快捷回复建议，可直接喂给 {@link #replyDirect}。
     */
    public static List<String> getSmartRepliesForTarget(String target) {
        ReplyActionHolder holder = resolveReplyHolder(target);
        if (holder == null) {
            return NotificationInfoExtractor.suggestSmartReplies("", "", "");
        }
        return NotificationInfoExtractor.suggestSmartReplies(
                holder.packageName, holder.senderTitle, holder.previewText);
    }

    /**
     * 获取 7 天通知聚合库完整摘要 JSON（未读分组 + 6 类结构化卡片 + 消费统计 + Smart Reply）。
     */
    public static JSONObject getNotificationHubSummaryJson(android.content.Context ctx) {
        long now = System.currentTimeMillis();
        long since24h = now - 24L * 3600L * 1000L;
        return NotificationVaultDb.getInstance(ctx).buildDigestJson(since24h, now);
    }

    /**
     * 获取面向人类阅读的近期通知与结构化信息中文简报。
     */
    public static String getNotificationBriefText(android.content.Context ctx, long windowMs) {
        if (ctx != null && !isNotificationAccessEnabled(ctx)) {
            return NOTIF_ACCESS_MISSING_HINT;
        }
        long now = System.currentTimeMillis();
        long span = windowMs > 0L ? windowMs : (24L * 3600L * 1000L);
        return NotificationVaultDb.getInstance(ctx).buildHumanBriefText(now - span, now);
    }

    private static ReplyActionHolder resolveReplyHolder(String target) {
        if (target != null && !target.trim().isEmpty()) {
            String t = target.trim();
            ReplyActionHolder holder = REPLY_MAP.get(t);
            if (holder == null) holder = REPLY_MAP.get("SENDER:" + t);
            if (holder == null) holder = REPLY_MAP.get("LAST:" + t);
            if (holder == null) {
                for (ReplyActionHolder h : REPLY_MAP.values()) {
                    if (h.senderTitle.contains(t) || h.packageName.contains(t)) {
                        return h;
                    }
                }
            }
            return holder;
        }
        return REPLY_MAP.get("LATEST_ANY");
    }

    /**
     * 免解锁后台直接通过 RemoteInput 回复通知（target 可传通知 key、发送人名称、包名或留空回复最新一条）
     */
    public static String replyDirect(android.content.Context ctx, String target, String message) {
        if (ctx != null && !isNotificationAccessEnabled(ctx)) {
            return NOTIF_ACCESS_MISSING_HINT;
        }
        if (message == null || message.trim().isEmpty()) {
            return "回复内容不能为空";
        }
        ReplyActionHolder holder = resolveReplyHolder(target);
        if (holder == null) {
            if (target != null && !target.trim().isEmpty()) {
                return "未找到联系人或应用「" + target.trim() + "」的近期可回复通知，为避免发错人已取消。";
            }
            return "当前没有可直接回复的近期通知。";
        }

        try {
            Intent localIntent = new Intent();
            Bundle bundle = new Bundle();
            for (RemoteInput ri : holder.remoteInputs) {
                bundle.putCharSequence(ri.getResultKey(), message);
            }
            RemoteInput.addResultsToIntent(holder.remoteInputs, localIntent, bundle);
            holder.pendingIntent.send(ctx, 0, localIntent);
            if (ctx != null) {
                try {
                    NotificationVaultDb.getInstance(ctx).markConversationRead(holder.packageName, holder.senderTitle);
                } catch (Throwable ignored) {}
            }
            return "已免切屏后台秒回「" + holder.senderTitle + "」：" + message;
        } catch (Throwable e) {
            return "免解锁回复失败: " + e.getMessage();
        }
    }
}
