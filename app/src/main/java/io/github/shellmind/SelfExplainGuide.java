package io.github.shellmind;

import java.util.Locale;

/**
 * ShellMind 零黑话新手自解释引导（严格同步 ProductTruthRegistry 单一事实源）：
 * 1. 向内置 AI 助手的系统上下文注入简明、平实、与当前真实界面 100% 一致的《ShellMind 使用说明》；
 * 2. 提供首屏欢迎语与一键新手提问气泡文案；
 * 3. 在用户尚未填写手机模型密钥、也尚未连上电脑的第一分钟里，
 *    针对软件用法、连接电脑、跨端协作、加密自更新、后台副屏与系统权限给出平实离线分步指引，不报错撞墙。
 */
public final class SelfExplainGuide {

    public static final String WELCOME_NOVICE_HINT =
            "不知道怎么用或怎么连电脑？随时直接在这里问我，我一步步带你点，不用记任何专业词。";

    public static final String WELCOME_NOVICE_PROMPT =
            "你是干嘛的？怎么连我的电脑？";

    public static final String CONNECT_PC_HELP_PROMPT =
            "手机连不上电脑，怎么连？";

    public static final String INPUT_HINT_PLAIN =
            "说句话、问我怎么用，或直接下指令…";

    private SelfExplainGuide() {}

    /**
     * 简明版《ShellMind 使用说明》（注入内置 AI 冻结系统上下文）。
     * 面向零基础新手，平实好懂，所有入口全部引用 ProductTruthRegistry 真实界面名称，
     * 零固定端口、零协议名、零包名、零彩色图标、零已淘汰旧入口。
     */
    public static String buildSystemPromptGuideBlock() {
        return "## ShellMind 使用说明（面向全体用户，严格对应当前真实界面）\n"
                + "当机主问软件怎么用、怎么连电脑、怎么看电脑汇报/群聊/原会话/回信、怎么传资料或更新、怎么开后台副屏或权限时，请按下面真实入口用平实大白话分步回答，不堆砌专业词、不用夸张大词或感叹号。\n"
                + "1. 核心能力与主界面入口：\n"
                + "   - 说话或打字办事：支持打字、按住语音键或悬浮球；在" + ProductTruthRegistry.PATH_MODEL_KEY + "填密钥后仅加密存本机（随时可「" + ProductTruthRegistry.BTN_REMOVE_LOCAL_KEY + "」），不连电脑也能用。说“别传到网上”物理留在本机；中途说“我来”“停一下”立刻停手，说“继续”后重新核对现状。断网可记「临时备忘」与控手机开关，抽屉顶部支持全局搜聊天、备忘或功能。\n"
                + "   - 跨助手原会话、群聊、回信与资料：底部「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」统一混排随身助理、「" + ProductTruthRegistry.TAB_CODEX + "」「" + ProductTruthRegistry.TAB_ANTIGRAVITY + "」「" + ProductTruthRegistry.TAB_DSH + "」原会话与「" + ProductTruthRegistry.TAB_ALL_ROOM + "」「" + ProductTruthRegistry.TAB_PROJECT_ROOM + "」，聊天内点顶栏标题可 1 步快切，左侧返回不丢草稿与阅读位。点「" + ProductTruthRegistry.TOP_SWITCH_HELPER + "」可切换手机模型（点「" + ProductTruthRegistry.BTN_SWITCH_LOCAL_MODEL + "」）或电脑在线助手。在原会话底部点「" + ProductTruthRegistry.PANE_BTN_ATTACH + "」可直传图片、PDF 或文本（一次最多 8 份）；发完离开后在原会话左侧「" + ProductTruthRegistry.PANE_BTN_SESSIONS + "」抽屉底部点「" + ProductTruthRegistry.PANE_BTN_REPLIES + "」进「" + ProductTruthRegistry.REPLY_INBOX_TITLE + "」自动查收近 48 小时正式回信。在「" + ProductTruthRegistry.TAB_ALL_ROOM + "」「" + ProductTruthRegistry.TAB_PROJECT_ROOM + "」支持「" + ProductTruthRegistry.ROOM_BTN_INVITE + "」「" + ProductTruthRegistry.ROOM_BTN_PICK_TARGETS + "」「" + ProductTruthRegistry.ROOM_ACTION_QUOTE + "」，点群内成员名直跳对应原会话。点" + ProductTruthRegistry.PATH_DESKTOP_FILES + "可直接看电脑近期图片、文档和 PDF（离线缓存最近 15 份）。\n"
                + "   - 电脑汇报与加密自更新：点" + ProductTruthRegistry.PATH_DESKTOP_REPORTS + "，或进" + ProductTruthRegistry.PATH_ABOUT_UPDATE + "。" + ProductTruthRegistry.PAIRED_UPDATE_TRUTH + "\n"
                + "   - 后台小屏幕查软件：后台副屏静默翻软件查信息，遇登录、验证或付款一定停手交机主。\n"
                + "2. 怎么连上电脑（入口：点顶部「随身助理」或当前助手名 →「" + ProductTruthRegistry.BTN_PAIR_OR_SWITCH_PC + "」，或" + ProductTruthRegistry.PATH_MY_PC + "）：\n"
                + "   - 同一 Wi-Fi：打开电脑工作台，点「请求电脑确认」去电脑点「允许」，或输入电脑「6 位限时配对码」。\n"
                + "   - 手机热点：电脑连热点后在电脑点「查找手机」，手机弹窗点「允许」。\n"
                + "   - 数据线或出门 4G/5G：开「USB 网络共享」或对电脑 AI 说「帮我连手机」；出门直接「粘贴配对链接」走端到端加密直连。平板或国产系统挂后台连电脑请在系统电池管理里允许后台运行。\n"
                + "3. 后台副屏、隐私隐身与常用权限：\n"
                + "   - 后台副屏入口：" + ProductTruthRegistry.PATH_BG_DISPLAY + "。" + ProductTruthRegistry.BG_RUNTIME_TRUTH_READY + " 首次纯手机配对先完成 3 关前置（临时连任意 Wi-Fi、开开发者选项、允许通知），点「前往无线调试并点出 6 位码」进入无线调试点「使用配对码配对设备」，看到 6 位数字后不要切回 ShellMind，直接点顶部通知横幅「输入配对码」填入；已配对过优先点「直接连接唤醒（免输 6 位码）」。\n"
                + "   - 隐私与隐身在" + ProductTruthRegistry.PATH_PRIVACY_STEALTH + "；常用权限在" + ProductTruthRegistry.PATH_HEALTH_CHECK + "缺哪项点哪项。\n"
                + "4. 表达方式：每次只给 2 到 4 个清楚的小步骤，不编造不存在的菜单名，不把未证实的原因说成定论。\n";
    }

    /**
     * 判断用户是否在询问关于本软件自身的使用方法、连接电脑、跨端协作、自更新、权限开启或功能介绍。
     */
    public static boolean isSoftwareGuideQuestion(String userText) {
        if (userText == null) return false;
        String clean = userText.trim();
        if (clean.isEmpty()) return false;
        if (WELCOME_NOVICE_PROMPT.equals(clean) || CONNECT_PC_HELP_PROMPT.equals(clean)) return true;

        String low = clean.toLowerCase(Locale.ROOT);
        boolean mentionsConnectPcIssue = clean.contains("电脑")
                && (clean.contains("连不上") || clean.contains("怎么连")
                || clean.contains("如何连") || clean.contains("连上")
                || clean.contains("搜不到") || clean.contains("找不到")
                || clean.contains("没找到") || clean.contains("未连接"));
        boolean mentionsSelfOrFeature = low.contains("shellmind")
                || clean.contains("这个软件") || clean.contains("这个应用") || clean.contains("这软件")
                || clean.contains("你是干嘛") || clean.contains("你能干嘛") || clean.contains("你能做什么")
                || clean.contains("你有什么用") || clean.contains("怎么用") || clean.contains("不会用")
                || clean.contains("新手") || clean.contains("上手") || clean.contains("说明书")
                || clean.contains("教程") || clean.contains("引导")
                || clean.contains("连电脑") || clean.contains("连我的电脑") || clean.contains("连接电脑")
                || clean.contains("配对电脑") || clean.contains("电脑联动")
                || mentionsConnectPcIssue
                || clean.contains("后台小屏幕") || clean.contains("隐身屏幕")
                || clean.contains("后台副屏") || clean.contains("后台屏幕")
                || clean.contains("副屏") || clean.contains("小屏")
                || clean.contains("电脑汇报") || clean.contains("检查更新") || clean.contains("远程更新")
                || clean.contains("自更新") || clean.contains("怎么更新") || clean.contains("怎么升级")
                || clean.contains("项目群聊") || clean.contains("项目群") || clean.contains("总群")
                || clean.contains("原会话回信") || clean.contains("查收回信") || clean.contains("正式回信")
                || clean.contains("传资料") || clean.contains("传附件") || clean.contains("发附件")
                || clean.contains("切换助手") || clean.contains("切换模型")
                || clean.contains("悬浮球") || clean.contains("开权限") || clean.contains("权限怎么");
        if (!mentionsSelfOrFeature) return false;

        boolean askingHelp = clean.contains("怎么") || clean.contains("如何") || clean.contains("干嘛")
                || clean.contains("做什么") || clean.contains("有什么用") || clean.contains("是什么")
                || clean.contains("不会") || clean.contains("教我") || clean.contains("介绍")
                || clean.contains("教程") || clean.contains("引导") || clean.contains("帮助")
                || clean.contains("说明") || clean.contains("哪") || clean.contains("连不上")
                || clean.contains("搜不到") || clean.contains("找不到")
                || clean.contains("唤醒") || clean.contains("激活")
                || clean.contains("为什么") || clean.contains("没反应") || clean.contains("打不开")
                || clean.contains("？") || clean.contains("?");
        return askingHelp || clean.length() <= 16;
    }

    /**
     * 仅用于“既未连电脑、手机又未填模型密钥”的零配置离线兜底回复。
     * 返回 null 表示非软件使用引导类问题。
     */
    public static String tryBuildOfflineGuideReply(String userText) {
        if (!isSoftwareGuideQuestion(userText)) {
            return null;
        }
        String q = userText.trim();
        boolean askConnectPc = CONNECT_PC_HELP_PROMPT.equals(q)
                || q.contains("连电脑") || q.contains("连我的电脑")
                || q.contains("连接电脑") || q.contains("配对") || q.contains("电脑联动")
                || (q.contains("电脑") && (q.contains("连不上") || q.contains("怎么连")
                        || q.contains("如何连") || q.contains("连上")
                        || q.contains("搜不到") || q.contains("找不到")
                        || q.contains("没找到") || q.contains("未连接")));
        boolean askBgScreen = q.contains("后台小屏幕") || q.contains("隐身屏幕")
                || q.contains("后台副屏") || q.contains("后台屏幕")
                || q.contains("副屏") || q.contains("小屏");
        boolean askUpdateOrReport = q.contains("更新") || q.contains("升级") || q.contains("汇报");
        boolean askRoomOrCollab = q.contains("群聊") || q.contains("项目群") || q.contains("总群")
                || q.contains("回信") || q.contains("资料") || q.contains("附件")
                || q.contains("切换助手") || q.contains("切换模型") || q.contains("原会话");
        boolean askPerm = q.contains("权限") || q.contains("悬浮球");
        boolean askWhat = q.contains("干嘛") || q.contains("做什么") || q.contains("有什么用")
                || q.contains("怎么用") || q.contains("不会用") || q.contains("新手")
                || q.contains("介绍") || q.contains("上手");

        StringBuilder sb = new StringBuilder();

        // 合并精简一屏版：新手点首屏「你是干嘛的？怎么连我的电脑？」时控制在 10~12 行以内
        if (askWhat && askConnectPc && !askBgScreen && !askPerm && !askUpdateOrReport && !askRoomOrCollab) {
            sb.append("我是你的手机随身助理，平时能帮你做四件事：\n")
                    .append("1. 离线记事与控手机：记取件码、整理文字、离线识别图片里的字，或者说「打开手电筒」「开启勿扰」本地直接办好。\n")
                    .append("2. 手机独立聊天办事：在「设置」→「").append(ProductTruthRegistry.SETTINGS_MODEL_KEY).append("」填好密钥就能脱离电脑独立用（密钥仅加密存在本机）。\n")
                    .append("3. 与电脑双向配合：底部「").append(ProductTruthRegistry.NAV_TAB_MESSAGES).append("」统一汇入随身助理、Codex、反重力、DSH 原会话与项目群聊，点顶栏标题可 1 步快切，支持会话内发「").append(ProductTruthRegistry.PANE_BTN_ATTACH).append("」、看「").append(ProductTruthRegistry.PLUS_DESKTOP_FILES).append("」和加密推送自更新。\n")
                    .append("4. 后台副屏查软件：开启后能在后台翻软件查信息，遇登录或付款一定停手交给你本人。\n\n")
                    .append("怎么连接电脑（入口：").append(ProductTruthRegistry.PATH_MY_PC).append("）：\n")
                    .append("- 同一 Wi-Fi：打开电脑工作台，点「请求电脑确认」在电脑点「允许」，或输入电脑 6 位限时配对码。\n")
                    .append("- 手机热点：电脑连上手机热点后，在电脑点「查找手机」，手机弹窗点「允许」即可。\n")
                    .append("- 数据线或出门 4G/5G：插线开「USB 网络共享」或对电脑 AI 说「帮我连手机」；出门直接粘贴电脑复制的配对链接加密直连。\n\n")
                    .append("有哪一步卡住，直接在这里问我就行。");
            return sb.toString().trim();
        }

        if (askWhat || (!askConnectPc && !askBgScreen && !askPerm && !askUpdateOrReport && !askRoomOrCollab)) {
            sb.append("我是你的手机随身助理，平时能帮你做四件事：\n")
                    .append("1. 离线记事与识图：记取件码、整理文字、离线提取图片里的文字，断网也能直接用。\n")
                    .append("2. 快捷控手机：说「打开手电筒」「调低亮度」「开启勿扰」，本地直接办好并可撤回。\n")
                    .append("3. 手机独立用 AI：在").append(ProductTruthRegistry.PATH_MODEL_KEY).append("填好密钥后，不连电脑也能随时聊天办事。\n")
                    .append("4. 与电脑双向配合：底部「").append(ProductTruthRegistry.NAV_TAB_MESSAGES).append("」统一进入随身助理、Codex、反重力、DSH 原会话与总群/项目群，左下角「+」→「").append(ProductTruthRegistry.PLUS_DESKTOP_FILES).append("」可看电脑文件。\n\n");
        }

        if (askConnectPc) {
            sb.append("连接电脑按当前上网方式选一种就行（入口：").append(ProductTruthRegistry.PATH_MY_PC).append("）：\n")
                    .append("情况 1：同一 Wi-Fi\n")
                    .append("打开电脑工作台后，点「请求电脑确认」去电脑点「允许」，或点「输入电脑 6 位码」填电脑上的 6 位限时配对码。\n\n")
                    .append("情况 2：手机开热点给电脑\n")
                    .append("电脑连上手机热点并打开工作台后，优先在电脑工作台点「查找手机」，手机弹出确认框点「允许」就能反向连上。\n\n")
                    .append("情况 3：只插着数据线\n")
                    .append("打开手机系统设置里的「USB 网络共享」即可直连；也可以直接对着电脑里的 AI 说「帮我连手机」让它帮你连上。\n\n")
                    .append("情况 4：出门用 4G/5G\n")
                    .append("在电脑工作台复制配对链接后，点手机里的「粘贴配对链接」即可走加密通道原生直连电脑。\n\n");
        }

        if (askUpdateOrReport) {
            sb.append("软件更新与电脑汇报：\n")
                    .append("1. 常规检查正式版更新：在").append(ProductTruthRegistry.PATH_ABOUT_UPDATE).append("。\n")
                    .append("2. 查看电脑汇报：点").append(ProductTruthRegistry.PATH_DESKTOP_REPORTS).append("，可查看电脑发来的汇报并点「").append(ProductTruthRegistry.REPORT_BTN_BACK_TO_SESSION).append("」回原会话。\n")
                    .append("3. ").append(ProductTruthRegistry.PAIRED_UPDATE_TRUTH).append("\n\n");
        }

        if (askRoomOrCollab) {
            sb.append("多助手原会话、群聊、回信与直传资料：\n")
                    .append("1. 跨助手历史与切换：点").append(ProductTruthRegistry.PATH_CROSS_HOST_HISTORY).append("。\n")
                    .append("2. 项目群聊与直跳原会话：点").append(ProductTruthRegistry.PATH_PROJECT_ROOM).append("，支持「").append(ProductTruthRegistry.ROOM_BTN_INVITE).append("」「").append(ProductTruthRegistry.ROOM_BTN_PICK_TARGETS).append("」「").append(ProductTruthRegistry.ROOM_ACTION_QUOTE).append("」，点群里的成员名就能直跳对方原会话。\n")
                    .append("3. 离开聊天页查收正式回信：").append(ProductTruthRegistry.PATH_TURN_REPLIES).append("，自动按原编号查收近 48 小时回信并可点「").append(ProductTruthRegistry.REPLY_BTN_OPEN_SESSION).append("」。\n")
                    .append("4. 会话内传附件：").append(ProductTruthRegistry.PATH_SESSION_ATTACHMENTS).append("。\n\n");
        }

        if (askBgScreen) {
            sb.append("后台小屏幕（副屏）配对与使用步骤：\n")
                    .append("1. 入口在").append(ProductTruthRegistry.PATH_BG_DISPLAY).append("。\n")
                    .append("2. 首次纯手机配对先按向导完成 3 关前置：临时连着任意 Wi-Fi、开启开发者选项、允许通知权限。\n")
                    .append("3. 点「前往无线调试并点出 6 位码」，进入系统无线调试点「使用配对码配对设备」；看到 6 位数字弹窗后不要切回 ShellMind，直接点顶部通知横幅里的「输入配对码」填入即可；以前配对过优先点「直接连接唤醒（免输 6 位码）」。\n")
                    .append("4. 启动成功后拔掉数据线、断开 Wi-Fi 切 4G/5G 照常运行；仅重启手机或从「").append(ProductTruthRegistry.SETTINGS_PRIVACY_STEALTH).append("」开启隐身停掉服务后，若无 Wi-Fi 需临时连任意 Wi-Fi 一键免码唤醒，或插数据线、经本机端口一次授信。\n\n");
        }

        if (askPerm) {
            sb.append("常用手机权限怎么开：\n")
                    .append("打开").append(ProductTruthRegistry.PATH_HEALTH_CHECK).append("，缺哪项权限（悬浮窗、麦克风、通知读取、勿扰控制等）直接点哪项就能跳到对应的手机设置页打开；隐私隐身与悬浮球开关在").append(ProductTruthRegistry.PATH_PRIVACY_STEALTH).append("。\n\n");
        }

        sb.append("有哪一步没找到，直接问我怎么点就行，不用记专业词。");
        return sb.toString().trim();
    }
}
