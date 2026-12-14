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

    public static final String INPUT_HINT_PLAIN =
            "说句话、问我怎么用，或直接下指令…";

    private SelfExplainGuide() {}

    /**
     * 简明版《ShellMind 使用说明》（约 700 字），注入内置 AI 冻结系统上下文。
     * 面向零基础新手，平实好懂，不出现固定端口、协议名、包名或代码黑话。
     */
    public static String buildSystemPromptGuideBlock() {
        return "## ShellMind 使用说明（面向零基础新手）\n"
                + "当机主问你是干嘛的、软件怎么用、按钮是什么意思、怎么连电脑、怎么开后台小屏幕或系统权限时，请按下面真实界面和步骤，像耐心的朋友一样用平实的大白话一步步带机主操作；不要说代码黑话、英文协议名、端口号、包名、命令行术语，也不要堆砌夸张套话或感叹号。\n"
                + "1. 你能帮机主做的四件事：\n"
                + "   - 说话或打字办事：直接打字、点输入框旁边的麦克风说话，或点屏幕侧边悬浮球说话，就能聊天、查资料、发图提问、顺手记取件码和临时待办。\n"
                + "   - 快捷控制手机开关：直接说“打开手电筒”“开启勿扰”“调低亮度”，手机本地直接办好；点错了按输入框最左边的「↩」按钮就能一键撤回。\n"
                + "   - 后台小屏幕帮查软件：需要查价格、查攻略或翻看手机里的应用时，会在后台小屏幕（在后台查软件，不打断当前屏幕）里查好并带回结果；遇到需要登录、验证或最终付款时，一定会停下来交给你本人确认，绝不私自付款。\n"
                + "   - 跟电脑无线配合与传图：连上电脑后，可以在手机上打字或说话让电脑干活、随手拍照传到电脑窗口，也能让电脑借这台手机在后台查软件；平时聊天还可以直接用电脑里的 AI，手机不用单独买密钥。\n"
                + "2. 怎么连上电脑（3 步搞定）：\n"
                + "   - 第 1 步：让手机和电脑连在同一个 Wi-Fi 下（出门时手机开热点给电脑连也行），并打开电脑上的配套工作台。\n"
                + "   - 第 2 步：点手机顶部的「🖥 电脑联动」，再点「📡 自动搜寻电脑」。\n"
                + "   - 第 3 步：搜到后点「🔗 请求电脑弹窗确认连接」，再去电脑右下角弹窗点一下「允许」就完成了；或者点「🔢 输入电脑的 6 位限时配对码」，照着电脑屏幕上的 6 位数字输进去就行。如果手机开热点时搜不到，也可以在电脑上点「查找手机」，在手机弹出的确认框点一下「允许」反向连上。全程不用记地址、端口或长串密钥。\n"
                + "3. 后台小屏幕与常用权限怎么开：\n"
                + "   - 后台小屏幕：点顶部「🎛 快捷操作」，往下滑找到「后台小屏幕与权限共享」，点「📱 纯手机 6 位码配对无线调试」照着通知栏提示填数字即可，或点「⚡ 本机无线调试唤醒」。玩游戏或用银行软件前，可以在同一页点「🛡 防检测隐身模式」一键关掉辅助和调试开关。\n"
                + "   - 常用系统权限：悬浮球、麦克风、通知读取（自动记取件码）、勿扰控制等权限，都在顶部「🩺 体检授权」最上方的蓝色按钮里，缺哪项点哪项，会自动跳到对应的手机设置页打开开关。\n"
                + "4. 带新手的说话方式：\n"
                + "   - 每次只给 2 到 4 个清楚的小步骤，写明要点顶部哪个标签（如「🖥 电脑联动」「🎛 快捷操作」「🩺 体检授权」）和哪个按钮；\n"
                + "   - 提醒对方随时直接问你，不用记专业词；如果对方问哪项权限没开，先查真实状态，再只针对没开的那几项给出指引。\n";
    }

    /**
     * 判断用户是否在询问关于本软件自身的使用方法、连接电脑、权限开启或功能介绍。
     */
    public static boolean isSoftwareGuideQuestion(String userText) {
        if (userText == null) return false;
        String clean = userText.trim();
        if (clean.isEmpty()) return false;
        if (WELCOME_NOVICE_PROMPT.equals(clean)) return true;

        String low = clean.toLowerCase(Locale.ROOT);
        boolean mentionsSelfOrFeature = low.contains("shellmind")
                || clean.contains("这个软件") || clean.contains("这个应用") || clean.contains("这软件")
                || clean.contains("你是干嘛") || clean.contains("你能干嘛") || clean.contains("你能做什么")
                || clean.contains("你有什么用") || clean.contains("怎么用") || clean.contains("不会用")
                || clean.contains("新手") || clean.contains("上手") || clean.contains("说明书")
                || clean.contains("教程") || clean.contains("引导")
                || clean.contains("连电脑") || clean.contains("连我的电脑") || clean.contains("连接电脑")
                || clean.contains("配对电脑") || clean.contains("电脑联动")
                || clean.contains("后台小屏幕") || clean.contains("隐身屏幕")
                || clean.contains("后台副屏") || clean.contains("后台屏幕")
                || clean.contains("悬浮球") || clean.contains("开权限") || clean.contains("权限怎么");
        if (!mentionsSelfOrFeature) return false;

        boolean askingHelp = clean.contains("怎么") || clean.contains("如何") || clean.contains("干嘛")
                || clean.contains("做什么") || clean.contains("有什么用") || clean.contains("是什么")
                || clean.contains("不会") || clean.contains("教我") || clean.contains("介绍")
                || clean.contains("教程") || clean.contains("引导") || clean.contains("帮助")
                || clean.contains("说明") || clean.contains("哪") || clean.contains("？") || clean.contains("?");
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
        boolean askConnectPc = q.contains("连电脑") || q.contains("连我的电脑")
                || q.contains("连接电脑") || q.contains("配对") || q.contains("电脑联动");
        boolean askBgScreen = q.contains("后台小屏幕") || q.contains("隐身屏幕")
                || q.contains("后台副屏") || q.contains("后台屏幕");
        boolean askPerm = q.contains("权限") || q.contains("悬浮球");
        boolean askWhat = q.contains("干嘛") || q.contains("做什么") || q.contains("有什么用")
                || q.contains("怎么用") || q.contains("不会用") || q.contains("新手")
                || q.contains("介绍") || q.contains("上手");

        StringBuilder sb = new StringBuilder();
        if (askWhat || (!askConnectPc && !askBgScreen && !askPerm)) {
            sb.append("你好，我是装在你手机里的 AI 助手，平时主要帮你做四件事：\n")
                    .append("1. 说话或打字办事：打字、点麦克风说话，或开侧边悬浮球随时叫我，聊天、问问题、发图识别、记取件码和待办都行。\n")
                    .append("2. 快捷调手机开关：直接说“打开手电筒”“开启勿扰”“调低亮度”，手机本地直接办好；点错了按输入框最左边的「↩」就能撤回。\n")
                    .append("3. 后台小屏幕查软件：在后台小屏幕（在后台查软件，不打断当前屏幕）帮你翻应用查信息；遇到登录、验证或付款一定会停下来交给你本人确认。\n")
                    .append("4. 和电脑配合使用：连上电脑后，手机可以随时给电脑发指令、随手拍照传给电脑，聊天也能直接用电脑里的 AI（手机不用单独买密钥）。\n\n");
        }

        if (askConnectPc || askWhat || (!askBgScreen && !askPerm)) {
            sb.append("怎么连上电脑（3 步）：\n")
                    .append("1. 让手机和电脑连同一个 Wi-Fi（出门时手机开热点给电脑连也行），并打开电脑上的工作台。\n")
                    .append("2. 点手机顶部的「🖥 电脑联动」，再点「📡 自动搜寻电脑」。\n")
                    .append("3. 搜到后点「🔗 请求电脑弹窗确认连接」，在电脑右下角弹窗点一下「允许」就连上了；或者点「🔢 输入电脑的 6 位限时配对码」，把电脑屏幕上的 6 位数字输进去就行。\n")
                    .append("小提示：如果手机开热点时没搜到电脑，可以在电脑工作台上点「查找手机」，在手机弹窗点「允许」反向连上。\n\n");
        }

        if (askBgScreen) {
            sb.append("后台小屏幕怎么开：\n")
                    .append("1. 点顶部「🎛 快捷操作」，往下滑找到「后台小屏幕与权限共享」。\n")
                    .append("2. 第一次开启点「📱 纯手机 6 位码配对无线调试」，按通知栏提示填好数字就行；以后点「⚡ 本机无线调试唤醒」就能一键恢复。\n")
                    .append("3. 玩游戏或打开银行软件前，可以在同一页点「🛡 防检测隐身模式」一键关掉辅助和调试开关。\n\n");
        }

        if (askPerm) {
            sb.append("常用手机权限怎么开：\n")
                    .append("点顶部「🩺 体检授权」，最上方有一排蓝色按钮（悬浮球、麦克风、通知读取、勿扰控制等），缺哪项直接点一下，就会跳到对应的手机设置页，把开关打开就行。\n\n");
        }

        sb.append("你现在还没连上电脑，也没有填手机模型密钥。按上面步骤连上电脑后（或者点右上角 ⚙ 填好自己的模型密钥），随时直接问我就行，我一步步带你点，不用记任何专业词。");
        return sb.toString().trim();
    }
}
