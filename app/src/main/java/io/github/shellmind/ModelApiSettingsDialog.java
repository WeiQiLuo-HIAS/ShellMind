package io.github.shellmind;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 手机独立模型 API 密钥、厂商线路、思考深度与新手零门槛接入引导弹窗控制器：
 * 从 {@link MainActivity} 拆出，独立管理模型测通/提交/密钥撤销全流程。
 */
final class ModelApiSettingsDialog {

    private final MainActivity host;

    ModelApiSettingsDialog(MainActivity host) {
        this.host = host;
    }

    void showModelAndApiDialog() {
        ThemeManager theme = host.currentTheme();
        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(10));
        box.setBackgroundColor(Color.TRANSPARENT);
        scroll.addView(box);

        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);

        TextView title = new TextView(host);
        title.setText("手机独立模型与密钥");
        title.setTextColor(textPrimary);
        title.setTextSize(15.5f);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView subTitle = new TextView(host);
        subTitle.setText("选厂商（如 DeepSeek）贴入密钥即可在手机上独立使用，不连电脑也能随时聊。");
        subTitle.setTextColor(textSub);
        subTitle.setTextSize(12f);
        subTitle.setPadding(0, host.dp(4), 0, host.dp(6));
        box.addView(subTitle);

        JSONObject primary = ModelProfileManager.getSlot(host, "primary");
        final String existingStoredKey = ModelProfileManager.getApiKeyForSlot(host, "primary");
        final String curBaseUrl = primary.optString("baseUrl", host.prefs().getString("base_url", MainActivity.DEFAULT_BASE_URL));
        final String curModel = primary.optString("model", ConfigManager.getPreferredModel(host));

        String initialProviderId = "custom";
        String initialLabel = primary.optString("label", "主模型");
        String initialProto = primary.optString("wireProtocol", ModelProfileManager.inferProtocol(curBaseUrl, ""));
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            if ((!tpl[2].isEmpty() && curBaseUrl != null && curBaseUrl.contains(tpl[2]))
                    || tpl[1].equals(initialLabel)) {
                initialProviderId = tpl[0];
                initialLabel = tpl[1];
                initialProto = tpl[3];
                break;
            }
        }
        final String[] activeProviderId = {initialProviderId};
        final String[] selLabel = {initialLabel};
        final String[] selProto = {initialProto};
        final String[] activeKeyLink = OnboardingWizard.resolveProviderKeyLink(initialProviderId, curBaseUrl);

        final EditText etKey = host.makeStyledEdit(
                "",
                existingStoredKey.isEmpty()
                        ? "粘贴你的模型密钥（仅保存在本机）"
                        : "已保存密钥（留空继续使用，粘贴新密钥可更换）",
                true);
        final EditText etBase = host.makeStyledEdit(curBaseUrl, "模型服务地址（选上方厂商自动填好）", false);
        final EditText etModel = host.makeStyledEdit(curModel, "模型名称（如 gemini-2.5-flash / deepseek-chat）", false);

        final Button btnGetKey = host.makeActionBtn(activeKeyLink[0], theme.surface, theme.textPrimary);
        host.applyBtnHeightSpec(btnGetKey, 36, 8, 6);
        btnGetKey.setTextSize(11.8f);
        btnGetKey.setOnClickListener(v -> {
            if (activeKeyLink[1] != null && !activeKeyLink[1].isEmpty()) {
                try {
                    host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(activeKeyLink[1])));
                } catch (Throwable t) {
                    host.toastLong("请用浏览器打开: " + activeKeyLink[1]);
                }
            } else {
                host.toastLong("请从对应模型服务商后台复制密钥");
            }
        });

        // 顶部 2 行齐平 7 厂商标签网格
        LinearLayout gridWrap = new LinearLayout(host);
        gridWrap.setOrientation(LinearLayout.VERTICAL);
        gridWrap.setPadding(0, host.dp(4), 0, host.dp(6));

        LinearLayout row1 = new LinearLayout(host);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setBaselineAligned(false);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout row2 = new LinearLayout(host);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setBaselineAligned(false);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = host.dp(6);
        row2.setLayoutParams(row2Lp);

        final List<Button> chipBtns = new ArrayList<>();
        final String[][] templates = ModelProfileManager.PROVIDER_TEMPLATES;
        final TextView tvAutoMatchHint = new TextView(host);
        tvAutoMatchHint.setTextSize(11.5f);
        tvAutoMatchHint.setTextColor(greenText);
        tvAutoMatchHint.setPadding(host.dp(2), host.dp(5), host.dp(2), 0);
        tvAutoMatchHint.setVisibility(View.GONE);

        final Runnable[] syncSaveReadyRef = new Runnable[1];
        final java.util.function.BiConsumer<String, Boolean> selectProviderById = (targetId, fromKeyAutoDetect) -> {
            for (int i = 0; i < templates.length; i++) {
                String[] tpl = templates[i];
                if (!tpl[0].equals(targetId)) continue;
                activeProviderId[0] = tpl[0];
                selLabel[0] = tpl[1];
                selProto[0] = tpl[3];
                if (!tpl[2].isEmpty()) etBase.setText(tpl[2]);
                if (!tpl[4].isEmpty()) {
                    etModel.setText(ModelProfileManager.normalizeRealModelOrDefault(tpl[4]));
                }
                String[] link = OnboardingWizard.resolveProviderKeyLink(tpl[0], tpl[2]);
                activeKeyLink[0] = link[0];
                activeKeyLink[1] = link[1];
                btnGetKey.setText(link[0]);
                for (int j = 0; j < chipBtns.size(); j++) {
                    Button other = chipBtns.get(j);
                    boolean active = (j == i);
                    other.setTextColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnFg : theme.textPrimary, Color.BLACK));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnBg : theme.surface, Color.LTGRAY));
                    if (!active) {
                        bg.setStroke(Math.max(1, host.dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
                    }
                    bg.setCornerRadius(host.dp(10));
                    other.setBackground(bg);
                }
                if (fromKeyAutoDetect) {
                    String shortName = MainActivity.resolveCompactProviderChipLabel(tpl[0], tpl[1]);
                    tvAutoMatchHint.setText("已按密钥格式自动匹配 " + shortName + " 地址，如需更改可点上方切换");
                    tvAutoMatchHint.setVisibility(View.VISIBLE);
                } else {
                    tvAutoMatchHint.setVisibility(View.GONE);
                }
                if (syncSaveReadyRef[0] != null) syncSaveReadyRef[0].run();
                break;
            }
        };

        int firstRowCount = Math.min(4, templates.length);
        for (int i = 0; i < templates.length; i++) {
            final String[] tpl = templates[i];
            boolean isRow1 = (i < firstRowCount);
            LinearLayout targetRow = isRow1 ? row1 : row2;
            int idxInRow = isRow1 ? i : (i - firstRowCount);
            int rowTotal = isRow1 ? firstRowCount : (templates.length - firstRowCount);

            boolean isCur = tpl[0].equals(activeProviderId[0]);
            String chipText = MainActivity.resolveCompactProviderChipLabel(tpl[0], tpl[1]);
            Button cb = host.makeActionBtn(chipText,
                    isCur ? theme.primaryBtnBg : theme.surface,
                    isCur ? theme.primaryBtnFg : theme.textPrimary);
            cb.setTextSize(11.5f);
            cb.setSingleLine(true);
            cb.setEllipsize(null);
            cb.setGravity(Gravity.CENTER);
            cb.setMinWidth(0);
            cb.setMinimumWidth(0);
            host.applyBtnHeightSpec(cb, 34, 4, 5);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (idxInRow < rowTotal - 1) {
                clp.setMarginEnd(host.dp(6));
            }
            cb.setLayoutParams(clp);
            chipBtns.add(cb);
            cb.setOnClickListener(v -> selectProviderById.accept(tpl[0], false));
            targetRow.addView(cb);
        }
        gridWrap.addView(row1);
        if (row2.getChildCount() > 0) {
            gridWrap.addView(row2);
        }
        box.addView(gridWrap);

        // 中部：唯一模型密钥输入框 + 获取/粘贴密钥行 + 自动识厂商绿字提示
        box.addView(host.makeFieldLabel("模型密钥（仅加密保存在你手机里）"));
        box.addView(etKey);
        box.addView(tvAutoMatchHint);

        LinearLayout keyActionRow = new LinearLayout(host);
        keyActionRow.setOrientation(LinearLayout.HORIZONTAL);
        keyActionRow.setBaselineAligned(false);
        keyActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams karLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        karLp.topMargin = host.dp(7);
        keyActionRow.setLayoutParams(karLp);

        LinearLayout.LayoutParams gkLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f);
        gkLp.setMarginEnd(host.dp(6));
        btnGetKey.setLayoutParams(gkLp);
        keyActionRow.addView(btnGetKey);

        Button btnPasteKey = host.makeActionBtn("粘贴密钥", theme.surface, theme.textPrimary);
        btnPasteKey.setTextSize(11.8f);
        host.applyBtnHeightSpec(btnPasteKey, 36, 8, 6);
        btnPasteKey.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f));
        btnPasteKey.setOnClickListener(v -> {
            String clip = host.readClipboardPlainText();
            if (clip.isEmpty()) {
                host.toast("剪贴板为空，请先复制模型密钥");
                return;
            }
            etKey.setText(clip);
            etKey.setSelection(clip.length());
            host.toast("已粘贴密钥");
        });
        keyActionRow.addView(btnPasteKey);
        box.addView(keyActionRow);

        // 思考深度亮/暗主题 Spinner
        box.addView(host.makeFieldLabel("思考深度"));
        String[] thinkPolicies = {"AUTO", "LOW", "HIGH", "XHIGH"};
        String[] thinkLabels = {"自动判断（推荐）", "快速回答", "深入思考", "全力深度推理"};
        Spinner spThink = new Spinner(host);
        host.styleThemedSpinner(spThink, thinkLabels);
        spThink.setMinimumHeight(host.dp(42));
        spThink.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        String curPolicy = ConfigManager.getThinkingPolicy(host);
        for (int i = 0; i < thinkPolicies.length; i++) {
            if (thinkPolicies[i].equalsIgnoreCase(curPolicy)) spThink.setSelection(i);
        }
        box.addView(spThink);

        // 可折叠高级参数区（服务地址 + 模型名 + 在线拉取模型列表）
        final LinearLayout advParamBox = new LinearLayout(host);
        advParamBox.setOrientation(LinearLayout.VERTICAL);
        advParamBox.setVisibility(View.GONE);

        advParamBox.addView(host.makeFieldLabel("模型服务地址"));
        advParamBox.addView(etBase);
        advParamBox.addView(host.makeFieldLabel("模型名称"));
        advParamBox.addView(etModel);

        Button btnFetch = host.makeActionBtn("查看可用的模型列表", theme.surface, theme.textPrimary);
        host.applyBtnHeightSpec(btnFetch, 36, 10, 6);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = host.dp(7);
        btnFetch.setLayoutParams(flp);
        btnFetch.setOnClickListener(v -> {
            String u = etBase.getText().toString().trim();
            String k = etKey.getText().toString().trim();
            if (k.isEmpty()) k = existingStoredKey;
            if (u.isEmpty() || k.isEmpty()) {
                host.toast("请先填好模型服务地址和密钥");
                return;
            }
            final String useK = k;
            AppExecutors.runIo(() -> {
                try {
                    List<String> list = ModelProfileManager.fetchRemoteModels(
                            host.getApplicationContext(), u, useK, ModelProfileManager.inferProtocol(u, ""));
                    host.runOnUiThread(() -> {
                        if (host.isFinishing() || host.isDestroyed()) return;
                        if (list.isEmpty()) {
                            host.toast("未返回模型清单，可直接手动输入模型名");
                            return;
                        }
                        String[] arr = list.toArray(new String[0]);
                        host.showThemedDialog(host.createThemedDialogBuilder()
                                .setTitle("选择模型 (" + arr.length + ")")
                                .setAdapter(host.createThemedListAdapter(arr), (d2, i) -> etModel.setText(arr[i]))
                                .setNegativeButton("取消", null));
                    });
                } catch (Throwable err) {
                    SelfDiagnostics.log("MODEL_API", "fetchRemoteModels err: " + err.getMessage());
                    host.runOnUiThread(() -> host.toastLong("获取模型列表失败，请检查服务地址、API 密钥和网络连接后重试"));
                }
            });
        });
        advParamBox.addView(btnFetch);

        Button btnAdvToggle = host.makeActionBtn("展开高级参数（服务地址与模型名）", theme.surface, theme.textSecondary);
        btnAdvToggle.setTextSize(11.8f);
        host.applyBtnHeightSpec(btnAdvToggle, 36, 10, 6);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        advLp.setMargins(0, host.dp(10), 0, host.dp(2));
        btnAdvToggle.setLayoutParams(advLp);
        btnAdvToggle.setOnClickListener(v -> {
            boolean open = advParamBox.getVisibility() != View.VISIBLE;
            advParamBox.setVisibility(open ? View.VISIBLE : View.GONE);
            btnAdvToggle.setText(open ? "收起高级参数（服务地址与模型名）" : "展开高级参数（服务地址与模型名）");
        });
        box.addView(btnAdvToggle);
        box.addView(advParamBox);

        final TextView tvLockHint = new TextView(host);
        tvLockHint.setText("填入有效密钥并确认地址与模型名后，底部「测通并保存」会自动点亮。");
        tvLockHint.setTextColor(textMuted);
        tvLockHint.setTextSize(11.3f);
        tvLockHint.setPadding(host.dp(2), host.dp(8), host.dp(2), 0);
        box.addView(tvLockHint);

        AlertDialog dlg = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setPositiveButton("测通并保存", null)
                .setNeutralButton(existingStoredKey.isEmpty() ? null : "移除本机密钥", (d, w) -> {
                    String revokeUrl = SecureCredentialStore.resolveProviderRevokeUrl(curBaseUrl);
                    String notice = SecureCredentialStore.removeSlotApiKey(host.getApplicationContext(), "primary");
                    CapabilityEvidenceStore.clearModelEvidence(host.getApplicationContext(), curBaseUrl, curModel);
                    host.refreshModelSpinnerBridge();
                    host.updateTopConnectionPill();
                    host.refreshDrawerData();
                    AlertDialog.Builder rb = host.createThemedDialogBuilder()
                            .setTitle("已移除本机密钥")
                            .setMessage(notice)
                            .setNegativeButton("知道了", null);
                    if (!revokeUrl.isEmpty()) {
                        rb.setPositiveButton("去官方后台撤销", (d2, w2) -> {
                            try {
                                host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(revokeUrl)));
                            } catch (Throwable t) {
                                host.toastLong("请在浏览器打开：" + revokeUrl);
                            }
                        });
                    }
                    host.showThemedDialog(rb);
                })
                .setNegativeButton("取消", (d, w) -> AiBootstrapCoordinator.cancelActiveAttempt()));

        final Button btnSave = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnSave != null) {
            btnSave.setOnClickListener(v -> {
                String u = etBase.getText().toString().trim();
                String m = etModel.getText().toString().trim();
                String k = etKey.getText().toString().trim();
                String effectiveKey = !k.isEmpty() ? k : existingStoredKey;
                if (u.isEmpty() || m.isEmpty() || effectiveKey.isEmpty()) {
                    return;
                }
                final String chosenThink = thinkPolicies[spThink.getSelectedItemPosition()];
                final String proto = ModelProfileManager.inferProtocol(u, "");
                final AiBootstrapCoordinator.CandidateConfig candidate =
                        new AiBootstrapCoordinator.CandidateConfig(
                                activeProviderId[0], selLabel[0], u, proto, m, effectiveKey);
                final long attemptId = AiBootstrapCoordinator.beginCandidateAttempt();
                btnSave.setEnabled(false);
                tvLockHint.setVisibility(View.VISIBLE);
                tvLockHint.setText("正在免费核对服务与凭据（不消耗聊天额度，未通过前不改动旧配置）…");

                AppExecutors.runIo(() -> {
                    AiBootstrapCoordinator.ProbeOutcome outcome =
                            AiBootstrapCoordinator.probeCandidateWithoutCharge(attemptId, candidate, 7000);
                    CapabilityEvidenceStore.recordBootstrapProbe(host.getApplicationContext(), candidate, outcome);
                    host.runOnUiThread(() -> {
                        if (host.isFinishing() || host.isDestroyed() || !dlg.isShowing()) return;
                        if (!AiBootstrapCoordinator.isAttemptStillCurrent(attemptId)) return;
                        btnSave.setEnabled(true);
                        if (outcome.canCommitCandidate
                                && AiBootstrapCoordinator.commitVerifiedCandidate(
                                        host.getApplicationContext(), attemptId, candidate, outcome)) {
                            host.prefs().edit().putString("thinking_policy", chosenThink).apply();
                            ConnectionStateEngine.Snapshot savedSnap = host.captureCurrentConnectionSnapshot();
                            if (!savedSnap.isEngineConnected()) {
                                ConfigManager.setExoRouteMode(host, "local_only");
                            }
                            dlg.dismiss();
                            host.refreshModelSpinnerBridge();
                            host.updateTopConnectionPill();
                            host.refreshDrawerData();
                            showBootstrapReadyConfirmDialog(candidate.label, outcome.userMessage);
                        } else {
                            tvLockHint.setText(outcome.userMessage + "（原有配置未受影响）");
                            tvLockHint.setVisibility(View.VISIBLE);
                            host.updateTopConnectionPill();
                        }
                    });
                });
            });
        }
        syncSaveReadyRef[0] = () -> {
            String k = etKey.getText().toString().trim();
            String u = etBase.getText().toString().trim();
            String m = etModel.getText().toString().trim();
            boolean ready = (!k.isEmpty() || !existingStoredKey.isEmpty()) && !u.isEmpty() && !m.isEmpty();
            if (btnSave != null) {
                btnSave.setEnabled(ready);
                btnSave.setAlpha(ready ? 1.0f : 0.42f);
            }
            tvLockHint.setVisibility(ready ? View.GONE : View.VISIBLE);
        };
        syncSaveReadyRef[0].run();

        etKey.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String rawKey = s != null ? s.toString().trim() : "";
                String detected = MainActivity.detectProviderIdFromApiKey(rawKey, activeProviderId[0]);
                if (!detected.isEmpty() && !detected.equals(activeProviderId[0])) {
                    selectProviderById.accept(detected, true);
                }
                syncSaveReadyRef[0].run();
            }
        });
        TextWatcher fieldWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { syncSaveReadyRef[0].run(); }
        };
        etBase.addTextChangedListener(fieldWatcher);
        etModel.addTextChangedListener(fieldWatcher);
    }

    /**
     * 纯新人极简手机接入引导（从结构上移除网址/模型编号/思考深度输入框，同时保留选择任意官方服务的自由）。
     */
    void showSimpleAiBootstrapDialog() {
        if (host.isFinishing() || host.isDestroyed()) return;
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(10));
        scroll.addView(box);

        TextView tvTitle = new TextView(host);
        tvTitle.setText("在手机上接入 AI");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvDesc = new TextView(host);
        tvDesc.setText("如果你平时用 DeepSeek 聊天，可以先用原来的方式登录官方开放平台；API 费用按开放平台规则另算。也可以随时切换到其他官方服务。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.2f);
        tvDesc.setLineSpacing(host.dp(2), 1.0f);
        tvDesc.setPadding(0, host.dp(5), 0, host.dp(12));
        box.addView(tvDesc);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final String[] selectedProvId = {"deepseek"};

        // 卡片 1：还没有 API 密钥 -> 去官方开放平台
        LinearLayout openPlatformCard = host.makeCard(theme.surface, theme.border, 14);
        openPlatformCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        TextView tvStep1Title = new TextView(host);
        tvStep1Title.setText("还没有 API 密钥？");
        tvStep1Title.setTextColor(textPrimary);
        tvStep1Title.setTextSize(13.8f);
        tvStep1Title.setTypeface(null, Typeface.BOLD);
        openPlatformCard.addView(tvStep1Title);

        TextView tvStep1Sub = new TextView(host);
        tvStep1Sub.setText("去官方开放平台查看费用、登录后在 API keys 页面新建一把密钥，复制后回到这里粘贴（不要发到聊天里）。");
        tvStep1Sub.setTextColor(textSub);
        tvStep1Sub.setTextSize(11.8f);
        tvStep1Sub.setLineSpacing(host.dp(2), 1.0f);
        tvStep1Sub.setPadding(0, host.dp(4), 0, host.dp(9));
        openPlatformCard.addView(tvStep1Sub);

        LinearLayout pBtnRow = new LinearLayout(host);
        pBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        pBtnRow.setBaselineAligned(false);
        host.addFlexBtnHelper(pBtnRow, "去 DeepSeek 官方平台", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            AiBootstrapCoordinator.saveWizardStep(host.getApplicationContext(), "deepseek", AiBootstrapCoordinator.STEP_OPEN_PLATFORM);
            try {
                host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(AiBootstrapCoordinator.DEEPSEEK_PLATFORM_URL)));
            } catch (Throwable t) {
                host.toastLong("请在浏览器打开：" + AiBootstrapCoordinator.DEEPSEEK_PLATFORM_URL);
            }
        });
        host.addFlexBtnHelper(pBtnRow, "换其他服务商", theme.bg, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showModelAndApiDialog();
        });
        openPlatformCard.addView(pBtnRow);
        box.addView(openPlatformCard);

        // 卡片 2：我手上已有 API 密钥 -> 单一专用粘贴框
        LinearLayout pasteCard = host.makeCard(theme.bg, theme.borderStrong, 14);
        pasteCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pcLp.topMargin = host.dp(12);
        pasteCard.setLayoutParams(pcLp);

        TextView tvStep2Title = new TextView(host);
        tvStep2Title.setText("已经有 API 密钥");
        tvStep2Title.setTextColor(textPrimary);
        tvStep2Title.setTextSize(13.8f);
        tvStep2Title.setTypeface(null, Typeface.BOLD);
        pasteCard.addView(tvStep2Title);

        TextView tvStep2Sub = new TextView(host);
        tvStep2Sub.setText("点下方按钮主动粘贴密钥，软件会先免费核对密钥和可用额度；未通过前不会改动你原有配置。");
        tvStep2Sub.setTextColor(textSub);
        tvStep2Sub.setTextSize(11.8f);
        tvStep2Sub.setPadding(0, host.dp(3), 0, host.dp(8));
        pasteCard.addView(tvStep2Sub);

        final EditText etQuickKey = host.makeStyledEdit("", "粘贴 API 密钥（仅加密保存在本机）", true);
        pasteCard.addView(etQuickKey);

        final TextView tvQuickStatus = new TextView(host);
        tvQuickStatus.setTextColor(textMuted);
        tvQuickStatus.setTextSize(11.5f);
        tvQuickStatus.setPadding(host.dp(2), host.dp(6), host.dp(2), host.dp(4));
        tvQuickStatus.setVisibility(View.GONE);
        pasteCard.addView(tvQuickStatus);

        LinearLayout qRow = new LinearLayout(host);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qRow.setBaselineAligned(false);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qrLp.topMargin = host.dp(6);
        qRow.setLayoutParams(qrLp);

        host.addFlexBtnHelper(qRow, "粘贴密钥", theme.surface, theme.textPrimary, v -> {
            String clip = host.readClipboardPlainText();
            if (clip.isEmpty()) {
                host.toast("剪贴板为空，请先复制密钥");
                return;
            }
            etQuickKey.setText(clip);
            etQuickKey.setSelection(clip.length());
            String detected = MainActivity.detectProviderIdFromApiKey(clip, selectedProvId[0]);
            if (!detected.isEmpty()) selectedProvId[0] = detected;
            tvQuickStatus.setText("已粘贴密钥，点右侧「验证并接通」核对。");
            tvQuickStatus.setVisibility(View.VISIBLE);
        });

        final Button btnVerify = host.makeActionBtn("验证并接通", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnVerify, 38, 10, 6);
        btnVerify.setTextSize(12.2f);
        LinearLayout.LayoutParams bvLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f);
        bvLp.setMarginStart(host.dp(6));
        btnVerify.setLayoutParams(bvLp);
        btnVerify.setOnClickListener(v -> {
            String rawKey = etQuickKey.getText().toString().trim();
            if (rawKey.isEmpty()) {
                tvQuickStatus.setText("请先粘贴密钥。");
                tvQuickStatus.setVisibility(View.VISIBLE);
                return;
            }
            String provId = MainActivity.detectProviderIdFromApiKey(rawKey, selectedProvId[0]);
            if (provId.isEmpty()) provId = "deepseek";
            String label = "DeepSeek";
            String baseUrl = AiBootstrapCoordinator.DEEPSEEK_DEFAULT_BASE_URL;
            String proto = ModelProfileManager.PROTO_OPENAI;
            String model = AiBootstrapCoordinator.DEEPSEEK_DEFAULT_MODEL;
            for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
                if (tpl[0].equals(provId) && !tpl[2].isEmpty()) {
                    label = tpl[1];
                    baseUrl = tpl[2];
                    proto = tpl[3];
                    model = tpl[4];
                    break;
                }
            }
            final AiBootstrapCoordinator.CandidateConfig candidate =
                    new AiBootstrapCoordinator.CandidateConfig(provId, label, baseUrl, proto, model, rawKey);
            final long attemptId = AiBootstrapCoordinator.beginCandidateAttempt();
            btnVerify.setEnabled(false);
            tvQuickStatus.setText("正在向 " + label + " 核对这把密钥和可用额度…");
            tvQuickStatus.setVisibility(View.VISIBLE);

            AppExecutors.runIo(() -> {
                AiBootstrapCoordinator.ProbeOutcome outcome =
                        AiBootstrapCoordinator.probeCandidateWithoutCharge(attemptId, candidate, 7000);
                CapabilityEvidenceStore.recordBootstrapProbe(host.getApplicationContext(), candidate, outcome);
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed() || (dlgRef[0] != null && !dlgRef[0].isShowing())) return;
                    if (!AiBootstrapCoordinator.isAttemptStillCurrent(attemptId)) return;
                    btnVerify.setEnabled(true);
                    if (outcome.canCommitCandidate
                            && AiBootstrapCoordinator.commitVerifiedCandidate(
                                    host.getApplicationContext(), attemptId, candidate, outcome)) {
                        ConnectionStateEngine.Snapshot savedSnap = host.captureCurrentConnectionSnapshot();
                        if (!savedSnap.isEngineConnected()) {
                            ConfigManager.setExoRouteMode(host, "local_only");
                        }
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        host.refreshModelSpinnerBridge();
                        host.updateTopConnectionPill();
                        host.refreshDrawerData();
                        showBootstrapReadyConfirmDialog(candidate.label, outcome.userMessage);
                    } else {
                        tvQuickStatus.setText(outcome.userMessage);
                        tvQuickStatus.setVisibility(View.VISIBLE);
                        host.updateTopConnectionPill();
                    }
                });
            });
        });
        qRow.addView(btnVerify);
        pasteCard.addView(qRow);
        box.addView(pasteCard);

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setNeutralButton("手动高级配置", (d, w) -> showModelAndApiDialog())
                .setNegativeButton("稍后再说", (d, w) -> AiBootstrapCoordinator.cancelActiveAttempt()));
    }

    /**
     * 首次真实聊天前透明确认：绝不未经用户同意悄悄发出付费请求；
     * 若有暂存的待续愿望，优先单次消费呈现，避免重复描述也绝不重复发送。
     */
    void showBootstrapReadyConfirmDialog(String providerLabel, String verifySummary) {
        if (host.isFinishing() || host.isDestroyed()) return;
        final AiBootstrapCoordinator.PendingWish wish = AiBootstrapCoordinator.peekPendingWish(host);
        StringBuilder msg = new StringBuilder();
        if (verifySummary != null && !verifySummary.isEmpty()) {
            msg.append(verifySummary).append("\n\n");
        }
        msg.append("已接好「").append(providerLabel).append("」。下一次发送消息会向服务商发出请求，按官方规则计费。");
        if (wish != null && wish.isValid()) {
            String preview = wish.text.length() > 48 ? wish.text.substring(0, 48) + "…" : wish.text;
            msg.append("\n\n刚才待继续的任务：「").append(preview).append("」");
        }

        AlertDialog.Builder b = host.createThemedDialogBuilder()
                .setTitle("现在可以聊天了")
                .setMessage(msg.toString())
                .setNegativeButton("先不试用，直接进入", null);
        if (wish != null && wish.isValid()) {
            final String targetWishId = wish.wishId;
            b.setPositiveButton("继续刚才那件事", (d, w) -> {
                String consumed = AiBootstrapCoordinator.consumePendingWish(host.getApplicationContext(), targetWishId);
                if (!consumed.isEmpty()) {
                    host.removeWelcomeCardIfPresent();
                    CommandCoordinator.dispatchAsync(host, consumed, false);
                }
            });
            b.setNeutralButton("发一句简短测试", (d, w) -> {
                host.removeWelcomeCardIfPresent();
                CommandCoordinator.dispatchAsync(host, "你好，请用一句话确认已连上。", false);
            });
        } else {
            b.setPositiveButton("发一句简短测试", (d, w) -> {
                host.removeWelcomeCardIfPresent();
                CommandCoordinator.dispatchAsync(host, "你好，请用一句话确认已连上。", false);
            });
        }
        host.showThemedDialog(b);
    }
}
