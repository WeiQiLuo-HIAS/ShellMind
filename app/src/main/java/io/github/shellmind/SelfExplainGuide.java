package io.github.shellmind;

import java.util.Locale;

/**
 * ShellMind 零黑话新手自解释引导：
 * 1. 向内置 AI 助手的系统上下文注入简明、平实的《ShellMind 使用说明》；
 * 2. 提供首屏欢迎语与一键新手提问气泡文案；
 * 3. 在用户尚未填写手机模型密钥、也尚未连上电脑的第一分钟里，
 *    当用户询问软件怎么用、怎么连电脑、怎么开权限或后台小屏幕时，直接给出平实的分步指引，避免报错撞墙。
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
     * 简明版《ShellMind 使用说明》（约 850 字），注入内置 AI 冻结系统上下文。
     * 面向零基础新手，平实好懂，准确对应 ShellMind 4.0 真实界面入口，不出现固定端口、协议名、包名、彩色图标或代码黑话。
     */
    public static String buildSystemPromptGuideBlock() {
        return "## ShellMind 使用说明（面向零基础新手）\n"
                + "当机主问你是干嘛的、软件怎么用、怎么连电脑、怎么看备忘记忆、怎么开后台小屏幕或系统权限时，请按下面真实界面和步骤，像耐心的朋友一样用平实的大白话分步引导；不要说代码黑话、英文协议名、端口号、包名、命令行术语，也不要用彩色表情、夸张套话或感叹号。\n"
                + "1. 你能帮机主做的四件事：\n"
                + "   - 说话或打字办事：打字、点输入框右侧语音按钮说话，或开侧边轻滑唤起随时叫你，就能聊天、查资料、发图提问、顺手记取件码和整理杂乱文字。\n"
                + "   - 临时备忘与长期记忆：说“帮我记个取件码”或“记一下待办”会直接存进「临时备忘」，随时直接问“我的取件码是多少”或“我刚才记了什么”都能零网络离线秒查；从左侧滑开抽屉，就能在「临时备忘」和「我记住的事」里查看或标过时。\n"
                + "   - 快捷控制手机开关：直接说“打开手电筒”“打开 Wi-Fi”“开启勿扰”“调低亮度”，手机本地直接办好；说“撤回”即可恢复。\n"
                + "   - 后台小屏幕与电脑无线配合：需要翻看手机应用查信息时，可在后台小屏幕里查好并带回结果（遇登录、验证或付款一定停下来交给你本人确认）；连上电脑后，聊天可直接借电脑的 AI，手机不用单独买密钥。\n"
                + "2. 怎么连上电脑（入口：点顶部「随身助理」，或抽屉底部「设置」→「连接电脑」）：\n"
                + "   - 情况 1（同 Wi-Fi）：电脑打开工作台，手机点「请求电脑弹窗确认连接」去电脑点「允许」，或点「输入电脑 6 位码」输入电脑上的 6 位限时配对码。\n"
                + "   - 情况 2（手机开热点）：电脑连上手机热点并打开工作台后，在电脑点「查找手机」，在手机弹窗点「允许」即可反向连上。\n"
                + "   - 情况 3（只插数据线）：打开手机「USB 网络共享」就能直连，或直接对电脑里的 AI 说「帮我连手机」。\n"
                + "   - 情况 4（出门在外 4G/5G）：贴入官方远程网页链接后，点「打开远程页」直接用本机正版浏览器免密直达。\n"
                + "   - 后台运行提醒：在平板或国产系统上若需长时间挂后台连电脑，记得在系统电池或应用启动管理里允许 ShellMind 后台运行。\n"
                + "3. 填手机模型密钥、后台小屏幕与常用权限（入口：左侧滑开抽屉 → 底部「设置」→ 展开「进阶选项」）：\n"
                + "   - 手机模型密钥：在「进阶选项」里点「手机独立模型与密钥」填写或切换。\n"
                + "   - 后台小屏幕与无线调试配对：在「进阶选项」→「后台副屏与无线调试」，首次配对按向导完成 3 关前置（连着任意 Wi-Fi、开启开发者选项、允许通知权限），再点「前往无线调试并点出 6 位码」进入系统无线调试点「使用配对码配对设备」；看到 6 位配对码后绝对不要切回 ShellMind，屏幕顶部会自动弹出通知横幅（或下拉通知栏第一条），直接点「输入配对码」填入这 6 位数字即可完成，之后点「本机无线调试唤醒」就能一键恢复。\n"
                + "   - 常用系统权限：在「进阶选项」里点「设备状态体检」，缺哪项直接点哪项跳转开启。\n"
                + "   - 两级银行/游戏隐身：在「设置」里随时可点「立即一键隐身」手动真隐身，也可授权「使用情况访问」后开启「银行与游戏自动隐身」。\n"
                + "4. 说话方式：每次只给 2 到 4 个清楚的小步骤，写明真实界面入口，提醒对方有卡住随时直接问你。\n";
    }

    /**
     * 判断用户是否在询问关于本软件自身的使用方法、连接电脑、权限开启或功能介绍。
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
        boolean askPerm = q.contains("权限") || q.contains("悬浮球");
        boolean askWhat = q.contains("干嘛") || q.contains("做什么") || q.contains("有什么用")
                || q.contains("怎么用") || q.contains("不会用") || q.contains("新手")
                || q.contains("介绍") || q.contains("上手");

        StringBuilder sb = new StringBuilder();

        // 合并精简一屏版：新手点首屏「你是干嘛的？怎么连我的电脑？」时控制在 10~12 行以内
        if (askWhat && askConnectPc && !askBgScreen && !askPerm) {
            sb.append("我是你的手机随身助理，平时能帮你做四件事：\n")
                    .append("1. 记事整理：说「帮我记个取件码」或发一段乱文字，离线就能存进「临时备忘」或整理成清单。\n")
                    .append("2. 快捷控手机：说「打开手电筒」「打开 Wi-Fi」「开启勿扰」，本地直接办好，说「撤回」能恢复。\n")
                    .append("3. 聊天问答与看图：连上电脑或填好手机模型密钥后，可以自由聊天、拍图提问。\n")
                    .append("4. 配合电脑与后台副屏：手机随时给电脑发指令，也能直接借电脑的 AI 回答，手机不用买密钥。\n\n")
                    .append("怎么连接电脑（点顶部「随身助理」，或左侧抽屉底部「设置」→「连接电脑」）：\n")
                    .append("- 同一 Wi-Fi：打开电脑工作台，点「请求电脑弹窗确认连接」在电脑点「允许」，或输入电脑 6 位限时配对码。\n")
                    .append("- 手机热点：电脑连上手机热点后，在电脑点「查找手机」，手机弹窗点「允许」即可。\n")
                    .append("- 仅插数据线：打开手机「USB 网络共享」直连，或直接对电脑里的 AI 说「帮我连手机」。\n\n")
                    .append("有哪一步卡住，直接在这里问我就行。");
            return sb.toString().trim();
        }

        if (askWhat || (!askConnectPc && !askBgScreen && !askPerm)) {
            sb.append("我是你的手机随身助理，平时能帮你做四件事：\n")
                    .append("1. 记事整理：说「帮我记个取件码」或发一段杂乱文字，离线就能存进「临时备忘」或拆成清单。\n")
                    .append("2. 快捷控手机：说「打开手电筒」「打开 Wi-Fi」「开启勿扰」，手机本地直接办好，说「撤回」即可恢复。\n")
                    .append("3. 聊天问答与看图：连上电脑或填好手机模型后，可以自由聊天、查资料和发图提问。\n")
                    .append("4. 配合电脑与后台副屏：连上电脑后，聊天也能直接用电脑里的 AI，手机不用单独买密钥。\n\n");
        }

        if (askConnectPc) {
            sb.append("连接电脑按当前上网方式选一种就行（点顶部「随身助理」，或左侧抽屉底部「设置」→「连接电脑」）：\n")
                    .append("情况 1：同一 Wi-Fi\n")
                    .append("打开电脑工作台后，点「请求电脑弹窗确认连接」去电脑点「允许」，或点「输入电脑 6 位码」填电脑上的 6 位限时配对码。\n\n")
                    .append("情况 2：手机开热点给电脑\n")
                    .append("电脑连上手机热点并打开工作台后，优先在电脑工作台点「查找手机」，手机弹出确认框点「允许」就能反向连上。\n\n")
                    .append("情况 3：只插着数据线\n")
                    .append("打开手机系统设置里的「USB 网络共享」即可直连；也可以直接对着电脑里的 AI 说「帮我连手机」让它帮你连上。\n\n")
                    .append("平板或国产系统若需长时间后台连电脑，记得在系统电池或应用启动管理里允许 ShellMind 后台运行。\n\n");
        }

        if (askBgScreen) {
            sb.append("后台小屏幕（副屏）配对与唤醒步骤：\n")
                    .append("1. 先按向导完成 3 关前置：连着任意 Wi-Fi（纯手机流量无法开启系统无线调试）、开启开发者选项、允许通知权限。\n")
                    .append("2. 从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」→「后台副屏与无线调试」。\n")
                    .append("3. 点「前往无线调试并点出 6 位码」，进入系统无线调试后点「使用配对码配对设备」；看到 6 位配对码弹窗后不要切回 ShellMind，直接点屏幕顶部自动弹出的通知横幅（或下拉通知栏第一条）里的「输入配对码」填入 6 位数字即可。\n")
                    .append("4. 配对完成后，平时在「设置」里随时可点「立即一键隐身」手动真隐身，或授权「使用情况访问」开启「银行与游戏自动隐身」。\n\n");
        }

        if (askPerm) {
            sb.append("常用手机权限怎么开：\n")
                    .append("从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」→「设备状态体检」。缺哪项权限（悬浮窗、麦克风、通知读取、勿扰控制等）直接点哪项就能跳到对应的手机设置页打开。\n\n");
        }

        sb.append("有哪一步没找到，直接问我怎么点就行，不用记专业词。");
        return sb.toString().trim();
    }
}
