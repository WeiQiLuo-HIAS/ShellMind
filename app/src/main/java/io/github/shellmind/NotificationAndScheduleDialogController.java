package io.github.shellmind;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.TimeZone;

/**
 * 通知聚合中枢与自然语言定时任务弹窗控制器：
 * 从 {@link MainActivity} 拆出，统一承载：
 * 1. 自然语言定时/循环提醒与系统日历创建、查看与取消；
 * 2. 通知读取授权引导与近 24 小时重要通知简报；
 * 3. 6 类结构化提取卡片（取件码/取餐码/取票码/车次/航班/账单）的复制与核销；
 * 4. 可回复未读会话 3 选 1 Smart Reply 后台秒回。
 */
final class NotificationAndScheduleDialogController {

    private final MainActivity host;

    NotificationAndScheduleDialogController(MainActivity host) {
        this.host = host;
    }

    void showNotificationHubAndSchedulerDialog() {
        ThemeManager theme = host.currentTheme();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int accentColor = ThemeManager.parseColorSafe(theme.accent, Color.DKGRAY);
        int accentOn = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);
        int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), accentColor);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(16), host.dp(14), host.dp(16), host.dp(10));
        scroll.addView(box);

        TextView tvIntro = new TextView(host);
        tvIntro.setText("一句话设提醒或写系统日历，集中看快递取件码、行程、账单，还能后台一键秒回未读消息。");
        tvIntro.setTextColor(textSub);
        tvIntro.setTextSize(12f);
        tvIntro.setPadding(0, 0, 0, host.dp(10));
        box.addView(tvIntro);

        // 1. 自然语言定时任务输入区
        final EditText etSchedule = new EditText(host);
        etSchedule.setHint("如：早七点提醒我吃药 / 每天早上8点发简报 / 明天3点开会写日历");
        etSchedule.setTextColor(textPrimary);
        etSchedule.setHintTextColor(textSub);
        etSchedule.setTextSize(13f);
        etSchedule.setMinHeight(host.dp(42));
        etSchedule.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(surfaceColor);
        inputBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        inputBg.setCornerRadius(host.dp(10));
        etSchedule.setBackground(inputBg);
        box.addView(etSchedule, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout addBtnRow = new LinearLayout(host);
        addBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        addBtnRow.setBaselineAligned(false);
        addBtnRow.setPadding(0, host.dp(8), 0, host.dp(12));

        Button btnCreate = new Button(host);
        btnCreate.setText("创建定时 / 写日历");
        btnCreate.setAllCaps(false);
        btnCreate.setTextColor(accentOn);
        btnCreate.setTextSize(12.5f);
        btnCreate.setTypeface(null, Typeface.BOLD);
        btnCreate.setMinHeight(host.dp(38));
        btnCreate.setMinimumHeight(host.dp(38));
        btnCreate.setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9));
        GradientDrawable createBg = new GradientDrawable();
        createBg.setColor(accentColor);
        createBg.setCornerRadius(host.dp(10));
        btnCreate.setBackground(createBg);
        btnCreate.setOnClickListener(v -> {
            String raw = etSchedule.getText() != null ? etSchedule.getText().toString().trim() : "";
            if (raw.isEmpty()) {
                host.toast("请先输入定时提醒内容");
                return;
            }
            TaskSchedulerEngine.ScheduleResult res =
                    TaskSchedulerEngine.createFromNaturalLanguage(host, raw);
            if (!res.ok || res.task == null) {
                host.toast(res.message != null && !res.message.isEmpty() ? res.message : "未能识别时间表达");
                return;
            }
            host.toast(res.message);
            host.refreshRedesignChromeAndPages();
            if (res.task.syncToCalendar && !res.calendarSynced) {
                try {
                    host.startActivity(TaskSchedulerEngine.buildCalendarInsertIntent(res.task));
                } catch (Throwable ignored) {}
            }
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showNotificationHubAndSchedulerDialog();
        });
        addBtnRow.addView(btnCreate, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(addBtnRow);

        // 2. 活跃定时任务列表
        List<TaskSchedulerEngine.ScheduledTask> activeTasks = TaskSchedulerEngine.listActiveTasks(host);
        TextView tvTaskHead = new TextView(host);
        tvTaskHead.setText("进行中的定时任务（" + activeTasks.size() + "）");
        tvTaskHead.setTextColor(textPrimary);
        tvTaskHead.setTextSize(13f);
        tvTaskHead.setTypeface(null, Typeface.BOLD);
        tvTaskHead.setPadding(0, host.dp(4), 0, host.dp(6));
        box.addView(tvTaskHead);

        if (activeTasks.isEmpty()) {
            TextView tvNone = new TextView(host);
            tvNone.setText("暂无定时任务，可以在上方直接用中文说一句来创建。");
            tvNone.setTextColor(textSub);
            tvNone.setTextSize(12f);
            tvNone.setPadding(0, 0, 0, host.dp(10));
            box.addView(tvNone);
        } else {
            for (final TaskSchedulerEngine.ScheduledTask t : activeTasks) {
                LinearLayout row = host.makeCard(theme.surface, theme.border, 12);
                TextView tvT = new TextView(host);
                tvT.setText(t.title + " · " + t.repeatRule.label);
                tvT.setTextColor(textPrimary);
                tvT.setTextSize(12.8f);
                tvT.setTypeface(null, Typeface.BOLD);
                row.addView(tvT);

                TextView tvTime = new TextView(host);
                tvTime.setText("下次触发：" + TaskSchedulerEngine.formatReadableTime(
                        t.nextTriggerAt, TimeZone.getDefault()));
                tvTime.setTextColor(textSub);
                tvTime.setTextSize(11.5f);
                tvTime.setPadding(0, host.dp(3), 0, host.dp(6));
                row.addView(tvTime);

                LinearLayout actRow = new LinearLayout(host);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                actRow.setBaselineAligned(false);
                host.addFlexBtnHelper(actRow, "取消此定时", theme.bg, theme.textPrimary, v -> {
                    TaskSchedulerEngine.cancelTask(host, t.id);
                    host.toast("已取消「" + t.title + "」");
                    host.refreshRedesignChromeAndPages();
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showNotificationHubAndSchedulerDialog();
                });
                row.addView(actRow);
                box.addView(row);
            }
        }

        // 3. 通知聚合中枢（6 类结构化卡片 + 简报 + 3 选 1 Smart Reply 后台秒回）
        TextView tvNotifHead = new TextView(host);
        tvNotifHead.setText("通知聚合中枢（6 类提取卡片 / 未读秒回）");
        tvNotifHead.setTextColor(textPrimary);
        tvNotifHead.setTextSize(13f);
        tvNotifHead.setTypeface(null, Typeface.BOLD);
        tvNotifHead.setPadding(0, host.dp(8), 0, host.dp(6));
        box.addView(tvNotifHead);

        boolean notifReady = ShellMindNotificationService.isNotificationAccessEnabled(host);
        if (!notifReady) {
            LinearLayout permCard = host.makeCard(theme.surface, theme.border, 12);
            TextView tvP = new TextView(host);
            tvP.setText("开启「通知读取权限」后，可自动整理取件码、取餐码、取票码、车次航班与账单，并在本页一键秒回消息。");
            tvP.setTextColor(textSub);
            tvP.setTextSize(12f);
            tvP.setPadding(0, 0, 0, host.dp(8));
            permCard.addView(tvP);
            LinearLayout pRow = new LinearLayout(host);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            pRow.setBaselineAligned(false);
            host.addFlexBtnHelper(pRow, "去开启通知读取", theme.accent, theme.primaryBtnFg, v ->
                    host.launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
            permCard.addView(pRow);
            box.addView(permCard);
        }

        NotificationVaultDb vault = NotificationVaultDb.getInstance(host);
        long now = System.currentTimeMillis();

        // 3.1 6 类结构化提取卡片（取件/取餐/取票/车次/航班/账单）
        List<NotificationInfoExtractor.ExtractedCard> cards = vault.queryCards(null, true, 8, now);
        if (cards != null && !cards.isEmpty()) {
            for (final NotificationInfoExtractor.ExtractedCard cardItem : cards) {
                if (cardItem == null) continue;
                LinearLayout cCard = host.makeCard(theme.surface, theme.border, 12);
                LinearLayout cHead = new LinearLayout(host);
                cHead.setOrientation(LinearLayout.HORIZONTAL);
                cHead.setBaselineAligned(false);
                cHead.setGravity(Gravity.CENTER_VERTICAL);

                TextView tvType = new TextView(host);
                String typeLabel = cardItem.cardType != null ? cardItem.cardType.label : "通知提取";
                tvType.setText(typeLabel);
                tvType.setTextColor(accentText);
                tvType.setTextSize(11.2f);
                tvType.setTypeface(null, Typeface.BOLD);
                tvType.setPadding(0, 0, host.dp(8), 0);
                cHead.addView(tvType);

                TextView tvCode = new TextView(host);
                tvCode.setText(cardItem.primaryCode != null && !cardItem.primaryCode.isEmpty()
                        ? cardItem.primaryCode : cardItem.title);
                tvCode.setTextColor(textPrimary);
                tvCode.setTextSize(13f);
                tvCode.setTypeface(null, Typeface.BOLD);
                tvCode.setSingleLine(true);
                tvCode.setEllipsize(TextUtils.TruncateAt.END);
                tvCode.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                cHead.addView(tvCode);
                cCard.addView(cHead);

                String summaryLine = cardItem.summary != null && !cardItem.summary.isEmpty()
                        ? cardItem.summary : cardItem.rawSnippet;
                if (summaryLine != null && !summaryLine.isEmpty()) {
                    TextView tvSum = new TextView(host);
                    tvSum.setText(summaryLine);
                    tvSum.setTextColor(textSub);
                    tvSum.setTextSize(11.6f);
                    tvSum.setMaxLines(2);
                    tvSum.setEllipsize(TextUtils.TruncateAt.END);
                    tvSum.setPadding(0, host.dp(3), 0, host.dp(6));
                    cCard.addView(tvSum);
                }

                LinearLayout cAct = new LinearLayout(host);
                cAct.setOrientation(LinearLayout.HORIZONTAL);
                cAct.setBaselineAligned(false);
                if (cardItem.primaryCode != null && !cardItem.primaryCode.isEmpty()) {
                    host.addFlexBtnHelper(cAct, "复制主码", theme.bg, theme.textPrimary, v -> {
                        copyTextToClipboard(cardItem.primaryCode);
                        host.toast("已复制：" + cardItem.primaryCode);
                    });
                }
                host.addFlexBtnHelper(cAct, "标完成", theme.bg, theme.textPrimary, v -> {
                    String key = (cardItem.dedupKey != null && !cardItem.dedupKey.isEmpty())
                            ? cardItem.dedupKey : cardItem.primaryCode;
                    vault.markCardDone(key);
                    host.toast("已标记完成");
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showNotificationHubAndSchedulerDialog();
                });
                cCard.addView(cAct);
                box.addView(cCard);
            }
        }

        // 3.2 近 24 小时通知简报卡片
        String brief = vault.buildHumanBriefText(now - 24L * 3600L * 1000L, now);
        LinearLayout briefCard = host.makeCard(theme.surface, theme.border, 12);
        TextView tvBrief = new TextView(host);
        tvBrief.setText(brief);
        tvBrief.setTextColor(textPrimary);
        tvBrief.setTextSize(12.2f);
        briefCard.addView(tvBrief);
        box.addView(briefCard);

        // 3.3 可回复未读会话：3 选 1 Smart Reply 后台秒回
        List<NotificationVaultDb.ConversationGroup> unreadGroups = vault.getUnreadConversations("", 5);
        for (final NotificationVaultDb.ConversationGroup g : unreadGroups) {
            if (!g.canReply) continue;
            LinearLayout gCard = host.makeCard(theme.surface, theme.border, 12);
            TextView tvG = new TextView(host);
            tvG.setText(g.appName + " · " + g.convTitle + "（" + g.unreadCount + " 条未读）");
            tvG.setTextColor(textPrimary);
            tvG.setTextSize(12.5f);
            tvG.setTypeface(null, Typeface.BOLD);
            gCard.addView(tvG);

            TextView tvPreview = new TextView(host);
            tvPreview.setText(g.latestPreview);
            tvPreview.setTextColor(textSub);
            tvPreview.setTextSize(11.8f);
            tvPreview.setPadding(0, host.dp(3), 0, host.dp(6));
            gCard.addView(tvPreview);

            LinearLayout replyRow = new LinearLayout(host);
            replyRow.setOrientation(LinearLayout.HORIZONTAL);
            replyRow.setBaselineAligned(false);
            for (final String replyText : g.smartReplies) {
                host.addFlexBtnHelper(replyRow, replyText, theme.bg, theme.textPrimary, v -> {
                    String res = ShellMindNotificationService.replyDirect(host, g.convTitle, replyText);
                    host.toast(res);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                });
            }
            gCard.addView(replyRow);
            box.addView(gCard);
        }

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("通知摘要与定时")
                .setView(scroll)
                .setNegativeButton("关闭", null));
    }

    private void copyTextToClipboard(String text) {
        if (text == null || text.isEmpty()) return;
        try {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("shellmind_notif_code", text));
            }
        } catch (Throwable ignored) {}
    }
}
