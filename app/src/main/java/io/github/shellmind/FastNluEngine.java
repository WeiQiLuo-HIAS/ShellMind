package io.github.shellmind;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.provider.AlarmClock;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 端侧 <1ms 脊髓快反射引擎 (Aho-Corasick 多模自动机 + 正则时空槽位提取 + 状态机直连执行)：
 * 无需加载百兆大模型、0 云端网络请求、0 幻觉，单次扫描 <1ms 命中高频日常手机与系统控制指令，
 * 并自动压入 StateSnapshotManager 支持 0.1s [↩ 撤回]。
 */
public class FastNluEngine {

    public static class FastResult {
        public final boolean matched;
        public final String badge;
        public final String summary;
        public final long elapsedMicros;
        public final List<String> surfaceAddedIds;
        public final List<String> surfaceDismissedIds;
        public final String surfaceReason;
        public final boolean openSurfaceDeck;

        public FastResult(boolean matched, String badge, String summary, long elapsedMicros) {
            this(matched, badge, summary, elapsedMicros, null, null, "", false);
        }

        public FastResult(
                boolean matched,
                String badge,
                String summary,
                long elapsedMicros,
                List<String> surfaceAddedIds,
                List<String> surfaceDismissedIds,
                String surfaceReason,
                boolean openSurfaceDeck
        ) {
            this.matched = matched;
            this.badge = badge;
            this.summary = summary;
            this.elapsedMicros = elapsedMicros;
            this.surfaceAddedIds = surfaceAddedIds != null
                    ? java.util.Collections.unmodifiableList(new ArrayList<>(surfaceAddedIds))
                    : java.util.Collections.emptyList();
            this.surfaceDismissedIds = surfaceDismissedIds != null
                    ? java.util.Collections.unmodifiableList(new ArrayList<>(surfaceDismissedIds))
                    : java.util.Collections.emptyList();
            this.surfaceReason = surfaceReason != null ? surfaceReason.trim() : "";
            this.openSurfaceDeck = openSurfaceDeck;
        }

        public boolean hasSurfaceChange() {
            return !surfaceAddedIds.isEmpty() || !surfaceDismissedIds.isEmpty();
        }

        public static FastResult miss() {
            return new FastResult(false, "", "", 0);
        }
    }

    private static class AcNode {
        final Map<Character, AcNode> next = new HashMap<>();
        AcNode fail;
        final List<String> outputs = new ArrayList<>();
    }

    private static volatile AcNode automatonRoot;
    private static volatile Map<String, String> dynamicRouteCache;
    private static volatile List<String[]> dynamicShortcutCache;

    public static synchronized void invalidateAutomaton() {
        automatonRoot = null;
        dynamicRouteCache = null;
        dynamicShortcutCache = null;
    }

    private static final String[][] SYNONYM_DICT = {
            {"ACT_ON", "打开", "开启", "启动", "开一下", "启用", "切到", "切换"},
            {"ACT_OFF", "关闭", "关掉", "关上", "停用", "退出", "取消", "解除"},
            {"UNDO", "撤回", "撤销", "恢复刚才", "取消刚才", "回滚", "undo"},
            {"DOCTOR", "体检", "自检", "一键体检", "6缝体检", "健康检查", "doctor"},
            {"SHIELD", "防检测", "隐身模式", "防检测隐身", "隐藏模式", "游戏隐藏", "素机净空", "净空护盾", "游戏护盾", "素机模式", "防风控净空", "隐身", "开启隐身", "进入隐身", "一键隐身", "打开隐身"},
            {"RESTORE_DEV", "恢复开发者", "找回开发者", "开启开发者", "打开开发者", "恢复调试", "恢复usb调试", "开启usb调试", "打开usb调试", "退出隐身", "关闭隐身", "取消隐身", "解除隐身"},
            {"TORCH", "手电筒", "闪光灯", "手电"},
            {"BRIGHTNESS", "亮度", "屏幕亮度", "调亮", "调暗", "亮一点", "暗一点"},
            {"VOLUME", "音量", "声音", "媒体音量", "静音", "大声点", "小声点", "mute", "unmute", "silent"},
            {"DND", "勿扰模式", "勿扰", "免打扰"},
            {"ALARM", "闹钟", "叫我起床", "定个闹钟"},
            {"TIMER", "倒计时", "计时器"},
            {"POCKET_NOTE", "帮我记个取件码", "记个取件码", "记住取件码", "记一下取件码", "记取件码", "帮我记一下", "记一下", "记入跑腿账本", "记一下待办", "记个备忘", "记个待办", "备忘"}
    };

    private static final Pattern QUICK_POCKET_NOTE_PATTERN = Pattern.compile(
            "^(?:请)?(?:帮我)?(?:记个取件码|记一个取件码|记一条取件码|记住取件码|记一下取件码|记取件码|存个取件码|存一下取件码|记个待办|记一下待办|记待办|记个备忘|记一下备忘|记入跑腿账本|记进临时备忘|记入临时备忘|记进随手暂存|记入随手暂存|记一下|记个|备忘录|备忘)[：:，,\\s]*(.+)$"
    );

    private static final Pattern INLINE_POCKET_PREFIX_REPEAT_PATTERN = Pattern.compile(
            "^(.+?)\\s*(?:请)?(?:帮我)?(?:记个取件码|记一个取件码|记一条取件码|记住取件码|记一下取件码|记取件码|存个取件码|存一下取件码|记个待办|记一下待办|记待办|记个备忘|记一下备忘|记一下|记个)[：:，,\\s]+(.+)$"
    );

    enum PocketQueryKind {
        NONE,
        PICKUP_CODE,
        ALL_POCKET
    }

    enum StealthCommandKind {
        NONE,
        ENTER,
        ENTER_FORCE_FULL,
        EXIT
    }

    private static final Pattern PICKUP_CODE_ITEM_PATTERN = Pattern.compile(
            "(?:取件码|取件|驿站|快递柜|快递|货架|格口|包裹|\\b\\d{1,3}[-—]\\d{1,3}[-—]\\d{2,6}\\b|(?:^|\\D)\\d{4,8}(?:\\D|$))"
    );

    private static final Pattern OFFLINE_ORGANIZE_PAYLOAD_PATTERN = Pattern.compile(
            "^(?:请)?(?:帮我)?(?:整理一下|整理这段文字|整理这段话|整理这段笔记|整理笔记|整理一下这段文字|整理一下笔记|整理待办|整理清单|把这段文字整理一下|把这段话整理一下|帮我整理一段[^：:\\n]{0,16}|整理一段[^：:\\n]{0,16}|整理)[：:，,\\s]+([\\s\\S]+)$"
    );

    private static final Pattern OFFLINE_ORGANIZE_PROMPT_ONLY_PATTERN = Pattern.compile(
            "^(?:请)?(?:帮我)?(?:整理这段文字|整理一下这段文字|整理一段文字|整理这段笔记|整理待办|整理一下)[。！!？?\\s]*$"
    );

    private static final Pattern TIME_CUE_PATTERN = Pattern.compile(
            "(今天|明天|后天|大后天|今晚|明早|明晚|下周|本周|这周|周末|月底|月初|上午|中午|下午|晚上|傍晚|凌晨|"
                    + "周[一二三四五六日天]|星期[一二三四五六日天]|"
                    + "\\d{1,2}\\s*(?:点半|点\\d{0,2}分?|[:：]\\d{2})|"
                    + "\\d{1,2}\\s*月\\s*\\d{1,2}\\s*[日号]?|\\d{1,2}\\s*号|"
                    + "之前|以前|截止|前要|前交|前寄|前去)"
    );

    private static final Pattern TODO_CUE_PATTERN = Pattern.compile(
            "(记得|别忘|不要忘|千万别忘|需要|要去|要去买|去买|去取|去寄|去办|去拿|要交|交一下|买|取|寄|交|发给|发一下|"
                    + "联系|约|预约|确认|核对|提交|准备|带|带上|回复|打给|打电话|开会|复查|续费|充值|报销|整理|安排|处理|下单|退货|缴费)"
    );

    static final class SystemSettingsTarget {
        final String action;
        final String fallbackAction;
        final String badge;
        final String summary;

        SystemSettingsTarget(String action, String fallbackAction, String badge, String summary) {
            this.action = action;
            this.fallbackAction = fallbackAction;
            this.badge = badge;
            this.summary = summary;
        }
    }

    private static final Pattern NUM_PATTERN = Pattern.compile("(\\d{1,3})");
    private static final Pattern ALARM_TIME_PATTERN = Pattern.compile("(\\d{1,2})\\s*(?:点|:|：)\\s*(半|\\d{1,2})?");
    private static final Pattern TIMER_MIN_SEC_PATTERN = Pattern.compile("(\\d{1,3})\\s*(小时|分钟|分|秒)");
    private static final Pattern SEARCH_PORTAL_PATTERN = Pattern.compile(
            "^(?:打开|跳到)([\\u4e00-\\u9fa5A-Za-z0-9]{1,10}?)(?:并|上|里)?(?:搜索|搜一下|搜|导航去|导航到)(.+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * 否定词护栏：凡带“别/不要/不用/不必/无需/不想/先别/千万别/请勿”等禁止执行表达（排除“别忘了/不要忘了”），
     * 一律阻断本地硬件快反射，交由真智能理解，绝不出现“别定闹钟却定了闹钟”“不用进隐身却进隐身”。
     */
    private static final Pattern NEGATION_GUARD_PATTERN = Pattern.compile(
            "(?:千万别|千万不要|千万不用|先别|先不要|暂时别|暂时不要|暂时不用|别再|不要再|别给我|不要给我|别帮我|不要帮我|别|不要|不用|不必|无需|不需要|不想|不打算|不准备|没必要|请勿)(?!忘|忘了)"
    );

    /**
     * 闲聊/叙述/抱怨语境护栏：避免普通聊天里提到“闹钟/手电筒/声音/亮度/隐身/倒计时”被快反射抢跑截胡。
     */
    private static final Pattern NARRATIVE_CHAT_GUARD_PATTERN = Pattern.compile(
            "(?:昨晚|昨天|前天|刚才|刚刚|上次|以前|之前|那时候|如果|假如|要是|听说|好像|感觉|以为|居然|竟然|没响|坏了|好亮|太亮|好暗|太暗|好吵|太吵|太大声|真亮|真吵|角色|技能|活动|买了|想买|买个|推荐个|怎么样|好用吗|是不是|迟到了|忘了|忘记)"
    );

    private static final String[] BYPASS_CUES = {
            "为什么", "怎么", "如何", "哪个", "吗", "呢", "是什么", "能不能",
            "多少钱", "价格", "房价", "房态", "券后", "比价", "对比", "推荐",
            "查一下", "查查", "后台", "攻略",
            "查", "搜", "找", "看", "哪家"
    };

    private static final String[] LONG_TERM_PREF_CUES = {
            "以后", "永远", "记住我", "我不喜欢", "我喜欢"
    };

    static boolean hasNegationGuard(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return false;
        return NEGATION_GUARD_PATTERN.matcher(rawText.trim()).find();
    }

    static boolean isNarrativeOrChatSentence(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return false;
        return NARRATIVE_CHAT_GUARD_PATTERN.matcher(rawText.trim()).find();
    }

    static boolean shouldBypassLocalReflex(String rawText) {
        if (rawText == null) return true;
        String text = rawText.trim();
        if (text.isEmpty() || text.length() > 72) return true;
        if (text.contains("?") || text.contains("？")) return true;
        if (hasNegationGuard(text)) return true;
        if (isNarrativeOrChatSentence(text)) return true;
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("http://") || low.contains("https://")) return true;
        if (text.contains("然后") || text.contains("接着") || text.contains("顺便") || text.contains("发给")) {
            return true;
        }
        Matcher portalM = SEARCH_PORTAL_PATTERN.matcher(text);
        String cueTarget = text;
        if (portalM.matches()) {
            String queryPart = portalM.group(2);
            cueTarget = queryPart != null ? queryPart.trim() : "";
        }
        for (String cue : BYPASS_CUES) {
            if (cueTarget.contains(cue)) return true;
        }
        return false;
    }

    private static boolean isExplicitTorchCommand(String text) {
        if (text == null || text.length() > 16 || hasNegationGuard(text)) return false;
        String c = text.replaceAll("[。！!，,\\s]+$", "");
        return c.equals("手电筒") || c.equals("手电") || c.equals("闪光灯")
                || c.matches("^(?:请)?(?:帮我)?(?:打开|开启|开一下|开|启动|关闭|关掉|关上|关)(?:一下)?(?:手机)?(?:手电筒|手电|闪光灯)$");
    }

    private static boolean isExplicitBrightnessCommand(String text) {
        if (text == null || text.length() > 22 || hasNegationGuard(text)) return false;
        return NUM_PATTERN.matcher(text).find()
                || text.contains("调亮") || text.contains("调暗")
                || text.contains("亮一点") || text.contains("暗一点")
                || text.contains("调高") || text.contains("调低")
                || text.contains("升高") || text.contains("降低")
                || text.contains("最亮") || text.contains("最暗")
                || text.contains("亮度调") || text.contains("亮度设");
    }

    private static boolean isExplicitVolumeCommand(String text) {
        if (text == null || text.length() > 22 || hasNegationGuard(text)) return false;
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("mute") || low.contains("unmute") || low.contains("silent")
                || text.contains("静音") || text.contains("大声点") || text.contains("小声点")
                || text.contains("恢复声音")) {
            return true;
        }
        return NUM_PATTERN.matcher(text).find()
                || text.contains("调大") || text.contains("调小")
                || text.contains("调高") || text.contains("调低")
                || text.contains("调到") || text.contains("设为")
                || text.contains("音量加") || text.contains("音量减")
                || text.contains("声音大") || text.contains("声音小")
                || text.contains("关掉声音") || text.contains("关闭声音");
    }

    private static boolean isExplicitDndCommand(String text) {
        if (text == null || text.length() > 18 || hasNegationGuard(text)) return false;
        String c = text.replaceAll("[。！!，,\\s]+$", "");
        return c.equals("勿扰") || c.equals("勿扰模式") || c.equals("免打扰")
                || c.matches("^(?:请)?(?:帮我)?(?:打开|开启|开一下|开|启动|进入|关闭|关掉|退出|取消|解除|停用)(?:一下)?(?:系统)?(?:勿扰模式|勿扰|免打扰模式|免打扰)$");
    }

    private static boolean isExplicitAlarmCommand(String text) {
        if (text == null || text.length() > 28 || hasNegationGuard(text)) return false;
        if (!ALARM_TIME_PATTERN.matcher(text).find()) return false;
        return text.contains("定") || text.contains("设") || text.contains("建")
                || text.contains("加") || text.contains("叫我") || text.contains("喊我")
                || text.startsWith("闹钟");
    }

    private static boolean isExplicitTimerCommand(String text) {
        if (text == null || text.length() > 26 || hasNegationGuard(text)) return false;
        if (!TIMER_MIN_SEC_PATTERN.matcher(text).find()) return false;
        return text.contains("倒计时") || text.contains("计时")
                || text.contains("开始") || text.contains("定") || text.contains("设");
    }

    static boolean isLongTermPreferenceStatement(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String cue : LONG_TERM_PREF_CUES) {
            if (text.contains(cue)) return true;
        }
        return false;
    }

    static String collapseAdjacentDuplicate(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() < 4) return s;
        // 精确无分隔连续双拼（如 "ABCABC"）
        if (s.length() % 2 == 0) {
            int half = s.length() / 2;
            String left = s.substring(0, half).trim();
            String right = s.substring(half).trim();
            if (!left.isEmpty() && left.equalsIgnoreCase(right)) {
                return left;
            }
        }
        // 带空格或标点分隔的连续双拼（如 "菜鸟驿站 12-3-4567 菜鸟驿站 12-3-4567"）
        int len = s.length();
        for (int split = Math.max(2, len / 2 - 2); split <= Math.min(len - 2, len / 2 + 2); split++) {
            String left = s.substring(0, split).replaceAll("[，,、；;：:\\s]+$", "").trim();
            String right = s.substring(split).replaceAll("^[，,、；;：:\\s]+", "").trim();
            if (left.length() >= 3 && left.equalsIgnoreCase(right)) {
                return left;
            }
        }
        return s;
    }

    /**
     * 识别明确本地速记/取件码请求并提取纯净正文（零网络、零 API 密钥直通「临时备忘」）。
     * 自动清理重复粘贴或原句叠加（如 "菜鸟驿站 12-3-4567帮我记个取件码 菜鸟驿站 12-3-4567" -> "菜鸟驿站 12-3-4567"）。
     * 返回 null 表示非明确本地速记请求。
     */
    static String extractQuickPocketNoteBody(String rawText) {
        if (rawText == null) return null;
        String text = collapseAdjacentDuplicate(rawText.trim());
        if (text.isEmpty() || text.length() > 240) return null;
        if (isLongTermPreferenceStatement(text)) return null;
        // 排除“怎么记取件码？”这类说明询问
        boolean hasColon = text.contains("：") || text.contains(":");
        if (!hasColon && (text.contains("?") || text.contains("？"))) return null;
        Matcher m = QUICK_POCKET_NOTE_PATTERN.matcher(text);
        if (!m.matches()) return null;
        String body = m.group(1) != null ? m.group(1).trim() : "";
        if (body.isEmpty()) return null;
        if (!hasColon && (body.startsWith("怎么") || body.startsWith("如何")
                || body.startsWith("为什么") || body.startsWith("在哪"))) {
            return null;
        }
        // 若正文中混入原句二次拼接（例如 "菜鸟驿站 12-3-4567帮我记个取件码 菜鸟驿站 12-3-4567"），提取单份纯净正文
        Matcher dupM = INLINE_POCKET_PREFIX_REPEAT_PATTERN.matcher(body);
        if (dupM.matches()) {
            String first = dupM.group(1) != null ? dupM.group(1).trim() : "";
            String second = dupM.group(2) != null ? dupM.group(2).trim() : "";
            if (!first.isEmpty() && !second.isEmpty()) {
                if (first.equalsIgnoreCase(second) || second.contains(first)) {
                    body = second;
                } else if (first.contains(second)) {
                    body = first;
                }
            }
        }
        body = collapseAdjacentDuplicate(body);
        return body.isEmpty() ? null : body;
    }

    /**
     * 离线自然口语隐身开关意图识别（零网络、零密钥、零 WRITE_SECURE_SETTINGS 亦可完成 1 级真隐身进退）：
     * - 命中「隐身」「开启隐身」「进入隐身」「一键隐身」「打开隐身」等 -> ENTER / ENTER_FORCE_FULL
     * - 命中「退出隐身」「关闭隐身」「恢复开发者」「取消隐身」等 -> EXIT
     * - 排除知识提问与明确要求显示/收起功能卡片或场景卡片的句子（如「我要进银行打开隐身」「把隐身和远程摆出来」）
     */
    static StealthCommandKind matchOfflineStealthCommand(String rawText) {
        if (rawText == null) return StealthCommandKind.NONE;
        String text = rawText.trim();
        if (text.isEmpty() || text.length() > 22) return StealthCommandKind.NONE;
        if (text.contains("?") || text.contains("？")) return StealthCommandKind.NONE;
        if (hasNegationGuard(text)) return StealthCommandKind.NONE;
        String clean = text.replaceAll("[。！!，,、\\s]+$", "");
        if (clean.isEmpty()) return StealthCommandKind.NONE;
        if (clean.contains("怎么") || clean.contains("如何") || clean.contains("为什么")
                || clean.contains("原理") || clean.contains("是什么") || clean.contains("教程")
                || clean.contains("区别") || clean.contains("能不能") || clean.contains("吗") || clean.contains("呢")) {
            return StealthCommandKind.NONE;
        }
        // 放行明确请求“功能卡片/面板/银行或游戏场景装配”的句子给 DynamicSurfaceAssembler
        if (clean.contains("卡片") || clean.contains("面板") || clean.contains("模块") || clean.contains("装配")
                || clean.contains("摆出来") || clean.contains("装出来") || clean.contains("放出来")
                || clean.contains("挂出来") || clean.contains("调出来") || clean.contains("收起")
                || clean.contains("远程") || clean.contains("银行") || clean.contains("转账")
                || clean.contains("打游戏") || clean.contains("玩游戏") || clean.contains("进游戏")) {
            return StealthCommandKind.NONE;
        }

        String compact = clean.toLowerCase(Locale.ROOT).replace(" ", "")
                .replaceFirst("^(?:请帮我|帮我|请给我|给我|请你|请|立刻|马上|立即|一键)", "");

        // 退出隐身 / 恢复开发者
        if (compact.equals("退出隐身") || compact.equals("退出隐身模式")
                || compact.equals("关闭隐身") || compact.equals("关闭隐身模式")
                || compact.equals("关掉隐身") || compact.equals("关掉隐身模式")
                || compact.equals("取消隐身") || compact.equals("取消隐身模式")
                || compact.equals("解除隐身") || compact.equals("解除隐身模式")
                || compact.equals("停用隐身") || compact.equals("停用隐身模式")
                || compact.equals("退出真隐身") || compact.equals("关闭真隐身") || compact.equals("取消真隐身")
                || compact.equals("退出防检测") || compact.equals("关闭防检测")
                || compact.equals("退出防检测隐身") || compact.equals("关闭防检测隐身")
                || compact.equals("退出防检测隐身模式") || compact.equals("关闭防检测隐身模式")
                || compact.equals("恢复开发者") || compact.equals("恢复开发者选项") || compact.equals("找回开发者")
                || compact.equals("开启开发者") || compact.equals("打开开发者")
                || compact.equals("恢复调试") || compact.equals("恢复usb调试")
                || compact.equals("开启usb调试") || compact.equals("打开usb调试")) {
            return StealthCommandKind.EXIT;
        }

        // 进入真隐身
        boolean forceFull = clean.contains("彻底") || clean.contains("强制") || clean.contains("全关");
        String enterCore = compact.replaceFirst("^(?:彻底|强制|全关)", "");
        if (enterCore.equals("隐身") || enterCore.equals("真隐身")
                || enterCore.equals("开启隐身") || enterCore.equals("进入隐身")
                || enterCore.equals("打开隐身") || enterCore.equals("启动隐身")
                || enterCore.equals("开启真隐身") || enterCore.equals("进入真隐身") || enterCore.equals("打开真隐身")
                || enterCore.equals("隐身模式") || enterCore.equals("开启隐身模式")
                || enterCore.equals("进入隐身模式") || enterCore.equals("打开隐身模式")
                || enterCore.equals("防检测") || enterCore.equals("防检测隐身") || enterCore.equals("防检测隐身模式")
                || enterCore.equals("开启防检测") || enterCore.equals("开启防检测隐身") || enterCore.equals("开启防检测隐身模式")
                || enterCore.equals("进入防检测隐身") || enterCore.equals("进入防检测隐身模式")
                || enterCore.equals("隐藏模式") || enterCore.equals("游戏隐藏")
                || enterCore.equals("素机净空") || enterCore.equals("净空护盾")
                || enterCore.equals("游戏护盾") || enterCore.equals("素机模式") || enterCore.equals("防风控净空")) {
            return forceFull ? StealthCommandKind.ENTER_FORCE_FULL : StealthCommandKind.ENTER;
        }
        return StealthCommandKind.NONE;
    }

    /**
     * 离线查询「随手暂存」与「取件码」意图识别（零网络、零密钥、先于 BYPASS_CUES 和问号拦截）。
     */
    static PocketQueryKind matchOfflinePocketQuery(String rawText) {
        if (rawText == null) return PocketQueryKind.NONE;
        String text = rawText.trim();
        if (text.isEmpty() || text.length() > 36) return PocketQueryKind.NONE;
        String clean = text.replaceAll("[。！!？?，,、\\s]+$", "");
        if (clean.isEmpty()) return PocketQueryKind.NONE;
        // 排除写入与使用教程类提问
        if (extractQuickPocketNoteBody(text) != null) return PocketQueryKind.NONE;
        if (clean.contains("怎么") || clean.contains("如何") || clean.contains("为什么")
                || clean.contains("教程") || clean.contains("原理")) {
            return PocketQueryKind.NONE;
        }
        if (clean.matches("^(?:请)?(?:帮我)?(?:记个|记一个|记一条|记住|记一下|记取件码|存个|存一下|存下|记录|添加|新增).*")) {
            return PocketQueryKind.NONE;
        }

        // 1. 取件码 / 快递码自然口语查询（优先于问号拦截与无 AI 兜底，直接命中本地 PocketLedger）
        if (clean.contains("取件码") || clean.contains("快递码")) {
            boolean isFeatureSettingOrEdit = clean.contains("自动收") || clean.contains("开启")
                    || clean.contains("打开") || clean.contains("关闭") || clean.contains("设置")
                    || clean.contains("权限") || clean.contains("通知") || clean.contains("卡片")
                    || clean.contains("删") || clean.contains("清空") || clean.contains("划掉")
                    || clean.contains("标完成") || clean.contains("已完成");
            if (!isFeatureSettingOrEdit) {
                boolean hasQueryCue = clean.equals("取件码") || clean.equals("快递码")
                        || clean.equals("驿站取件码") || clean.equals("快递取件码") || clean.equals("我的取件码")
                        || clean.matches(".*(?:查|看|找|列出|翻|显示|告诉|报一下|念一下|说一下|什么|啥|多少|几|哪|有没有|还有|来着|刚才|刚刚|之前|前面|最近|今天|记了|记的|记下|存了|存的|我的).*");
                if (hasQueryCue) {
                    return PocketQueryKind.PICKUP_CODE;
                }
            }
        }

        // 2. 临时备忘 / 随手暂存 / 刚才记了什么 / 待办与备忘查询
        if (clean.equals("临时备忘") || clean.equals("随手暂存") || clean.equals("跑腿账本") || clean.equals("待办")
                || clean.equals("待办清单") || clean.equals("备忘清单")
                || clean.matches("^(?:请)?(?:帮我)?(?:查一下|查查|查询|查|看看|看下|看一下|查看|列出|打开)?(?:我的)?(?:临时备忘|随手暂存|跑腿账本|临时暂存|临时待办|待办事项|待办清单|待办|备忘录|备忘)(?:里有什么|有什么|有哪些|列表|清单)?$")
                || clean.matches("^(?:我)?(?:刚才|刚刚|前面|之前|今天|最近)?(?:记了|记下|存了|写下)(?:什么|啥|哪些|哪些事|哪些待办|哪些东西|哪些备忘|啥事|什么事|什么待办|什么备忘|了什么)?$")
                || clean.matches("^(?:临时备忘|随手暂存|跑腿账本|待办|备忘)(?:里)?(?:有什么|有哪些|记了什么|存了什么)$")
                || clean.matches("^(?:我)?(?:现在|目前)?(?:有哪些|有什么)(?:待办|备忘|暂存|记下的事)$")) {
            return PocketQueryKind.ALL_POCKET;
        }
        return PocketQueryKind.NONE;
    }

    static boolean isPickupCodeItem(JSONObject item) {
        if (item == null) return false;
        String combined = (item.optString("topic", "") + " " + item.optString("note", "")).trim();
        return !combined.isEmpty() && PICKUP_CODE_ITEM_PATTERN.matcher(combined).find();
    }

    static String formatOfflinePocketQueryReply(JSONArray allItems, PocketQueryKind kind) {
        List<JSONObject> active = new ArrayList<>();
        if (allItems != null) {
            for (int i = 0; i < allItems.length(); i++) {
                JSONObject it = allItems.optJSONObject(i);
                if (it == null) continue;
                if (!"active".equals(it.optString("status", "active"))) continue;
                String topic = it.optString("topic", "").trim();
                String note = it.optString("note", "").trim();
                if (topic.isEmpty() && note.isEmpty()) continue;
                active.add(it);
            }
        }
        if (active.isEmpty()) {
            return "临时备忘里目前是空的，直接对我说「帮我记个取件码…」就能随时记下。";
        }
        active.sort((a, b) -> Long.compare(b.optLong("createdAt", 0L), a.optLong("createdAt", 0L)));

        List<JSONObject> ordered = new ArrayList<>();
        List<JSONObject> pickupHits = new ArrayList<>();
        List<JSONObject> others = new ArrayList<>();
        if (kind == PocketQueryKind.PICKUP_CODE) {
            for (JSONObject it : active) {
                if (isPickupCodeItem(it)) {
                    pickupHits.add(it);
                } else {
                    others.add(it);
                }
            }
            ordered.addAll(pickupHits);
            ordered.addAll(others);
        } else {
            ordered.addAll(active);
        }

        StringBuilder sb = new StringBuilder();
        if (kind == PocketQueryKind.PICKUP_CODE) {
            if (!pickupHits.isEmpty()) {
                sb.append("为你找到 ").append(pickupHits.size()).append(" 条取件码相关记录（按时间倒序）：\n");
                appendPocketItemsLines(sb, pickupHits);
                if (!others.isEmpty()) {
                    sb.append("\n其他临时备忘：\n");
                    appendPocketItemsLines(sb, others);
                }
            } else {
                sb.append("临时备忘里目前没有标明取件码的条目，但还有 ").append(ordered.size()).append(" 条未完成备忘：\n");
                appendPocketItemsLines(sb, ordered);
            }
        } else {
            sb.append("当前临时备忘里有 ").append(ordered.size()).append(" 条未完成记录（按时间倒序）：\n");
            appendPocketItemsLines(sb, ordered);
        }
        sb.append("\n（纯本机离线查询，在左侧抽屉点一下条目即可划掉完成。）");
        return sb.toString().trim();
    }

    private static void appendPocketItemsLines(StringBuilder sb, List<JSONObject> items) {
        for (int i = 0; i < items.size(); i++) {
            JSONObject it = items.get(i);
            String topic = it.optString("topic", "").trim();
            String note = it.optString("note", "").trim();
            sb.append(i + 1).append(". ")
                    .append(DualMemoryVault.formatPocketDisplayLine(topic, note, "："))
                    .append('\n');
        }
    }

    /**
     * 识别高频系统设置直达指令（零网络、零密钥、零商业包名）。
     */
    static SystemSettingsTarget matchSystemSettingsTarget(String rawText) {
        if (rawText == null) return null;
        String clean = rawText.trim().replaceAll("[。！!，,？?\\s]+$", "");
        if (clean.isEmpty() || clean.length() > 22) return null;
        String low = clean.toLowerCase(Locale.ROOT);
        String compact = low.replace(" ", "").replace("-", "")
                .replaceFirst("^(?:请帮我|帮我|请给我|给我|请你|请|我想|我要|去)", "");

        // 避免误拦带具体数值的调节指令（如“把声音调到50%”、“亮度调低一点”）
        if (NUM_PATTERN.matcher(clean).find()
                || clean.contains("调高") || clean.contains("调低")
                || clean.contains("调大") || clean.contains("调小")
                || clean.contains("亮一点") || clean.contains("暗一点")
                || clean.contains("大声") || clean.contains("小声")) {
            return null;
        }

        if (compact.equals("打开设置") || compact.equals("进系统设置") || compact.equals("进入系统设置")
                || compact.equals("打开系统设置") || compact.equals("进入设置") || compact.equals("系统设置")
                || compact.equals("手机设置") || compact.equals("打开手机设置")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_SETTINGS, null, "已打开系统设置", "已直接进入手机系统设置。");
        }
        if (compact.equals("打开wifi") || compact.equals("连wifi") || compact.equals("连接wifi")
                || compact.equals("wifi设置") || compact.equals("打开wifi设置")
                || compact.equals("打开无线网") || compact.equals("无线网") || compact.equals("无线网设置")
                || compact.equals("打开无线网络") || compact.equals("无线网络设置") || compact.equals("连无线网")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_SETTINGS,
                    "已打开 Wi-Fi 设置", "已直接打开系统 Wi-Fi 设置页。");
        }
        if (compact.equals("打开蓝牙") || compact.equals("蓝牙设置") || compact.equals("打开蓝牙设置")
                || compact.equals("进蓝牙设置") || compact.equals("连蓝牙") || compact.equals("连接蓝牙")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_SETTINGS,
                    "已打开蓝牙设置", "已直接打开系统蓝牙设置页。");
        }
        if (compact.equals("打开声音设置") || compact.equals("打开音量设置") || compact.equals("声音设置")
                || compact.equals("音量设置") || compact.equals("声音与振动设置") || compact.equals("打开声音与振动")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS,
                    "已打开声音与音量设置", "已直接打开系统声音与音量设置页。");
        }
        if (compact.equals("打开显示设置") || compact.equals("打开亮度设置") || compact.equals("显示设置")
                || compact.equals("亮度设置") || compact.equals("显示与亮度设置") || compact.equals("打开显示与亮度")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_SETTINGS,
                    "已打开显示与亮度设置", "已直接打开系统显示与亮度设置页。");
        }
        if (compact.equals("打开电池设置") || compact.equals("打开电量设置") || compact.equals("电池设置")
                || compact.equals("电量设置") || compact.equals("查看电池设置") || compact.equals("打开电池")
                || compact.equals("电池管理") || compact.equals("打开电池管理")) {
            return new SystemSettingsTarget(
                    Intent.ACTION_POWER_USAGE_SUMMARY, Settings.ACTION_SETTINGS,
                    "已打开电池与电量设置", "已直接打开系统电池与电量页面。");
        }
        if (compact.equals("打开应用管理") || compact.equals("应用管理") || compact.equals("应用设置")
                || compact.equals("打开应用设置") || compact.equals("管理应用")) {
            return new SystemSettingsTarget(
                    Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_SETTINGS,
                    "已打开应用管理", "已直接打开系统应用管理页面。");
        }
        return null;
    }

    /**
     * 提取明确待离线整理的文本正文（如「帮我整理这段文字：...」「整理待办：...」）。
     */
    static String extractOfflineOrganizePayload(String rawText) {
        if (rawText == null) return null;
        String text = rawText.trim();
        if (text.isEmpty() || text.length() > 4000) return null;
        Matcher m = OFFLINE_ORGANIZE_PAYLOAD_PATTERN.matcher(text);
        if (!m.matches()) return null;
        String body = m.group(1) != null ? m.group(1).trim() : "";
        if (body.length() < 4) return null;
        // 排除“怎么整理待办？”之类纯提问
        if ((body.startsWith("怎么") || body.startsWith("如何") || body.startsWith("为什么"))
                && !text.contains("：") && !text.contains(":")) {
            return null;
        }
        return body;
    }

    static boolean isOfflineOrganizePromptOnly(String rawText) {
        if (rawText == null) return false;
        return OFFLINE_ORGANIZE_PROMPT_ONLY_PATTERN.matcher(rawText.trim()).matches();
    }

    /**
     * 纯 Java 确定性离线文本切分与整理器：
     * 按标点、换行与口语连接词（还有/另外/顺便/然后/明天/记得等）拆分成编号清晰的
     * 「要点清单 + 待办事项 + 时间提醒」。
     */
    public static String organizeTextOffline(String rawPayload) {
        if (rawPayload == null || rawPayload.trim().isEmpty()) {
            return "";
        }
        String normalized = rawPayload.trim()
                .replace("\r\n", "\n")
                .replace('\r', '\n');

        // 1. 按换行和中文/英文分句标点先切一次
        String[] coarse = normalized.split("[\\n。；;！!？?]+");
        List<String> clauses = new ArrayList<>();
        for (String seg : coarse) {
            if (seg == null) continue;
            String s = seg.trim();
            if (s.isEmpty()) continue;
            // 2. 再按逗号与高频口语连接词切分（保留“记得/明天”等语义词，不误切“大后天”）
            String splitByCue = s
                    .replaceAll("[，,]+", "\n")
                    .replaceAll("(还有|另外|顺便|此外|并且|然后|接着|对了|以及|加上|同时)", "\n$1")
                    .replaceAll("(?<![\\n大从到在约])(记得|别忘了|不要忘了|明天|后天|今晚|下周)", "\n$1");
            for (String sub : splitByCue.split("\\n+")) {
                String cleaned = cleanOrganizeClause(sub);
                if (!cleaned.isEmpty()) {
                    clauses.add(cleaned);
                }
            }
        }

        if (clauses.isEmpty()) {
            clauses.add(normalized);
        }

        // 去重保序
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(clauses));
        List<String> timeReminders = new ArrayList<>();
        List<String> todoItems = new ArrayList<>();
        List<String> keyPoints = new ArrayList<>();

        for (String item : unique) {
            boolean hasTime = TIME_CUE_PATTERN.matcher(item).find();
            boolean hasTodo = TODO_CUE_PATTERN.matcher(item).find();
            if (hasTime) {
                timeReminders.add(item);
            } else if (hasTodo) {
                todoItems.add(item);
            } else {
                keyPoints.add(item);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("已为你离线整理成 ").append(unique.size()).append(" 条清晰内容：\n");

        if (!keyPoints.isEmpty()) {
            sb.append("\n要点清单\n");
            appendNumberedLines(sb, keyPoints);
        }
        if (!todoItems.isEmpty()) {
            sb.append("\n待办事项\n");
            appendNumberedLines(sb, todoItems);
        }
        if (!timeReminders.isEmpty()) {
            sb.append("\n时间提醒\n");
            appendNumberedLines(sb, timeReminders);
        }

        sb.append("\n（以上为本机离线整理，零网络、零密钥即可直接使用。）");
        return sb.toString().trim();
    }

    private static String cleanOrganizeClause(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        // 去掉句首口水衔接词，但保留“记得”“明天”等有意义的语义头
        s = s.replaceFirst("^(?:还有就是|还有|另外|顺便|此外|并且|然后|接着|对了|以及|加上|同时|就是说|就是|那个|嗯|呃)[，,、：:\\s]*", "");
        s = s.replaceFirst("^[\\-•·\\d]+[\\.、\\)\\s]+", "");
        s = s.replaceAll("[，,、；;：:\\s]+$", "").trim();
        return s.length() >= 2 ? s : "";
    }

    private static void appendNumberedLines(StringBuilder sb, List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            sb.append(i + 1).append(". ").append(lines.get(i)).append('\n');
        }
    }

    private static boolean hasAnyAiConfigured(Context ctx) {
        if (ctx == null) return false;
        try {
            ModelProfileManager.syncPrimaryFromPrefs(ctx);
            String key = ModelProfileManager.getApiKeyForSlot(ctx, "primary");
            if (key != null && !key.trim().isEmpty()) {
                return true;
            }
        } catch (Throwable ignored) {}
        try {
            if (ConfigManager.isExoPaired(ctx)) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean launchSystemSettingsTarget(Context ctx, SystemSettingsTarget target) {
        if (ctx == null || target == null) return false;
        try {
            Intent i = new Intent(target.action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            if (target.fallbackAction != null) {
                try {
                    Intent fb = new Intent(target.fallbackAction);
                    fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(fb);
                    return true;
                } catch (Throwable ignored2) {}
            }
            return false;
        }
    }

    static boolean isLearnedRouteMatch(String cleanLow, String routeKey) {
        if (cleanLow == null || routeKey == null) return false;
        String kl = routeKey.trim().toLowerCase(Locale.ROOT);
        if (kl.isEmpty()) return false;
        return cleanLow.equals(kl)
                || cleanLow.equals("打开" + kl)
                || cleanLow.equals("开启" + kl)
                || cleanLow.equals("关闭" + kl)
                || cleanLow.equals("启动" + kl);
    }

    static boolean isStaticShortcutMatch(String rawText, String normInput, String appLow, String scLow) {
        if (normInput == null || scLow == null || scLow.isEmpty()) return false;
        if (normInput.equals(scLow)) return true;
        if (appLow != null && !appLow.isEmpty()) {
            if (normInput.equals(appLow + scLow) || normInput.equals(appLow + "的" + scLow)) {
                return true;
            }
        }
        boolean explicitOpen = rawText != null
                && (rawText.startsWith("打开") || rawText.startsWith("启动") || rawText.startsWith("跳到"));
        return explicitOpen && scLow.length() >= 3 && normInput.contains(scLow);
    }

    static String[] matchForegroundPortalSearch(String text) {
        if (text == null || shouldBypassLocalReflex(text)) return null;
        Matcher sm = SEARCH_PORTAL_PATTERN.matcher(text.trim());
        if (!sm.find()) return null;
        String appWord = sm.group(1);
        String query = sm.group(2) != null ? sm.group(2).trim() : "";
        if (query.isEmpty()) return null;
        return new String[]{appWord, query};
    }

    /** @deprecated 已停止在运行期使用硬编码商业私有深链，仅保留纯编码辅助供历史回归兼容。 */
    @Deprecated
    static String buildJdSearchUri(String query) {
        try {
            JSONObject params = new JSONObject()
                    .put("category", "jump")
                    .put("des", "search")
                    .put("keyWord", query != null ? query : "");
            return "openapp.jdmobile://virtual?params="
                    + java.net.URLEncoder.encode(params.toString(), "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            return "openapp.jdmobile://virtual";
        }
    }

    static Map.Entry<String, String> resolveAppMatch(Map<String, String> installed, String targetApp) {
        if (installed == null || targetApp == null || targetApp.trim().isEmpty()) return null;
        String clean = targetApp.trim();
        String cleanLow = clean.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : installed.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(clean)) {
                return entry;
            }
        }
        if (clean.length() >= 2) {
            for (Map.Entry<String, String> entry : installed.entrySet()) {
                if (entry.getKey() != null && entry.getKey().toLowerCase(Locale.ROOT).contains(cleanLow)) {
                    return entry;
                }
            }
        }
        return null;
    }

    private static synchronized AcNode ensureAutomaton() {
        if (automatonRoot != null) return automatonRoot;
        AcNode root = new AcNode();
        for (String[] row : SYNONYM_DICT) {
            String tag = row[0];
            for (int i = 1; i < row.length; i++) {
                String word = row[i].toLowerCase(Locale.ROOT);
                AcNode cur = root;
                for (int c = 0; c < word.length(); c++) {
                    cur = cur.next.computeIfAbsent(word.charAt(c), k -> new AcNode());
                }
                cur.outputs.add(tag);
            }
        }
        Queue<AcNode> q = new ArrayDeque<>();
        for (AcNode child : root.next.values()) {
            child.fail = root;
            q.add(child);
        }
        while (!q.isEmpty()) {
            AcNode u = q.poll();
            for (Map.Entry<Character, AcNode> entry : u.next.entrySet()) {
                char ch = entry.getKey();
                AcNode v = entry.getValue();
                AcNode f = u.fail;
                while (f != null && !f.next.containsKey(ch)) {
                    f = f.fail;
                }
                v.fail = (f == null) ? root : f.next.get(ch);
                v.outputs.addAll(v.fail.outputs);
                q.add(v);
            }
        }
        automatonRoot = root;
        return root;
    }

    public static Set<String> scanTags(String text) {
        Set<String> hits = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) return hits;
        AcNode root = ensureAutomaton();
        AcNode cur = root;
        String lower = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            while (cur != root && !cur.next.containsKey(ch)) {
                cur = cur.fail;
            }
            cur = cur.next.getOrDefault(ch, root);
            if (!cur.outputs.isEmpty()) {
                hits.addAll(cur.outputs);
            }
        }
        return hits;
    }

    public static FastResult tryExecuteLocal(Context ctx, String rawInput) {
        if (ctx == null || rawInput == null) {
            return FastResult.miss();
        }
        String text = rawInput.trim();
        long t0 = System.nanoTime();

        // 0. 离线取件码 / 临时备忘查询（先于 BYPASS_CUES 与问号拦截，零网络、零密钥秒答）
        PocketQueryKind pocketQueryKind = matchOfflinePocketQuery(text);
        if (pocketQueryKind != PocketQueryKind.NONE) {
            try {
                JSONArray items = DualMemoryVault.loadPocketItems(ctx, false);
                String reply = formatOfflinePocketQueryReply(items, pocketQueryKind);
                try {
                    FeedbackController.pulseSuccess(ctx);
                } catch (Throwable ignored) {}
                return done(
                        t0,
                        pocketQueryKind == PocketQueryKind.PICKUP_CODE ? "离线取件码查询" : "临时备忘查询",
                        reply
                );
            } catch (Throwable ignored) {}
        }

        // 0.1 明确本地速记 / 取件码请求（优先于任何远程模型和 BYPASS_CUES，零网络、零密钥直通「临时备忘」）
        String quickPocketBody = extractQuickPocketNoteBody(text);
        if (quickPocketBody != null) {
            try {
                String topic = quickPocketBody.length() > 24 ? quickPocketBody.substring(0, 24) : quickPocketBody;
                String note = quickPocketBody.equals(topic) ? "" : quickPocketBody;
                DualMemoryVault.addPocketItem(ctx, "errand", topic, note, 24);
                try {
                    FeedbackController.pulseSuccess(ctx);
                } catch (Throwable ignored) {}
                return done(
                        t0,
                        "已记进「临时备忘」",
                        "已记进「临时备忘」：" + quickPocketBody + "。从左侧滑开抽屉就能随时查看，过期会自动淡出。"
                );
            } catch (Throwable ignored) {}
        }

        // 0.12 离线自然口语隐身开关（零网络、零密钥、无 WRITE_SECURE_SETTINGS 亦可完整进退 1 级真隐身）
        StealthCommandKind stealthCmd = matchOfflineStealthCommand(text);
        if (stealthCmd == StealthCommandKind.EXIT) {
            String msg = AutoStealthGuard.exitTrueStealth(ctx);
            boolean failed = msg != null && (msg.startsWith("❌") || msg.contains("未能"));
            String badge = failed ? "未能恢复调试开关" : "已退出隐私隐身模式";
            return done(t0, badge, msg);
        }
        if (stealthCmd == StealthCommandKind.ENTER || stealthCmd == StealthCommandKind.ENTER_FORCE_FULL) {
            String msg = AutoStealthGuard.enterTrueStealth(ctx, stealthCmd == StealthCommandKind.ENTER_FORCE_FULL);
            boolean failed = msg != null && (msg.startsWith("❌") || msg.contains("未能"));
            String badge = failed ? "未能开启隐私隐身" : "已进入隐私隐身模式";
            return done(t0, badge, msg);
        }

        // 0.15 离线自然语言按需显示功能卡片与「功能面板」直达（零网络、零密钥即刻触发；含内容查询词时防误伤放行给 AI）
        DynamicSurfaceAssembler.LocalSurfaceIntent surfaceIntent =
                DynamicSurfaceAssembler.isContentQuerySentence(text)
                        ? DynamicSurfaceAssembler.LocalSurfaceIntent.none()
                        : DynamicSurfaceAssembler.inferLocalSurfaceRequest(text);
        if (surfaceIntent.matched) {
            try {
                if (surfaceIntent.openDeckDialog) {
                    try {
                        FeedbackController.pulseSuccess(ctx);
                    } catch (Throwable ignored) {}
                    return new FastResult(
                            true,
                            "打开功能面板",
                            surfaceIntent.replySummary,
                            (System.nanoTime() - t0) / 1000L,
                            null,
                            null,
                            surfaceIntent.reason,
                            true
                    );
                }
                List<String> dismissedOut = new ArrayList<>();
                List<String> addedOut = new ArrayList<>();
                if (!surfaceIntent.dismissIds.isEmpty()) {
                    DynamicSurfaceAssembler.SurfaceChange dc =
                            DynamicSurfaceAssembler.dismiss(ctx, surfaceIntent.dismissIds);
                    dismissedOut.addAll(dc.dismissedIds);
                }
                if (!surfaceIntent.assembleIds.isEmpty()) {
                    DynamicSurfaceAssembler.SurfaceChange ac =
                            DynamicSurfaceAssembler.assemble(ctx, surfaceIntent.assembleIds, surfaceIntent.reason);
                    // 即使某卡片已在主幕，也把本次请求的目标传给 UI 以便轻触高亮定位
                    addedOut.addAll(ac.addedIds.isEmpty() ? surfaceIntent.assembleIds : ac.addedIds);
                }
                try {
                    FeedbackController.pulseSuccess(ctx);
                } catch (Throwable ignored) {}
                String badge = !surfaceIntent.assembleIds.isEmpty() ? "已打开功能卡片" : "已收起功能卡片";
                return new FastResult(
                        true,
                        badge,
                        surfaceIntent.replySummary,
                        (System.nanoTime() - t0) / 1000L,
                        addedOut,
                        dismissedOut,
                        surfaceIntent.reason,
                        false
                );
            } catch (Throwable ignored) {}
        }

        // 0.2 纯本地离线文字整理（无手机模型密钥且未连电脑时，零门槛直接整理成要点、待办与时间提醒）
        if (!hasAnyAiConfigured(ctx)) {
            String organizePayload = extractOfflineOrganizePayload(text);
            if (organizePayload != null) {
                String organized = organizeTextOffline(organizePayload);
                if (!organized.isEmpty()) {
                    try {
                        FeedbackController.pulseSuccess(ctx);
                    } catch (Throwable ignored) {}
                    return done(t0, "本地离线整理", organized);
                }
            } else if (isOfflineOrganizePromptOnly(text)) {
                return done(
                        t0,
                        "可直接离线整理文字",
                        "把要整理的文字直接发给我即可，比如：\n"
                                + "帮我整理这段文字：明天下午三点开会，记得交电费，顺便周六去拿干洗衣服。\n"
                                + "不用连电脑或填密钥，我会直接帮你拆成要点清单、待办事项和时间提醒。"
                );
            }
        }

        // 0.5 高频系统设置直达（零网络、零密钥，早于音量/亮度模糊词匹配防止误触发调音量或亮度）
        SystemSettingsTarget sysTarget = matchSystemSettingsTarget(text);
        if (sysTarget != null) {
            if (launchSystemSettingsTarget(ctx, sysTarget)) {
                try {
                    FeedbackController.pulseSuccess(ctx);
                } catch (Throwable ignored) {}
                return done(t0, sysTarget.badge, sysTarget.summary);
            }
        }

        if (!ConfigManager.isPartEnabled(ctx, "fast-nlu-assets")) {
            return FastResult.miss();
        }
        if (shouldBypassLocalReflex(text)) {
            return FastResult.miss();
        }

        Set<String> tags = scanTags(text);
        boolean wantOff = tags.contains("ACT_OFF") || text.startsWith("关");
        boolean wantOn = tags.contains("ACT_ON") || (!wantOff);

        try {
            // 1. 一键撤回
            if (tags.contains("UNDO") && text.length() <= 10) {
                String msg = StateSnapshotManager.undoLast(ctx);
                return done(t0, "本地秒撤回", msg);
            }

            // 2. 一键体检
            if (tags.contains("DOCTOR") && text.length() <= 14) {
                ShellMindDoctor.DoctorReport rep = ShellMindDoctor.runAll(ctx);
                return done(t0, "设备体检 " + rep.passCount + "/6", rep.toMarkdown());
            }

            // 3. 隐私隐身模式（仅命中明确短指令且通过否定词护栏，统一走 AutoStealthGuard 1 级真隐身与无损恢复）
            StealthCommandKind fallbackStealth = matchOfflineStealthCommand(text);
            if (fallbackStealth == StealthCommandKind.EXIT) {
                String msg = AutoStealthGuard.exitTrueStealth(ctx);
                boolean failed = msg != null && (msg.startsWith("❌") || msg.contains("未能"));
                String badge = failed ? "未能恢复调试开关" : "已退出隐私隐身模式";
                return done(t0, badge, msg);
            }
            if (fallbackStealth == StealthCommandKind.ENTER || fallbackStealth == StealthCommandKind.ENTER_FORCE_FULL) {
                boolean forceFull = fallbackStealth == StealthCommandKind.ENTER_FORCE_FULL;
                String msg = AutoStealthGuard.enterTrueStealth(ctx, forceFull);
                boolean failed = msg != null && (msg.startsWith("❌") || msg.contains("未能"));
                String badge = failed ? "未能开启隐私隐身" : "已进入隐私隐身模式";
                return done(t0, badge, msg);
            }

            // 3.5 已学会的快捷操作闭环（仅精确或带动作前缀的完整匹配，禁止宽松 contains 误劫持）
            Map<String, String> learned = getDynamicRouteCache(ctx);
            String cleanLow = text.replaceAll("[。！？，、\\s]+$", "").toLowerCase(Locale.ROOT);
            for (Map.Entry<String, String> e : learned.entrySet()) {
                String k = e.getKey();
                if (isLearnedRouteMatch(cleanLow, k)) {
                    if (DeviceAssetCard.launchActionSpec(ctx, e.getValue())) {
                        FeedbackController.pulseSuccess(ctx);
                        return done(t0, "已学会的快捷操作 · " + k, "已直接打开 `" + e.getValue() + "`");
                    }
                }
            }

            // 5. 手电筒（显式短指令校验 + 否定词护栏）
            if (tags.contains("TORCH") && isExplicitTorchCommand(text)) {
                StateSnapshotManager.setTorchWithSnapshot(ctx, !wantOff && wantOn);
                FeedbackController.pulseSuccess(ctx);
                return done(t0, "手电筒" + (wantOff ? "已关" : "已开"),
                        "已切换手机闪光灯开关（直接说「撤回」即可恢复）");
            }

            // 6. 屏幕亮度（显式调节意图校验 + 否定词护栏）
            if (tags.contains("BRIGHTNESS") && isExplicitBrightnessCommand(text)) {
                int beforeMode = Settings.System.getInt(ctx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                int cur = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                int nextVal;
                Matcher m = NUM_PATTERN.matcher(text);
                if (m.find()) {
                    int pct = Math.max(1, Math.min(100, Integer.parseInt(m.group(1))));
                    nextVal = Math.round(pct * 255f / 100f);
                } else if (text.contains("暗") || text.contains("低") || text.contains("小") || text.contains("减") || text.contains("降") || wantOff) {
                    nextVal = Math.max(12, cur - 55);
                } else {
                    nextVal = Math.min(255, cur + 55);
                }
                boolean hasWrite = PrivilegeSeedManager.hasWriteSettings(ctx);
                PrivilegeSeedManager.putSystem(ctx, Settings.System.SCREEN_BRIGHTNESS_MODE, "0");
                boolean putOk = PrivilegeSeedManager.putSystem(ctx, Settings.System.SCREEN_BRIGHTNESS, String.valueOf(nextVal));
                int after = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, cur);
                boolean changed = (hasWrite && putOk) || (nextVal != cur && after == nextVal) || (putOk && after == nextVal);
                if (!hasWrite && !changed) {
                    return done(t0, "需开启修改系统设置权限",
                            "尚未授予「修改系统设置」权限，屏幕亮度未改变。请打开" + ProductTruthRegistry.PATH_HEALTH_CHECK + "开启权限。");
                }
                StateSnapshotManager.snapshotBrightnessWithValues(beforeMode, cur);
                int shownPct = Math.round(nextVal * 100f / 255f);
                FeedbackController.pulseSuccess(ctx);
                return done(t0, "亮度已调至 " + shownPct + "%", "屏幕亮度已调至 " + shownPct + "%（直接说「撤回」即可恢复）");
            }

            // 10. 媒体/铃声/通知音量与静音（显式音量调节意图校验）
            if (tags.contains("VOLUME") && isExplicitVolumeCommand(text)) {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    String lowText = text.toLowerCase(Locale.ROOT);
                    boolean isUnmute = lowText.contains("unmute")
                            || text.contains("取消静音") || text.contains("解除静音")
                            || text.contains("关闭静音") || text.contains("恢复声音");
                    boolean isMute = !isUnmute && (lowText.contains("mute")
                            || lowText.contains("silent") || text.contains("静音") || wantOff);
                    int maxMusic = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int curMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC);

                    if (isMute || isUnmute) {
                        int maxRing = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_RING));
                        int curRing = am.getStreamVolume(AudioManager.STREAM_RING);
                        int maxNotif = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION));
                        int curNotif = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);

                        int targetMusic = isMute ? 0 : Math.max(1, Math.round(maxMusic * 0.5f));
                        int targetRing = isMute ? 0 : Math.max(1, Math.round(maxRing * 0.5f));
                        int targetNotif = isMute ? 0 : Math.max(1, Math.round(maxNotif * 0.5f));

                        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetMusic, 0);
                        boolean ringerBlocked = false;
                        try {
                            am.setStreamVolume(AudioManager.STREAM_RING, targetRing, 0);
                        } catch (SecurityException se) {
                            ringerBlocked = true;
                        }
                        try {
                            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, targetNotif, 0);
                        } catch (SecurityException se) {
                            ringerBlocked = true;
                        }

                        int afterMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                        int afterRing = am.getStreamVolume(AudioManager.STREAM_RING);
                        int afterNotif = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
                        boolean musicOk = (afterMusic == targetMusic) || (targetMusic == curMusic);
                        boolean ringOk = !ringerBlocked && (afterRing == targetRing);
                        boolean notifOk = !ringerBlocked && (afterNotif == targetNotif);

                        if (!musicOk && !ringOk && !notifOk) {
                            return done(t0, "静音操作未生效", "系统限制了当前音量修改，请手动调整音量键，或在" + ProductTruthRegistry.PATH_HEALTH_CHECK + "检查权限。");
                        }
                        StateSnapshotManager.snapshotVolumeStreams(
                                isMute ? "静音前音量" : "取消静音前音量",
                                new int[]{AudioManager.STREAM_MUSIC, AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION},
                                new int[]{curMusic, curRing, curNotif});
                        FeedbackController.pulseSuccess(ctx);
                        if (isMute) {
                            String extra = (ringOk || notifOk) ? "媒体与铃声已关闭" : "媒体音已关闭（铃声受勿扰限制未变动）";
                            return done(t0, "已静音", extra + "（直接说「撤回」即可恢复）");
                        }
                        return done(t0, "已取消静音", "声音已恢复（直接说「撤回」即可恢复）");
                    }

                    int next;
                    Matcher m = NUM_PATTERN.matcher(text);
                    if (m.find()) {
                        int pct = Math.max(0, Math.min(100, Integer.parseInt(m.group(1))));
                        next = Math.round(pct * maxMusic / 100f);
                    } else if (text.contains("小") || text.contains("低") || text.contains("降") || text.contains("减")) {
                        next = Math.max(0, curMusic - Math.max(1, maxMusic / 6));
                    } else {
                        next = Math.min(maxMusic, curMusic + Math.max(1, maxMusic / 6));
                    }
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
                    int after = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    if (next != curMusic && after == curMusic) {
                        return done(t0, "音量未改变", "系统阻止了音量调整，请手动按音量键调整。");
                    }
                    StateSnapshotManager.snapshotStreamVolumeWithValue(AudioManager.STREAM_MUSIC, "媒体音量", curMusic);
                    int pct = Math.round(next * 100f / maxMusic);
                    FeedbackController.pulseSuccess(ctx);
                    return done(t0, "音量已调至 " + pct + "%", "媒体音量已调至 " + next + "/" + maxMusic + "（直接说「撤回」即可恢复）");
                }
            }

            // 11. 勿扰模式（优先系统勿扰控制权限；显式开关校验 + 80ms 延迟双重回读）
            if (tags.contains("DND") && isExplicitDndCommand(text)) {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                DndControlPort port = createAndroidDndPort(ctx, nm);
                int prevZenInt = port.getZenModeInt();
                int prevFilter = nm != null
                        ? port.getCurrentInterruptionFilter()
                        : NotificationManager.INTERRUPTION_FILTER_ALL;

                DndToggleOutcome outcome = executeDndToggle(wantOff, port, DND_VERIFY_DELAY_MS);
                if (!outcome.ok) {
                    return done(t0, outcome.badge, outcome.summary);
                }

                final String restoreZenStr = String.valueOf(prevZenInt);
                final boolean restoreWantOff = (prevZenInt == 0
                        && prevFilter == NotificationManager.INTERRUPTION_FILTER_ALL);
                StateSnapshotManager.push("勿扰模式恢复原状", c -> {
                    NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (m != null && m.isNotificationPolicyAccessGranted()) {
                        m.setInterruptionFilter(prevFilter);
                        return;
                    }
                    if (!PrivilegeSeedManager.putGlobal(c, "zen_mode", restoreZenStr)) {
                        throw new IllegalStateException("缺少勿扰访问权限");
                    }
                    try {
                        Thread.sleep(DND_VERIFY_DELAY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    int curZen = Settings.Global.getInt(c.getContentResolver(), "zen_mode", 0);
                    int curFilter = m != null
                            ? m.getCurrentInterruptionFilter()
                            : NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
                    boolean zenOk = restoreWantOff ? (curZen == 0) : (curZen != 0);
                    boolean filterOk = (curFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                            || (restoreWantOff
                            ? curFilter == NotificationManager.INTERRUPTION_FILTER_ALL
                            : curFilter != NotificationManager.INTERRUPTION_FILTER_ALL);
                    if (!zenOk || !filterOk) {
                        throw new IllegalStateException("缺少勿扰访问权限（系统已回滚勿扰状态）");
                    }
                });
                FeedbackController.pulseSuccess(ctx);
                return done(t0, outcome.badge, outcome.summary);
            }

            // 12. 静默定闹钟 (P0 EXTRA_SKIP_UI=true，显式设定意图 + 否定词护栏)
            if (tags.contains("ALARM") && isExplicitAlarmCommand(text)) {
                Matcher tm = ALARM_TIME_PATTERN.matcher(text);
                if (tm.find()) {
                    int hour = Integer.parseInt(tm.group(1));
                    String minPart = tm.group(2);
                    int minute = "半".equals(minPart) ? 30 : (minPart != null ? Integer.parseInt(minPart) : 0);
                    if ((text.contains("下午") || text.contains("晚上") || text.contains("今晚")) && hour < 12) {
                        hour += 12;
                    } else if ((text.contains("晚上") || text.contains("今晚") || text.contains("午夜") || text.contains("半夜")) && hour == 12) {
                        hour = 0;
                    }
                    if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59) {
                        Intent ai = new Intent(AlarmClock.ACTION_SET_ALARM)
                                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                                .putExtra(AlarmClock.EXTRA_MESSAGE, "ShellMind 闹钟")
                                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(ai);
                        FeedbackController.pulseSuccess(ctx);
                        String fmt = String.format(Locale.ROOT, "%02d:%02d", hour, minute);
                        return done(t0, "闹钟已定 " + fmt, "已直接设定 " + fmt + " 闹钟（免跳时钟界面）");
                    }
                }
            }

            // 13. 静默倒计时（显式启动意图 + 否定词护栏）
            if (tags.contains("TIMER") && isExplicitTimerCommand(text)) {
                Matcher mm = TIMER_MIN_SEC_PATTERN.matcher(text);
                if (mm.find()) {
                    int val = Integer.parseInt(mm.group(1));
                    String unit = mm.group(2);
                    int secs = unit.startsWith("小时") ? val * 3600 : (unit.startsWith("分") ? val * 60 : val);
                    Intent ti = new Intent(AlarmClock.ACTION_SET_TIMER)
                            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                            .putExtra(AlarmClock.EXTRA_MESSAGE, "ShellMind 倒计时")
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(ti);
                    FeedbackController.pulseSuccess(ctx);
                    return done(t0, "倒计时 " + val + unit, "已后台启动 " + val + unit + " 倒计时");
                }
            }

            // 15.5 X 光静态 shortcuts.xml 捷径直达（纯本机已安装应用动态发现，零商业私有深链硬编码）
            if (ConfigManager.isPartEnabled(ctx, "x-ray-portal")) {
                List<String[]> scList = getDynamicShortcutCache(ctx);
                String normInput = text.replaceFirst("^(打开|启动|进入|跳到)", "").trim().toLowerCase(Locale.ROOT);
                for (String[] sc : scList) {
                    String appLabel = sc[0];
                    String scLabel = sc[1];
                    String actionSpec = sc[2];
                    String appLow = appLabel.toLowerCase(Locale.ROOT);
                    String scLow = scLabel.toLowerCase(Locale.ROOT);
                    boolean match = isStaticShortcutMatch(text, normInput, appLow, scLow);
                    if (match && DeviceAssetCard.launchActionSpec(ctx, actionSpec)) {
                        FeedbackController.pulseSuccess(ctx);
                        return done(t0, "应用快捷入口 · " + appLabel + "·" + scLabel,
                                "通过快捷入口直达内部功能 `" + actionSpec + "`");
                    }
                }
            }

            // 16. 秒开本机任意已安装应用（"打开微信" / "启动设置"）
            if ((text.startsWith("打开") || text.startsWith("启动")) && text.length() <= 16) {
                String targetApp = text.substring(2).trim();
                Map.Entry<String, String> hit = resolveAppMatch(DeviceAssetCard.getInstalledAppMap(ctx), targetApp);
                if (hit != null) {
                    Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(hit.getValue());
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(launch);
                        FeedbackController.pulseSuccess(ctx);
                        return done(t0, "已打开 " + hit.getKey(), "已直接启动 `" + hit.getValue() + "`");
                    }
                }
            }
        } catch (Throwable ignored) {}

        return FastResult.miss();
    }

    private static synchronized Map<String, String> getDynamicRouteCache(Context ctx) {
        if (dynamicRouteCache != null) return dynamicRouteCache;
        Map<String, String> map = new HashMap<>();
        try {
            JSONObject root = DeviceAssetCard.ensureLoaded(ctx);
            JSONObject routes = root.optJSONObject("verifiedRoutes");
            if (routes != null) {
                JSONArray names = routes.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String key = names.optString(i, "").trim();
                        JSONObject item = routes.optJSONObject(key);
                        if (!key.isEmpty() && item != null) {
                            String spec = item.optString("actionSpec", "").trim();
                            if (!spec.isEmpty()) map.put(key, spec);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        dynamicRouteCache = map;
        return map;
    }

    private static synchronized List<String[]> getDynamicShortcutCache(Context ctx) {
        if (dynamicShortcutCache != null) return dynamicShortcutCache;
        List<String[]> list = new ArrayList<>();
        try {
            JSONObject root = DeviceAssetCard.ensureLoaded(ctx);
            JSONArray sc = root.optJSONArray("staticShortcuts");
            if (sc != null) {
                for (int i = 0; i < sc.length(); i++) {
                    JSONObject item = sc.optJSONObject(i);
                    if (item == null) continue;
                    String appLabel = item.optString("appLabel", "").trim();
                    String label = item.optString("label", "").trim();
                    String spec = item.optString("actionSpec", "").trim();
                    if (!label.isEmpty() && !spec.isEmpty()) {
                        list.add(new String[]{appLabel, label, spec});
                    }
                }
            }
        } catch (Throwable ignored) {}
        dynamicShortcutCache = list;
        return list;
    }

    static final long DND_VERIFY_DELAY_MS = 80L;

    interface DndControlPort {
        boolean isNotificationPolicyAccessGranted();
        boolean hasWriteSecureSettings();
        int getZenModeInt();
        int getCurrentInterruptionFilter();
        boolean setInterruptionFilter(int filter);
        boolean putGlobalZenMode(String value);
    }

    static final class DndToggleOutcome {
        final boolean ok;
        final boolean usedPolicyApi;
        final boolean rolledBackBySystem;
        final String badge;
        final String summary;

        DndToggleOutcome(boolean ok, boolean usedPolicyApi, boolean rolledBackBySystem, String badge, String summary) {
            this.ok = ok;
            this.usedPolicyApi = usedPolicyApi;
            this.rolledBackBySystem = rolledBackBySystem;
            this.badge = badge != null ? badge : "";
            this.summary = summary != null ? summary : "";
        }
    }

    private static DndControlPort createAndroidDndPort(final Context ctx, final NotificationManager nm) {
        return new DndControlPort() {
            @Override
            public boolean isNotificationPolicyAccessGranted() {
                try {
                    return nm != null && nm.isNotificationPolicyAccessGranted();
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override
            public boolean hasWriteSecureSettings() {
                return PrivilegeSeedManager.hasWriteSecureSettings(ctx);
            }

            @Override
            public int getZenModeInt() {
                try {
                    return Settings.Global.getInt(ctx.getContentResolver(), "zen_mode", 0);
                } catch (Throwable ignored) {
                    return 0;
                }
            }

            @Override
            public int getCurrentInterruptionFilter() {
                try {
                    return nm != null
                            ? nm.getCurrentInterruptionFilter()
                            : NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
                } catch (Throwable ignored) {
                    return NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
                }
            }

            @Override
            public boolean setInterruptionFilter(int filter) {
                if (nm == null) return false;
                try {
                    nm.setInterruptionFilter(filter);
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override
            public boolean putGlobalZenMode(String value) {
                return PrivilegeSeedManager.putGlobal(ctx, "zen_mode", value);
            }
        };
    }

    static DndToggleOutcome executeDndToggle(boolean wantOff, DndControlPort port, long verifyDelayMs) {
        if (port == null) {
            return new DndToggleOutcome(false, false, false, "需开启勿扰控制权限",
                    "无法访问系统勿扰服务，请前往系统「勿扰访问权限」授权后再试。");
        }
        String targetZen = wantOff ? "0" : "1";
        int targetFilter = wantOff
                ? NotificationManager.INTERRUPTION_FILTER_ALL
                : NotificationManager.INTERRUPTION_FILTER_PRIORITY;

        // 1. 优先检查系统「勿扰访问权限」
        if (port.isNotificationPolicyAccessGranted()) {
            boolean applied = port.setInterruptionFilter(targetFilter);
            if (applied) {
                int afterFilter = port.getCurrentInterruptionFilter();
                int afterZen = port.getZenModeInt();
                boolean filterOk = wantOff
                        ? afterFilter == NotificationManager.INTERRUPTION_FILTER_ALL
                        : (afterFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                        && afterFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN);
                boolean zenOk = wantOff ? (afterZen == 0) : (afterZen != 0);
                if (filterOk || zenOk) {
                    return new DndToggleOutcome(true, true, false,
                            "勿扰" + (wantOff ? "已关" : "已开"),
                            "已静默切换系统勿扰状态（直接说「撤回」即可恢复）");
                }
            }
        }

        // 2. 未获系统勿扰控制权限时，若尝试通过 WRITE_SECURE_SETTINGS 写 zen_mode，
        // 必须延迟 ~80ms 再回读 zen_mode 与 interruptionFilter 双重校验，防止 Android 14 回滚导致假成功
        if (!port.hasWriteSecureSettings()) {
            return new DndToggleOutcome(false, false, false,
                    "需开启勿扰控制权限",
                    "尚未授予「勿扰访问权限」，勿扰状态未改变。请前往系统「勿扰访问权限」，或打开" + ProductTruthRegistry.PATH_HEALTH_CHECK + "开启后再试。");
        }

        boolean zenPutOk = port.putGlobalZenMode(targetZen);
        if (!zenPutOk) {
            return new DndToggleOutcome(false, false, false,
                    "需开启勿扰控制权限",
                    "尚未授予「勿扰访问权限」，勿扰状态未改变。请前往系统「勿扰访问权限」，或打开" + ProductTruthRegistry.PATH_HEALTH_CHECK + "开启后再试。");
        }

        if (verifyDelayMs > 0L) {
            try {
                Thread.sleep(verifyDelayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        int afterZen = port.getZenModeInt();
        int afterFilter = port.getCurrentInterruptionFilter();
        boolean zenMatches = wantOff ? (afterZen == 0) : (afterZen != 0);
        boolean filterMatches = (afterFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                || (wantOff
                ? afterFilter == NotificationManager.INTERRUPTION_FILTER_ALL
                : afterFilter != NotificationManager.INTERRUPTION_FILTER_ALL);

        if (!zenMatches || !filterMatches) {
            return new DndToggleOutcome(false, false, true,
                    "需开启勿扰控制权限",
                    "未获系统「勿扰访问权限」，勿扰切换已被 Android 系统自动回滚（当前仍未生效）。请前往系统「勿扰访问权限」为 ShellMind 授权后再试。");
        }

        return new DndToggleOutcome(true, false, false,
                "勿扰" + (wantOff ? "已关" : "已开"),
                "已静默切换系统勿扰状态（直接说「撤回」即可恢复）");
    }

    private static FastResult done(long startNano, String badge, String detail) {
        long micros = Math.max(1, (System.nanoTime() - startNano) / 1000L);
        return new FastResult(true, badge, detail, micros);
    }
}
