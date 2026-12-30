package io.github.shellmind;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一键快捷语与自定义场景弹窗 + 首页极简可折叠「一键快捷语」轻条构建器：
 * 从 {@link MainActivity} 拆出，统一管理预置/自定义自然语言指令模板的执行、排序、新建、删除与首页可折叠轻条。
 */
final class QuickScenesDialogController {

    static final int DEFAULT_STRIP_MAX_ITEMS = 4;

    private final MainActivity host;

    QuickScenesDialogController(MainActivity host) {
        this.host = host;
    }

    /**
     * 纯静态辅助：截取首页轻条展示的前 N 条快捷语（便于纯 JVM 单元测试验证）。
     */
    static List<QuickSceneVault.SceneCard> selectQuickStripPreview(
            List<QuickSceneVault.SceneCard> allScenes,
            int maxCount
    ) {
        if (allScenes == null || allScenes.isEmpty() || maxCount <= 0) {
            return Collections.emptyList();
        }
        int limit = Math.min(allScenes.size(), maxCount);
        List<QuickSceneVault.SceneCard> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            QuickSceneVault.SceneCard item = allScenes.get(i);
            if (item != null) out.add(item);
        }
        return out;
    }

    /**
     * 构建/刷新首页极简可折叠「一键快捷语」轻条：
     * - 折叠态（expanded == false）完全不占位（GONE），避免首页信息噪音；
     * - 展开态（expanded == true）呈现极简 2×2 胶囊网格（零横滑、零固定 dp 高度）+「管理全部 / 收起」。
     */
    void renderCollapsibleQuickScenesStrip(
            LinearLayout container,
            boolean expanded,
            Runnable onCollapseRequested
    ) {
        if (container == null) return;
        container.removeAllViews();
        if (!expanded) {
            container.setVisibility(View.GONE);
            return;
        }
        ThemeManager theme = host.currentTheme();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), textPrimary);

        List<QuickSceneVault.SceneCard> preview = selectQuickStripPreview(
                QuickSceneVault.listScenes(host), DEFAULT_STRIP_MAX_ITEMS);
        if (preview.isEmpty()) {
            container.setVisibility(View.GONE);
            return;
        }

        container.setVisibility(View.VISIBLE);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(host.dp(12), host.dp(6), host.dp(12), host.dp(4));

        LinearLayout card = host.makeCard(theme.surface, theme.border, 14);
        card.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));

        LinearLayout header = new LinearLayout(host);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBaselineAligned(false);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, host.dp(8));

        TextView tvTitle = new TextView(host);
        tvTitle.setText("一键快捷语");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(12.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvTitle);

        TextView tvManage = new TextView(host);
        tvManage.setText("管理全部");
        tvManage.setTextColor(accentText);
        tvManage.setTextSize(11.8f);
        tvManage.setTypeface(null, Typeface.BOLD);
        tvManage.setPadding(host.dp(8), host.dp(2), host.dp(8), host.dp(2));
        tvManage.setOnClickListener(v -> {
            if (onCollapseRequested != null) onCollapseRequested.run();
            showQuickScenesDialog();
        });
        header.addView(tvManage);

        TextView tvHide = new TextView(host);
        tvHide.setText("收起");
        tvHide.setTextColor(textSub);
        tvHide.setTextSize(11.8f);
        tvHide.setPadding(host.dp(6), host.dp(2), host.dp(2), host.dp(2));
        tvHide.setOnClickListener(v -> {
            if (onCollapseRequested != null) onCollapseRequested.run();
        });
        header.addView(tvHide);
        card.addView(header);

        for (int i = 0; i < preview.size(); i += 2) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            if (i > 0) {
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = host.dp(6);
                row.setLayoutParams(rlp);
            }
            addQuickStripChip(row, preview.get(i), surfaceColor, borderColor, textPrimary,
                    i + 1 < preview.size(), onCollapseRequested);
            if (i + 1 < preview.size()) {
                addQuickStripChip(row, preview.get(i + 1), surfaceColor, borderColor, textPrimary,
                        false, onCollapseRequested);
            }
            card.addView(row);
        }

        container.addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addQuickStripChip(
            LinearLayout row,
            final QuickSceneVault.SceneCard scene,
            int fillColor,
            int borderColor,
            int fgColor,
            boolean addEndGap,
            final Runnable onCollapseRequested
    ) {
        TextView chip = new TextView(host);
        chip.setText(scene.title);
        chip.setTextColor(fgColor);
        chip.setTextSize(12f);
        chip.setTypeface(null, Typeface.BOLD);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMinHeight(host.dp(34));
        chip.setPadding(host.dp(10), host.dp(7), host.dp(10), host.dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        bg.setCornerRadius(host.dp(10));
        chip.setBackground(bg);
        chip.setOnClickListener(v -> {
            if (onCollapseRequested != null) onCollapseRequested.run();
            executeSceneCard(scene);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (addEndGap) lp.setMarginEnd(host.dp(6));
        row.addView(chip, lp);
    }

    void executeSceneCard(QuickSceneVault.SceneCard scene) {
        if (scene == null) return;
        if ("camera_vision".equals(scene.actionHint)) {
            host.launchUnifiedCameraEntry(false);
        } else {
            host.openLocalAssistantChat(null);
            host.removeWelcomeCardIfPresent();
            CommandCoordinator.dispatchAsync(host, scene.prompt, false);
        }
    }

    void showQuickScenesDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(16), host.dp(12), host.dp(16), host.dp(8));
        scroll.addView(box);

        TextView tvSub = new TextView(host);
        tvSub.setText("点击任意快捷语立即执行，也可自定义你的高频自然语言指令。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, 0, 0, host.dp(10));
        box.addView(tvSub);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        List<QuickSceneVault.SceneCard> scenes = QuickSceneVault.listScenes(host);
        for (int i = 0; i < scenes.size(); i++) {
            final int idx = i;
            final QuickSceneVault.SceneCard scene = scenes.get(i);
            LinearLayout card = host.makeCard(theme.surface, theme.border, 12);

            TextView tvTitle = new TextView(host);
            tvTitle.setText(scene.title + " · " + scene.category);
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            card.addView(tvTitle);

            TextView tvPrompt = new TextView(host);
            tvPrompt.setText(scene.prompt);
            tvPrompt.setTextColor(textSub);
            tvPrompt.setTextSize(11.8f);
            tvPrompt.setMaxLines(2);
            tvPrompt.setEllipsize(TextUtils.TruncateAt.END);
            tvPrompt.setPadding(0, host.dp(3), 0, host.dp(8));
            card.addView(tvPrompt);

            LinearLayout actRow = new LinearLayout(host);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            actRow.setBaselineAligned(false);
            host.addFlexBtnHelper(actRow, "立即运行", theme.accent, theme.primaryBtnFg, v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                executeSceneCard(scene);
            });
            if (idx > 0) {
                host.addFlexBtnHelper(actRow, "上移", theme.bg, theme.textPrimary, v -> {
                    QuickSceneVault.moveScene(host, idx, idx - 1);
                    host.refreshRedesignChromeAndPages();
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showQuickScenesDialog();
                });
            }
            host.addFlexBtnHelper(actRow, "删除", theme.bg, theme.textPrimary, v -> {
                QuickSceneVault.deleteScene(host, scene.id);
                host.toast("已删除「" + scene.title + "」");
                host.refreshRedesignChromeAndPages();
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showQuickScenesDialog();
            });
            card.addView(actRow);
            box.addView(card);
        }

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("一键快捷语")
                .setView(scroll)
                .setPositiveButton("新建指令", (d, w) -> showCreateQuickSceneDialog())
                .setNeutralButton("恢复默认", (d, w) -> {
                    QuickSceneVault.resetToDefaults(host);
                    host.toast("已恢复默认快捷语模板");
                    host.refreshRedesignChromeAndPages();
                    showQuickScenesDialog();
                })
                .setNegativeButton("关闭", null));
    }

    void showCreateQuickSceneDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(4));

        EditText etTitle = new EditText(host);
        etTitle.setHint("快捷语标题（如：晚间账单汇总）");
        etTitle.setTextColor(textPrimary);
        etTitle.setHintTextColor(textSub);
        etTitle.setSingleLine(true);
        etTitle.setMinHeight(host.dp(40));
        form.addView(etTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        EditText etPrompt = new EditText(host);
        etPrompt.setHint("点一下要让助理帮你做什么…");
        etPrompt.setTextColor(textPrimary);
        etPrompt.setHintTextColor(textSub);
        etPrompt.setMinLines(3);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = host.dp(8);
        form.addView(etPrompt, plp);

        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("新建一键快捷语")
                .setView(form)
                .setPositiveButton("保存", (d, w) -> {
                    String title = etTitle.getText() != null ? etTitle.getText().toString().trim() : "";
                    String prompt = etPrompt.getText() != null ? etPrompt.getText().toString().trim() : "";
                    try {
                        QuickSceneVault.addScene(host, title, prompt, "自定义", "chat");
                        host.toast("已保存快捷语「" + title + "」");
                        host.refreshRedesignChromeAndPages();
                        showQuickScenesDialog();
                    } catch (Throwable err) {
                        SelfDiagnostics.log("QUICK_SCENE", "addScene err: " + err.getMessage());
                        String msg = err instanceof IllegalArgumentException && err.getMessage() != null
                                && err.getMessage().trim().length() <= 32
                                && !err.getMessage().matches(".*[A-Za-z]{4,}.*")
                                ? err.getMessage().trim()
                                : "保存失败，请检查标题和内容是否填写完整";
                        host.toast(msg);
                    }
                })
                .setNegativeButton("取消", null));
    }
}
