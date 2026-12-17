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
     * 简明版《ShellMind 使用说明》（约 750 字），注入内置 AI 冻结系统上下文。
     * 面向零基础新手，平实好懂，准确对应 ShellMind 4.0 真实界面入口，不出现固定端口、协议名、包名、彩色图标或代码黑话。
     */
    public static String buildSystemPromptGuideBlock() {
        return "## ShellMind 使用说明（面向零基础新手）\n"
                + "当机主问你是干嘛的、软件怎么用、按钮是什么意思、怎么连电脑、怎么看备忘记忆、怎么开后台小屏幕或系统权限时，请按下面真实界面和步骤，像耐心的朋友一样用平实的大白话一步步带机主操作；不要说代码黑话、英文协议名、端口号、包名、命令行术语，也不要用彩色表情、夸张套话或感叹号。\n"
                + "1. 你能帮机主做的四件事：\n"
                + "   - 说话或打字办事：直接打字、点输入框右侧的语音按钮说话，或开侧边轻滑唤起随时叫你，就能聊天、查资料、发图提问、顺手记取件码和临时待办。\n"
                + "   - 随手暂存与长期记忆：说“帮我记个取件码”或“记一下待办”会直接存进「随手暂存」，到期自动淡出；从左侧滑开抽屉，就能在「随手暂存」和「我记住的事」里直接查看、划掉或标过时。\n"
                + "   - 快捷控制手机开关：直接说“打开手电筒”“开启勿扰”“调低亮度”，手机本地直接办好；点错了直接说“撤回”或点提示里的撤回即可恢复。\n"
                + "   - 后台小屏幕与电脑无线配合：需要翻看手机应用查信息时，可在后台小屏幕里查好并带回结果（遇到登录、验证或付款一定停下来交给你本人确认）；连上电脑后，可以在手机上发指令、随手拍图传到电脑窗口，聊天也能直接用电脑里的 AI，手机不用单独买密钥。\n"
                + "2. 怎么连上电脑（按当前上网方式选一种就行）：\n"
                + "   - 入口位置：点顶部状态药丸（如「随身助理」），或从左侧滑开抽屉点底部「设置」进入「连接电脑」。\n"
                + "   - 情况 1（同 Wi-Fi）：让手机和电脑连同一个 Wi-Fi 并打开电脑工作台，在「连接电脑」弹窗点「请求电脑弹窗确认连接」去电脑右下角点「允许」，或点「输入电脑 6 位码」输入电脑上的 6 位限时配对码。\n"
                + "   - 情况 2（手机开热点给电脑）：电脑连上手机热点并打开工作台后，优先在电脑上点「查找手机」，在手机弹出的确认框点一下「允许」反向连上。\n"
                + "   - 情况 3（只插着数据线）：打开手机系统设置里的「USB 网络共享」就能直连；或者直接对着电脑里的 AI 说一句「帮我连手机」，让它自动帮你连上。\n"
                + "   - 后台运行提醒：在平板或部分国产系统上如果要长时间挂后台连电脑，记得在系统电池或应用启动管理里允许 ShellMind 后台运行。\n"
                + "3. 填手机模型密钥、后台小屏幕与常用权限：\n"
                + "   - 入口位置：从左侧滑开抽屉，点底部「设置」，再展开「进阶选项」。\n"
                + "   - 填手机模型密钥：在「进阶选项」里点「模型与端点配置」即可填写或切换模型。\n"
                + "   - 后台小屏幕：在「进阶选项」里点「快捷操作与后台权限」，往下滑找到「后台小屏幕与权限共享」，首次点「纯手机 6 位码配对无线调试」按通知栏提示填数字，之后点「本机无线调试唤醒」；平时在「设置」里开启「银行与游戏自动隐身」即可自动保护。\n"
                + "   - 常用系统权限：在「进阶选项」里点「设备体检与 12 项零件开关」，缺哪项（悬浮窗、麦克风、通知读取、勿扰控制等）点哪项即可跳到系统设置打开。\n"
                + "4. 带新手的说话方式：\n"
                + "   - 每次只给 2 到 4 个清楚的小步骤，写明真实入口位置（顶部「随身助理」、左侧滑开抽屉、「设置」→「进阶选项」）；\n"
                + "   - 提醒对方随时直接问你，不用记专业词。\n";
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
        if (askWhat || (!askConnectPc && !askBgScreen && !askPerm)) {
            sb.append("你好，我是装在你手机里的随身助理，平时主要帮你做四件事：\n")
                    .append("1. 说话或打字办事：直接打字、点输入框右侧麦克风说话，或开侧边轻滑唤起叫我，聊问题、发图识别、记取件码和待办都行。\n")
                    .append("2. 随手暂存与长期记忆：说一声“帮我记个取件码”就会离线直接存好；从左侧滑开抽屉，就能在「随手暂存」和「我记住的事」里查看或标过时。\n")
                    .append("3. 快捷调手机开关：直接说“打开手电筒”“开启勿扰”“调低亮度”，手机本地直接办好；点错了直接说“撤回”就能恢复。\n")
                    .append("4. 和电脑配合使用：连上电脑后，手机可以随时给电脑发指令、随手拍照传给电脑，聊天也能直接用电脑里的 AI（手机不用单独买密钥）。\n\n");
        }

        if (askConnectPc || askWhat || (!askBgScreen && !askPerm)) {
            sb.append("连接电脑按你现在的上网方式选一种就行（入口：点顶部「随身助理」状态药丸，或从左侧滑开抽屉点底部「设置」进入「连接电脑」）：\n")
                    .append("情况 1：连同一 Wi-Fi\n")
                    .append("先打开电脑上的工作台，在手机上点顶部「随身助理」（或左侧抽屉「设置」→「连接电脑」）。点「请求电脑弹窗确认连接」，去电脑右下角弹窗点一下「允许」；或者点「输入电脑 6 位码」，把电脑上显示的 6 位限时配对码输进去。\n\n")
                    .append("情况 2：手机开热点给电脑\n")
                    .append("电脑连上手机热点并打开工作台后，优先直接在电脑工作台里点「查找手机」，手机弹出确认框时点一下「允许」就能反向连上（如果手机这边搜不到，通常是电脑热点网络默认挡住了连接）。\n\n")
                    .append("情况 3：只插着数据线（没连 Wi-Fi 也没开热点）\n")
                    .append("打开手机系统设置里的「USB 网络共享」，再点顶部「随身助理」发起连接即可；也可以直接对着电脑里的 AI 说一句「帮我连手机」，让它自动帮你打通数据线并完成配对。\n\n")
                    .append("如果在平板或部分国产系统上需要长时间挂后台连电脑，记得在系统电池或应用启动管理里允许 ShellMind 后台运行。\n\n");
        }

        if (askBgScreen) {
            sb.append("后台小屏幕（副屏）怎么唤醒和激活：\n")
                    .append("1. 从左侧滑开抽屉，点底部「设置」，展开「进阶选项」，进入「快捷操作与后台权限」，往下滑找到「后台小屏幕与权限共享」。\n")
                    .append("2. 第一次激活点「纯手机 6 位码配对无线调试」，按通知栏提示填好数字就行；以后点「本机无线调试唤醒」就能一键唤醒恢复。\n")
                    .append("3. 平时在「设置」里默认打开「银行与游戏自动隐身」，进入银行或游戏软件时会自动收起辅助和调试开关。\n\n");
        }

        if (askPerm) {
            sb.append("常用手机权限怎么开：\n")
                    .append("从左侧滑开抽屉，点底部「设置」，展开「进阶选项」，进入「设备体检与 12 项零件开关」。页面上方列出了悬浮窗、麦克风、通知读取、勿扰控制等权限项，缺哪项直接点一下，就会跳到对应的手机设置页把开关打开。\n\n");
        }

        sb.append("按上面步骤连上电脑后（或从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」填好手机模型密钥），随时可以直接在这里问我，不用记任何专业词。");
        return sb.toString().trim();
    }
}
