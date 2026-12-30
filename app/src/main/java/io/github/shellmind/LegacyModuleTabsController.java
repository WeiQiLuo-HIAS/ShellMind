package io.github.shellmind;

import android.graphics.Color;
import android.graphics.Typeface;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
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
import java.util.Locale;

/**
 * 侧边/分栏模块标签页（应用直达与配方、暂存与长期记忆、设备体检就绪卡片）渲染控制器：
 * 从 {@link MainActivity} 拆出，独立维护模块面板 UI 渲染与应用配方编辑交互。
 */
final class LegacyModuleTabsController {

    private static final String[][] ASSET_FILTERS = {
            {"all", "全部"},
            {"self", "应用状态"},
            {"oem", "手机自带 AI"},
            {"portals", "应用直达"},
            {"learned", "已学动作"},
            {"recipes", "应用配方"}
    };

    private final MainActivity host;
    private String activeAssetFilter = "all";

    LegacyModuleTabsController(MainActivity host) {
        this.host = host;
    }

    /**
     * Tab 4: 能力清单（人话能力卡片 + 快捷直达「试一下」+ 应用配方）
     */
    void renderCapabilitiesTab() {
        ThemeManager theme = host.currentTheme();
        LinearLayout mdCard = host.makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        LinearLayout topRow = new LinearLayout(host);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setBaselineAligned(false);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvT = host.makeSectionHeader("本机应用直达与能力（自动扫描）");
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnRescan = host.makeActionBtn("重扫", theme.bg, theme.textPrimary);
        host.applyBtnHeightSpec(btnRescan, 32, 10, 5);
        btnRescan.setMinWidth(host.dp(72));
        btnRescan.setMinimumWidth(host.dp(72));
        btnRescan.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnRescan.setOnClickListener(v -> {
            DeviceAssetCard.rescanAndPersist(host);
            host.renderActiveTabPanel();
            host.toast("已重新扫描本机应用与能力");
        });
        topRow.addView(tvT);
        topRow.addView(btnRescan);
        mdCard.addView(topRow);

        // 2 行 x 3 列等宽按钮网格，彻底避免窄屏下「应用配方」被挤成窄条
        LinearLayout filterGrid = new LinearLayout(host);
        filterGrid.setOrientation(LinearLayout.VERTICAL);
        filterGrid.setPadding(0, host.dp(8), 0, host.dp(4));
        for (int rowIdx = 0; rowIdx < ASSET_FILTERS.length; rowIdx += 3) {
            LinearLayout filterRow = new LinearLayout(host);
            filterRow.setOrientation(LinearLayout.HORIZONTAL);
            filterRow.setBaselineAligned(false);
            filterRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (rowIdx > 0) rowLp.topMargin = host.dp(6);
            filterRow.setLayoutParams(rowLp);
            for (int col = 0; col < 3; col++) {
                int i = rowIdx + col;
                if (i < ASSET_FILTERS.length) {
                    final String fid = ASSET_FILTERS[i][0];
                    boolean sel = fid.equals(activeAssetFilter);
                    Button fb = host.makeActionBtn(ASSET_FILTERS[i][1],
                            sel ? theme.primaryBtnBg : theme.bg,
                            sel ? theme.primaryBtnFg : theme.textPrimary);
                    fb.setTextSize(11.5f);
                    fb.setSingleLine(true);
                    fb.setEllipsize(TextUtils.TruncateAt.END);
                    host.applyBtnHeightSpec(fb, 34, 6, 5);
                    LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (col > 0) flp.setMarginStart(host.dp(6));
                    fb.setLayoutParams(flp);
                    fb.setOnClickListener(v -> {
                        activeAssetFilter = fid;
                        host.renderActiveTabPanel();
                    });
                    filterRow.addView(fb);
                } else {
                    View spacer = new View(host);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (col > 0) slp.setMarginStart(host.dp(6));
                    spacer.setLayoutParams(slp);
                    filterRow.addView(spacer);
                }
            }
            filterGrid.addView(filterRow);
        }
        mdCard.addView(filterGrid);

        LinearLayout mdBox = new LinearLayout(host);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, host.dp(6), 0, 0);
        if (!"recipes".equals(activeAssetFilter)) {
            MarkdownRenderer.renderInto(host, mdBox,
                    DeviceAssetCard.renderHumanFriendlyCapabilities(host, activeAssetFilter), theme, 13f, theme.textPrimary);
            mdCard.addView(mdBox);
        }
        host.layoutTabPanel.addView(mdCard);

        if (!"recipes".equals(activeAssetFilter) && !"self".equals(activeAssetFilter)) {
            renderCapabilityQuickTryCard();
        }

        if ("recipes".equals(activeAssetFilter) || "learned".equals(activeAssetFilter) || "all".equals(activeAssetFilter)) {
            renderAppRecipesSection();
        }
    }

    private void renderCapabilityQuickTryCard() {
        ThemeManager theme = host.currentTheme();
        JSONObject root = DeviceAssetCard.ensureLoaded(host);
        LinearLayout tryCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        tryCard.addView(host.makeSectionHeader("直接试一下"));
        int added = 0;

        boolean showPortals = "all".equals(activeAssetFilter) || "portals".equals(activeAssetFilter);
        boolean showLearned = "all".equals(activeAssetFilter) || "learned".equals(activeAssetFilter);
        boolean showOem = "oem".equals(activeAssetFilter);
        int cardCols = host.getCurrentCardCols();
        List<View> quickCards = new ArrayList<>();

        if (showLearned) {
            JSONObject routes = root.optJSONObject("verifiedRoutes");
            JSONArray names = routes != null ? routes.names() : null;
            if (names != null) {
                for (int i = 0; i < names.length() && added < 6; i++) {
                    final String key = names.optString(i, "").trim();
                    JSONObject r = routes.optJSONObject(key);
                    final String spec = r != null ? r.optString("actionSpec", "").trim() : "";
                    if (key.isEmpty() || spec.isEmpty()) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchActionSpec(host, spec);
                        host.toast(ok ? "已执行：" + key : "未能直接打开，可在 AI 对话中执行");
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("" + key, action));
                    } else {
                        addTryActionRow(tryCard, "" + key, action);
                    }
                    added++;
                }
            }
        }

        if (showPortals) {
            JSONArray portals = root.optJSONArray("appPortals");
            if (portals != null) {
                for (int i = 0; i < portals.length() && added < 8; i++) {
                    JSONObject p = portals.optJSONObject(i);
                    if (p == null) continue;
                    final String pName = p.optString("name", "").trim();
                    final String uriTpl = p.optString("uriTemplate", "").trim();
                    if (pName.isEmpty() || uriTpl.isEmpty() || uriTpl.contains("{query}")) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchUriPortal(host, uriTpl);
                        host.toast(ok ? "已打开：" + pName : "未能打开：" + pName);
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("" + pName, action));
                    } else {
                        addTryActionRow(tryCard, "" + pName, action);
                    }
                    added++;
                }
            }
            JSONArray shortcuts = root.optJSONArray("staticShortcuts");
            if (shortcuts != null) {
                for (int i = 0; i < shortcuts.length() && added < 10; i++) {
                    JSONObject sc = shortcuts.optJSONObject(i);
                    if (sc == null) continue;
                    final String label = (sc.optString("appLabel", "") + " · " + sc.optString("label", "")).trim();
                    final String spec = sc.optString("actionSpec", "").trim();
                    if (label.isEmpty() || spec.isEmpty()) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchActionSpec(host, spec);
                        host.toast(ok ? "已打开：" + label : "未能打开：" + label);
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("" + label, action));
                    } else {
                        addTryActionRow(tryCard, "" + label, action);
                    }
                    added++;
                }
            }
        }

        if (showOem) {
            JSONArray oemMatrix = OemPrivilegeDiscovery.discoverAll(host);
            for (int i = 0; i < oemMatrix.length() && added < 6; i++) {
                JSONObject item = oemMatrix.optJSONObject(i);
                if (item == null || !item.optBoolean("callable", false)) continue;
                final String role = item.optString("role", OemPrivilegeDiscovery.ROLE_AGENT_GUI);
                final String label = item.optString("name", item.optString("pkg"));
                Runnable action = () -> new Thread(() -> {
                    String msg = OemPrivilegeDiscovery.invokeByRole(host.getApplicationContext(), role, "");
                    host.runOnUiThread(() -> host.toastLong(msg));
                }).start();
                if (cardCols >= 2) {
                    quickCards.add(makeQuickTryTile("" + label, action));
                } else {
                    addTryActionRow(tryCard, "" + label, action);
                }
                added++;
            }
        }

        if (added == 0) {
            Runnable torchAction = () -> host.runQuickLocal("打开手电筒");
            Runnable docAction = () -> host.switchTab("doctor");
            if (cardCols >= 2) {
                quickCards.add(makeQuickTryTile("打开手电筒（支持一键撤回）", torchAction));
                quickCards.add(makeQuickTryTile("检查设备权限准备度", docAction));
            } else {
                addTryActionRow(tryCard, "打开手电筒（支持一键撤回）", torchAction);
                addTryActionRow(tryCard, "检查设备权限准备度", docAction);
            }
        }
        if (cardCols >= 2 && !quickCards.isEmpty()) {
            host.addResponsiveCardGrid(tryCard, quickCards, cardCols);
        }
        host.layoutTabPanel.addView(tryCard);
    }

    private LinearLayout makeQuickTryTile(String title, Runnable onTry) {
        ThemeManager theme = host.currentTheme();
        LinearLayout tile = host.makeCard(theme.bg, theme.border, 12);
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(host);
        tv.setText(title);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.2f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(host.dp(6));
        tv.setLayoutParams(tlp);

        Button btnTry = host.makeActionBtn("试一下", theme.inputBg, theme.textPrimary);
        btnTry.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnTry, 30, 10, 5);
        btnTry.setMinWidth(host.dp(60));
        btnTry.setMinimumWidth(host.dp(60));
        btnTry.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnTry.setOnClickListener(v -> onTry.run());

        row.addView(tv);
        row.addView(btnTry);
        tile.addView(row);
        return tile;
    }

    private void addTryActionRow(LinearLayout parent, String title, Runnable onTry) {
        ThemeManager theme = host.currentTheme();
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, host.dp(5), 0, host.dp(3));

        TextView tv = new TextView(host);
        tv.setText(title);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.5f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(host.dp(8));
        tv.setLayoutParams(tlp);

        Button btnTry = host.makeActionBtn("试一下", theme.bg, theme.textPrimary);
        btnTry.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnTry, 30, 10, 5);
        btnTry.setMinWidth(host.dp(64));
        btnTry.setMinimumWidth(host.dp(64));
        btnTry.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnTry.setOnClickListener(v -> onTry.run());

        row.addView(tv);
        row.addView(btnTry);
        parent.addView(row);
    }

    private void renderAppRecipesSection() {
        ThemeManager theme = host.currentTheme();
        LinearLayout recipeCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        LinearLayout headerRow = new LinearLayout(host);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = host.makeSectionHeader("已记住的应用直达配方");
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnAdd = host.makeActionBtn("新增/编辑配方", theme.primaryBtnBg, theme.primaryBtnFg);
        btnAdd.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnAdd, 30, 10, 5);
        btnAdd.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnAdd.setOnClickListener(v -> showRecipeEditorDialog(null));
        headerRow.addView(tvTitle);
        headerRow.addView(btnAdd);
        recipeCard.addView(headerRow);

        TextView tvSub = new TextView(host);
        tvSub.setText("在后台小窗查过新应用后会自动记下直达路径，下次直接 2 秒打开，也可手动添加或修改。");
        tvSub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvSub.setTextSize(11.5f);
        tvSub.setPadding(0, host.dp(4), 0, host.dp(6));
        recipeCard.addView(tvSub);

        JSONArray recipes = AppRecipeVault.listRecipesFull(host);
        if (recipes.length() == 0) {
            TextView tvEmpty = new TextView(host);
            tvEmpty.setText("暂无已保存的应用配方，点「新增/编辑配方」可手动添加。");
            tvEmpty.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(0, host.dp(4), 0, host.dp(4));
            recipeCard.addView(tvEmpty);
        } else {
            List<View> recipeCards = new ArrayList<>();
            for (int i = 0; i < recipes.length(); i++) {
                final JSONObject r = recipes.optJSONObject(i);
                if (r == null) continue;
                final String pkg = r.optString("pkg", "");
                final String appName = r.optString("appName", pkg);
                final String entryUri = r.optString("entryUriTemplate", "");
                final String stepsNote = r.optString("verifiedStepsNote", "");
                JSONArray hintsArr = r.optJSONArray("dismissHints");
                StringBuilder hintsSb = new StringBuilder();
                if (hintsArr != null) {
                    for (int h = 0; h < hintsArr.length(); h++) {
                        String hv = hintsArr.optString(h, "").trim();
                        if (!hv.isEmpty()) {
                            if (hintsSb.length() > 0) hintsSb.append(", ");
                            hintsSb.append(hv);
                        }
                    }
                }

                LinearLayout itemCard = host.makeCard(theme.bg, theme.border, 12);
                TextView tvName = new TextView(host);
                tvName.setText("" + (appName.isEmpty() ? pkg : appName));
                tvName.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tvName.setTextSize(13f);
                tvName.setTypeface(null, Typeface.BOLD);
                itemCard.addView(tvName);

                StringBuilder meta = new StringBuilder();
                if (!entryUri.isEmpty()) meta.append("直达模板: ").append(entryUri).append('\n');
                if (hintsSb.length() > 0) meta.append("弹窗消除词: ").append(hintsSb).append('\n');
                if (!stepsNote.isEmpty()) meta.append("验证步骤: ").append(stepsNote);
                if (meta.length() > 0) {
                    TextView tvMeta = new TextView(host);
                    tvMeta.setText(meta.toString().trim());
                    tvMeta.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
                    tvMeta.setTextSize(11.8f);
                    tvMeta.setPadding(0, host.dp(4), 0, host.dp(4));
                    itemCard.addView(tvMeta);
                }

                LinearLayout btnRow = new LinearLayout(host);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setBaselineAligned(false);
                btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                btnRow.setPadding(0, host.dp(4), 0, 0);

                Button btnEdit = host.makeActionBtn("编辑", theme.surface, theme.textPrimary);
                btnEdit.setTextSize(11.5f);
                host.applyBtnHeightSpec(btnEdit, 30, 10, 5);
                btnEdit.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnEdit.setOnClickListener(v -> showRecipeEditorDialog(r));

                Button btnDel = host.makeActionBtn("删除", theme.redSoftHex(), theme.redTextHex());
                btnDel.setTextSize(11.5f);
                host.applyBtnHeightSpec(btnDel, 30, 10, 5);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMarginStart(host.dp(6));
                btnDel.setLayoutParams(dlp);
                btnDel.setOnClickListener(v -> {
                    boolean ok = AppRecipeVault.deleteRecipe(host, pkg);
                    Toast.makeText(host.getApplicationContext(),
                            ok ? "已删除配方: " + pkg : "删除失败: " + pkg, Toast.LENGTH_SHORT).show();
                    host.renderActiveTabPanel();
                });

                btnRow.addView(btnEdit);
                btnRow.addView(btnDel);
                itemCard.addView(btnRow);
                recipeCards.add(itemCard);
            }
            host.addResponsiveCardGrid(recipeCard, recipeCards, host.getCurrentCardCols());
        }
        host.layoutTabPanel.addView(recipeCard);
    }

    private void showRecipeEditorDialog(JSONObject existing) {
        ScrollView sv = new ScrollView(host);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(14), host.dp(18), host.dp(10));
        box.setBackgroundColor(Color.TRANSPARENT);
        sv.addView(box);

        String initPkg = existing != null ? existing.optString("pkg", "") : "";
        String initName = existing != null ? existing.optString("appName", "") : "";
        String initUri = existing != null ? existing.optString("entryUriTemplate", "") : "";
        String initNote = existing != null ? existing.optString("verifiedStepsNote", "") : "";
        StringBuilder initHints = new StringBuilder();
        if (existing != null) {
            JSONArray ha = existing.optJSONArray("dismissHints");
            if (ha != null) {
                for (int i = 0; i < ha.length(); i++) {
                    String s = ha.optString(i, "").trim();
                    if (!s.isEmpty()) {
                        if (initHints.length() > 0) initHints.append(", ");
                        initHints.append(s);
                    }
                }
            }
        }

        box.addView(host.makeFieldLabel("应用标识包名（进阶填写，如 com.example.shop）"));
        EditText etPkg = host.makeStyledEdit(initPkg, "com.example.app", false);
        box.addView(etPkg);

        box.addView(host.makeFieldLabel("应用显示名"));
        EditText etName = host.makeStyledEdit(initName, "应用名称", false);
        box.addView(etName);

        box.addView(host.makeFieldLabel("直达页面链接模板（选填，支持 {query} 搜索词）"));
        EditText etUri = host.makeStyledEdit(initUri, "scheme://search?q={query}", false);
        box.addView(etUri);

        box.addView(host.makeFieldLabel("弹窗自动消除词（英文逗号分隔）"));
        EditText etHints = host.makeStyledEdit(initHints.toString(), "跳过, 暂不, 关闭", false);
        box.addView(etHints);

        box.addView(host.makeFieldLabel("已验证操作步骤备注"));
        EditText etSteps = host.makeStyledEdit(initNote, "描述如何直达或避坑", false);
        etSteps.setSingleLine(false);
        etSteps.setMinLines(2);
        box.addView(etSteps);

        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle(existing == null ? "新增应用配方" : "编辑应用配方")
                .setView(sv)
                .setPositiveButton("保存配方", (d, w) -> {
                    String pkg = etPkg.getText().toString().trim();
                    String appName = etName.getText().toString().trim();
                    String uri = etUri.getText().toString().trim();
                    String hintsRaw = etHints.getText().toString();
                    String note = etSteps.getText().toString().trim();

                    JSONArray hintsArr = new JSONArray();
                    for (String part : hintsRaw.split("[,，]")) {
                        String p = part.trim();
                        if (!p.isEmpty()) hintsArr.put(p);
                    }
                    try {
                        JSONObject raw = new JSONObject()
                                .put("pkg", pkg)
                                .put("appName", appName.isEmpty() ? pkg : appName)
                                .put("entryUriTemplate", uri)
                                .put("dismissHints", hintsArr)
                                .put("verifiedStepsNote", note);
                        JSONObject saved = AppRecipeVault.saveRecipe(host, raw);
                        if (saved == null) {
                            Toast.makeText(host.getApplicationContext(),
                                    "保存失败：请填写正确的应用标识包名", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(host.getApplicationContext(),
                                    "已保存配方: " + saved.optString("appName"), Toast.LENGTH_SHORT).show();
                            host.renderActiveTabPanel();
                        }
                    } catch (Throwable t) {
                        SelfDiagnostics.log("RECIPE", "saveRecipe err: " + t.getMessage());
                        Toast.makeText(host.getApplicationContext(), "保存失败，请检查填写内容后重试", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null));
    }

    /**
     * Tab 5: 备忘与长期偏好原稿
     */
    void renderMemoryTab() {
        ThemeManager theme = host.currentTheme();
        // 1. 随手临时备忘
        LinearLayout pktCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        pktCard.addView(host.makeSectionHeader("随手临时备忘（到期自动清理）"));

        LinearLayout addRow = new LinearLayout(host);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setBaselineAligned(false);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(0, host.dp(8), 0, host.dp(6));
        EditText etPkt = host.makeStyledEdit("", "随手记个取件码或待办…", false);
        etPkt.setSingleLine(true);
        etPkt.setEllipsize(TextUtils.TruncateAt.END);
        etPkt.setMinHeight(host.dp(40));
        etPkt.setPadding(host.dp(11), host.dp(8), host.dp(11), host.dp(8));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        elp.setMarginEnd(host.dp(6));
        etPkt.setLayoutParams(elp);
        Button btnAddPkt = host.makeActionBtn("+ 记下来", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnAddPkt, 40, 12, 8);
        btnAddPkt.setMinWidth(host.dp(78));
        btnAddPkt.setMinimumWidth(host.dp(78));
        btnAddPkt.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnAddPkt.setOnClickListener(v -> {
            String txt = etPkt.getText().toString().trim();
            if (!txt.isEmpty()) {
                String cleanTopic = txt.length() > 18 ? txt.substring(0, 18) : txt;
                String cleanNote = txt.length() > 18 ? txt : "";
                DualMemoryVault.addPocketItem(host, "pickup", cleanTopic, cleanNote, 24);
                host.renderActiveTabPanel();
                host.refreshDrawerData();
            }
        });
        addRow.addView(etPkt);
        addRow.addView(btnAddPkt);
        pktCard.addView(addRow);

        JSONArray activePkts = DualMemoryVault.loadPocketItems(host, true);
        if (activePkts.length() == 0) {
            TextView empty = new TextView(host);
            empty.setText("当前暂无待办或取件码（收到快递通知时也会自动帮你记下来）。");
            empty.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            empty.setTextSize(12f);
            pktCard.addView(empty);
        } else {
            for (int i = 0; i < activePkts.length(); i++) {
                JSONObject item = activePkts.optJSONObject(i);
                if (item == null) continue;
                final String rawIdStr = item.optString("id", "");
                final long itemIdLong = item.optLong("id", item.optLong("createdAt", 0L));
                final String lens = item.optString("lens", "");
                final String topic = item.optString("topic", "").trim();
                final String note = item.optString("note", "").trim();
                String lensLabel = mapPocketLensLabel(lens);

                String displayLine = "• [" + lensLabel + "] "
                        + DualMemoryVault.formatPocketDisplayLine(topic, note, "\n  ");

                LinearLayout itemRow = new LinearLayout(host);
                itemRow.setOrientation(LinearLayout.HORIZONTAL);
                itemRow.setBaselineAligned(false);
                itemRow.setGravity(Gravity.CENTER_VERTICAL);
                itemRow.setPadding(0, host.dp(5), 0, host.dp(5));

                TextView tvInfo = new TextView(host);
                tvInfo.setText(displayLine);
                tvInfo.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tvInfo.setTextSize(12.5f);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                ilp.setMarginEnd(host.dp(6));
                tvInfo.setLayoutParams(ilp);

                Button btnEdit = host.makeActionBtn("编辑", theme.bg, theme.textPrimary);
                btnEdit.setTextSize(11.5f);
                host.applyBtnHeightSpec(btnEdit, 32, 8, 5);
                btnEdit.setMinWidth(host.dp(56));
                btnEdit.setMinimumWidth(host.dp(56));
                LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                editLp.setMarginEnd(host.dp(4));
                btnEdit.setLayoutParams(editLp);
                btnEdit.setOnClickListener(v -> host.showEditPocketItemDialog(itemIdLong, topic, note));

                Button btnDone = host.makeActionBtn("标完成", theme.greenSoftHex(), theme.greenTextHex());
                btnDone.setTextSize(11.5f);
                host.applyBtnHeightSpec(btnDone, 32, 8, 5);
                btnDone.setMinWidth(host.dp(56));
                btnDone.setMinimumWidth(host.dp(56));
                btnDone.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnDone.setOnClickListener(v -> {
                    DualMemoryVault.markPocketDone(host, rawIdStr);
                    host.renderActiveTabPanel();
                    host.refreshDrawerData();
                });

                itemRow.addView(tvInfo);
                itemRow.addView(btnEdit);
                itemRow.addView(btnDone);
                pktCard.addView(itemRow);
            }
        }
        host.layoutTabPanel.addView(pktCard);

        // 2. 长期个人习惯与偏好 + 本地关键词搜索
        LinearLayout memCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        memCard.addView(host.makeSectionHeader("长期个人习惯与偏好"));

        LinearLayout searchRow = new LinearLayout(host);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setBaselineAligned(false);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(0, host.dp(8), 0, host.dp(6));
        EditText etFts = host.makeStyledEdit("", "输入关键词搜备忘…", false);
        etFts.setSingleLine(true);
        etFts.setEllipsize(TextUtils.TruncateAt.END);
        etFts.setMinHeight(host.dp(40));
        etFts.setPadding(host.dp(11), host.dp(8), host.dp(11), host.dp(8));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.setMarginEnd(host.dp(6));
        etFts.setLayoutParams(slp);
        Button btnSearch = host.makeActionBtn("搜索", theme.bg, theme.textPrimary);
        host.applyBtnHeightSpec(btnSearch, 40, 12, 8);
        btnSearch.setMinWidth(host.dp(68));
        btnSearch.setMinimumWidth(host.dp(68));
        btnSearch.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView tvSearchRes = new TextView(host);
        tvSearchRes.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvSearchRes.setTextSize(12f);
        tvSearchRes.setPadding(0, host.dp(2), 0, host.dp(6));
        tvSearchRes.setVisibility(View.GONE);
        btnSearch.setOnClickListener(v -> {
            String q = etFts.getText().toString().trim();
            tvSearchRes.setVisibility(View.VISIBLE);
            if (q.isEmpty()) {
                tvSearchRes.setText("请输入关键词后再点搜索。");
                return;
            }
            JSONArray hits = DualMemoryVault.searchMemoryFts(host, q, 5);
            if (hits.length() == 0) {
                tvSearchRes.setText("未找到与「" + q + "」相关的记录。");
                return;
            }
            StringBuilder sb = new StringBuilder("找到 " + hits.length() + " 条相关记录：\n");
            for (int i = 0; i < hits.length(); i++) {
                JSONObject h = hits.optJSONObject(i);
                if (h == null) continue;
                String hTitle = h.optString("title", "").replace("USER.md", "个人偏好").trim();
                String hBody = h.optString("body", "").trim();
                if (hBody.length() > 120) hBody = hBody.substring(0, 120) + "…";
                sb.append(i + 1).append(". ");
                if (!hTitle.isEmpty()) sb.append(hTitle).append("：");
                sb.append(hBody).append('\n');
            }
            tvSearchRes.setText(sb.toString().trim());
        });
        searchRow.addView(etFts);
        searchRow.addView(btnSearch);
        memCard.addView(searchRow);
        memCard.addView(tvSearchRes);

        memCard.addView(host.makeFieldLabel("长期个人习惯与偏好（可直接编辑，最多 2000 字）"));
        EditText etUserMd = host.makeStyledEdit(DualMemoryVault.readUserMarkdown(host), "写下你的常用偏好或习惯…", false);
        etUserMd.setSingleLine(false);
        etUserMd.setMinLines(5);
        etUserMd.setMaxLines(10);
        etUserMd.setTextSize(12f);
        memCard.addView(etUserMd);

        Button btnSaveMd = host.makeActionBtn("保存习惯设置", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnSaveMd, 38, 10, 7);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMargins(0, host.dp(8), 0, 0);
        btnSaveMd.setLayoutParams(mlp);
        btnSaveMd.setOnClickListener(v -> {
            DualMemoryVault.writeUserMarkdown(host, etUserMd.getText().toString());
            DualMemoryVault.resetFrozenSessionCache();
            host.refreshDrawerData();
            host.toast("个人习惯已保存并更新本地索引");
        });
        memCard.addView(btnSaveMd);
        host.layoutTabPanel.addView(memCard);
    }

    private static String mapPocketLensLabel(String lens) {
        if (lens == null) return "备忘";
        String l = lens.trim().toLowerCase(Locale.ROOT);
        if ("pickup".equals(l)) return "取件/临时";
        if ("errand".equals(l)) return "待办";
        if ("preference".equals(l)) return "偏好";
        return l.isEmpty() ? "备忘" : lens.trim();
    }

    void renderDoctorReadinessCards(LinearLayout reportBox, ShellMindDoctor.DoctorReport rep) {
        ThemeManager theme = host.currentTheme();
        reportBox.removeAllViews();
        if (rep == null || rep.seams == null) return;

        TextView tvSummary = new TextView(host);
        tvSummary.setText("设备准备度：" + rep.passCount + " / " + rep.seams.size() + " 项已就绪");
        tvSummary.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvSummary.setTextSize(13f);
        tvSummary.setTypeface(null, Typeface.BOLD);
        tvSummary.setPadding(0, 0, 0, host.dp(6));
        reportBox.addView(tvSummary);

        for (ShellMindDoctor.SeamResult s : rep.seams) {
            if (s == null) continue;
            boolean ok = "PASS".equals(s.status);
            LinearLayout itemCard = host.makeCard(
                    theme.bg,
                    ok ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER,
                    12);
            itemCard.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));

            LinearLayout top = new LinearLayout(host);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setBaselineAligned(false);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(host);
            tvTitle.setText(humanDoctorTitle(s.id, s.title));
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvBadge = new TextView(host);
            tvBadge.setText(ShellMindDoctor.resolveSeamStatusLabel(s, false));
            tvBadge.setTextColor(ThemeManager.parseColorSafe(
                    ok ? theme.greenTextHex() : theme.amberTextHex(), Color.DKGRAY));
            tvBadge.setTextSize(11.5f);
            tvBadge.setTypeface(null, Typeface.BOLD);

            top.addView(tvTitle);
            top.addView(tvBadge);
            itemCard.addView(top);

            TextView tvDetail = new TextView(host);
            tvDetail.setText(humanDoctorDetail(s.id, s.detail));
            tvDetail.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvDetail.setTextSize(11.5f);
            tvDetail.setPadding(0, host.dp(4), 0, 0);
            itemCard.addView(tvDetail);

            reportBox.addView(itemCard);
        }
    }

    private String humanDoctorTitle(String id, String rawTitle) {
        if ("seam-1:overlay-window".equals(id)) return "1. 悬浮球与语音小窗";
        if ("seam-2:ime-speech".equals(id)) return "2. 语音输入与识别";
        if ("seam-3:privilege-seed".equals(id)) return "3. 永久授权与临时屏幕辅助";
        if ("seam-4:stock-assistant".equals(id)) return "4. 手机自带助手与功能清单";
        if ("seam-5:notif-memory".equals(id)) return "5. 通知读取与备忘检索";
        if ("seam-6:exo-bridge".equals(id)) return "6. 电脑无线联动通道";
        return sanitizeDoctorJargon(rawTitle);
    }

    private String humanDoctorDetail(String id, String rawDetail) {
        if ("seam-2:ime-speech".equals(id)) {
            if (rawDetail != null && !rawDetail.trim().isEmpty()) {
                return sanitizeDoctorJargon(rawDetail);
            }
        }
        if ("seam-3:privilege-seed".equals(id)) {
            boolean wsSec = PrivilegeSeedManager.hasWriteSecureSettings(host);
            boolean wsSys = PrivilegeSeedManager.hasWriteSettings(host);
            boolean usage = PrivilegeSeedManager.hasUsageStats(host);
            String a11yBefore = Settings.Secure.getString(
                    host.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean zeroRest = (a11yBefore == null || !a11yBefore.contains(PrivilegeSeedManager.A11Y_COMPONENT));
            return "永久基础授权：" + (wsSec ? "已开启" : "待开启")
                    + " · 系统调节：" + (wsSys ? "已开启" : "待开启")
                    + " · 应用状态读取：" + (usage ? "已开启" : "待开启")
                    + " · 平时无障碍自动关闭：" + (zeroRest ? "正常" : "需关闭");
        }
        if ("seam-4:stock-assistant".equals(id)) {
            if (rawDetail == null || rawDetail.trim().isEmpty()) {
                return "仅使用本机内置能力";
            }
        }
        if ("seam-5:notif-memory".equals(id)) {
            boolean notifAllowed = PrivilegeSeedManager.isNotificationListenerEnabled(host);
            return "通知读取权限：" + (notifAllowed ? "已开启" : "待开启（可选）") + " · 本地备忘搜索：已开启";
        }
        if ("seam-6:exo-bridge".equals(id)) {
            return ShellMindDoctor.humanizeExoBridgeDetail(rawDetail);
        }
        return sanitizeDoctorJargon(rawDetail);
    }

    static String sanitizeDoctorJargon(String raw) {
        if (raw == null) return "";
        return raw
                .replace("[FAIL]", "待开启")
                .replace("[WARN]", "待开启")
                .replace("[PASS]", "已开启")
                .replace("`FAIL`", "待开启")
                .replace("`WARN`", "待开启")
                .replace("`PASS`", "已开启")
                .replace("WRITE_SECURE_SETTINGS", "永久基础授权")
                .replace("WRITE_SECURE", "永久基础授权")
                .replace("WRITE_SETTINGS", "系统设置修改权限")
                .replace("PACKAGE_USAGE_STATS", "应用状态读取权限")
                .replace("USAGE_STATS", "应用状态读取权限")
                .replace("FTS5 (unicode61)", "本地搜索")
                .replace("FTS4 (unicode61)", "本地搜索")
                .replace("FTS5", "本地搜索")
                .replace("FTS4", "本地搜索")
                .replace("μs", "微秒")
                .replace("桌面外骨骼", "电脑联动")
                .replace("随身外骨骼", "ShellMind")
                .replace("后台副屏", "后台小窗")
                .trim();
    }
}
