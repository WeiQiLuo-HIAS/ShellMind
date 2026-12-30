package io.github.shellmind;

import java.util.Locale;

/**
 * 手机端产品真相单一事实源（Single Source of Truth，v4.2.7+）：
 * 统一维护当前版本的真实界面入口、后台副屏与加密自更新运行机理、工具中文展示名以及已废弃旧入口/旧黑话黑名单。
 * MainActivity、SelfExplainGuide、AiRouterClient、FeatureActionCatalog、ShellMindDoctor、
 * CommandCoordinator、FastNluEngine、公开文档与防漂移单测全部以本类为准，消除多处手写文案各自漂移的空间。
 */
public final class ProductTruthRegistry {

    private ProductTruthRegistry() {}

    // ===== 1. 当前版本真实界面控件名（必须与各 Activity / Dialog 源码严格一致） =====
    // 1.1 MainActivity 主界面与设置项
    public static final String SETTINGS_MODEL_KEY = "手机独立模型与密钥";
    public static final String SETTINGS_MY_PC = "我的电脑";
    public static final String SETTINGS_BG_DISPLAY = "后台副屏与无线调试";
    public static final String SETTINGS_PRIVACY_STEALTH = "隐私与隐身";
    public static final String SETTINGS_ABOUT_UPDATE = "关于与更新";
    public static final String SETTINGS_DEV_OPTIONS = "开发者选项";
    public static final String SETTINGS_MORE = "更多设置";
    public static final String SETTINGS_HEALTH_CHECK = "设备状态体检";
    public static final String SETTINGS_DIAGNOSTICS = "运行诊断日志";
    public static final String PLUS_DESKTOP_FILES = "电脑文件";
    public static final String TOP_SWITCH_HELPER = "切换助手";
    public static final String BTN_PAIR_OR_SWITCH_PC = "配对 / 换电脑";
    public static final String BTN_REMOVE_LOCAL_KEY = "移除本机密钥";
    public static final String BTN_SWITCH_LOCAL_MODEL = "换模型 / 改密钥";
    public static final String BTN_PROJECT_ROOM = "项目群聊";
    public static final String BTN_REMOTE_CODEX = "远程 Codex 对话";
    public static final String BTN_CHECK_RELEASE_UPDATE = "检查正式版更新";
    public static final String BTN_CHECK_PAIRED_UPDATE = "从配对电脑接收测试包";

    // 1.2 底部 3-Tab 主导航与单一主画布跨端会话控件（MobileRedesignViews.java / RemoteConversationPane.java）
    public static final String NAV_TAB_MESSAGES = "消息";
    public static final String NAV_TAB_ASSISTANT = NAV_TAB_MESSAGES;
    public static final String NAV_TAB_ROOMS = NAV_TAB_MESSAGES;
    public static final String NAV_TAB_TOOLBOX = "百宝箱";
    public static final String NAV_TAB_ME = "我的";
    public static final String TAB_CODEX = "Codex";
    public static final String TAB_ANTIGRAVITY = "反重力";
    public static final String TAB_DSH = "DSH";
    public static final String TAB_ALL_ROOM = "总群";
    public static final String TAB_PROJECT_ROOM = "项目群";
    public static final String TAB_REPORTS = "汇报";
    public static final String PANE_BTN_SESSIONS = "会话";
    public static final String PANE_BTN_ATTACH = "资料";
    public static final String PANE_BTN_REPLIES = "回信";
    public static final String PANE_BTN_RECEIPTS = "回执";

    // 1.3 电脑汇报页（DesktopReportActivity.java）
    public static final String REPORT_PAGE_TITLE = "电脑汇报";
    public static final String REPORT_BTN_CHECK_UPDATE = "检查更新";
    public static final String REPORT_BTN_BACK_TO_SESSION = "回到原会话";

    // 1.4 项目群聊页（ProjectRoomDialog.java）
    public static final String ROOM_BTN_INVITE = "邀请会话";
    public static final String ROOM_BTN_PICK_TARGETS = "选择收件人";
    public static final String ROOM_ACTION_QUOTE = "引用回复";

    // 1.5 离开聊天页正式回信收件箱（TurnReplyActivity.java）
    public static final String REPLY_INBOX_TITLE = "原会话回信";
    public static final String REPLY_BTN_ONLY_CHECK = "只查原件";
    public static final String REPLY_BTN_OPEN_SESSION = "进入原会话";

    // ===== 2. 面向新手与 Agent 的标准路径描述 =====
    public static final String PATH_MODEL_KEY =
            "左侧抽屉 → 底部「设置」→「" + SETTINGS_MODEL_KEY + "」";
    public static final String PATH_MY_PC =
            "左侧抽屉 → 底部「设置」→「" + SETTINGS_MY_PC + "」（或点顶部当前助手名 →「" + BTN_PAIR_OR_SWITCH_PC + "」）";
    public static final String PATH_BG_DISPLAY =
            "左侧抽屉 → 底部「设置」→「" + SETTINGS_BG_DISPLAY + "」";
    public static final String PATH_PRIVACY_STEALTH =
            "左侧抽屉 → 底部「设置」→「" + SETTINGS_PRIVACY_STEALTH + "」";
    public static final String PATH_ABOUT_UPDATE =
            "「我的」或左侧抽屉 →「设置」→「" + SETTINGS_ABOUT_UPDATE + "」→「" + BTN_CHECK_RELEASE_UPDATE
                    + "」（开启「" + SETTINGS_DEV_OPTIONS + "」后可解锁「" + BTN_CHECK_PAIRED_UPDATE + "」）";
    public static final String PATH_HEALTH_CHECK =
            "左侧抽屉 → 底部「设置」→「" + SETTINGS_MORE + "」→「" + SETTINGS_HEALTH_CHECK + "」";
    public static final String PATH_DESKTOP_FILES =
            "主界面左下角「+」→「" + PLUS_DESKTOP_FILES + "」";
    public static final String PATH_DESKTOP_REPORTS =
            "底部「" + NAV_TAB_TOOLBOX + "」→「" + REPORT_PAGE_TITLE + "」（进入后可点顶栏「" + REPORT_BTN_CHECK_UPDATE + "」）";
    public static final String PATH_PROJECT_ROOM =
            "底部「" + NAV_TAB_MESSAGES + "」统一消息列表（筛选「群聊」进入「" + TAB_ALL_ROOM + "」与「" + TAB_PROJECT_ROOM + "」，或聊天内点顶栏标题 1 步互切，也可点「" + TOP_SWITCH_HELPER + "」→「" + BTN_PROJECT_ROOM + "」）";
    public static final String PATH_CROSS_HOST_HISTORY =
            "底部「" + NAV_TAB_MESSAGES + "」统一消息列表（按「" + TAB_ANTIGRAVITY + "」「" + TAB_CODEX + "」「" + TAB_DSH + "」筛选或聊天内点顶栏标题 1 步互切，点「" + TOP_SWITCH_HELPER + "」可切换手机模型或电脑在线助手）";
    public static final String PATH_TURN_REPLIES =
            "底部「" + NAV_TAB_MESSAGES + "」或底部「" + NAV_TAB_TOOLBOX + "」打开「" + REPLY_INBOX_TITLE + "」（也可在「" + TAB_CODEX + " / " + TAB_ANTIGRAVITY + " / " + TAB_DSH + "」原会话左侧「" + PANE_BTN_SESSIONS + "」抽屉底部点「" + PANE_BTN_REPLIES + "」）";
    public static final String PATH_SESSION_ATTACHMENTS =
            "在「" + TAB_CODEX + " / " + TAB_ANTIGRAVITY + " / " + TAB_DSH + "」原会话输入框左侧点「" + PANE_BTN_ATTACH + "」直传图片、PDF 或文本（一次最多 8 份）";

    // ===== 3. 后台副屏与加密推送自更新真实运行机理（禁止模型误导“必须一直连 Wi-Fi”或虚构更新流程） =====
    public static final String BG_RUNTIME_TRUTH_READY =
            "后台副屏服务已在本机运行，拔掉数据线或断开 Wi-Fi 切纯 4G/5G 流量均正常可用，无需一直连着 Wi-Fi；"
                    + "仅在重启手机、被系统清理或主动开启隐私隐身停掉服务后，若想不插电脑重新唤醒，才需临时连任意 Wi-Fi 点一键免码唤醒（或插数据线、用本机端口完成一次授信）。";

    public static final String BG_RUNTIME_TRUTH_NOT_READY =
            "后台副屏当前尚未启动。若纯手机通过无线调试首次配对或重启后重新唤醒，需要临时连一下任意 Wi-Fi、开启开发者选项并允许通知权限；"
                    + "启动成功后即可断开 Wi-Fi，拔掉数据线或切 4G/5G 照常运行。若身边有电脑，也可插数据线或经本机端口一次授信直接唤醒，连 Wi-Fi 都不需要。";

    public static final String PAIRED_UPDATE_TRUTH =
            "常规用户可在「" + SETTINGS_ABOUT_UPDATE + "」点「" + BTN_CHECK_RELEASE_UPDATE
                    + "」，核对 SHA-256 后经系统安装页无损覆盖升级；开启「" + SETTINGS_DEV_OPTIONS
                    + "」后，也可通过已配对电脑的端到端加密通道接收测试包（公网不开放额外调试端口），"
                    + "安装前强制核对完整性、同包名同证书签名和版本递增，本机后台副屏服务在线时优先静默覆盖并自动重开新版，"
                    + "服务离线或受系统安全开关限制时平滑切至系统安装页确认一次，全程保留聊天记录、密钥与电脑配对。";

    public static final String PAIRED_UPDATE_TECH_TRUTH =
            "双分轨无损覆盖更新：常规用户默认在「" + SETTINGS_ABOUT_UPDATE + "」走「" + BTN_CHECK_RELEASE_UPDATE
                    + "」（SHA-256 校验 + 系统安装器）；开启「" + SETTINGS_DEV_OPTIONS
                    + "」后解锁已配对电脑端到端加密推送同签开发包（仅认原配对电脑，SHA-256 + 同证书签名 + 版本码递增三重硬校验），"
                    + "sm_shz_hub 在线时优先走独立脱离子进程静默覆盖安装并自动拉起新版 MainActivity，"
                    + "离线或 ROM 拦截时自动平滑降级为系统安装页一次确认（Android 12+ 优先 PackageInstaller 会话），全程保留全部数据与配对凭据。";

    // ===== 4. 必须真实存在于对应界面源码中的核心锚点（供防漂移单测自动反向校验） =====
    public static final String[] REQUIRED_MAIN_UI_ANCHORS = {
            SETTINGS_MODEL_KEY,
            SETTINGS_MY_PC,
            SETTINGS_BG_DISPLAY,
            SETTINGS_PRIVACY_STEALTH,
            SETTINGS_ABOUT_UPDATE,
            SETTINGS_DEV_OPTIONS,
            SETTINGS_MORE,
            SETTINGS_HEALTH_CHECK,
            PLUS_DESKTOP_FILES,
            TOP_SWITCH_HELPER,
            BTN_REMOVE_LOCAL_KEY,
            BTN_SWITCH_LOCAL_MODEL,
            BTN_PROJECT_ROOM,
            BTN_REMOTE_CODEX,
            BTN_CHECK_RELEASE_UPDATE,
            BTN_CHECK_PAIRED_UPDATE
    };

    public static final String[] REQUIRED_REPORT_UI_ANCHORS = {
            REPORT_PAGE_TITLE,
            REPORT_BTN_CHECK_UPDATE,
            REPORT_BTN_BACK_TO_SESSION
    };

    public static final String[] REQUIRED_ROOM_UI_ANCHORS = {
            ROOM_BTN_INVITE,
            ROOM_BTN_PICK_TARGETS,
            ROOM_ACTION_QUOTE
    };

    public static final String[] REQUIRED_REPLY_UI_ANCHORS = {
            REPLY_INBOX_TITLE,
            REPLY_BTN_ONLY_CHECK,
            REPLY_BTN_OPEN_SESSION
    };

    public static final String[] REQUIRED_PANE_UI_ANCHORS = {
            TAB_CODEX,
            TAB_ANTIGRAVITY,
            TAB_DSH,
            TAB_ALL_ROOM,
            TAB_PROJECT_ROOM,
            TAB_REPORTS,
            PANE_BTN_SESSIONS,
            PANE_BTN_ATTACH,
            PANE_BTN_REPLIES,
            PANE_BTN_RECEIPTS
    };

    // ===== 5. 已废弃的旧入口与旧黑话黑名单（禁止再出现在面向用户或 Agent 的引导、回执、资源和公开说明中） =====
    public static final String[] DEPRECATED_USER_FACING_TERMS = {
            "进阶选项",
            "防检测隐身模式",
            "防检测隐身",
            "设置」→「连接电脑",
            "设置 -> 连接电脑",
            "设置 → 连接电脑",
            "打开远程页",
            "快捷操作与后台权限",
            "素机净空",
            "永久过户火种",
            "需先连上 Wi-Fi",
            "2 行 × 3 列",
            "ShellMind-v3.4.0",
            "ShellMind-v3.3.0"
    };

    // ===== 6. 用户可见工具胶囊纯中文展示名（避免聊天页直接露出英文参数） =====
    public static String humanizeControlAction(String rawAction) {
        String a = rawAction == null ? "" : rawAction.trim().toLowerCase(Locale.ROOT);
        switch (a) {
            case "":
            case "inspect_capabilities":
                return "查看设备与连接状态";
            case "discover_engines":
                return "搜索附近电脑";
            case "connect_host":
                return "连接电脑";
            case "switch_agent_host":
                return "切换电脑助手";
            case "revive_bg_display":
                return "唤醒后台副屏";
            default:
                return "设备状态操作";
        }
    }

    public static String humanizeHubAction(String rawAction) {
        String a = rawAction == null ? "" : rawAction.trim().toLowerCase(Locale.ROOT);
        switch (a) {
            case "":
            case "status":
                return "检查本地后台服务状态";
            case "boot_cmd":
                return "生成服务启动命令";
            case "allow_client":
                return "加入本地高权限白名单";
            case "revoke_client":
                return "移除本地高权限白名单";
            default:
                return "本地后台服务管理";
        }
    }
}
