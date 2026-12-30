package io.github.shellmind;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 随身口袋（取件码/临时备忘）、本地长期偏好记忆、记忆出处脚印与历史会话管理弹窗控制器：
 * 从 {@link MainActivity} 拆出，聚合全部手机独立记忆与会话管理交互。
 */
final class PocketAndMemoryDialogController {

    private final MainActivity host;

    PocketAndMemoryDialogController(MainActivity host) {
        this.host = host;
    }

    void showEditPocketItemDialog(long itemId, String curTopic, String curNote) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(8));
        box.setBackgroundColor(Color.TRANSPARENT);

        box.addView(host.makeFieldLabel("标题 / 摘要"));
        EditText etTopic = host.makeStyledEdit(curTopic, "简短标题（如 菜鸟驿站取件码）", false);
        etTopic.setSingleLine(true);
        etTopic.setEllipsize(TextUtils.TruncateAt.END);
        etTopic.setMinHeight(host.dp(40));
        box.addView(etTopic);

        box.addView(host.makeFieldLabel("详细内容"));
        EditText etNote = host.makeStyledEdit(curNote, "完整备忘内容或备注…", false);
        etNote.setSingleLine(false);
        etNote.setMinLines(2);
        etNote.setMaxLines(4);
        box.addView(etNote);

        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("编辑随手备忘")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String newTopic = etTopic.getText().toString().trim();
                    String newNote = etNote.getText().toString().trim();
                    if (newTopic.isEmpty() && newNote.isEmpty()) {
                        host.toast("内容不能为空");
                        return;
                    }
                    if (newTopic.isEmpty()) {
                        newTopic = newNote.length() > 18 ? newNote.substring(0, 18) : newNote;
                    }
                    boolean ok = DualMemoryVault.updatePocketItem(host, itemId, newTopic, newNote);
                    host.toast(ok ? "已更新备忘" : "未找到该条备忘");
                    host.renderActiveTabPanel();
                    host.refreshDrawerData();
                })
                .setNegativeButton("取消", null));
    }

    void showPocketManagerDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int accentColor = ThemeManager.parseColorSafe(theme.accent, textPrimary);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(14), host.dp(18), host.dp(8));
        scroll.addView(box);

        JSONArray pocket = DualMemoryVault.loadPocketItems(host, false);
        int shown = 0;
        final AlertDialog[] dlgRef = new AlertDialog[1];
        for (int i = 0; i < pocket.length(); i++) {
            JSONObject item = pocket.optJSONObject(i);
            if (item == null) continue;
            String st = item.optString("status", "active");
            if ("expired".equals(st)) continue;
            shown++;
            final String idStr = item.optString("id", "");
            final String topic = item.optString("topic", "").trim();
            final String note = item.optString("note", "").trim();
            final boolean done = "done".equals(st);

            LinearLayout card = host.makeCard(theme.surface, theme.border, 13);
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout col = new LinearLayout(host);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvT = new TextView(host);
            tvT.setText(topic);
            tvT.setTextColor(textPrimary);
            tvT.setTextSize(13.8f);
            tvT.setTypeface(null, Typeface.BOLD);
            if (done) tvT.setPaintFlags(tvT.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            col.addView(tvT);

            if (!note.isEmpty()) {
                TextView tvN = new TextView(host);
                tvN.setText(note);
                tvN.setTextColor(textSub);
                tvN.setTextSize(11.8f);
                tvN.setPadding(0, host.dp(2), 0, 0);
                col.addView(tvN);
            }
            row.addView(col);

            TextView tvAct = new TextView(host);
            tvAct.setText(done ? "已完成" : "标完成");
            tvAct.setTextColor(done ? textSub : accentColor);
            tvAct.setTextSize(12.2f);
            tvAct.setTypeface(null, Typeface.BOLD);
            tvAct.setPadding(host.dp(10), host.dp(4), host.dp(2), host.dp(4));
            row.addView(tvAct);
            card.addView(row);
            card.setAlpha(done ? 0.55f : 1f);
            card.setOnClickListener(v -> {
                if (!done) {
                    DualMemoryVault.markPocketDone(host, !idStr.isEmpty() ? idStr : topic);
                    host.refreshDrawerData();
                    host.refreshRedesignChromeAndPages();
                    host.toast("已标为完成");
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showPocketManagerDialog();
                }
            });
            box.addView(card);
        }

        if (shown == 0) {
            TextView empty = new TextView(host);
            empty.setText("当前还没有取件码或临时备忘。点下方「记一条」可随时记录，断网也完全可用。");
            empty.setTextColor(textSub);
            empty.setTextSize(12.8f);
            empty.setLineSpacing(host.dp(2), 1.0f);
            box.addView(empty);
        }

        boolean autoPickupEnabled = ShellMindNotificationService.isNotificationAccessEnabled(host);
        LinearLayout autoCard = host.makeCard(theme.surface, theme.border, 12);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aclp.topMargin = host.dp(10);
        autoCard.setLayoutParams(aclp);
        TextView tvAuto = new TextView(host);
        tvAuto.setText(autoPickupEnabled
                ? "快递取件码自动收集已开启：收到快递通知会自动存入这里。"
                : "开启通知读取后，收到快递短信或通知会自动帮你提取取件码。");
        tvAuto.setTextColor(textSub);
        tvAuto.setTextSize(12f);
        autoCard.addView(tvAuto);
        if (!autoPickupEnabled) {
            Button btnAuto = host.makeActionBtn("开启自动收取件码", theme.bg, theme.textPrimary);
            host.applyBtnHeightSpec(btnAuto, 36, 10, 6);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = host.dp(8);
            btnAuto.setLayoutParams(blp);
            btnAuto.setOnClickListener(v -> host.launchSettingsIntentWithFallback(
                    new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
            autoCard.addView(btnAuto);
        }
        box.addView(autoCard);

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("取件码与临时备忘")
                .setView(scroll)
                .setPositiveButton("记一条", (d, w) -> host.showQuickTempMemoDialog())
                .setNegativeButton("关闭", null));
    }

    /** 格式化记忆卡来源标注（纯 JVM 可单测）：清晰区分「来自讨论帖 / 电脑同步 / 本机」。 */
    static String formatMemoryCardBadge(DualMemoryVault.MemoryCard card) {
        if (card == null) return "本机";
        return card.category + " · " + card.sourceDisplayLabel();
    }

    void showMemoryManagerDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int accentColor = ThemeManager.parseColorSafe(theme.accent, textPrimary);

        LinearLayout container = new LinearLayout(host);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(8));
        container.setBackgroundColor(Color.TRANSPARENT);

        final List<DualMemoryVault.MemoryCard> allCards = host.getEffectiveMemoryCardsSnapshot();
        final AlertDialog[] dlgRef = new AlertDialog[1];

        EditText etSearch = host.makeStyledEdit("", "搜索记忆关键词（如 习惯、讨论、方案）", false);
        etSearch.setSingleLine(true);
        etSearch.setEllipsize(TextUtils.TruncateAt.END);
        etSearch.setMinHeight(host.dp(40));
        container.addView(etSearch);

        TextView tvSearchSummary = new TextView(host);
        tvSearchSummary.setTextColor(textSub);
        tvSearchSummary.setTextSize(11.5f);
        tvSearchSummary.setPadding(host.dp(2), host.dp(6), host.dp(2), host.dp(6));
        container.addView(tvSearchSummary);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f));

        Runnable renderList = () -> {
            String query = etSearch.getText() != null ? etSearch.getText().toString().trim() : "";
            List<DualMemoryVault.MemoryCard> matched = query.isEmpty()
                    ? allCards
                    : DualMemoryVault.searchMemoryCardsLocal(host, allCards, query);
            listBox.removeAllViews();
            if (allCards.isEmpty()) {
                tvSearchSummary.setText("当前共 0 条记忆（离线本地检索随时可用）");
                TextView tvEmpty = new TextView(host);
                tvEmpty.setText("还没有记住的长期偏好。平时在聊天里说一句「以后订酒店优先选靠地铁的」，我就会自动记在这里，下次直接「照上次的来」。");
                tvEmpty.setTextColor(textSub);
                tvEmpty.setTextSize(12.8f);
                tvEmpty.setLineSpacing(host.dp(3), 1.0f);
                listBox.addView(tvEmpty);
                return;
            }
            tvSearchSummary.setText(query.isEmpty()
                    ? ("共 " + allCards.size() + " 条记忆 · 支持本地关键词秒搜")
                    : ("找到 " + matched.size() + " / " + allCards.size() + " 条相关记忆"));
            if (matched.isEmpty()) {
                TextView tvNoHit = new TextView(host);
                tvNoHit.setText("没有找到与「" + query + "」相关的记忆，试试换个关键词。");
                tvNoHit.setTextColor(textSub);
                tvNoHit.setTextSize(12.6f);
                tvNoHit.setPadding(host.dp(2), host.dp(8), host.dp(2), host.dp(8));
                listBox.addView(tvNoHit);
                return;
            }
            for (final DualMemoryVault.MemoryCard cardItem : matched) {
                LinearLayout row = host.makeCard(theme.surface, theme.border, 13);
                row.setAlpha(cardItem.stale ? 0.55f : 1f);

                LinearLayout top = new LinearLayout(host);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setBaselineAligned(false);
                top.setGravity(Gravity.CENTER_VERTICAL);

                TextView tvCat = new TextView(host);
                tvCat.setText(formatMemoryCardBadge(cardItem));
                tvCat.setTextColor(accentColor);
                tvCat.setTextSize(11.5f);
                tvCat.setTypeface(null, Typeface.BOLD);
                tvCat.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(tvCat);

                TextView tvToggle = new TextView(host);
                tvToggle.setText(cardItem.stale ? "恢复" : "标过时");
                tvToggle.setTextColor(textSub);
                tvToggle.setTextSize(11.8f);
                tvToggle.setTypeface(null, Typeface.BOLD);
                tvToggle.setPadding(host.dp(8), host.dp(2), host.dp(2), host.dp(2));
                tvToggle.setOnClickListener(v -> host.confirmAndMarkMemoryCardStale(
                        cardItem,
                        !cardItem.stale,
                        () -> {
                            if (dlgRef[0] != null && dlgRef[0].isShowing()) dlgRef[0].dismiss();
                            showMemoryManagerDialog();
                        }));
                top.addView(tvToggle);
                row.addView(top);

                TextView tvBody = new TextView(host);
                tvBody.setText(cardItem.text);
                tvBody.setTextColor(textPrimary);
                tvBody.setTextSize(13f);
                tvBody.setPadding(0, host.dp(5), 0, 0);
                row.addView(tvBody);
                listBox.addView(row);
            }
        };

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderList.run(); }
        });
        renderList.run();

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("习惯与「照上次」（" + allCards.size() + " 条）")
                .setView(container)
                .setPositiveButton("照上次的来", (d, w) -> host.triggerRepeatLastHabitOrPrompt())
                .setNegativeButton("关闭", null));
    }

    void showMemoryRefsSheetDialog(final List<ExoRemoteClient.MemoryRef> refs, final boolean isDemoOnly) {
        ThemeManager theme = host.currentTheme();
        if (refs == null || refs.isEmpty() || theme == null) return;
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(14), host.dp(18), host.dp(8));
        scroll.addView(box);

        TextView tvSub = new TextView(host);
        tvSub.setText(isDemoOnly
                ? "以下为演示用的示例记忆出处，点「标为过时」仅在演示中体验，不会改写真实记忆。"
                : "以下为电脑端在本次回答中实际参考的记忆条目，若某条已不再适用可一键标为过时。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setLineSpacing(host.dp(2), 1.0f);
        tvSub.setPadding(0, 0, 0, host.dp(10));
        box.addView(tvSub);

        final List<ExoRemoteClient.MemoryRef> workingRefs = isDemoOnly
                ? new ArrayList<>(host.offlineDemoController.getDemoMemoryRefs())
                : new ArrayList<>(refs);

        for (final ExoRemoteClient.MemoryRef ref : workingRefs) {
            if (ref == null) continue;
            LinearLayout card = host.makeCard(theme.surface, theme.border, 12);
            card.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));

            LinearLayout head = new LinearLayout(host);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setBaselineAligned(false);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(host);
            tvTitle.setText(ref.displayTitle());
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13.2f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(tvTitle);

            final boolean[] staleFlag = new boolean[]{ref.stale};
            final TextView tvStaleBtn = host.makeSubtleTextLink(staleFlag[0] ? "已标过时" : "标为过时");
            tvStaleBtn.setOnClickListener(v -> {
                boolean nextStale = !staleFlag[0];
                if (isDemoOnly) {
                    staleFlag[0] = nextStale;
                    tvStaleBtn.setText(nextStale ? "已标过时" : "标为过时");
                    host.offlineDemoController.markDemoMemoryStale(ref.id, nextStale);
                    host.toast(nextStale ? "演示体验：已标为过时（未写入真实记忆）" : "演示体验：已恢复有效");
                } else {
                    host.confirmAndMarkMemoryCardStale(ref.toMemoryCard(), nextStale, () -> {
                        staleFlag[0] = nextStale;
                        tvStaleBtn.setText(nextStale ? "已标过时" : "标为过时");
                    });
                }
            });
            head.addView(tvStaleBtn);
            card.addView(head);

            TextView tvBody = new TextView(host);
            tvBody.setText(ref.displayExcerpt());
            tvBody.setTextColor(textSub);
            tvBody.setTextSize(12.2f);
            tvBody.setLineSpacing(host.dp(2), 1.0f);
            tvBody.setPadding(0, host.dp(5), 0, 0);
            card.addView(tvBody);

            if (ref.hasDiscussionSource() || !ref.path.isEmpty()) {
                TextView tvPath = new TextView(host);
                String meta = ref.hasDiscussionSource()
                        ? ref.sourceDisplayLabel()
                        : ref.path;
                tvPath.setText(meta);
                tvPath.setTextColor(textMuted);
                tvPath.setTextSize(11f);
                tvPath.setPadding(0, host.dp(4), 0, 0);
                card.addView(tvPath);
            }
            box.addView(card);
        }

        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("本次参考的记忆（" + workingRefs.size() + " 条）")
                .setView(scroll)
                .setNegativeButton("关闭", null));
    }

    void showSessionManagerDialog() {
        ThemeManager theme = host.currentTheme();
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(host);
        List<HarnessSessionStore.SessionMeta> sessions = HarnessSessionStore.listSessions(host);

        ScrollView sv = new ScrollView(host);
        sv.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(host.dp(16), host.dp(12), host.dp(16), host.dp(12));
        root.setBackgroundColor(Color.TRANSPARENT);
        sv.addView(root);

        TextView sub = new TextView(host);
        sub.setText("当前对话：" + active.title + "（" + active.messageCount + " 条记录）");
        sub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        sub.setTextSize(12f);
        sub.setPadding(0, 0, 0, host.dp(8));
        root.addView(sub);

        LinearLayout quickRow = new LinearLayout(host);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setBaselineAligned(false);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickRow.setPadding(0, 0, 0, host.dp(10));
        quickRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button btnRename = host.makeActionBtn("重命名", theme.surface, theme.textPrimary);
        Button btnCompact = host.makeActionBtn("精简历史记录", theme.surface, theme.textPrimary);
        Button btnDelete = host.makeActionBtn("删除当前", theme.redSoftHex(), theme.redTextHex());

        host.applyBtnHeightSpec(btnRename, 36, 6, 6);
        host.applyBtnHeightSpec(btnCompact, 36, 6, 6);
        host.applyBtnHeightSpec(btnDelete, 36, 6, 6);

        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        q1.setMarginEnd(host.dp(6));
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f);
        q2.setMarginEnd(host.dp(6));
        LinearLayout.LayoutParams q3 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        btnRename.setLayoutParams(q1);
        btnCompact.setLayoutParams(q2);
        btnDelete.setLayoutParams(q3);
        btnRename.setTextSize(11.5f);
        btnCompact.setTextSize(11.5f);
        btnDelete.setTextSize(11.5f);

        quickRow.addView(btnRename);
        quickRow.addView(btnCompact);
        quickRow.addView(btnDelete);
        root.addView(quickRow);

        Button btnExportMd = host.makeActionBtn("导出并分享对话", theme.surface, theme.textPrimary);
        btnExportMd.setTextSize(12f);
        host.applyBtnHeightSpec(btnExportMd, 38, 10, 7);
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        exLp.setMargins(0, 0, 0, host.dp(10));
        btnExportMd.setLayoutParams(exLp);
        btnExportMd.setOnClickListener(v -> {
            String res = CommandCoordinator.exportAndShareActiveSession(host, active.id, true);
            host.toastLong(res);
        });
        root.addView(btnExportMd);

        final AlertDialog[] dlgHolder = new AlertDialog[1];

        btnRename.setOnClickListener(v -> {
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            LinearLayout rBox = new LinearLayout(host);
            rBox.setOrientation(LinearLayout.VERTICAL);
            rBox.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(6));
            EditText etName = host.makeStyledEdit(active.title, "输入新会话标题", false);
            rBox.addView(etName);
            host.showThemedDialog(host.createThemedDialogBuilder()
                    .setTitle("重命名当前会话")
                    .setView(rBox)
                    .setPositiveButton("保存", (d, w) -> {
                        String nt = etName.getText().toString().trim();
                        if (!nt.isEmpty()) {
                            HarnessSessionStore.renameSession(host, active.id, nt);
                            host.syncLocalSessionTitleToRecentSpaces(active.id, nt);
                            host.syncSessionBarFromDiskQuietly();
                            host.refreshDrawerData();
                            host.refreshRedesignChromeAndPages();
                        }
                    })
                    .setNegativeButton("取消", null));
        });

        btnCompact.setOnClickListener(v -> {
            if (CommandCoordinator.isAgentLoopRunning()) {
                Toast.makeText(host.getApplicationContext(), "任务执行中，请稍后再精简历史记录", Toast.LENGTH_SHORT).show();
                return;
            }
            int removed = HarnessSessionStore.compactLlmHistory(host, active.id, 8);
            CommandCoordinator.reloadActiveSessionIntoMemory(host);
            host.renderActiveHarnessTimeline();
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            Toast.makeText(host.getApplicationContext(),
                    removed > 0 ? "已精简历史记录（清理 " + removed + " 条旧消息）" : "当前历史记录已足够精简",
                    Toast.LENGTH_SHORT).show();
        });

        btnDelete.setOnClickListener(v -> {
            if (CommandCoordinator.isAgentLoopRunning()) {
                Toast.makeText(host.getApplicationContext(), "任务执行中，请先停止再删除会话", Toast.LENGTH_SHORT).show();
                return;
            }
            host.confirmAndDeleteLocalSession(active.id, active.title, () -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            });
        });

        TextView listHeader = new TextView(host);
        listHeader.setText("全部对话（点击切换，点右侧删除或长按管理）：");
        listHeader.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        listHeader.setTextSize(12f);
        listHeader.setTypeface(null, Typeface.BOLD);
        listHeader.setPadding(0, host.dp(2), 0, host.dp(6));
        root.addView(listHeader);

        for (final HarnessSessionStore.SessionMeta s : sessions) {
            boolean isCur = s.id.equals(active.id);
            String stLabel;
            if (HarnessSessionStore.STATUS_RUNNING.equals(s.status)) {
                stLabel = "运行中";
            } else if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(s.status)) {
                stLabel = "待接手";
            } else {
                stLabel = "空闲";
            }

            LinearLayout row = host.makeCard(
                    isCur ? theme.inputBg : theme.surface,
                    isCur ? theme.borderStrong : theme.border,
                    12);
            LinearLayout rowInner = new LinearLayout(host);
            rowInner.setOrientation(LinearLayout.HORIZONTAL);
            rowInner.setBaselineAligned(false);
            rowInner.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout infoCol = new LinearLayout(host);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            infoCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvTitle = new TextView(host);
            tvTitle.setText((isCur ? "[当前] " : "") + s.title);
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvTitle.setTextSize(13f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            infoCol.addView(tvTitle);

            TextView tvMeta = new TextView(host);
            tvMeta.setText(s.messageCount + " 条记录 · " + stLabel);
            tvMeta.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvMeta.setTextSize(11.5f);
            tvMeta.setPadding(0, host.dp(2), 0, 0);
            infoCol.addView(tvMeta);
            rowInner.addView(infoCol);

            TextView tvDel = new TextView(host);
            tvDel.setText("删除");
            tvDel.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
            tvDel.setTextSize(12f);
            tvDel.setTypeface(null, Typeface.BOLD);
            tvDel.setPadding(host.dp(10), host.dp(6), host.dp(4), host.dp(6));
            tvDel.setOnClickListener(v -> host.confirmAndDeleteLocalSession(s.id, s.title, () -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                showSessionManagerDialog();
            }));
            rowInner.addView(tvDel);
            row.addView(rowInner);

            row.setOnClickListener(v -> {
                if (CommandCoordinator.isAgentLoopRunning()) {
                    host.toast("当前有任务正在执行，请先等待完成或点 [急停]");
                    return;
                }
                HarnessSessionStore.switchSession(host, s.id);
                CommandCoordinator.reloadActiveSessionIntoMemory(host);
                host.openLocalAssistantChat(s.id);
                host.renderActiveHarnessTimeline();
                host.refreshDrawerData();
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            });
            row.setOnLongClickListener(v -> {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                host.showLocalSessionLongPressMenuById(s.id);
                return true;
            });
            root.addView(row);
        }

        dlgHolder[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("历史对话管理")
                .setView(sv)
                .setPositiveButton("＋ 新对话", (d, w) -> host.createAndSwitchNewSession())
                .setNegativeButton("关闭", null));
    }
}
