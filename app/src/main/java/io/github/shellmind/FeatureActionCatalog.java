package io.github.shellmind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 本机功能直达目录（纯 JVM 可单测，零 API Key 依赖）：
 * 1. 供左侧抽屉顶部搜索框实时匹配高频与低频功能入口；
 * 2. 供聊天框自然语言短指令在离线/零密钥状态下直接弹出对应设置或功能按钮，避免减法后用户找不到入口。
 */
public final class FeatureActionCatalog {

    public static final String ACTION_MODEL_KEY = "model_key";
    public static final String ACTION_PAIR_PC = "pair_pc";
    public static final String ACTION_DESKTOP_REPORTS = "desktop_reports";
    public static final String ACTION_PROJECT_ROOM = "project_room";
    public static final String ACTION_MULTI_BRAIN_TOPIC = "multi_brain_topic";
    public static final String ACTION_APP_UPDATE = "app_update";
    public static final String ACTION_TURN_REPLIES = "turn_replies";
    public static final String ACTION_PC_FILES = "pc_files";
    public static final String ACTION_PC_CONTROL = "pc_control";
    public static final String ACTION_REMOTE_RELAY = "remote_relay";
    public static final String ACTION_BG_DISPLAY = "bg_display";
    public static final String ACTION_STEALTH = "stealth";
    public static final String ACTION_OFFLINE_OCR = "offline_ocr";
    public static final String ACTION_DIAGNOSTICS = "diagnostics";
    public static final String ACTION_TOOLBOX = "toolbox";
    public static final String ACTION_TASKS_SCHEDULE = "tasks_schedule";

    public static final class ActionEntry {
        public final String id;
        public final String title;
        public final String subtitle;
        public final List<String> keywords;
        public final List<String> directPhrases;

        ActionEntry(String id, String title, String subtitle, String[] keywords, String[] directPhrases) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.keywords = Collections.unmodifiableList(Arrays.asList(keywords));
            this.directPhrases = Collections.unmodifiableList(Arrays.asList(directPhrases));
        }
    }

    private static final List<ActionEntry> ENTRIES = Collections.unmodifiableList(Arrays.asList(
            new ActionEntry(
                    ACTION_MODEL_KEY,
                    ProductTruthRegistry.SETTINGS_MODEL_KEY,
                    "配置 DeepSeek / Gemini 等独立模型，不连电脑随时聊",
                    new String[]{"密钥", "api", "key", "deepseek", "gemini", "豆包", "通义", "硅基", "模型", "换模型", "额度", "充值"},
                    new String[]{"配密钥", "填密钥", "改密钥", "换模型", "配置模型", "api key", "deepseek密钥", "手机模型", "领免费额度"}
            ),
            new ActionEntry(
                    ACTION_PAIR_PC,
                    ProductTruthRegistry.SETTINGS_MY_PC,
                    "扫码、6 位码、数据线、局域网或加密链接连接电脑",
                    new String[]{"连电脑", "连接电脑", "配对", "电脑", "6位码", "六位码", "扫码", "usb", "局域网", "换电脑"},
                    new String[]{"连电脑", "连接电脑", "配对电脑", "连上电脑", "换电脑", "怎么连电脑", "绑定电脑"}
            ),
            new ActionEntry(
                    ACTION_DESKTOP_REPORTS,
                    ProductTruthRegistry.REPORT_PAGE_TITLE,
                    "查看电脑发来的汇报、回到原会话或查收附带的更新卡片",
                    new String[]{"汇报", "电脑汇报", "日报", "进展汇报", "推送汇报", "汇报列表"},
                    new String[]{"打开电脑汇报", "看电脑汇报", "查看电脑汇报", "电脑汇报", "看汇报"}
            ),
            new ActionEntry(
                    ACTION_PROJECT_ROOM,
                    ProductTruthRegistry.BTN_PROJECT_ROOM,
                    "打开总群或项目群，邀请会话、定向发送并点成员直跳原会话",
                    new String[]{"群聊", "项目群", "项目群聊", "总群", "拉群", "邀请会话", "群消息"},
                    new String[]{"打开项目群聊", "打开项目群", "打开总群", "项目群聊", "看群聊", "进项目群"}
            ),
            new ActionEntry(
                    ACTION_MULTI_BRAIN_TOPIC,
                    "拉群一起讨论",
                    "拉几位助手一起讨论或匿名讨论一个话题",
                    new String[]{"群聊讨论", "拉群讨论", "多脑", "多脑讨论", "自由议题", "发起议题", "匿名讨论", "自由帖", "盲评", "几个脑子", "多模型讨论", "话题讨论"},
                    new String[]{"拉群讨论", "群聊讨论", "多脑讨论", "发起议题", "发起自由议题", "匿名讨论", "匿名讨论一下", "开个自由帖", "多找几个脑子想想", "找几个脑子想想", "叫几个ai一起讨论"}
            ),
            new ActionEntry(
                    ACTION_APP_UPDATE,
                    ProductTruthRegistry.REPORT_BTN_CHECK_UPDATE,
                    "检查新版并安全升级，聊天记录和配置都会保留；开启开发者选项后可从电脑安装测试版",
                    new String[]{"更新", "检查更新", "自更新", "升级", "新版", "覆盖更新", "远程更新", "开发者"},
                    new String[]{"检查更新", "检查新版", "更新软件", "升级版本", "电脑推送更新", "远程更新", "开发者选项"}
            ),
            new ActionEntry(
                    ACTION_TURN_REPLIES,
                    "离线回复",
                    "查看离开聊天页后电脑发回的离线回复，不会重复发送",
                    new String[]{"离线回复", "回信", "原会话回信", "正式回信", "查收回复", "收件箱", "回执"},
                    new String[]{"打开离线回复", "看离线回复", "打开原会话回信", "看原会话回信", "查收正式回信", "原会话回信", "查看回信"}
            ),
            new ActionEntry(
                    ACTION_PC_FILES,
                    ProductTruthRegistry.PLUS_DESKTOP_FILES,
                    "直接查看电脑里最近的图片、PDF 和文档，自动离线缓存最近 15 份",
                    new String[]{"文件", "电脑文件", "pdf", "图片", "文档", "表格", "传文件", "看文件", "下载"},
                    new String[]{"打开电脑文件", "看电脑文件", "查看电脑文件", "电脑里的文件", "看pdf", "电脑文件"}
            ),
            new ActionEntry(
                    ACTION_PC_CONTROL,
                    "电脑控制（急停 / 撤回）",
                    "停住电脑任务、恢复执行或撤回上一步改动",
                    new String[]{"急停", "停止", "暂停", "撤回", "回滚", "操控", "控制电脑", "电脑控制", "同步对话"},
                    new String[]{"急停电脑", "停住电脑", "撤回电脑改动", "撤回上一步", "打开电脑控制", "电脑控制"}
            ),
            new ActionEntry(
                    ACTION_REMOTE_RELAY,
                    "自定义远程地址",
                    "配置个人服务器或远程地址，出门用移动网络加密直连电脑",
                    new String[]{"远程地址", "中转", "公网", "远程", "frp", "服务器", "4g", "5g", "出门", "外出", "tailscale", "ipv6"},
                    new String[]{"配公网中转", "配置远程中转", "远程中转", "自定义中转", "出门连电脑", "公网中转", "自定义远程地址"}
            ),
            new ActionEntry(
                    ACTION_BG_DISPLAY,
                    "后台小窗与无线调试",
                    "开启后台小窗，开启后拔线或用流量都能照常运行",
                    new String[]{"后台小窗", "小窗", "副屏", "后台", "无线调试", "操作手机", "帮我操作", "查软件", "shizuku"},
                    new String[]{"打开后台小窗", "开启后台小窗", "打开后台副屏", "开启后台副屏", "无线调试", "帮我操作手机", "后台副屏"}
            ),
            new ActionEntry(
                    ACTION_STEALTH,
                    "隐私隐身",
                    "一键隐藏入口与悬浮球，或打开银行与游戏时自动隐身",
                    new String[]{"隐身", "隐私", "隐私隐身", "银行", "游戏", "隐藏", "悬浮球", "边缘"},
                    new String[]{"打开隐身", "一键隐身", "隐私隐身", "隐私与隐身", "自动隐身", "关闭隐身", "退出隐身"}
            ),
            new ActionEntry(
                    ACTION_OFFLINE_OCR,
                    "拍照识字",
                    "无需联网和 API 密钥，拍照直接提取纸面或屏幕文字",
                    new String[]{"识字", "ocr", "拍照", "扫描", "提取文字", "拍图", "转文字"},
                    new String[]{"拍照识字", "离线识字", "扫描文字", "提取文字", "帮我识字"}
            ),
            new ActionEntry(
                    ACTION_DIAGNOSTICS,
                    ProductTruthRegistry.SETTINGS_HEALTH_CHECK + "与运行日志",
                    "查看权限准备度、导出恢复记忆或排查问题日志",
                    new String[]{"体检", "日志", "诊断", "备份", "换机", "导出", "恢复", "版本"},
                    new String[]{"设备体检", "设备状态体检", "运行日志", "诊断日志", "记忆备份", "换机备份"}
            ),
            new ActionEntry(
                    ACTION_TOOLBOX,
                    "快捷百宝箱",
                    "不退出当前对话，直接呼出定时任务、电脑汇报、文件、悬浮球等全部工具",
                    new String[]{"百宝箱", "工具箱", "面板", "任务面板", "悬浮球", "快捷语", "常用工具"},
                    new String[]{"打开百宝箱", "快捷百宝箱", "打开工具箱", "常用工具"}
            ),
            new ActionEntry(
                    ACTION_TASKS_SCHEDULE,
                    "任务与定时提醒",
                    "查看通知摘要、日程待办与定时任务面板",
                    new String[]{"任务", "任务面板", "任务看板", "定时", "定时任务", "提醒", "日程", "通知摘要"},
                    new String[]{"打开任务面板", "任务面板", "定时任务", "打开通知摘要", "看定时任务"}
            )
    ));

    private FeatureActionCatalog() {}

    public static List<ActionEntry> allEntries() {
        return ENTRIES;
    }

    /**
     * 抽屉顶部搜索框匹配：优先返回标题精确/子串命中条目，其次返回副标题与关键词命中条目，最多返回 limit 条。
     */
    public static List<ActionEntry> searchForDrawer(String rawQuery, int limit) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return Collections.emptyList();
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, limit);
        List<ActionEntry> titleHits = new ArrayList<>();
        List<ActionEntry> secondaryHits = new ArrayList<>();
        for (ActionEntry e : ENTRIES) {
            if (e.title.toLowerCase(Locale.ROOT).contains(q)) {
                titleHits.add(e);
            } else if (matchesSecondary(e, q)) {
                secondaryHits.add(e);
            }
        }
        List<ActionEntry> out = new ArrayList<>(Math.min(max, titleHits.size() + secondaryHits.size()));
        for (ActionEntry e : titleHits) {
            out.add(e);
            if (out.size() >= max) return out;
        }
        for (ActionEntry e : secondaryHits) {
            out.add(e);
            if (out.size() >= max) return out;
        }
        return out;
    }

    private static boolean matchesSecondary(ActionEntry e, String q) {
        if (e.subtitle.toLowerCase(Locale.ROOT).contains(q)) return true;
        for (String kw : e.keywords) {
            if (kw.toLowerCase(Locale.ROOT).contains(q) || q.contains(kw.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 聊天框自然语言短指令直达判定（仅命中明确的“找入口/打开某功能”短句，不误拦普通长对话）。
     */
    public static ActionEntry matchDirectIntent(String rawText) {
        if (rawText == null) return null;
        String clean = rawText.trim().toLowerCase(Locale.ROOT)
                .replace(" ", "")
                .replace("？", "")
                .replace("?", "")
                .replace("。", "")
                .replace("！", "")
                .replace("!", "");
        if (clean.isEmpty() || clean.length() > 26) return null;

        // 1. 强意图短语精准命中
        for (ActionEntry e : ENTRIES) {
            for (String p : e.directPhrases) {
                String np = p.toLowerCase(Locale.ROOT).replace(" ", "");
                if (clean.equals(np) || clean.contains(np)) {
                    return e;
                }
            }
        }

        // 2. 带有明确操作引导前缀（打开/设置/配置/怎么/我要/帮我/去/找）+ 关键词命中
        boolean hasOpenIntent = clean.startsWith("打开") || clean.startsWith("进入")
                || clean.startsWith("设置") || clean.startsWith("配置")
                || clean.startsWith("怎么") || clean.startsWith("如何")
                || clean.startsWith("我要") || clean.startsWith("我想")
                || clean.startsWith("去") || clean.startsWith("找")
                || clean.contains("在哪") || clean.contains("入口");
        if (!hasOpenIntent) return null;

        for (ActionEntry e : ENTRIES) {
            for (String kw : e.keywords) {
                String nkw = kw.toLowerCase(Locale.ROOT).replace(" ", "");
                if (nkw.length() >= 2 && clean.contains(nkw)) {
                    return e;
                }
            }
        }
        return null;
    }
}
