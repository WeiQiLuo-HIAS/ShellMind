package io.github.shellmind;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 手机单栏会话右侧工作栏控制器（与左侧会话导航栏对称）：
 * - 仅在具体会话页（随身助理 / 电脑单聊 / 项目群聊）启用，首页一级页绝不套娃；
 * - 支持页内从右向左实时跟手拉出、展开后向右推回，以及会话右上角按钮一键滑出；
 * - 上区承接当前会话即时动作，中下区直达任务与定时、电脑汇报、离线回复、电脑文件与随身常用工具，
 *   点选并关闭对应工具后原封不动停留在当前聊天位置。
 */
final class RightDrawerController {

    private final MainActivity host;
    private LinearLayout rootContent;

    RightDrawerController(MainActivity host) {
        this.host = host;
    }

    int drawerWidthPx() {
        if (host.mobileRightDrawerHost != null && host.mobileRightDrawerHost.getWidth() > 0) {
            return host.mobileRightDrawerHost.getWidth();
        }
        return host.dp(308);
    }

    void refreshRightDrawerContent() {
        if (host.mobileRightDrawerHost == null) return;
        ThemeManager theme = host.currentTheme();
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int accentFg = ThemeManager.parseColorSafe(theme.accentTextHex(), textPrimary);
        int accentSoft = ThemeManager.parseColorSafe(theme.accentSoftHex(), bgColor);

        MobileRedesignViews.UiStateSnapshot st = host.buildRedesignStateSnapshotBridge();
        MainActivity.StageMode stage = host.currentStageModeBridge();

        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(surfaceColor);
        root.setClickable(true);

        // 顶部栏
        LinearLayout topWrap = new LinearLayout(host);
        topWrap.setOrientation(LinearLayout.HORIZONTAL);
        topWrap.setBaselineAligned(false);
        topWrap.setGravity(Gravity.CENTER_VERTICAL);
        topWrap.setPadding(host.dp(14), host.dp(12), host.dp(10), host.dp(10));

        ImageView ivIcon = new ImageView(host);
        ivIcon.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.SPLIT_PANE, 17, accentFg));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(host.dp(8));
        topWrap.addView(ivIcon, ilp);

        LinearLayout titleCol = new LinearLayout(host);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(host);
        tvTitle.setText("工作栏");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        titleCol.addView(tvTitle);

        TextView tvSub = new TextView(host);
        tvSub.setText(resolveStageSubtitle(stage));
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(11.5f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(tvSub);
        topWrap.addView(titleCol);

        ImageView btnClose = new ImageView(host);
        btnClose.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CLOSE, 17, textSub));
        btnClose.setPadding(host.dp(8), host.dp(8), host.dp(8), host.dp(8));
        btnClose.setContentDescription("关闭右侧工作栏");
        btnClose.setOnClickListener(v -> closeRightDrawer());
        topWrap.addView(btnClose, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(topWrap);

        View topDiv = new View(host);
        topDiv.setBackgroundColor(borderColor);
        root.addView(topDiv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // 中部可滚动内容区
        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(14));
        scroll.addView(body);

        // 1. 当前会话快捷操作
        addSectionTitle(body, "当前会话", textMuted);
        if (stage == MainActivity.StageMode.REMOTE_CHAT) {
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.REFRESH, "刷新同步", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.triggerActiveSessionRefreshBridge()),
                    makeActionPill(MonoIcons.Icon.NEW_CHAT, "新建电脑对话", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.triggerActiveSessionNewBridge())));
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.CHECK, "发送记录", bgColor, borderColor, textPrimary, textSub,
                            () -> host.triggerActiveSessionTurnsBridge()),
                    makeActionPill(MonoIcons.Icon.SHIELD, "电脑控制", bgColor, borderColor, textPrimary, textSub,
                            () -> host.openDesktopControlFromRightDrawerBridge())));
        } else if (stage == MainActivity.StageMode.ROOM_CHAT) {
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.REFRESH, "刷新群消息", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.triggerActiveSessionRefreshBridge()),
                    makeActionPill(MonoIcons.Icon.SPARK, "消息速览", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.triggerActiveRoomCatchupBridge())));
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.USERS_GROUP, "拉助手入群", bgColor, borderColor, textPrimary, textSub,
                            () -> host.triggerActiveRoomInviteBridge()),
                    makeActionPill(MonoIcons.Icon.LIST, "展开/收起讨论", bgColor, borderColor, textPrimary, textSub,
                            () -> host.triggerActiveRoomExpandToggleBridge())));
        } else {
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.NEW_CHAT, "新建对话", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.createAndSwitchNewSession()),
                    makeActionPill(MonoIcons.Icon.MONITOR, "切换助手/模型", bgColor, borderColor, textPrimary, accentFg,
                            () -> host.openHostSwitcherFromRightDrawerBridge())));
            body.addView(makeTwoColRow(
                    makeActionPill(MonoIcons.Icon.SHIELD, "电脑控制", bgColor, borderColor, textPrimary, textSub,
                            () -> host.openDesktopControlFromRightDrawerBridge()),
                    makeActionPill(MonoIcons.Icon.LINK, st.pcConnected ? "电脑已连接" : "连接电脑",
                            bgColor, borderColor, textPrimary, st.pcConnected ? accentFg : textSub,
                            () -> host.openPairConnectFromRightDrawerBridge())));
        }

        // 2. 高频工作面板（不离当前会话 1 步直达）
        addSectionTitle(body, "常用面板", textMuted);
        String taskSub = st.activeScheduledTaskCount > 0
                ? (st.activeScheduledTaskCount + " 项定时") : "通知与提醒";
        String reportSub = st.pcConnected ? "看阶段进展" : "离线可回看";
        String replySub = "离开后的回信";
        String fileSub = st.pcConnected ? "文档与图片" : "最近 15 份缓存";

        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.BELL, "任务与定时", taskSub, accentSoft, borderColor, textPrimary, textSub, accentFg,
                        () -> host.openNotificationAndTasksDialogBridge()),
                makeToolCard(MonoIcons.Icon.LIST, "电脑汇报", reportSub, bgColor, borderColor, textPrimary, textSub, accentFg,
                        () -> host.openDesktopReportsBridge())));
        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.CHAT_BUBBLE, "离线回复", replySub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openTurnReplyInboxBridge()),
                makeToolCard(MonoIcons.Icon.FILE, "电脑文件", fileSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.onUnifiedUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction.DESKTOP_FILES))));

        // 3. 随身工具箱（同源复用首页百宝箱能力）
        addSectionTitle(body, "随身工具", textMuted);
        String pocketSub = st.activePocketCount > 0 ? (st.activePocketCount + " 条待办") : "取件码与速记";
        String memSub = st.memoryCardCount > 0 ? ("已记 " + st.memoryCardCount + " 条") : "个人习惯";
        boolean bgRunning = st.bgVirtualDisplayCreated || st.bgTaskActive;
        boolean bgReady = bgRunning || st.hubAlive || (st.connSnap != null && st.connSnap.bgDisplayReady);
        String bgSub = bgRunning ? "运行中" : (bgReady ? "已就绪" : "去开启");
        String orbSub = st.overlayShowing ? "已开启" : "点击呼出";
        String stealthSub = st.manualStealthActive ? "隐身中" : "一键隐身";
        String sceneSub = st.quickSceneCount > 0 ? (st.quickSceneCount + " 条指令") : "常用快捷语";

        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.BOOKMARK, "取件码备忘", pocketSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openPocketFromRightDrawerBridge()),
                makeToolCard(MonoIcons.Icon.SPARK, "习惯与记忆", memSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openMemoryFromRightDrawerBridge())));
        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.PHONE, "后台小窗", bgSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openBgDisplayFromRightDrawerBridge()),
                makeToolCard(MonoIcons.Icon.CAPSULE, "悬浮球", orbSub, bgColor, borderColor, textPrimary, textSub,
                        st.overlayShowing ? accentFg : textSub,
                        () -> host.toggleFloatingCapsuleFromRightDrawerBridge())));
        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.CAMERA, "拍照识字", "离线免联网", bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openOcrFromRightDrawerBridge()),
                makeToolCard(MonoIcons.Icon.SHIELD, "隐私隐身", stealthSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openPrivacyFromRightDrawerBridge())));
        body.addView(makeTwoColRow(
                makeToolCard(MonoIcons.Icon.TOOLBOX, "一键快捷语", sceneSub, bgColor, borderColor, textPrimary, textSub, textSub,
                        () -> host.openQuickScenesFromRightDrawerBridge()),
                makeToolCard(MonoIcons.Icon.LINK, "连接电脑", st.pcConnected ? "在线管理" : "扫码/6位码",
                        bgColor, borderColor, textPrimary, textSub, st.pcConnected ? accentFg : textSub,
                        () -> host.openPairConnectFromRightDrawerBridge())));

        root.addView(scroll);

        // 底部固定条：回主页 + 设置
        View footDiv = new View(host);
        footDiv.setBackgroundColor(borderColor);
        root.addView(footDiv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout footer = new LinearLayout(host);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setBaselineAligned(false);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(host.dp(12), host.dp(8), host.dp(12), host.dp(10));

        LinearLayout btnHome = makeActionPill(MonoIcons.Icon.CHEVRON_RIGHT, "回消息首页",
                bgColor, borderColor, textPrimary, accentFg,
                () -> host.exitActiveChatToMessagesList());
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
        hlp.setMarginEnd(host.dp(6));
        footer.addView(btnHome, hlp);

        LinearLayout btnSettings = makeActionPill(MonoIcons.Icon.SETTINGS, "设置",
                bgColor, borderColor, textPrimary, textSub,
                () -> host.openSettingsDialogBridge());
        footer.addView(btnSettings, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        root.addView(footer);

        rootContent = root;
        host.mobileRightDrawerHost.removeAllViews();
        host.mobileRightDrawerHost.addView(rootContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static String resolveStageSubtitle(MainActivity.StageMode stage) {
        if (stage == MainActivity.StageMode.REMOTE_CHAT) return "电脑 AI 单聊 · 常用面板直达";
        if (stage == MainActivity.StageMode.ROOM_CHAT) return "项目群聊 · 常用面板直达";
        return "随身助理 · 常用面板直达";
    }

    private void addSectionTitle(LinearLayout parent, String title, int textColor) {
        TextView tv = new TextView(host);
        tv.setText(title);
        tv.setTextColor(textColor);
        tv.setTextSize(11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(host.dp(2), host.dp(8), host.dp(2), host.dp(6));
        parent.addView(tv);
    }

    private LinearLayout makeTwoColRow(View left, View right) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = host.dp(6);
        row.setLayoutParams(rlp);

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.setMarginEnd(host.dp(6));
        row.addView(left, llp);
        row.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private LinearLayout makeActionPill(
            MonoIcons.Icon icon,
            String label,
            int bgColor,
            int borderColor,
            int textPrimary,
            int iconColor,
            Runnable action
    ) {
        LinearLayout pill = new LinearLayout(host);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setBaselineAligned(false);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(host.dp(36));
        pill.setPadding(host.dp(9), host.dp(7), host.dp(9), host.dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        bg.setCornerRadius(host.dp(10));
        pill.setBackground(bg);

        ImageView iv = new ImageView(host);
        iv.setImageDrawable(MonoIcons.create(host, icon, 14, iconColor));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(host.dp(6));
        pill.addView(iv, ilp);

        TextView tv = new TextView(host);
        tv.setText(label);
        tv.setTextColor(textPrimary);
        tv.setTextSize(12.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        pill.addView(tv);

        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setOnClickListener(v -> {
            closeRightDrawer();
            if (action != null) action.run();
        });
        return pill;
    }

    private LinearLayout makeToolCard(
            MonoIcons.Icon icon,
            String title,
            String subtitle,
            int bgColor,
            int borderColor,
            int textPrimary,
            int textSub,
            int iconColor,
            Runnable action
    ) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setMinimumHeight(host.dp(54));
        card.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        bg.setCornerRadius(host.dp(12));
        card.setBackground(bg);

        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(host);
        iv.setImageDrawable(MonoIcons.create(host, icon, 14, iconColor));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(host.dp(6));
        head.addView(iv, ilp);

        TextView tvTitle = new TextView(host);
        tvTitle.setText(title);
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(12.6f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(tvTitle);
        card.addView(head);

        TextView tvSub = new TextView(host);
        tvSub.setText(subtitle);
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(10.8f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        tvSub.setPadding(0, host.dp(3), 0, 0);
        card.addView(tvSub);

        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            closeRightDrawer();
            if (action != null) action.run();
        });
        return card;
    }

    void beginInteractiveDrag(boolean opening) {
        if (host.mobileRightDrawerHost == null || host.drawerScrim == null) return;
        if (opening && !host.canOpenMobileDrawerInCurrentStage()) return;
        host.mobileRightDrawerHost.animate().cancel();
        host.drawerScrim.animate().cancel();
        int width = drawerWidthPx();
        if (opening) {
            if (host.mobileDrawerOpen) host.closeMobileDrawerQuietlyForRightDrawer();
            host.hideSoftKeyboardForDrawer();
            refreshRightDrawerContent();
            host.drawerScrim.setVisibility(View.VISIBLE);
            host.drawerScrim.setAlpha(0f);
            host.mobileRightDrawerHost.setVisibility(View.VISIBLE);
            host.mobileRightDrawerHost.setTranslationX(width);
        } else {
            host.drawerScrim.setVisibility(View.VISIBLE);
            host.mobileRightDrawerHost.setVisibility(View.VISIBLE);
        }
    }

    void updateInteractiveDrag(float progress) {
        if (host.mobileRightDrawerHost == null || host.drawerScrim == null) return;
        float p = Math.max(0f, Math.min(1f, progress));
        int width = drawerWidthPx();
        host.mobileRightDrawerHost.setTranslationX(width * (1f - p));
        host.drawerScrim.setAlpha(p);
    }

    void settleInteractiveDrag(boolean openTarget) {
        if (host.mobileRightDrawerHost == null || host.drawerScrim == null) return;
        int width = drawerWidthPx();
        host.mobileRightDrawerHost.animate().cancel();
        host.drawerScrim.animate().cancel();
        if (openTarget && host.canOpenMobileDrawerInCurrentStage()) {
            host.mobileRightDrawerOpen = true;
            float curTx = host.mobileRightDrawerHost.getTranslationX();
            float remainFrac = Math.max(0f, Math.min(1f, Math.abs(curTx) / Math.max(1f, (float) width)));
            long dur = Math.max(100L, Math.min(210L, (long) (200f * remainFrac + 70f)));
            host.drawerScrim.setVisibility(View.VISIBLE);
            host.drawerScrim.animate().alpha(1f).setDuration(dur).start();
            host.mobileRightDrawerHost.setVisibility(View.VISIBLE);
            host.mobileRightDrawerHost.animate().translationX(0f).setDuration(dur).start();
        } else {
            host.mobileRightDrawerOpen = false;
            float curTx = host.mobileRightDrawerHost.getTranslationX();
            float remainFrac = Math.max(0f, Math.min(1f, (width - curTx) / Math.max(1f, (float) width)));
            long dur = Math.max(100L, Math.min(190L, (long) (180f * remainFrac + 60f)));
            host.drawerScrim.animate().alpha(0f).setDuration(dur)
                    .withEndAction(() -> {
                        if (!host.mobileDrawerOpen && !host.mobileRightDrawerOpen && host.drawerScrim != null) {
                            host.drawerScrim.setVisibility(View.GONE);
                        }
                    }).start();
            host.mobileRightDrawerHost.animate().translationX(width).setDuration(dur)
                    .withEndAction(() -> {
                        if (!host.mobileRightDrawerOpen && host.mobileRightDrawerHost != null) {
                            host.mobileRightDrawerHost.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }

    void toggleRightDrawer() {
        if (!host.canOpenMobileDrawerInCurrentStage()) return;
        if (host.mobileRightDrawerOpen) closeRightDrawer();
        else openRightDrawer();
    }

    void openRightDrawer() {
        if (!host.canOpenMobileDrawerInCurrentStage()
                || host.mobileRightDrawerHost == null || host.drawerScrim == null) return;
        if (host.mobileDrawerOpen) host.closeMobileDrawerQuietlyForRightDrawer();
        host.hideSoftKeyboardForDrawer();
        host.mobileRightDrawerOpen = true;
        refreshRightDrawerContent();
        host.drawerScrim.animate().cancel();
        host.mobileRightDrawerHost.animate().cancel();
        host.drawerScrim.setVisibility(View.VISIBLE);
        host.drawerScrim.setAlpha(0f);
        host.drawerScrim.animate().alpha(1f).setDuration(200).start();

        int width = drawerWidthPx();
        host.mobileRightDrawerHost.setVisibility(View.VISIBLE);
        host.mobileRightDrawerHost.setTranslationX(width);
        host.mobileRightDrawerHost.animate().translationX(0f).setDuration(220).start();
    }

    void closeRightDrawer() {
        if (!host.mobileRightDrawerOpen) return;
        host.mobileRightDrawerOpen = false;
        if (host.drawerScrim != null && !host.mobileDrawerOpen) {
            host.drawerScrim.animate().cancel();
            host.drawerScrim.animate().alpha(0f).setDuration(180)
                    .withEndAction(() -> {
                        if (!host.mobileDrawerOpen && !host.mobileRightDrawerOpen && host.drawerScrim != null) {
                            host.drawerScrim.setVisibility(View.GONE);
                        }
                    }).start();
        }
        if (host.mobileRightDrawerHost != null) {
            int width = drawerWidthPx();
            host.mobileRightDrawerHost.animate().cancel();
            host.mobileRightDrawerHost.animate().translationX(width).setDuration(190)
                    .withEndAction(() -> {
                        if (!host.mobileRightDrawerOpen && host.mobileRightDrawerHost != null) {
                            host.mobileRightDrawerHost.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }
}
