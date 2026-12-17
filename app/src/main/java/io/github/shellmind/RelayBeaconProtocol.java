package io.github.shellmind;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.BatteryManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 纯文本安全双向回呼信标协议 (RelayBeaconProtocol)：
 * 1. 下行解析：从远端网页回复中提取最后一个 [[EXO_MOBILE_CALL:{...}]] JSON 信标；
 * 2. 物理安全白名单：严格只放行 bg_scroll_collect / pocket_list / pocket_add / memory_list / status，
 *    硬锁拦截一切未知操作、付款/转账/密码/删除/执行类敏感指令，并联动 AutoStealthGuard 保护金融与游戏应用；
 * 3. 上行回传：封装为单行紧凑 [[EXO_MOBILE_RESULT:{...}]] 并限制 data 长度（<= 3200 字符）。
 */
public final class RelayBeaconProtocol {

    public static final String CALL_PREFIX = "[[EXO_MOBILE_CALL:";
    public static final String RESULT_PREFIX = "[[EXO_MOBILE_RESULT:";
    public static final String BEACON_SUFFIX = "]]";

    public static final int MIN_SCROLL_PAGES = 1;
    public static final int MAX_SCROLL_PAGES = 6;
    public static final int DEFAULT_SCROLL_PAGES = 3;
    public static final int MAX_RESULT_DATA_CHARS = 3200;

    public static final Set<String> ALLOWED_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "bg_scroll_collect",
            "pocket_list",
            "pocket_add",
            "memory_list",
            "status"
    )));

    private static final String[] SENSITIVE_ZH_KEYWORDS = {
            "支付", "付款", "扣款", "转账", "汇款", "打款", "提现", "充值", "买单", "结账", "下单",
            "密码", "口令", "验证码", "银行卡", "信用卡", "借记卡", "银行", "钱包", "理财", "证券",
            "刷脸", "指纹确认", "删除", "清空", "注销", "卸载", "格式化", "刷机", "发送短信", "群发消息"
    };

    private static final Pattern SENSITIVE_EN_PATTERN = Pattern.compile(
            "(?i)(?:\\b(?:pay|payment|checkout|transfer|withdraw|bank|banking|wallet|password|passwd|"
                    + "passcode|pincode|otp|cvv|delete|remove|wipe|format|uninstall|shell|exec|sudo|"
                    + "send_message|sendmessage|tap|click)\\b|rm\\s+-rf|su\\s+-c)");

    public static final class BeaconCall {
        public final String id;
        public final String op;
        public final String app;
        public final String query;
        public final String text;
        public final int maxPages;
        public final String rawJson;

        public BeaconCall(
                String id,
                String op,
                String app,
                String query,
                String text,
                int maxPages,
                String rawJson
        ) {
            this.id = id != null ? id.trim() : "";
            this.op = op != null ? op.trim().toLowerCase(Locale.ROOT) : "";
            this.app = app != null ? app.trim() : "";
            this.query = query != null ? query.trim() : "";
            this.text = text != null ? text.trim() : "";
            this.maxPages = clampMaxPages(maxPages);
            this.rawJson = rawJson != null ? rawJson.trim() : "";
        }
    }

    public static final class SafetyDecision {
        public final boolean allowed;
        public final boolean blocked;
        public final String reason;

        public SafetyDecision(boolean allowed, boolean blocked, String reason) {
            this.allowed = allowed;
            this.blocked = blocked;
            this.reason = reason != null ? reason : "";
        }
    }

    private RelayBeaconProtocol() {}

    public static int clampMaxPages(int requested) {
        return Math.max(MIN_SCROLL_PAGES, Math.min(MAX_SCROLL_PAGES, requested));
    }

    /**
     * 解析文本中最后一个 [[EXO_MOBILE_CALL:{...}]] 信标；找不到或 JSON 非法返回 null。
     */
    public static BeaconCall parseLastMobileCall(String text) {
        if (text == null || text.isEmpty()) return null;
        int prefixIdx = text.lastIndexOf(CALL_PREFIX);
        if (prefixIdx < 0) return null;

        int jsonStart = prefixIdx + CALL_PREFIX.length();
        while (jsonStart < text.length() && Character.isWhitespace(text.charAt(jsonStart))) {
            jsonStart++;
        }
        if (jsonStart >= text.length() || text.charAt(jsonStart) != '{') {
            return null;
        }

        int jsonEnd = findMatchingJsonObjectEnd(text, jsonStart);
        if (jsonEnd < 0) return null;

        int afterJson = jsonEnd + 1;
        while (afterJson < text.length() && Character.isWhitespace(text.charAt(afterJson))) {
            afterJson++;
        }
        if (!text.startsWith(BEACON_SUFFIX, afterJson)) {
            return null;
        }

        String rawJson = text.substring(jsonStart, jsonEnd + 1).trim();
        try {
            JSONObject obj = new JSONObject(rawJson);
            String op = obj.optString("op", "").trim().toLowerCase(Locale.ROOT);
            if (op.isEmpty()) return null;
            String id = obj.optString("id", "").trim();
            String app = obj.optString("app", obj.optString("packageName", "")).trim();
            String query = obj.optString("query", obj.optString("keyword", "")).trim();
            String bodyText = obj.optString("text",
                    obj.optString("note", obj.optString("topic", ""))).trim();
            int rawPages = obj.has("maxPages")
                    ? obj.optInt("maxPages", DEFAULT_SCROLL_PAGES)
                    : obj.optInt("max_pages", DEFAULT_SCROLL_PAGES);
            return new BeaconCall(id, op, app, query, bodyText, clampMaxPages(rawPages), rawJson);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int findMatchingJsonObjectEnd(String s, int startIdx) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = startIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 物理安全护栏检查：严格白名单 + 敏感词检测 + AutoStealthGuard 金融/游戏防护。
     */
    public static SafetyDecision evaluateSafety(BeaconCall call) {
        if (call == null || call.op.isEmpty()) {
            return new SafetyDecision(false, true, "信标格式无效或缺少操作名，已拦截");
        }
        if (!ALLOWED_OPS.contains(call.op)) {
            return new SafetyDecision(false, true, "操作不在安全白名单内，已物理拦截: " + call.op);
        }

        if (!call.app.isEmpty()) {
            AutoStealthGuard.Decision stealth = AutoStealthGuard.evaluate(
                    call.app, AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, call.app, null);
            if (stealth.shouldStealth) {
                return new SafetyDecision(false, true, "目标属于金融/支付或受保护场景，已物理拦截");
            }
        }

        String[] fields = {call.app, call.query, call.text};
        for (String f : fields) {
            String hit = findSensitiveKeyword(f);
            if (!hit.isEmpty()) {
                return new SafetyDecision(false, true, "指令包含敏感金融、密码或高危动作关键词，已物理拦截: " + hit);
            }
        }

        return new SafetyDecision(true, false, "");
    }

    static String findSensitiveKeyword(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String trimmed = raw.trim();
        for (String kw : SENSITIVE_ZH_KEYWORDS) {
            if (trimmed.contains(kw)) {
                return kw;
            }
        }
        java.util.regex.Matcher m = SENSITIVE_EN_PATTERN.matcher(trimmed);
        if (m.find()) {
            return m.group().trim();
        }
        return "";
    }

    /**
     * 格式化单行紧凑回传信标 [[EXO_MOBILE_RESULT:{...}]]，并限制 data 长度 <= 3200 字符。
     */
    public static String formatResultBeacon(
            String id, boolean ok, boolean blocked, String summary, String data) {
        String safeId = id != null ? id.trim() : "";
        String safeSummary = summary != null ? summary.replace('\r', ' ').replace('\n', ' ').trim() : "";
        String safeData = data != null ? data : "";
        if (safeData.length() > MAX_RESULT_DATA_CHARS) {
            safeData = safeData.substring(0, MAX_RESULT_DATA_CHARS - 3) + "...";
        }
        JSONObject obj = new JSONObject();
        try {
            obj.put("id", safeId);
            obj.put("ok", ok);
            obj.put("blocked", blocked);
            obj.put("summary", safeSummary);
            obj.put("data", safeData);
        } catch (Throwable ignored) {}
        String singleLine = obj.toString().replace("\r", "\\r").replace("\n", "\\n");
        return RESULT_PREFIX + singleLine + BEACON_SUFFIX;
    }

    /**
     * 安全执行白名单手机回呼指令并返回格式化后的 [[EXO_MOBILE_RESULT:{...}]]。
     */
    public static String executeSafeMobileCall(Context ctx, BeaconCall call) {
        String callId = call != null ? call.id : "";
        SafetyDecision decision = evaluateSafety(call);
        if (!decision.allowed) {
            return formatResultBeacon(callId, false, true, decision.reason, "");
        }
        if (ctx == null) {
            return formatResultBeacon(callId, false, false, "当前运行上下文不可用", "");
        }

        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            if ("pocket_list".equals(call.op)) {
                JSONArray items = DualMemoryVault.loadPocketItems(app, true);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    String topic = it.optString("topic", "").trim();
                    String note = it.optString("note", "").trim();
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(i + 1).append(". ").append(topic);
                    if (!note.isEmpty() && !note.equals(topic)) {
                        sb.append(" — ").append(note);
                    }
                }
                String summary = "当前共有 " + items.length() + " 条随手暂存";
                return formatResultBeacon(callId, true, false, summary, sb.toString());
            }

            if ("pocket_add".equals(call.op)) {
                String content = !call.text.isEmpty() ? call.text : call.query;
                if (content.isEmpty()) {
                    return formatResultBeacon(callId, false, false, "缺少待记录内容", "");
                }
                String topic = content;
                String note = "";
                int sep = content.indexOf('：');
                if (sep < 0) sep = content.indexOf(':');
                if (sep > 0 && sep < content.length() - 1 && sep <= 20) {
                    topic = content.substring(0, sep).trim();
                    note = content.substring(sep + 1).trim();
                } else if (content.length() > 24) {
                    topic = content.substring(0, 24).trim();
                    note = content;
                }
                JSONObject saved = DualMemoryVault.addPocketItem(app, "remote", topic, note, 72);
                String savedTopic = saved != null ? saved.optString("topic", topic) : topic;
                return formatResultBeacon(callId, true, false, "已写入随手暂存", savedTopic + (note.isEmpty() ? "" : ("：" + note)));
            }

            if ("memory_list".equals(call.op)) {
                List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.loadHumanMemoryCards(app);
                StringBuilder sb = new StringBuilder();
                int activeCount = 0;
                for (DualMemoryVault.MemoryCard card : cards) {
                    if (card == null || card.stale || card.text.isEmpty()) continue;
                    activeCount++;
                    if (activeCount <= 15) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append("- [").append(card.category).append("] ").append(card.text);
                    }
                }
                return formatResultBeacon(callId, true, false,
                        "共读取 " + activeCount + " 条长期偏好记忆", sb.toString());
            }

            if ("status".equals(call.op)) {
                JSONObject st = collectPhoneStatusSnapshot(app);
                String summary = "电量 " + st.optString("battery", "未知")
                        + " · 网络 " + st.optString("network", "未知")
                        + " · 后台副屏 " + (st.optBoolean("bgDisplayReady", false) ? "就绪" : "未激活");
                return formatResultBeacon(callId, true, false, summary, st.toString());
            }

            if ("bg_scroll_collect".equals(call.op)) {
                if (ConfigManager.isCleanShieldStealthActive(app)) {
                    return formatResultBeacon(callId, false, true, "当前处于隐身保护模式，已暂停后台采集", "");
                }
                // 对解析后的真实包名再次执行 AutoStealthGuard 校验，防止中文别名绕过金融保护
                if (!call.app.isEmpty()) {
                    String resolvedPkg = BgVirtualDisplayManager.resolvePackageOrAppName(app, call.app);
                    if (!resolvedPkg.isEmpty()) {
                        AutoStealthGuard.Decision pkgGuard = AutoStealthGuard.evaluate(
                                resolvedPkg, AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, call.app,
                                AutoStealthGuard.parseCustomProtectedSet(ConfigManager.getPrivacyBlacklist(app)));
                        if (pkgGuard.shouldStealth) {
                            return formatResultBeacon(callId, false, true,
                                    "目标应用命中自动隐身保护清单，已物理拦截", "");
                        }
                    }
                }
                JSONObject args = new JSONObject();
                if (!call.app.isEmpty()) args.put("app", call.app);
                if (!call.query.isEmpty()) args.put("query", call.query);
                args.put("maxPages", clampMaxPages(call.maxPages));
                args.put("includeScreenshot", false);
                JSONObject res = BgVirtualDisplayManager.executeMobileOp(app, "bg_scroll_collect", args);
                boolean ok = res != null && res.optBoolean("ok", false);
                boolean guardBlocked = res != null && "payment_blocked".equals(res.optString("guardState", ""));
                if (guardBlocked) {
                    return formatResultBeacon(callId, false, true,
                            res.optString("guardReason", "遇到支付或密码界面已自动冻结"), "");
                }
                String collected = res != null ? res.optString("collectedText", "") : "";
                int pages = res != null ? res.optInt("pagesScanned", 0) : 0;
                int lines = res != null ? res.optInt("uniqueLinesCount", 0) : 0;
                String msg = ok
                        ? ("已扫描 " + pages + " 页，采集 " + lines + " 条纯文本")
                        : (res != null ? res.optString("message", res.optString("error", "后台采集未就绪")) : "后台采集未就绪");
                return formatResultBeacon(callId, ok, false, msg, collected);
            }

            return formatResultBeacon(callId, false, true, "未受支持的操作", "");
        } catch (Throwable t) {
            return formatResultBeacon(callId, false, false,
                    "执行异常: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()), "");
        }
    }

    private static JSONObject collectPhoneStatusSnapshot(Context app) {
        JSONObject st = new JSONObject();
        try {
            int batteryPct = -1;
            try {
                Intent bat = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bat != null) {
                    int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                    if (level >= 0 && scale > 0) {
                        batteryPct = Math.round(level * 100f / scale);
                    }
                }
            } catch (Throwable ignored) {}

            String netLabel = "未知";
            try {
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    NetworkInfo ni = cm.getActiveNetworkInfo();
                    if (ni != null && ni.isConnected()) {
                        netLabel = ni.getTypeName() != null ? ni.getTypeName() : "已联网";
                    } else {
                        netLabel = "离线";
                    }
                }
            } catch (Throwable ignored) {}

            boolean bgReady = BgBrowserRelayController.isBgDisplayReady(app);
            st.put("battery", batteryPct >= 0 ? (batteryPct + "%") : "未知");
            st.put("network", netLabel);
            st.put("bgDisplayReady", bgReady);
            st.put("stealthActive", ConfigManager.isCleanShieldStealthActive(app));
        } catch (Throwable ignored) {}
        return st;
    }
}
