package io.github.shellmind;

import android.app.Notification;
import android.app.RemoteInput;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯静态零耗多类型中文信息捕手 + 群聊未读智能摘要构造器 + Smart Reply 3 选 1 快捷回复建议生成器。
 * <p>
 * 覆盖 6 大高频结构化信息卡片：
 * 1. 快递取件码 (PICKUP)
 * 2. 外卖/饮品取餐码 (FOOD_ORDER)
 * 3. 电影/演出/门票取票码 (TICKET)
 * 4. 高铁/动车/火车车次与座位 (TRAIN)
 * 5. 航班号与登机口 (FLIGHT)
 * 6. 账单消费与收支金额 (BILL)
 * <p>
 * 同时提供富文本通知合并（兼容 EXTRA_BIG_TEXT / EXTRA_MESSAGES / EXTRA_TEXT_LINES）、
 * 群聊/应用未读摘要构造与面向 IM RemoteInput 的 3 选 1 中文快捷回复建议。
 */
public final class NotificationInfoExtractor {

    public enum CardType {
        PICKUP("pickup", "快递取件码", "pickup", 72),
        FOOD_ORDER("food_order", "外卖取餐码", "food_order", 12),
        TICKET("ticket", "演出/电影取票码", "ticket", 48),
        TRAIN("train", "高铁/列车行程", "train", 72),
        FLIGHT("flight", "航班行程", "flight", 72),
        BILL("bill", "账单消费", "bill", 168);

        public final String key;
        public final String label;
        public final String pocketLens;
        public final int defaultTtlHours;

        CardType(String key, String label, String pocketLens, int defaultTtlHours) {
            this.key = key;
            this.label = label;
            this.pocketLens = pocketLens;
            this.defaultTtlHours = defaultTtlHours;
        }

        public static CardType fromKey(String key) {
            if (key == null) return null;
            String clean = key.trim().toLowerCase(Locale.ROOT);
            for (CardType t : values()) {
                if (t.key.equals(clean)) return t;
            }
            return null;
        }
    }

    /**
     * 结构化自动捕获卡片模型。
     */
    public static final class ExtractedCard {
        public final String dedupKey;
        public final CardType cardType;
        public final String primaryCode;
        public final String title;
        public final String summary;
        public final String rawSnippet;
        public final String packageName;
        public final String senderTitle;
        public final double amount;
        public final String direction; // "expense" | "income" | ""
        public final JSONObject metadata;
        public final long timestamp;
        public final long expiresAt;
        public final String status; // "active" | "done" | "expired"

        public ExtractedCard(
                String dedupKey,
                CardType cardType,
                String primaryCode,
                String title,
                String summary,
                String rawSnippet,
                String packageName,
                String senderTitle,
                double amount,
                String direction,
                JSONObject metadata,
                long timestamp,
                long expiresAt,
                String status
        ) {
            this.cardType = cardType != null ? cardType : CardType.PICKUP;
            this.primaryCode = primaryCode != null ? primaryCode.trim() : "";
            this.dedupKey = (dedupKey != null && !dedupKey.trim().isEmpty())
                    ? dedupKey.trim()
                    : (this.cardType.key + ":" + this.primaryCode.toLowerCase(Locale.ROOT));
            this.title = title != null ? title.trim() : "";
            this.summary = summary != null ? summary.trim() : "";
            this.rawSnippet = rawSnippet != null ? rawSnippet.trim() : "";
            this.packageName = packageName != null ? packageName.trim() : "";
            this.senderTitle = senderTitle != null ? senderTitle.trim() : "";
            this.amount = amount;
            this.direction = direction != null ? direction.trim() : "";
            this.metadata = metadata != null ? metadata : new JSONObject();
            this.timestamp = timestamp;
            this.expiresAt = expiresAt > 0L
                    ? expiresAt
                    : (timestamp + this.cardType.defaultTtlHours * 3600_000L);
            this.status = (status != null && !status.trim().isEmpty()) ? status.trim() : "active";
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("dedupKey", dedupKey);
                o.put("type", cardType.key);
                o.put("typeLabel", cardType.label);
                o.put("primaryCode", primaryCode);
                o.put("title", title);
                o.put("summary", summary);
                o.put("rawSnippet", rawSnippet);
                o.put("pkg", packageName);
                o.put("sender", senderTitle);
                if (cardType == CardType.BILL) {
                    o.put("amount", amount);
                    o.put("direction", direction);
                }
                o.put("metadata", metadata);
                o.put("timestamp", timestamp);
                o.put("expiresAt", expiresAt);
                o.put("status", status);
            } catch (Throwable ignored) {}
            return o;
        }

        public static ExtractedCard fromJson(JSONObject o) {
            if (o == null) return null;
            CardType type = CardType.fromKey(o.optString("type", ""));
            if (type == null) return null;
            return new ExtractedCard(
                    o.optString("dedupKey", ""),
                    type,
                    o.optString("primaryCode", ""),
                    o.optString("title", ""),
                    o.optString("summary", ""),
                    o.optString("rawSnippet", ""),
                    o.optString("pkg", ""),
                    o.optString("sender", ""),
                    o.optDouble("amount", 0.0),
                    o.optString("direction", ""),
                    o.optJSONObject("metadata"),
                    o.optLong("timestamp", 0L),
                    o.optLong("expiresAt", 0L),
                    o.optString("status", "active")
            );
        }
    }

    /**
     * 轻量未读消息输入模型（供群聊摘要构造器与 VaultDb 复用）。
     */
    public static final class MessageSample {
        public final String packageName;
        public final String appName;
        public final String conversationTitle;
        public final String sender;
        public final String text;
        public final long timestamp;
        public final boolean canReply;

        public MessageSample(
                String packageName,
                String appName,
                String conversationTitle,
                String sender,
                String text,
                long timestamp,
                boolean canReply
        ) {
            this.packageName = packageName != null ? packageName.trim() : "";
            this.appName = (appName != null && !appName.trim().isEmpty())
                    ? appName.trim()
                    : getFriendlyAppName(this.packageName);
            this.conversationTitle = conversationTitle != null ? conversationTitle.trim() : "";
            this.sender = sender != null ? sender.trim() : "";
            this.text = text != null ? text.trim() : "";
            this.timestamp = timestamp;
            this.canReply = canReply;
        }
    }

    /**
     * 群聊/会话未读智能摘要结果。
     */
    public static final class UnreadSummary {
        public final int totalMessages;
        public final int conversationCount;
        public final int highPriorityCount;
        public final String briefText;
        public final JSONArray conversationsJson;

        public UnreadSummary(
                int totalMessages,
                int conversationCount,
                int highPriorityCount,
                String briefText,
                JSONArray conversationsJson
        ) {
            this.totalMessages = totalMessages;
            this.conversationCount = conversationCount;
            this.highPriorityCount = highPriorityCount;
            this.briefText = briefText != null ? briefText : "";
            this.conversationsJson = conversationsJson != null ? conversationsJson : new JSONArray();
        }
    }

    // ==================== 动态应用名解析缓存与通知能力驱动的 IM 状态 ====================

    private static volatile Context boundAppContext;
    private static final Map<String, String> RESOLVED_APP_NAME_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> OBSERVED_IM_PACKAGES = ConcurrentHashMap.newKeySet();

    private static final Set<String> GENERIC_PKG_NOISE_SEGMENTS = new LinkedHashSet<>(Arrays.asList(
            "com", "cn", "org", "net", "io", "me", "app", "android", "mobile",
            "client", "view", "activity", "wireless", "main", "pro", "release", "beta", "lite"
    ));

    private static final Set<String> GENERIC_MESSAGING_SEGMENTS = new LinkedHashSet<>(Arrays.asList(
            "mms", "sms", "messaging", "message", "messages", "chat", "messenger", "im"
    ));

    public static void bindApplicationContext(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            boundAppContext = app != null ? app : ctx;
        }
    }

    static void registerResolvedAppName(String packageName, String appLabel) {
        String pkg = packageName != null ? packageName.trim() : "";
        String label = appLabel != null ? appLabel.trim() : "";
        if (!pkg.isEmpty() && !label.isEmpty()) {
            RESOLVED_APP_NAME_CACHE.put(pkg, label);
        }
    }

    public static void recordObservedImCapability(String packageName, boolean isMessagingCapable) {
        String pkg = packageName != null ? packageName.trim() : "";
        if (pkg.isEmpty()) return;
        if (isMessagingCapable) {
            OBSERVED_IM_PACKAGES.add(pkg);
        } else {
            OBSERVED_IM_PACKAGES.remove(pkg);
        }
    }

    static void resetResolvedCachesForTest() {
        boundAppContext = null;
        RESOLVED_APP_NAME_CACHE.clear();
        OBSERVED_IM_PACKAGES.clear();
    }

    // ==================== 6 类信息捕手正则 ====================

    // 1. 快递取件码
    private static final Pattern PICKUP_EXPLICIT = Pattern.compile(
            "(?:取件码|提货码|取货码|凭取件码|凭提货码|开箱码|取件密码)[：:为是\\s]*([A-Za-z0-9\\-]{3,14})");
    private static final Pattern PICKUP_STATION_CTX = Pattern.compile(
            "(?:菜鸟驿站|丰巢|快递柜|妈妈驿站|兔喜|中邮速递易|驿站|快递已到|包裹已到|代收点|快递柜)");
    private static final Pattern PICKUP_IMPLICIT = Pattern.compile(
            "凭[\\s：:]*([A-Za-z0-9]{1,3}-[A-Za-z0-9]{1,4}(?:-[A-Za-z0-9]{1,5})?|[A-Za-z]?\\d{5,8})[\\s]*(?:到|前往|取件|领|开箱)");
    private static final Pattern PICKUP_LOCATION_ANCHORED = Pattern.compile(
            "(?:已到|到达|已存入|存放于|放至|前往|到)[\\s：:]*([\\u4e00-\\u9fa5A-Za-z0-9]{1,10}(?:菜鸟驿站|丰巢快递柜|丰巢柜|快递柜|妈妈驿站|兔喜生活|兔喜驿站|驿站|代收点))");
    private static final Pattern PICKUP_LOCATION_FALLBACK = Pattern.compile(
            "(菜鸟驿站|丰巢快递柜|丰巢柜|妈妈驿站|兔喜生活|兔喜驿站|中邮速递易|快递柜)");

    // 2. 外卖/饮品取餐码
    private static final Pattern FOOD_EXPLICIT = Pattern.compile(
            "(?:取餐码|取餐号|取茶码|取茶号|取饮码|取杯码|排号|餐号|叫号)[：:为是第#\\s]*([A-Za-z]{0,2}-?\\d{1,6}[A-Za-z]?)");
    private static final Pattern FOOD_CONTEXT = Pattern.compile(
            "(?:取餐|出餐|饮品|咖啡|奶茶|外卖|堂食|瑞幸|星巴克|喜茶|霸王茶姬|奈雪|麦当劳|肯德基|蜜雪冰城|茶百道|古茗|库迪|汉堡王|必胜客|美团外卖|饿了么)");
    private static final Pattern FOOD_IMPLICIT = Pattern.compile(
            "(?:请凭|您的)[\\s#]*([A-Za-z]\\d{2,5}|#?\\d{3,5})(?:号餐|号饮品|取餐|取茶|领取)");
    private static final Pattern FOOD_BRAND = Pattern.compile(
            "(瑞幸咖啡|瑞幸|星巴克|喜茶|霸王茶姬|奈雪的茶|奈雪|麦当劳|肯德基|蜜雪冰城|茶百道|古茗|库迪咖啡|汉堡王|必胜客|美团外卖|饿了么|海底捞|Manner|Peet's)");

    // 3. 电影/演出/门票取票码
    private static final Pattern TICKET_EXPLICIT = Pattern.compile(
            "(?:取票码|取票号|验票码|检票码|入场码|电子票码|核销码)[：:为是\\s]*([A-Za-z0-9]{4,16}(?:[\\s\\-][A-Za-z0-9]{3,8}){0,2})");
    private static final Pattern TICKET_CONTEXT = Pattern.compile(
            "(?:电影|影城|影院|猫眼|淘票票|大麦|演出|演唱会|话剧|音乐会|门票|景区|入园|场次|号厅|排\\d+座|电子票)");
    private static final Pattern TICKET_REDEEM = Pattern.compile(
            "兑换码[：:为是\\s]*([A-Za-z0-9]{4,16}(?:[\\s\\-][A-Za-z0-9]{3,8}){0,2})");
    private static final Pattern TICKET_SEAT = Pattern.compile(
            "(\\d+号厅\\s*\\d+排\\d+座|\\d+排\\d+座|[A-Za-z0-9]+区\\d+排\\d+座)");

    // 4. 高铁/动车/火车车次与座位
    private static final Pattern TRAIN_NO = Pattern.compile(
            "(?<![A-Za-z0-9])([GDCZTKYL]\\d{1,4})(?!\\d)");
    private static final Pattern TRAIN_CONTEXT = Pattern.compile(
            "(?:12306|铁路|高铁|动车|火车|列车|检票口|车厢|二等座|一等座|商务座|特等座|硬座|硬卧|软卧|无座|乘车|发车|候车|站开|出票成功|次列车|\\d{1,2}\\s*车(?:厢)?\\s*\\d{1,3}[A-Fa-f号座])");
    private static final Pattern TRAIN_COACH_SEAT = Pattern.compile(
            "(\\d{1,2})\\s*车(?:厢)?\\s*(\\d{1,3}[A-Fa-f](?:号|座)?|\\d{1,3}号(?:[上中下]铺)?|\\d{1,3}[座号])");
    private static final Pattern TRAIN_GATE = Pattern.compile(
            "(?:检票口[：:\\s]*([A-Za-z0-9\\-]{1,8})|([A-Za-z0-9\\-]{1,8})检票口)");
    private static final Pattern CLOCK_TIME = Pattern.compile(
            "(?<![\\d:])([01]?\\d|2[0-3]):([0-5]\\d)(?!\\d)");

    // 5. 航班号与登机口
    private static final Pattern FLIGHT_NO = Pattern.compile(
            "(?<![A-Za-z0-9])((?:CA|MU|CZ|HU|ZH|MF|3U|SC|FM|HO|9C|KN|GS|PN|EU|JD|GJ|TV|BK|DZ|QW|KY|DR|NS|OQ|JR|GX|GT|UQ|RY|8L|G5|AQ|Y8|CX|HX|KA|BR|CI|SQ|NH|JL|KE|OZ|LH|AF|BA|UA|AA|DL|EK|QR|TG|AK|TR|FD|MH|VN|PR|KL|LX|OS|TK|SU|QF|NZ|AC)\\d{3,4}|(?:[A-Z]{2}|[0-9][A-Z]|[A-Z][0-9])\\d{3,4})(?!\\d)");
    private static final Pattern FLIGHT_CONTEXT = Pattern.compile(
            "(?:航班|登机口|航站楼|值机|起飞|降落|飞往|机场|航旅纵横|飞常准|机票|登机牌|舱位|经济舱|公务舱|头等舱|国航|东航|南航|海航|川航|厦航|深航|春秋航空|吉祥航空)");
    private static final Pattern FLIGHT_GATE = Pattern.compile(
            "(?:登机口[：:\\s]*([A-Za-z]?\\d{1,3}[A-Za-z]?)|([A-Za-z]\\d{1,3})\\s*登机口)");
    private static final Pattern FLIGHT_TERMINAL = Pattern.compile(
            "(?<![A-Za-z0-9])(T[1-5]|S[12])(?:航站楼|楼)?");
    private static final Pattern FLIGHT_SEAT = Pattern.compile(
            "(?:座位|座号)[：:\\s]*(\\d{1,2}[A-Ka-k])");

    // 6. 账单/支出与收入金额
    private static final Pattern BILL_TX_CONTEXT = Pattern.compile(
            "(?:消费|支出|扣款|付款|支付|实付|入账|收款|到账|转出|转账|退款|动账|交易金额|微信支付|支付宝|银行卡|储蓄卡|信用卡|尾号\\d{4}|还款成功|消费人民币|账单)");
    private static final Pattern BILL_PROMO_GUARD = Pattern.compile(
            "(?:满\\d+减\\d+|立减|优惠券|代金券|最高可借|额度|抽奖|瓜分|领\\d+元|返现最高|限时特惠|折起)");
    private static final Pattern BILL_REAL_TX = Pattern.compile(
            "(?:消费|支出|扣款|付款成功|支付成功|支付凭证|已支付|实付|入账|收款到账|到账|转出|退款成功|动账|尾号\\d{4}|交易金额|已扣款|账单金额|本期应还)");
    private static final Pattern BILL_INCOME_CUE = Pattern.compile(
            "(?:入账|收款|到账|收入|退款|转入|发薪|工资)");
    private static final Pattern BILL_LABELED_AMOUNT = Pattern.compile(
            "(?:消费|支出|扣款|付款|支付|实付|交易|入账|收款|到账|转出|退款|应还|账单金额|金额|共|合计)(?:[\\(（][\\u4e00-\\u9fa5]{1,6}[\\)）])?[：:了为\\s]*(?:人民币|RMB|CNY|¥|￥)?\\s*(\\d{1,8}(?:,\\d{3})*(?:\\.\\d{1,2})?)\\s*(?:元|块)?");
    private static final Pattern BILL_CURRENCY_AMOUNT = Pattern.compile(
            "(?:人民币|RMB|CNY|¥|￥)\\s*(\\d{1,8}(?:,\\d{3})*(?:\\.\\d{1,2})?)");
    private static final Pattern BILL_MERCHANT = Pattern.compile(
            "(?:您在|向|商户[：:\\s]*|来自)([\\u4e00-\\u9fa5A-Za-z0-9·\\-()（）]{2,18}?)(?=消费|支付|付款|下单|转账|扣款|[，,。\\s]|$)");

    // 高优消息判断（群聊/重要通知）
    private static final Pattern IMPORTANT_CUE = Pattern.compile(
            "(@我|@所有人|有人@你|紧急|加急|十万火急|马上|立刻|赶紧|截止|DDL|deadline|请确认|确认一下|审批|待审批|开会|会议|例会|组会|回电话|打个电话|联系我|请回复|收到请回复|故障|报错|告警|异常|验证码|取件码|登机口|检票口|扣款|异常登录)");
    private static final Pattern PLACEHOLDER_SUMMARY_LINE = Pattern.compile(
            "^\\[?\\d+条\\]?\\s*(?:新消息|未读消息)?$|^正在后台运行$|^点击查看详情$");

    private NotificationInfoExtractor() {}

    public static String getFriendlyAppName(String packageName) {
        return getFriendlyAppName(boundAppContext, packageName);
    }

    public static String getFriendlyAppName(Context ctx, String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return "未知应用";
        String clean = packageName.trim();
        String cached = RESOLVED_APP_NAME_CACHE.get(clean);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        Context effectiveCtx = ctx != null ? ctx : boundAppContext;
        if (effectiveCtx != null) {
            try {
                PackageManager pm = effectiveCtx.getPackageManager();
                if (pm != null) {
                    ApplicationInfo ai = pm.getApplicationInfo(clean, 0);
                    if (ai != null) {
                        CharSequence labelCs = pm.getApplicationLabel(ai);
                        String label = labelCs != null ? labelCs.toString().trim() : "";
                        if (!label.isEmpty() && !label.equals(clean)) {
                            RESOLVED_APP_NAME_CACHE.put(clean, label);
                            return label;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return humanizePackageName(clean);
    }

    static String humanizePackageName(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return "未知应用";
        String clean = packageName.trim();
        String[] parts = clean.split("\\.");
        String picked = "";
        for (int i = parts.length - 1; i >= 0; i--) {
            String seg = parts[i] != null ? parts[i].trim() : "";
            if (seg.isEmpty()) continue;
            if (!GENERIC_PKG_NOISE_SEGMENTS.contains(seg.toLowerCase(Locale.ROOT))) {
                picked = seg;
                break;
            }
        }
        if (picked.isEmpty()) {
            picked = parts[parts.length - 1].trim();
        }
        if (picked.isEmpty()) return clean;
        String spaced = picked
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                .replaceAll("\\s+", " ")
                .trim();
        if (spaced.isEmpty()) return clean;
        StringBuilder sb = new StringBuilder();
        for (String token : spaced.split(" ")) {
            if (token.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            if (token.length() <= 3 && token.equals(token.toUpperCase(Locale.ROOT))) {
                sb.append(token);
            } else {
                sb.append(Character.toUpperCase(token.charAt(0)));
                if (token.length() > 1) sb.append(token.substring(1));
            }
        }
        return sb.length() > 0 ? sb.toString() : clean;
    }

    /**
     * 基于系统通知通用能力的 IM 判定（优先依据 MessagingStyle / RemoteInput / CATEGORY_MESSAGE）。
     */
    public static boolean isInstantMessagingNotification(
            boolean hasRemoteInput,
            boolean hasMessagingStyle,
            String category
    ) {
        if (hasRemoteInput || hasMessagingStyle) return true;
        return category != null && Notification.CATEGORY_MESSAGE.equalsIgnoreCase(category.trim());
    }

    public static boolean isInstantMessagingNotification(Notification notification) {
        if (notification == null) return false;
        boolean hasRemoteInput = false;
        if (notification.actions != null) {
            for (Notification.Action act : notification.actions) {
                if (act == null) continue;
                RemoteInput[] inputs = act.getRemoteInputs();
                if (inputs != null && inputs.length > 0) {
                    hasRemoteInput = true;
                    break;
                }
            }
        }
        boolean hasMessagingStyle = false;
        Bundle extras = notification.extras;
        if (extras != null) {
            try {
                if (extras.getParcelableArray(Notification.EXTRA_MESSAGES) != null) {
                    hasMessagingStyle = true;
                } else {
                    String template = extras.getString(Notification.EXTRA_TEMPLATE, "");
                    if (template != null && template.contains("MessagingStyle")) {
                        hasMessagingStyle = true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return isInstantMessagingNotification(hasRemoteInput, hasMessagingStyle, notification.category);
    }

    public static boolean isInstantMessagingPackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        String clean = packageName.trim();
        if (OBSERVED_IM_PACKAGES.contains(clean)) return true;
        for (String seg : clean.toLowerCase(Locale.ROOT).split("\\.")) {
            if (GENERIC_MESSAGING_SEGMENTS.contains(seg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 富文本通知内容组装器（纯静态可单测）：
     * 合并 title、text、EXTRA_BIG_TEXT、EXTRA_MESSAGES 与 EXTRA_TEXT_LINES，
     * 彻底解决折叠长通知与微信/QQ多条合并消息漏抓的问题。
     */
    public static String assembleRichNotificationText(
            String title,
            String text,
            String bigText,
            List<String> extraMessages,
            List<String> extraTextLines
    ) {
        LinkedHashSet<String> parts = new LinkedHashSet<>();

        // 1. 优先保留多条合并消息（如微信 MessagingStyle）
        if (extraMessages != null) {
            for (String line : extraMessages) {
                String clean = normalizeLine(line);
                if (!clean.isEmpty()) {
                    parts.add(clean);
                }
            }
        }

        // 2. InboxStyle 多行文本（如微信/短信多条折叠摘要）
        if (extraTextLines != null) {
            for (String line : extraTextLines) {
                String clean = normalizeLine(line);
                if (!clean.isEmpty() && !isCoveredByExisting(parts, clean)) {
                    parts.add(clean);
                }
            }
        }

        // 3. BigText 折叠长正文优先于截断的 EXTRA_TEXT
        String cleanBig = normalizeMultiline(bigText);
        String cleanText = normalizeMultiline(text);
        if (!cleanBig.isEmpty() && !isCoveredByExisting(parts, cleanBig)) {
            parts.add(cleanBig);
        }
        if (!cleanText.isEmpty()
                && !cleanBig.contains(cleanText)
                && !isCoveredByExisting(parts, cleanText)
                && !(parts.size() > 0 && PLACEHOLDER_SUMMARY_LINE.matcher(cleanText).matches())) {
            parts.add(cleanText);
        }

        if (parts.isEmpty()) {
            return normalizeLine(title);
        }

        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(p);
        }
        return sb.toString().trim();
    }

    private static boolean isCoveredByExisting(Set<String> existing, String candidate) {
        if (candidate == null || candidate.isEmpty()) return true;
        for (String e : existing) {
            if (e.equals(candidate) || e.contains(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeLine(String s) {
        if (s == null) return "";
        return s.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String normalizeMultiline(String s) {
        if (s == null) return "";
        String[] lines = s.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(trimmed);
            }
        }
        return sb.toString();
    }

    // ==================== 6 类信息捕手独立静态入口 ====================

    /**
     * 1. 提取快递取件码（与 ShellMindNotificationService.extractPickupCode 保持 100% 兼容）。
     */
    public static String extractPickupCode(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        Matcher m = PICKUP_EXPLICIT.matcher(text);
        if (m.find()) {
            String code = cleanCodeToken(m.group(1));
            if (isValidPickupToken(code)) return code;
        }
        if (PICKUP_STATION_CTX.matcher(text).find()) {
            Matcher im = PICKUP_IMPLICIT.matcher(text);
            if (im.find()) {
                String code = cleanCodeToken(im.group(1));
                if (isValidPickupToken(code)) return code;
            }
        }
        return null;
    }

    private static boolean isValidPickupToken(String code) {
        if (code == null || code.length() < 3 || code.length() > 14) return false;
        // 至少包含一个数字，排除纯英文字母如 VIP / CODE
        boolean hasDigit = false;
        for (int i = 0; i < code.length(); i++) {
            if (Character.isDigit(code.charAt(i))) {
                hasDigit = true;
                break;
            }
        }
        if (!hasDigit) return false;
        String upper = code.toUpperCase(Locale.ROOT);
        return !upper.startsWith("VIP") && !upper.startsWith("OFF");
    }

    public static ExtractedCard extractPickupCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        String code = extractPickupCode(combined);
        if (code == null) return null;

        String station = "";
        Matcher locM = PICKUP_LOCATION_ANCHORED.matcher(combined);
        if (locM.find()) {
            station = locM.group(1);
        } else {
            Matcher fbM = PICKUP_LOCATION_FALLBACK.matcher(combined);
            if (fbM.find()) {
                station = fbM.group(1);
            }
        }
        JSONObject meta = new JSONObject();
        try {
            meta.put("code", code);
            if (!station.isEmpty()) meta.put("station", station);
        } catch (Throwable ignored) {}

        String summary = !station.isEmpty() ? ("驿站/柜点：" + station) : buildSnippet(combined, 80);
        return new ExtractedCard(
                "pickup:" + code.toLowerCase(Locale.ROOT),
                CardType.PICKUP,
                code,
                "取件码 " + code,
                summary,
                buildSnippet(combined, 180),
                pkg,
                title,
                0.0,
                "",
                meta,
                timestamp,
                timestamp + CardType.PICKUP.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 2. 提取外卖/奶茶/咖啡取餐码。
     */
    public static String extractFoodCode(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        if (text.contains("取件码") || text.contains("提货码") || text.contains("验证码")) {
            // 若同句明确是快递或验证码且不含取餐字样，不误判
            if (!text.contains("取餐") && !text.contains("取茶") && !text.contains("餐号")) {
                return null;
            }
        }
        Matcher m = FOOD_EXPLICIT.matcher(text);
        if (m.find()) {
            String code = cleanCodeToken(m.group(1));
            if (isValidShortCode(code)) return code;
        }
        if (FOOD_CONTEXT.matcher(text).find()) {
            Matcher im = FOOD_IMPLICIT.matcher(text);
            if (im.find()) {
                String code = cleanCodeToken(im.group(1));
                if (isValidShortCode(code)) return code;
            }
        }
        return null;
    }

    private static boolean isValidShortCode(String code) {
        if (code == null || code.isEmpty() || code.length() > 8) return false;
        boolean hasDigit = false;
        for (int i = 0; i < code.length(); i++) {
            if (Character.isDigit(code.charAt(i))) {
                hasDigit = true;
                break;
            }
        }
        return hasDigit;
    }

    public static ExtractedCard extractFoodCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        String code = extractFoodCode(combined);
        if (code == null) return null;

        String brand = "";
        Matcher bm = FOOD_BRAND.matcher(combined);
        if (bm.find()) brand = bm.group(1);

        JSONObject meta = new JSONObject();
        try {
            meta.put("code", code);
            if (!brand.isEmpty()) meta.put("merchant", brand);
        } catch (Throwable ignored) {}

        String cardTitle = !brand.isEmpty() ? (brand + " 取餐码 " + code) : ("取餐码 " + code);
        String summary = !brand.isEmpty() ? ("门店：" + brand + " · 凭 " + code + " 取餐") : buildSnippet(combined, 80);
        return new ExtractedCard(
                "food_order:" + (brand.isEmpty() ? "" : brand + ":") + code.toLowerCase(Locale.ROOT),
                CardType.FOOD_ORDER,
                code,
                cardTitle,
                summary,
                buildSnippet(combined, 180),
                pkg,
                title,
                0.0,
                "",
                meta,
                timestamp,
                timestamp + CardType.FOOD_ORDER.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 3. 提取电影/演出/门票取票码。
     */
    public static String extractTicketCode(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        Matcher m = TICKET_EXPLICIT.matcher(text);
        if (m.find()) {
            String code = compactTicketCode(m.group(1));
            if (isValidTicketToken(code)) return code;
        }
        if (TICKET_CONTEXT.matcher(text).find()) {
            Matcher rm = TICKET_REDEEM.matcher(text);
            if (rm.find()) {
                String code = compactTicketCode(rm.group(1));
                if (isValidTicketToken(code)) return code;
            }
        }
        return null;
    }

    private static String compactTicketCode(String raw) {
        if (raw == null) return "";
        return raw.trim().replaceAll("\\s+", "");
    }

    private static boolean isValidTicketToken(String code) {
        if (code == null || code.length() < 4 || code.length() > 24) return false;
        for (int i = 0; i < code.length(); i++) {
            if (Character.isDigit(code.charAt(i))) return true;
        }
        return false;
    }

    public static ExtractedCard extractTicketCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        String code = extractTicketCode(combined);
        if (code == null) return null;

        String seatInfo = "";
        Matcher sm = TICKET_SEAT.matcher(combined);
        if (sm.find()) seatInfo = sm.group(1).replaceAll("\\s+", " ").trim();

        JSONObject meta = new JSONObject();
        try {
            meta.put("code", code);
            if (!seatInfo.isEmpty()) meta.put("seat", seatInfo);
        } catch (Throwable ignored) {}

        String summary = !seatInfo.isEmpty() ? ("场次座位：" + seatInfo) : buildSnippet(combined, 80);
        return new ExtractedCard(
                "ticket:" + code.toLowerCase(Locale.ROOT),
                CardType.TICKET,
                code,
                "取票码 " + code,
                summary,
                buildSnippet(combined, 180),
                pkg,
                title,
                0.0,
                "",
                meta,
                timestamp,
                timestamp + CardType.TICKET.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 4. 提取高铁/动车/火车车次与座位（如 G1234 05车12A）。
     */
    public static ExtractedCard extractTrainCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        if (combined.isEmpty()) return null;
        if (!TRAIN_CONTEXT.matcher(combined).find()) return null;

        Matcher noM = TRAIN_NO.matcher(combined);
        if (!noM.find()) return null;
        String trainNo = noM.group(1).toUpperCase(Locale.ROOT);

        String coach = "";
        String seat = "";
        Matcher seatM = TRAIN_COACH_SEAT.matcher(combined);
        if (seatM.find()) {
            coach = seatM.group(1) + "车";
            seat = seatM.group(2).toUpperCase(Locale.ROOT);
            if (seat.endsWith("号") && seat.length() >= 3 && Character.isLetter(seat.charAt(seat.length() - 2))) {
                seat = seat.substring(0, seat.length() - 1);
            }
            if (seat.endsWith("座") && seat.length() >= 3 && Character.isLetter(seat.charAt(seat.length() - 2))) {
                seat = seat.substring(0, seat.length() - 1);
            }
        }

        String gate = "";
        Matcher gateM = TRAIN_GATE.matcher(combined);
        if (gateM.find()) {
            gate = gateM.group(1) != null ? gateM.group(1) : gateM.group(2);
            if (gate != null) gate = gate.toUpperCase(Locale.ROOT);
        }

        String departTime = "";
        Matcher tm = CLOCK_TIME.matcher(combined);
        if (tm.find()) {
            departTime = tm.group(1) + ":" + tm.group(2);
        }

        String primary = trainNo + (!coach.isEmpty() ? (" " + coach + seat) : "");
        StringBuilder sum = new StringBuilder();
        sum.append("车次 ").append(trainNo);
        if (!coach.isEmpty()) sum.append(" · ").append(coach).append(seat);
        if (!departTime.isEmpty()) sum.append(" · ").append(departTime).append("开");
        if (!gate.isEmpty()) sum.append(" · 检票口").append(gate);

        JSONObject meta = new JSONObject();
        try {
            meta.put("trainNo", trainNo);
            if (!coach.isEmpty()) meta.put("coach", coach);
            if (!seat.isEmpty()) meta.put("seat", seat);
            if (!gate.isEmpty()) meta.put("gate", gate);
            if (!departTime.isEmpty()) meta.put("departTime", departTime);
        } catch (Throwable ignored) {}

        return new ExtractedCard(
                "train:" + trainNo.toLowerCase(Locale.ROOT) + (coach.isEmpty() ? "" : (":" + coach + seat)),
                CardType.TRAIN,
                primary,
                "列车行程 " + primary,
                sum.toString(),
                buildSnippet(combined, 180),
                pkg,
                title,
                0.0,
                "",
                meta,
                timestamp,
                timestamp + CardType.TRAIN.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 5. 提取航班号与登机口（如 CA1234 / CA1234 登机口B12）。
     */
    public static ExtractedCard extractFlightCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        if (combined.isEmpty()) return null;
        if (!FLIGHT_CONTEXT.matcher(combined).find()) return null;

        Matcher fm = FLIGHT_NO.matcher(combined);
        String flightNo = null;
        while (fm.find()) {
            String candidate = fm.group(1).toUpperCase(Locale.ROOT);
            // 排除 T1/T2/T3 等不可能的航站楼短串（正则已要求 3~4 位数字）和年份型误判
            if (!candidate.startsWith("20") && !candidate.startsWith("19")) {
                flightNo = candidate;
                break;
            }
        }
        if (flightNo == null) return null;

        String gate = "";
        Matcher gm = FLIGHT_GATE.matcher(combined);
        if (gm.find()) {
            gate = gm.group(1) != null ? gm.group(1) : gm.group(2);
            if (gate != null) gate = gate.toUpperCase(Locale.ROOT);
        }

        String terminal = "";
        Matcher termM = FLIGHT_TERMINAL.matcher(combined);
        if (termM.find()) {
            terminal = termM.group(1).toUpperCase(Locale.ROOT);
        }

        String seat = "";
        Matcher sm = FLIGHT_SEAT.matcher(combined);
        if (sm.find()) {
            seat = sm.group(1).toUpperCase(Locale.ROOT);
        }

        String departTime = "";
        Matcher tm = CLOCK_TIME.matcher(combined);
        if (tm.find()) {
            departTime = tm.group(1) + ":" + tm.group(2);
        }

        String primary = flightNo + (!gate.isEmpty() ? (" 登机口" + gate) : "");
        StringBuilder sum = new StringBuilder();
        sum.append("航班 ").append(flightNo);
        if (!terminal.isEmpty()) sum.append(" · ").append(terminal);
        if (!gate.isEmpty()) sum.append(" · 登机口").append(gate);
        if (!seat.isEmpty()) sum.append(" · 座位").append(seat);
        if (!departTime.isEmpty()) sum.append(" · ").append(departTime);

        JSONObject meta = new JSONObject();
        try {
            meta.put("flightNo", flightNo);
            if (!gate.isEmpty()) meta.put("gate", gate);
            if (!terminal.isEmpty()) meta.put("terminal", terminal);
            if (!seat.isEmpty()) meta.put("seat", seat);
            if (!departTime.isEmpty()) meta.put("departTime", departTime);
        } catch (Throwable ignored) {}

        return new ExtractedCard(
                "flight:" + flightNo.toLowerCase(Locale.ROOT),
                CardType.FLIGHT,
                primary,
                "航班行程 " + primary,
                sum.toString(),
                buildSnippet(combined, 180),
                pkg,
                title,
                0.0,
                "",
                meta,
                timestamp,
                timestamp + CardType.FLIGHT.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 6. 提取账单/消费支出/入账金额（带营销话术拦截与余额隔离）。
     */
    public static ExtractedCard extractBillCard(String pkg, String title, String text, long timestamp) {
        String combined = combineTitleAndBody(title, text);
        if (combined.isEmpty()) return null;
        if (!BILL_TX_CONTEXT.matcher(combined).find()) return null;
        if (BILL_PROMO_GUARD.matcher(combined).find() && !BILL_REAL_TX.matcher(combined).find()) {
            return null;
        }

        // 优先匹配带交易动词标签的金额（避免抓取“余额2345.67元”）
        String rawAmount = null;
        Matcher lm = BILL_LABELED_AMOUNT.matcher(combined);
        if (lm.find()) {
            rawAmount = lm.group(1);
        }
        if (rawAmount == null) {
            Matcher cm = BILL_CURRENCY_AMOUNT.matcher(combined);
            if (cm.find()) {
                rawAmount = cm.group(1);
            }
        }
        if (rawAmount == null) return null;

        double amount;
        try {
            amount = Double.parseDouble(rawAmount.replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
        if (amount <= 0.0 || amount > 10_000_000.0) return null;

        boolean isIncome = BILL_INCOME_CUE.matcher(combined).find()
                && !combined.contains("消费")
                && !combined.contains("扣款")
                && !combined.contains("付款")
                && !combined.contains("支出")
                && !combined.contains("实付");
        String direction = isIncome ? "income" : "expense";
        String formattedAmount = String.format(Locale.ROOT, "%.2f", amount);
        String primary = (isIncome ? "+¥" : "¥") + formattedAmount;

        String merchant = "";
        Matcher mm = BILL_MERCHANT.matcher(combined);
        if (mm.find()) {
            merchant = mm.group(1).trim();
        }

        String channel = getFriendlyAppName(pkg);
        String cardTitle = (isIncome ? "入账 " : "消费支出 ") + primary;
        StringBuilder sum = new StringBuilder();
        sum.append(channel);
        if (!merchant.isEmpty()) sum.append(" · ").append(merchant);
        sum.append(" · ").append(isIncome ? "收入 " : "支出 ").append("¥").append(formattedAmount);

        JSONObject meta = new JSONObject();
        try {
            meta.put("amount", amount);
            meta.put("formatted", formattedAmount);
            meta.put("direction", direction);
            meta.put("channel", channel);
            if (!merchant.isEmpty()) meta.put("merchant", merchant);
        } catch (Throwable ignored) {}

        // 账单按 5 分钟窗口 + 金额 + 包名去重，防止同一笔交易重复入账，同时保留不同时段同金额消费
        long timeBucket = timestamp > 0L ? (timestamp / (5L * 60_000L)) : 0L;
        String dedupKey = "bill:" + (pkg != null ? pkg : "") + ":" + direction + ":" + formattedAmount + ":" + timeBucket;

        return new ExtractedCard(
                dedupKey,
                CardType.BILL,
                primary,
                cardTitle,
                sum.toString(),
                buildSnippet(combined, 180),
                pkg,
                title,
                amount,
                direction,
                meta,
                timestamp,
                timestamp + CardType.BILL.defaultTtlHours * 3600_000L,
                "active"
        );
    }

    /**
     * 一次性扫描单条通知中的全部 6 类结构化信息卡片。
     */
    public static List<ExtractedCard> extractAll(String pkg, String title, String fullText, long timestamp) {
        List<ExtractedCard> out = new ArrayList<>();
        if ((title == null || title.trim().isEmpty()) && (fullText == null || fullText.trim().isEmpty())) {
            return out;
        }
        long ts = timestamp > 0L ? timestamp : System.currentTimeMillis();

        ExtractedCard pickup = extractPickupCard(pkg, title, fullText, ts);
        if (pickup != null) out.add(pickup);

        ExtractedCard food = extractFoodCard(pkg, title, fullText, ts);
        if (food != null) out.add(food);

        ExtractedCard ticket = extractTicketCard(pkg, title, fullText, ts);
        if (ticket != null) out.add(ticket);

        ExtractedCard train = extractTrainCard(pkg, title, fullText, ts);
        if (train != null) out.add(train);

        ExtractedCard flight = extractFlightCard(pkg, title, fullText, ts);
        if (flight != null) out.add(flight);

        ExtractedCard bill = extractBillCard(pkg, title, fullText, ts);
        if (bill != null) out.add(bill);

        return out;
    }

    public static boolean isImportantNotification(String title, String fullText) {
        String combined = combineTitleAndBody(title, fullText);
        return !combined.isEmpty() && IMPORTANT_CUE.matcher(combined).find();
    }

    // ==================== Smart Reply 3 选 1 快捷回复建议生成器 ====================

    /**
     * 针对微信/QQ/钉钉/飞书/短信等未读消息，零耗生成恰好 3 条贴合语境的中文快捷回复建议，
     * 可直接传入 {@link ShellMindNotificationService#replyDirect} 通过 RemoteInput 秒回。
     */
    public static List<String> suggestSmartReplies(String pkg, String senderTitle, String messageText) {
        String cleanMsg = messageText != null ? messageText.trim() : "";
        String lower = cleanMsg.toLowerCase(Locale.ROOT);

        // 1. 问位置/到哪了
        if (matchesAny(cleanMsg, "在哪", "到哪", "到了吗", "快到了", "出门了吗", "出发了吗", "位置")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "在路上了，马上到",
                    "刚出发，大概十几分钟",
                    "已经到了，你在哪？"
            ));
        }
        // 2. 会议/电话/语音
        if (matchesAny(cleanMsg, "开会", "会议", "组会", "例会", "打电话", "回电话", "方便接", "语音一下", "聊一下")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "现在方便，直接打吧",
                    "手头有点忙，稍后回你",
                    "收到，准时参加"
            ));
        }
        // 3. 催进度/发文件/资料
        if (matchesAny(cleanMsg, "发我", "发一下", "好了吗", "弄完", "进展", "进度", "改完", "看看", "资料", "文件", "周报")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "收到，我马上整理发你",
                    "正在处理，快好了",
                    "稍等一下，忙完手头这段就发"
            ));
        }
        // 4. 约饭/约时间/日程安排
        if (matchesAny(cleanMsg, "几点", "什么时候", "有空吗", "方便吗", "吃饭", "午饭", "晚饭", "聚餐", "一起去", "约")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "可以，你定时间地点",
                    "我先看下日程，稍后回你",
                    "今天不太方便，咱们改天吧"
            ));
        }
        // 5. 跑腿/取快递/代买
        if (matchesAny(cleanMsg, "取一下", "拿一下", "带一下", "买点", "顺路", "快递", "外卖", "取件码")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "好的，我顺路带回去",
                    "收到，马上过去拿",
                    "我现在不在附近，晚点行吗"
            ));
        }
        // 6. 确认/请求帮忙/审批
        if (matchesAny(cleanMsg, "确认", "收到请回复", "麻烦", "帮我", "帮忙", "可以吗", "行吗", "行不行", "同意", "批一下", "审批")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "好的，没问题",
                    "收到，我来跟进处理",
                    "稍等我看下细节再回你"
            ));
        }
        // 7. 感谢/客气
        if (matchesAny(cleanMsg, "谢谢", "感谢", "多谢", "辛苦了", "麻烦了")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "不客气，应该的",
                    "没事，有需要随时说",
                    "好的，不用客气"
            ));
        }
        // 8. 一般问句
        if (cleanMsg.contains("?") || cleanMsg.contains("？")
                || matchesAny(lower, "吗", "是不是", "要不要", "怎么", "能不能", "ok?")) {
            return Collections.unmodifiableList(Arrays.asList(
                    "好的，可以",
                    "我确认一下马上回你",
                    "先按这个来吧"
            ));
        }
        // 9. 默认工作/日常场景区分（按消息与会话语义判定，不硬编码任何商业包名）
        String ctxText = (senderTitle != null ? senderTitle : "") + " " + cleanMsg;
        boolean workContext = matchesAny(ctxText, "项目", "需求", "工单", "评审", "汇报", "方案", "上线", "客户", "排期", "同事", "部门");
        if (workContext) {
            return Collections.unmodifiableList(Arrays.asList(
                    "收到，马上跟进",
                    "好的，已了解",
                    "稍后详细回复你"
            ));
        }
        return Collections.unmodifiableList(Arrays.asList(
                "收到，好的",
                "明白，稍后处理",
                "现在不太方便，晚点回你"
        ));
    }

    private static boolean matchesAny(String text, String... keywords) {
        if (text == null || text.isEmpty()) return false;
        for (String kw : keywords) {
            if (text.contains(kw)) return true;
        }
        return false;
    }

    // ==================== 群聊/未读消息智能摘要构造器 ====================

    /**
     * 将一批未读消息按「应用 + 会话」聚合，置顶高优/@提醒会话，
     * 输出简洁中文简报与附带 3 选 1 快捷回复建议的结构化摘要。
     */
    public static UnreadSummary buildUnreadSummary(List<MessageSample> samples, int maxConversations) {
        if (samples == null || samples.isEmpty()) {
            return new UnreadSummary(0, 0, 0, "当前暂无未读通知消息。", new JSONArray());
        }
        int cap = Math.max(1, Math.min(20, maxConversations));

        Map<String, List<MessageSample>> grouped = new LinkedHashMap<>();
        for (MessageSample s : samples) {
            if (s == null || (s.conversationTitle.isEmpty() && s.text.isEmpty())) continue;
            String conv = !s.conversationTitle.isEmpty() ? s.conversationTitle : s.appName;
            String key = s.packageName + "|" + conv;
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }

        List<ConvDigest> digests = new ArrayList<>();
        int totalImportant = 0;
        for (List<MessageSample> list : grouped.values()) {
            list.sort((a, b) -> Long.compare(a.timestamp, b.timestamp));
            MessageSample latest = list.get(list.size() - 1);
            int impCount = 0;
            String highlightText = "";
            Set<String> participants = new LinkedHashSet<>();
            for (MessageSample m : list) {
                if (!m.sender.isEmpty()) participants.add(m.sender);
                if (isImportantNotification(m.conversationTitle, m.text)) {
                    impCount++;
                    highlightText = m.text;
                }
            }
            if (highlightText.isEmpty()) {
                // 跳过纯占位文本，取最后一条有实质内容的消息
                for (int i = list.size() - 1; i >= 0; i--) {
                    String candidate = list.get(i).text;
                    if (!candidate.isEmpty() && !PLACEHOLDER_SUMMARY_LINE.matcher(candidate).matches()) {
                        highlightText = candidate;
                        break;
                    }
                }
                if (highlightText.isEmpty()) highlightText = latest.text;
            }
            totalImportant += impCount;
            digests.add(new ConvDigest(
                    latest.packageName,
                    latest.appName,
                    !latest.conversationTitle.isEmpty() ? latest.conversationTitle : latest.appName,
                    list.size(),
                    impCount,
                    latest.timestamp,
                    latest.canReply,
                    buildSnippet(highlightText, 90),
                    participants,
                    suggestSmartReplies(latest.packageName, latest.conversationTitle, highlightText)
            ));
        }

        // 排序：高优消息多的会话置顶，其次按最新时间倒序
        digests.sort((a, b) -> {
            int impCmp = Integer.compare(b.importantCount, a.importantCount);
            if (impCmp != 0) return impCmp;
            return Long.compare(b.latestTs, a.latestTs);
        });

        JSONArray convArr = new JSONArray();
        StringBuilder brief = new StringBuilder();
        brief.append("共 ").append(samples.size()).append(" 条未读（")
                .append(digests.size()).append(" 个会话");
        if (totalImportant > 0) {
            brief.append("，含 ").append(totalImportant).append(" 条重点提醒");
        }
        brief.append("）：");

        int shown = Math.min(cap, digests.size());
        for (int i = 0; i < shown; i++) {
            ConvDigest d = digests.get(i);
            brief.append('\n');
            if (d.importantCount > 0) brief.append("[重点] ");
            brief.append(d.appName).append("·").append(d.convTitle)
                    .append("（").append(d.count).append("条）：")
                    .append(d.highlightText);

            JSONObject obj = new JSONObject();
            try {
                obj.put("pkg", d.pkg);
                obj.put("appName", d.appName);
                obj.put("conversation", d.convTitle);
                obj.put("unreadCount", d.count);
                obj.put("importantCount", d.importantCount);
                obj.put("latestTimestamp", d.latestTs);
                obj.put("canReply", d.canReply);
                obj.put("highlight", d.highlightText);
                JSONArray replies = new JSONArray();
                for (String r : d.smartReplies) replies.put(r);
                obj.put("smartReplies", replies);
                convArr.put(obj);
            } catch (Throwable ignored) {}
        }

        return new UnreadSummary(samples.size(), digests.size(), totalImportant, brief.toString(), convArr);
    }

    private static final class ConvDigest {
        final String pkg;
        final String appName;
        final String convTitle;
        final int count;
        final int importantCount;
        final long latestTs;
        final boolean canReply;
        final String highlightText;
        final Set<String> participants;
        final List<String> smartReplies;

        ConvDigest(
                String pkg,
                String appName,
                String convTitle,
                int count,
                int importantCount,
                long latestTs,
                boolean canReply,
                String highlightText,
                Set<String> participants,
                List<String> smartReplies
        ) {
            this.pkg = pkg;
            this.appName = appName;
            this.convTitle = convTitle;
            this.count = count;
            this.importantCount = importantCount;
            this.latestTs = latestTs;
            this.canReply = canReply;
            this.highlightText = highlightText;
            this.participants = participants;
            this.smartReplies = smartReplies;
        }
    }

    // ==================== 内部工具方法 ====================

    private static String combineTitleAndBody(String title, String body) {
        String t = title != null ? title.trim() : "";
        String b = body != null ? body.trim() : "";
        if (t.isEmpty()) return b;
        if (b.isEmpty()) return t;
        if (b.contains(t)) return b;
        return t + " " + b;
    }

    private static String cleanCodeToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (s.startsWith("#") || s.startsWith("-") || s.startsWith(":") || s.startsWith("：")) {
            s = s.substring(1).trim();
        }
        while (s.endsWith("-") || s.endsWith(".") || s.endsWith("。") || s.endsWith("，") || s.endsWith(",")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    private static String buildSnippet(String text, int maxLen) {
        if (text == null) return "";
        String clean = text.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (clean.length() <= maxLen) return clean;
        return clean.substring(0, Math.max(1, maxLen - 1)) + "…";
    }
}
