package io.github.shellmind;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 电脑外骨骼已配对操作台、远控指令/拍图/语音远控、待审批与待拍板卡片、手动连接表单及动态摘要控制器：
 * 从 {@link MainActivity} 拆出，独立维护桌面联动面板的 UI 渲染与远控交互逻辑。
 */
final class ExoDesktopPanelController {

    private final MainActivity host;
    private boolean exoDevManualExpanded = false;
    private final java.util.concurrent.atomic.AtomicInteger exoProbeGen =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private String exoRemoteInputDraft = "";
    private String exoRoleTargetDraft = "@coordinator";
    private String exoTicketDraft = "";
    private String lastFailedPhotoWakePrompt = "";
    private String lastFailedPhotoWakeError = "";
    private String exoDialogueFeedCache = "点击「刷新对话流」拉取电脑端角色协作消息…";

    ExoDesktopPanelController(MainActivity host) {
        this.host = host;
    }

    void renderExoPairedState() {
        ThemeManager theme = host.currentTheme();
        final LinearLayout headerStrip = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        headerStrip.setOrientation(LinearLayout.HORIZONTAL);
        headerStrip.setBaselineAligned(false);
        headerStrip.setGravity(Gravity.CENTER_VERTICAL);
        headerStrip.setPadding(host.dp(12), host.dp(8), host.dp(10), host.dp(8));

        final TextView tvConnected = new TextView(host);
        tvConnected.setText("正在核实电脑连接…");
        tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvConnected.setTextSize(12.5f);
        tvConnected.setTypeface(null, Typeface.BOLD);
        tvConnected.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnConnSettings = host.makeActionBtn(host.exoSettingsOpen ? "收起" : "连接设置", theme.bg, theme.textPrimary);
        btnConnSettings.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnConnSettings, 30, 10, 5);
        btnConnSettings.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        headerStrip.addView(tvConnected);
        headerStrip.addView(btnConnSettings);
        host.layoutTabPanel.addView(headerStrip);

        // 401 / AUTH_REQUIRED clean recovery card
        final LinearLayout authRecoveryCard = host.makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, theme.cornerRadiusDp);
        authRecoveryCard.setVisibility(View.GONE);
        TextView tvAuthTip = new TextView(host);
        tvAuthTip.setText("已发现电脑端，需要重新确认配对授权（1 步点允许或输 6 位限时码即可）：");
        tvAuthTip.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
        tvAuthTip.setTextSize(12f);
        tvAuthTip.setPadding(0, 0, 0, host.dp(8));
        authRecoveryCard.addView(tvAuthTip);
        authRecoveryCard.addView(host.buildZeroFrictionPairActionsCard(host.exoDiscoveredTargetUrl, false));
        host.layoutTabPanel.addView(authRecoveryCard);

        // Offline recovery banner
        final LinearLayout offlineRecoveryCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        offlineRecoveryCard.setVisibility(View.GONE);
        final TextView tvOfflineTip = new TextView(host);
        tvOfflineTip.setText("还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
        tvOfflineTip.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvOfflineTip.setTextSize(12f);
        tvOfflineTip.setPadding(0, 0, 0, host.dp(8));
        offlineRecoveryCard.addView(tvOfflineTip);

        LinearLayout offBtnRow = new LinearLayout(host);
        offBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        offBtnRow.setBaselineAligned(false);
        offBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        offBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button btnRediscoverProminent = host.makeActionBtn("再搜一次", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnRediscoverProminent, 40, 8, 7);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.setMarginEnd(host.dp(6));
        btnRediscoverProminent.setLayoutParams(rlp);
        Button btnAskAiOffline = host.makeActionBtn("怎么连？问 AI", theme.bg, theme.textPrimary);
        host.applyBtnHeightSpec(btnAskAiOffline, 40, 8, 7);
        btnAskAiOffline.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f));
        btnAskAiOffline.setOnClickListener(v -> host.askAiHowToConnectPc());
        offBtnRow.addView(btnRediscoverProminent);
        offBtnRow.addView(btnAskAiOffline);
        offlineRecoveryCard.addView(offBtnRow);

        Button btnImportOff = host.makeActionBtn("从剪贴板导入配对信息", theme.bg, theme.textPrimary);
        btnImportOff.setTextSize(12f);
        host.applyBtnHeightSpec(btnImportOff, 36, 10, 7);
        LinearLayout.LayoutParams iolp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        iolp.setMargins(0, host.dp(6), 0, 0);
        btnImportOff.setLayoutParams(iolp);
        btnImportOff.setOnClickListener(v -> openImportPairingDialog());
        offlineRecoveryCard.addView(btnImportOff);
        host.layoutTabPanel.addView(offlineRecoveryCard);

        final LinearLayout cfgCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        cfgCard.addView(host.makeSectionHeader("连接与配对设置"));
        cfgCard.addView(buildManualConnectionForm(true));
        cfgCard.setVisibility(host.exoSettingsOpen ? View.VISIBLE : View.GONE);
        host.layoutTabPanel.addView(cfgCard);

        btnConnSettings.setOnClickListener(v -> {
            host.exoSettingsOpen = !host.exoSettingsOpen;
            host.exoSettingsManualOverride = true;
            cfgCard.setVisibility(host.exoSettingsOpen ? View.VISIBLE : View.GONE);
            btnConnSettings.setText(host.exoSettingsOpen ? "收起" : "连接设置");
        });

        // Card 1: 手机遥控电脑干活 & 随手拍传电脑
        renderExoRemoteAndPhotoCard();

        // Card 2: 从电脑指挥这台手机后台查 App
        renderExoPhoneErrandCard();

        // Card 3: 手机日常聊天借用电脑大脑
        renderExoBrainShareCard();

        // Collapsed Bottom Drawer
        renderExoAdvancedDrawer();

        // 单源事件驱动探活
        final java.util.function.Consumer<Boolean> runProbe = (rediscoverFirst) -> {
            final int gen = exoProbeGen.incrementAndGet();
            ThemeManager curTheme = host.currentTheme();
            if (AutoStealthGuard.isLevel1ManualStealthActive(host)) {
                host.applyCardColors(headerStrip, curTheme.surface, curTheme.border);
                tvConnected.setText("隐身模式已开启 · 已暂停网络探测（0 流量）");
                tvConnected.setTextColor(ThemeManager.parseColorSafe(curTheme.textSecondary, Color.GRAY));
                authRecoveryCard.setVisibility(View.GONE);
                offlineRecoveryCard.setVisibility(View.GONE);
                String stealthMsg = "当前已开启隐私隐身模式，已停用所有网络探测与监听（0 流量）。如需恢复连接电脑，请先退出隐身模式。";
                host.exoLastDynSummary = stealthMsg;
                if (host.activeExoDynSummaryView != null) host.activeExoDynSummaryView.setText(stealthMsg);
                if (host.activeExoPendingQuestionsBox != null) host.activeExoPendingQuestionsBox.setVisibility(View.GONE);
                return;
            }
            host.applyCardColors(headerStrip, curTheme.surface, curTheme.border);
            tvConnected.setText("正在核实电脑连接…");
            tvConnected.setTextColor(ThemeManager.parseColorSafe(curTheme.textPrimary, Color.BLACK));
            if (host.activeExoDynSummaryView != null) {
                host.activeExoDynSummaryView.setText("正在核实电脑连接…");
            }
            new Thread(() -> {
                if (rediscoverFirst) {
                    ExoRemoteClient.discoverDesktopExoUrl(host.getApplicationContext());
                }
                ExoRemoteClient.LiveConnectionProbe live =
                        ExoRemoteClient.probeLiveConnectionWithAutoHeal(host.getApplicationContext());
                final boolean isHotspot = (!"ONLINE".equals(live.status) && rediscoverFirst)
                        && ExoRemoteClient.isMobileHotspotActive(host.getApplicationContext());
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed() || !"exo".equals(host.activeTab)) return;
                    if (gen != exoProbeGen.get()) return;
                    ThemeManager uiTheme = host.currentTheme();
                    String st = live != null && live.status != null ? live.status : "OFFLINE";
                    boolean hasToken = !ConfigManager.getHubToken(host).isEmpty();
                    if ("ONLINE".equals(st) && hasToken) {
                        String peerName = !live.desktopName.isEmpty()
                                ? live.desktopName
                                : ConfigManager.getHubDesktopName(host);
                        String displayPeer = !peerName.isEmpty() ? peerName : "电脑工作台";
                        host.applyCardColors(headerStrip, uiTheme.surface, ThemeManager.SEMANTIC_GREEN);
                        tvConnected.setText("电脑在线 · " + displayPeer);
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(uiTheme.greenTextHex(), Color.DKGRAY));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        if (!host.exoSettingsManualOverride) {
                            host.exoSettingsOpen = false;
                            cfgCard.setVisibility(View.GONE);
                            btnConnSettings.setText("连接设置");
                        }
                        ExoRemoteClient.ProbeStatus ps = live.probeStatus;
                        host.lastExoProbeStatus = ps;
                        String summary = ps != null
                                ? formatHumanExoDynamics(ps)
                                : ("电脑在线 · " + displayPeer + " 随时待命接收指令。");
                        host.exoLastDynSummary = summary;
                        if (host.activeExoDynSummaryView != null) host.activeExoDynSummaryView.setText(summary);
                        if (host.activeExoPendingQuestionsBox != null) {
                            renderPendingQuestionsBox(host.activeExoPendingQuestionsBox, ps, host.activeExoDynSummaryView);
                        }
                        if (rediscoverFirst) {
                            host.toast("已连上「" + displayPeer + "」");
                        }
                    } else if ("AUTH_REQUIRED".equals(st) || ("ONLINE".equals(st) && !hasToken)) {
                        host.exoDiscoveredTargetUrl = !live.hubUrl.isEmpty()
                                ? live.hubUrl : ExoRemoteClient.getLastDiscoveredHubUrl();
                        host.applyCardColors(headerStrip, uiTheme.surface, ThemeManager.SEMANTIC_AMBER);
                        tvConnected.setText("已发现电脑，需重新确认配对");
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(uiTheme.amberTextHex(), Color.DKGRAY));
                        authRecoveryCard.setVisibility(View.VISIBLE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        cfgCard.setVisibility(View.GONE);
                        host.exoSettingsOpen = false;
                        btnConnSettings.setText("连接设置");
                        String msg = "已发现电脑端，但本地连接授权需要更新。请点上方「请求电脑弹窗确认连接」或「输入电脑的 6 位限时配对码」1 步恢复。";
                        host.exoLastDynSummary = msg;
                        if (host.activeExoDynSummaryView != null) host.activeExoDynSummaryView.setText(msg);
                        if (host.activeExoPendingQuestionsBox != null) {
                            host.activeExoPendingQuestionsBox.setVisibility(View.GONE);
                        }
                        if (rediscoverFirst) {
                            host.toastLong("已发现电脑，请点击 1 步弹窗确认或输入 6 位限时码完成配对");
                        }
                    } else if ("UNPAIRED".equals(st) && !ConfigManager.isExoPaired(host)) {
                        host.renderActiveTabPanel();
                    } else if (host.remoteEngineOnlineCached || ExoStreamHub.isStreamConnected()) {
                        // 远程 E2EE 或全双工流已经在线时，绝不被仅限局域网的旧探活覆写成「电脑当前未连接」
                        host.applyCardColors(headerStrip, uiTheme.surface, uiTheme.border);
                        tvConnected.setText("电脑在线 · 远程连接");
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(uiTheme.textPrimary, Color.BLACK));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                    } else {
                        String lastOnline = MainActivity.formatLastOnlineLabel(
                                ConfigManager.getHubLastOnlineAt(host),
                                System.currentTimeMillis());
                        host.applyCardColors(headerStrip, uiTheme.surface, uiTheme.border);
                        tvConnected.setText("电脑当前未连接" + (lastOnline.isEmpty() ? "" : (" · " + lastOnline)));
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(uiTheme.textSecondary, Color.GRAY));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.VISIBLE);
                        String guidance = rediscoverFirst
                                ? ExoRemoteClient.buildScanNotFoundGuidance(isHotspot)
                                : ("电脑当前未连接"
                                        + (lastOnline.isEmpty() ? "" : ("（" + lastOnline + "）"))
                                        + "。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
                        tvOfflineTip.setText(rediscoverFirst
                                ? guidance
                                : "还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
                        host.exoLastDynSummary = guidance;
                        if (host.activeExoDynSummaryView != null) host.activeExoDynSummaryView.setText(guidance);
                        if (host.activeExoPendingQuestionsBox != null) {
                            host.activeExoPendingQuestionsBox.setVisibility(View.GONE);
                        }
                        if (rediscoverFirst) {
                            host.toastLong(guidance);
                        }
                    }
                });
            }).start();
        };

        host.activeExoProbeRunner = () -> runProbe.accept(false);
        btnRediscoverProminent.setOnClickListener(v -> runProbe.accept(true));
        runProbe.accept(false);
    }

    private LinearLayout buildManualConnectionForm(boolean includePairedActions) {
        ThemeManager theme = host.currentTheme();
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, host.dp(8), 0, 0);

        if (includePairedActions) {
            LinearLayout topTools = new LinearLayout(host);
            topTools.setOrientation(LinearLayout.HORIZONTAL);
            topTools.setPadding(0, 0, 0, host.dp(6));
            host.addFlexBtnHelper(topTools, "重新搜寻电脑", theme.bg, theme.textPrimary, v -> {
                if (host.activeExoProbeRunner != null) {
                    host.toast("正在重新搜寻同网络电脑...");
                    new Thread(() -> {
                        ExoRemoteClient.discoverDesktopExoUrl(host.getApplicationContext());
                        host.runOnUiThread(() -> {
                            if (host.activeExoProbeRunner != null) host.activeExoProbeRunner.run();
                        });
                    }).start();
                }
            });
            host.addFlexBtnHelper(topTools, "剪贴板导入", theme.bg, theme.textPrimary, v -> openImportPairingDialog());
            box.addView(topTools);

            LinearLayout pairQuickRow = new LinearLayout(host);
            pairQuickRow.setOrientation(LinearLayout.HORIZONTAL);
            pairQuickRow.setPadding(0, 0, 0, host.dp(6));
            host.addFlexBtnHelper(pairQuickRow, "请求弹窗确认", theme.primaryBtnBg, theme.primaryBtnFg,
                    v -> host.startDirectionBApprovalFlow(host.exoDiscoveredTargetUrl));
            host.addFlexBtnHelper(pairQuickRow, "输电脑 6 位码", theme.bg, theme.textPrimary,
                    v -> host.showEnterDesktopSixDigitCodeDialog(host.exoDiscoveredTargetUrl));
            box.addView(pairQuickRow);

            LinearLayout pairBar = new LinearLayout(host);
            pairBar.setOrientation(LinearLayout.HORIZONTAL);
            pairBar.setBaselineAligned(false);
            pairBar.setGravity(Gravity.CENTER_VERTICAL);
            pairBar.setPadding(0, host.dp(2), 0, host.dp(6));
            final TextView tvCodeInline = new TextView(host);
            tvCodeInline.setText("本机 6 位限时码：" + ConfigManager.getOrCreateCompanionPairCode(host));
            tvCodeInline.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvCodeInline.setTextSize(12.5f);
            tvCodeInline.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvCodeInline.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button btnReCode = host.makeActionBtn("刷新码", theme.bg, theme.textPrimary);
            btnReCode.setTextSize(11f);
            host.applyBtnHeightSpec(btnReCode, 30, 10, 5);
            btnReCode.setMinWidth(host.dp(60));
            btnReCode.setMinimumWidth(host.dp(60));
            btnReCode.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnReCode.setOnClickListener(v -> {
                String nc = ConfigManager.regenerateHubPairCode(host);
                tvCodeInline.setText("本机 6 位限时码：" + nc);
            });
            pairBar.addView(tvCodeInline);
            pairBar.addView(btnReCode);
            box.addView(pairBar);

            LinearLayout utilRow = new LinearLayout(host);
            utilRow.setOrientation(LinearLayout.HORIZONTAL);
            utilRow.setPadding(0, 0, 0, host.dp(6));
            host.addFlexBtnHelper(utilRow, "复制电脑 AI 连接话术", theme.bg, theme.textPrimary, v -> host.copyPlainTextToClipboard(
                    "shellmind_ai_onboarding",
                    buildAiOnboardingCardText(host),
                    "已复制，直接粘贴发给电脑上的任意 AI 就能连上手机"));
            host.addFlexBtnHelper(utilRow, "断开配对", theme.redSoftHex(), theme.redTextHex(), v -> {
                ConfigManager.clearExoPairing(host);
                host.exoDiscoveredTargetUrl = "";
                host.exoSettingsOpen = false;
                host.exoSettingsManualOverride = false;
                host.exoAdvancedDrawerOpen = false;
                host.refreshModelSpinnerBridge();
                host.toast("已清除本地电脑配对参数");
                host.renderActiveTabPanel();
            });
            box.addView(utilRow);
        }

        // 把 32 位密钥框与手动 URL 收入折叠区
        final LinearLayout devFields = host.buildDeveloperManualFieldsBox(false);
        devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
        final Button btnDevToggle = host.makeActionBtn(
                (exoDevManualExpanded ? "▴ " : "▾ ") + "高级手动设置（开发者用）",
                theme.inputBg, theme.textSecondary);
        btnDevToggle.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnDevToggle, 34, 10, 6);
        btnDevToggle.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnDevToggle.setOnClickListener(v -> {
            exoDevManualExpanded = !exoDevManualExpanded;
            devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
            btnDevToggle.setText((exoDevManualExpanded ? "▴ " : "▾ ") + "高级手动设置（开发者用）");
        });
        box.addView(btnDevToggle);
        box.addView(devFields);

        Button btnGetExo = host.makeActionBtn("获取电脑端协同工作台 ↗", theme.bg, theme.textPrimary);
        btnGetExo.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnGetExo, 34, 10, 6);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMargins(0, host.dp(8), 0, 0);
        btnGetExo.setLayoutParams(glp);
        btnGetExo.setOnClickListener(v -> {
            String url = "https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton";
            try {
                host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Throwable t) {
                host.toastLong("请用浏览器打开: " + url);
            }
        });
        box.addView(btnGetExo);
        return box;
    }

    private void renderExoRemoteAndPhotoCard() {
        ThemeManager theme = host.currentTheme();
        LinearLayout card = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(host.makeSectionHeader("手机遥控电脑干活 & 随手拍传电脑"));

        TextView tvGuide = new TextView(host);
        tvGuide.setText("直接在这里打字或说话给电脑派活；也可以拍下手写草图、白板笔记或报错画面，照片会直接传到电脑预览窗口并通知电脑助手处理。");
        tvGuide.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvGuide.setTextSize(12f);
        tvGuide.setPadding(0, host.dp(4), 0, host.dp(8));
        card.addView(tvGuide);

        LinearLayout inputRow = new LinearLayout(host);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setBaselineAligned(false);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(0, 0, 0, host.dp(8));

        final EditText etRemote = host.makeStyledEdit(exoRemoteInputDraft,
                "给电脑下指令，如：帮我跑下测试 / 按刚拍的草图改界面…", false);
        etRemote.setSingleLine(false);
        etRemote.setMaxLines(3);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rlp.setMarginEnd(host.dp(6));
        etRemote.setLayoutParams(rlp);
        etRemote.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                exoRemoteInputDraft = s != null ? s.toString() : "";
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        final Button btnMicRemote = host.makeActionBtn("语音", theme.bg, theme.textPrimary);
        btnMicRemote.setTextSize(13f);
        host.applyBtnHeightSpec(btnMicRemote, 40, 10, 6);
        btnMicRemote.setMinWidth(host.dp(48));
        btnMicRemote.setMinimumWidth(host.dp(48));
        btnMicRemote.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        inputRow.addView(etRemote);
        inputRow.addView(btnMicRemote);
        card.addView(inputRow);

        // Live dynamic & pending question container inside Card 1
        final LinearLayout dynBox = host.makeCard(theme.bg, theme.border, 12);
        LinearLayout dynHeader = new LinearLayout(host);
        dynHeader.setOrientation(LinearLayout.HORIZONTAL);
        dynHeader.setBaselineAligned(false);
        dynHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvDynTitle = new TextView(host);
        tvDynTitle.setText("电脑当前动态 & 待你确认");
        tvDynTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvDynTitle.setTextSize(12.5f);
        tvDynTitle.setTypeface(null, Typeface.BOLD);
        tvDynTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefreshDyn = host.makeActionBtn("刷新动态", theme.surface, theme.textPrimary);
        btnRefreshDyn.setTextSize(11f);
        host.applyBtnHeightSpec(btnRefreshDyn, 30, 10, 5);
        btnRefreshDyn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dynHeader.addView(tvDynTitle);
        dynHeader.addView(btnRefreshDyn);
        dynBox.addView(dynHeader);

        final TextView tvDynSummary = new TextView(host);
        tvDynSummary.setText(host.exoLastDynSummary.isEmpty() ? "正在核实电脑连接…" : host.exoLastDynSummary);
        tvDynSummary.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDynSummary.setTextSize(12f);
        tvDynSummary.setPadding(0, host.dp(6), 0, host.dp(2));
        dynBox.addView(tvDynSummary);
        host.activeExoDynSummaryView = tvDynSummary;

        final LinearLayout boxPendingQuestions = new LinearLayout(host);
        boxPendingQuestions.setOrientation(LinearLayout.VERTICAL);
        boxPendingQuestions.setVisibility(View.GONE);
        dynBox.addView(boxPendingQuestions);
        host.activeExoPendingQuestionsBox = boxPendingQuestions;

        btnMicRemote.setOnClickListener(v -> startExoVoiceRemoteCapture(etRemote, btnMicRemote, tvDynSummary));

        LinearLayout actionRow1 = new LinearLayout(host);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);
        actionRow1.setPadding(0, 0, 0, host.dp(6));
        host.addFlexBtnHelper(actionRow1, "发给电脑立即执行", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String cmd = etRemote.getText().toString().trim();
            if (cmd.isEmpty()) {
                Toast.makeText(host.getApplicationContext(), "请先输入或说出要让电脑执行的指令", Toast.LENGTH_SHORT).show();
                return;
            }
            etRemote.setText("");
            exoRemoteInputDraft = "";
            tvDynSummary.setText("正在发往电脑立即执行：" + cmd);
            new Thread(() -> {
                HarnessSessionStore.SessionMeta meta =
                        HarnessSessionStore.ensureActiveSession(host.getApplicationContext());
                ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                        host.getApplicationContext(), cmd, meta.id, meta.title);
                handleCard1DelegateResult(meta.id, dr, tvDynSummary, true, true);
            }).start();
        });
        host.addFlexBtnHelper(actionRow1, "记入电脑待办草稿", theme.bg, theme.textPrimary, v -> {
            String draft = etRemote.getText().toString().trim();
            if (!draft.isEmpty()) {
                etRemote.setText("");
                exoRemoteInputDraft = "";
                sendPrefixedExoCommandAsync("草稿：", draft, tvDynSummary);
            } else {
                dispatchExoQuickPrefixedCommand(
                        "草稿：",
                        "记入电脑待办草稿",
                        "输入想记下的想法或待办事项，会直接保存到电脑端",
                        tvDynSummary);
            }
        });
        card.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(host);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionRow2.setPadding(0, 0, 0, host.dp(8));
        host.addFlexBtnHelper(actionRow2, "拍照传到电脑窗口", theme.bg, theme.textPrimary,
                v -> host.launchCameraCapture(MainActivity.CAMERA_MODE_EXO));
        host.addFlexBtnHelper(actionRow2, "选相册图传电脑", theme.bg, theme.textPrimary, v -> {
            host.pendingSandboxUploadAfterPick = true;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            host.startActivityForResult(Intent.createChooser(pick, "选择要传给电脑的图片"), MainActivity.REQ_PICK_IMAGE);
        });
        card.addView(actionRow2);
        card.addView(dynBox);
        host.layoutTabPanel.addView(card);

        btnRefreshDyn.setOnClickListener(v -> {
            if (host.activeExoProbeRunner != null) {
                host.activeExoProbeRunner.run();
            } else {
                tvDynSummary.setText("正在核实电脑连接…");
                new Thread(() -> {
                    ExoRemoteClient.ProbeStatus ps = ExoRemoteClient.probeAndFetchState(host.getApplicationContext(), false);
                    String summary = formatHumanExoDynamics(ps);
                    host.runOnUiThread(() -> {
                        host.lastExoProbeStatus = ps;
                        host.exoLastDynSummary = summary;
                        tvDynSummary.setText(summary);
                        renderPendingQuestionsBox(boxPendingQuestions, ps, tvDynSummary);
                    });
                }).start();
            }
        });
    }

    private void renderExoPhoneErrandCard() {
        ThemeManager theme = host.currentTheme();
        LinearLayout card = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(host.makeSectionHeader("从电脑指挥这台手机后台查 App"));

        TextView tvGuide = new TextView(host);
        tvGuide.setText("不用碰手机，坐在电脑前对电脑 AI 说下面这类话，这台手机会在后台小窗（不打断当前屏幕）打开软件查好并把截图传回电脑：");
        tvGuide.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvGuide.setTextSize(12f);
        tvGuide.setPadding(0, host.dp(4), 0, host.dp(8));
        card.addView(tvGuide);

        final String ex1 = "用我连着的手机在后台打开【某应用】搜一下【关键词】，把结果和截图带回来";
        final String ex2 = "在手机后台打开指定页面，截张真机画面传回电脑预览窗口核对排版";

        Button btnEx1 = host.makeActionBtn("示例 1：“" + ex1 + "”", theme.bg, theme.textPrimary);
        btnEx1.setTextSize(11.5f);
        btnEx1.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx1.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
        LinearLayout.LayoutParams e1lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e1lp.setMargins(0, 0, 0, host.dp(6));
        btnEx1.setLayoutParams(e1lp);
        btnEx1.setOnClickListener(v -> host.copyPlainTextToClipboard("exo_errand_1", ex1, "已复制示例话术 1，可直接发给电脑 AI"));
        card.addView(btnEx1);

        Button btnEx2 = host.makeActionBtn("示例 2：“" + ex2 + "”", theme.bg, theme.textPrimary);
        btnEx2.setTextSize(11.5f);
        btnEx2.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx2.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
        LinearLayout.LayoutParams e2lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e2lp.setMargins(0, 0, 0, host.dp(8));
        btnEx2.setLayoutParams(e2lp);
        btnEx2.setOnClickListener(v -> host.copyPlainTextToClipboard("exo_errand_2", ex2, "已复制示例话术 2，可直接发给电脑 AI"));
        card.addView(btnEx2);

        boolean bgReady = BgBrowserRelayController.isBgDisplayReady(host);
        if (bgReady) {
            TextView tvReady = new TextView(host);
            tvReady.setText("本机后台小窗已就绪（在后台查软件，不打断当前屏幕）");
            tvReady.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
            tvReady.setTextSize(12f);
            tvReady.setTypeface(null, Typeface.BOLD);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), Color.LTGRAY));
            rbg.setCornerRadius(host.dp(10));
            tvReady.setBackground(rbg);
            tvReady.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
            card.addView(tvReady);
        } else {
            Button btnEnableBg = host.makeActionBtn("去开启后台小屏幕（后台查软件不打断当前屏幕）",
                    theme.primaryBtnBg, theme.primaryBtnFg);
            btnEnableBg.setTextSize(12f);
            host.applyBtnHeightSpec(btnEnableBg, 38, 10, 7);
            btnEnableBg.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnEnableBg.setOnClickListener(v -> host.showWirelessPairingStepWizard());
            card.addView(btnEnableBg);
        }
        host.layoutTabPanel.addView(card);
    }

    private void renderExoBrainShareCard() {
        ThemeManager theme = host.currentTheme();
        LinearLayout card = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(host.makeSectionHeader("手机聊天直接用电脑里的 AI（手机不用买密钥）"));

        String desc = "在对话里聊天时，可以选优先用电脑里的 AI，或者优先用手机模型并在网络受限时自动改由电脑端接力。";
        TextView tvDesc = new TextView(host);
        tvDesc.setText(desc);
        tvDesc.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDesc.setTextSize(11.5f);
        tvDesc.setPadding(0, host.dp(4), 0, host.dp(6));
        card.addView(tvDesc);

        String curRoute = MobileRedesignViews.normalizeRouteModeKey(ConfigManager.getExoRouteMode(host));
        addSelectableChipRow(card, MobileRedesignViews.ROUTE_MODE_OPTIONS, curRoute, val -> {
            ConfigManager.setExoRouteMode(host, val);
            host.refreshModelSpinnerBridge();
            host.refreshRedesignChromeAndPages();
            host.renderActiveTabPanel();
        });
        host.layoutTabPanel.addView(card);
    }

    private void renderExoAdvancedDrawer() {
        ThemeManager theme = host.currentTheme();
        Button btnToggleAdv = host.makeActionBtn(
                (host.exoAdvancedDrawerOpen ? "▴ 收起更多控制" : "▾ 展开更多控制"),
                theme.surface, theme.textSecondary);
        btnToggleAdv.setTextSize(11.5f);
        host.applyBtnHeightSpec(btnToggleAdv, 36, 10, 7);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, host.dp(4), 0, host.dp(6));
        btnToggleAdv.setLayoutParams(tlp);
        btnToggleAdv.setOnClickListener(v -> {
            host.exoAdvancedDrawerOpen = !host.exoAdvancedDrawerOpen;
            host.renderActiveTabPanel();
        });
        host.layoutTabPanel.addView(btnToggleAdv);

        if (!host.exoAdvancedDrawerOpen) {
            return;
        }

        // 1. 4-tier selector & context mode
        LinearLayout tierCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        tierCard.addView(host.makeSectionHeader("电脑端算力档位与工作模式"));

        tierCard.addView(host.makeFieldLabel("算力档位"));
        String curTier = ConfigManager.getExoPreferredTier(host);
        String[][] tierOptions = {
                {"auto", "自动选择"},
                {"l1_web", "快速草稿"},
                {"errand_no_qa", "快速查信息"},
                {"l3_main", "仔细想一想"}
        };
        addSelectableChipRow(tierCard, tierOptions, curTier, val -> {
            ConfigManager.setExoPreferredTier(host, val);
            host.renderActiveTabPanel();
        });

        tierCard.addView(host.makeFieldLabel("工作上下文模式"));
        String curCtxMode = ConfigManager.getExoContextMode(host);
        String[][] ctxOptions = {
                {"life", "日常生活"},
                {"engineering", "代码工程"}
        };
        addSelectableChipRow(tierCard, ctxOptions, curCtxMode, val -> {
            ConfigManager.setExoContextMode(host, val);
            host.renderActiveTabPanel();
        });
        host.layoutTabPanel.addView(tierCard);

        // 2. Role dialogue
        LinearLayout dlgCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        dlgCard.addView(host.makeSectionHeader("找电脑特定角色单聊"));

        String[][] roleChips = {
                {"@coordinator", "电脑助手"},
                {"@worker.errand", "后台跑腿"},
                {"@qa.blackbox", "结果核对"}
        };
        addSelectableChipRow(dlgCard, roleChips, exoRoleTargetDraft, val -> {
            exoRoleTargetDraft = val;
            host.renderActiveTabPanel();
        });

        final EditText etDialogueMsg = host.makeStyledEdit("", "输入发给该角色的消息...", false);
        etDialogueMsg.setSingleLine(false);
        etDialogueMsg.setMinLines(2);
        etDialogueMsg.setMaxLines(4);
        dlgCard.addView(etDialogueMsg);

        final EditText etTicketId = host.makeStyledEdit(exoTicketDraft, "可选：指定工单编号（一般留空即可）", false);
        etTicketId.setVisibility(exoTicketDraft.isEmpty() ? View.GONE : View.VISIBLE);
        Button btnShowTicket = host.makeActionBtn(
                etTicketId.getVisibility() == View.VISIBLE ? "▴ 隐藏可选工单编号" : "▸ 指定工单编号（可选）",
                theme.inputBg, theme.textSecondary);
        btnShowTicket.setTextSize(11f);
        host.applyBtnHeightSpec(btnShowTicket, 30, 10, 5);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stlp.setMargins(0, host.dp(6), 0, host.dp(4));
        btnShowTicket.setLayoutParams(stlp);
        btnShowTicket.setOnClickListener(v -> {
            boolean vis = etTicketId.getVisibility() == View.VISIBLE;
            etTicketId.setVisibility(vis ? View.GONE : View.VISIBLE);
            btnShowTicket.setText(vis ? "▸ 指定工单编号（可选）" : "▴ 隐藏可选工单编号");
        });
        dlgCard.addView(btnShowTicket);
        dlgCard.addView(etTicketId);

        final TextView tvDialogueFeed = new TextView(host);
        tvDialogueFeed.setText(exoDialogueFeedCache);
        tvDialogueFeed.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDialogueFeed.setTextSize(11.5f);
        tvDialogueFeed.setTextIsSelectable(true);
        GradientDrawable feedBg = new GradientDrawable();
        feedBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
        feedBg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        feedBg.setCornerRadius(host.dp(10));
        tvDialogueFeed.setBackground(feedBg);
        tvDialogueFeed.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));

        LinearLayout dlgBtnRow = new LinearLayout(host);
        dlgBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dlgBtnRow.setPadding(0, host.dp(8), 0, host.dp(8));
        host.addFlexBtnHelper(dlgBtnRow, "发送消息", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String ticket = etTicketId.getText().toString().trim();
            exoTicketDraft = ticket;
            String msg = etDialogueMsg.getText().toString().trim();
            if (msg.isEmpty()) {
                Toast.makeText(host.getApplicationContext(), "请先输入消息内容", Toast.LENGTH_SHORT).show();
                return;
            }
            String roleDisplay = "@worker.errand".equals(exoRoleTargetDraft)
                    ? "后台跑腿"
                    : ("@qa.blackbox".equals(exoRoleTargetDraft) ? "结果核对" : "电脑助手");
            tvDialogueFeed.setText("正在发给电脑端「" + roleDisplay + "」…");
            new Thread(() -> {
                JSONObject sendRes = ExoRemoteClient.sendRoleDialogue(
                        host.getApplicationContext(), exoRoleTargetDraft, msg, ticket, false);
                JSONObject listRes = sendRes.optBoolean("ok", false)
                        ? ExoRemoteClient.fetchRoleDialogue(host.getApplicationContext(), exoRoleTargetDraft, ticket, 30)
                        : null;
                String formatted = (listRes != null && listRes.optBoolean("ok", false))
                        ? formatDialogueFeed(listRes)
                        : formatDialogueFeed(sendRes);
                host.runOnUiThread(() -> {
                    exoDialogueFeedCache = formatted;
                    tvDialogueFeed.setText(formatted);
                    if (sendRes.optBoolean("ok", false)) {
                        etDialogueMsg.setText("");
                        Toast.makeText(host.getApplicationContext(), "消息已投递", Toast.LENGTH_SHORT).show();
                    }
                });
            }).start();
        });
        host.addFlexBtnHelper(dlgBtnRow, "刷新对话流", theme.bg, theme.textPrimary, v -> {
            String ticket = etTicketId.getText().toString().trim();
            exoTicketDraft = ticket;
            tvDialogueFeed.setText("正在拉取角色对话流...");
            new Thread(() -> {
                JSONObject listRes = ExoRemoteClient.fetchRoleDialogue(
                        host.getApplicationContext(), exoRoleTargetDraft, ticket, 30);
                String formatted = formatDialogueFeed(listRes);
                host.runOnUiThread(() -> {
                    exoDialogueFeedCache = formatted;
                    tvDialogueFeed.setText(formatted);
                });
            }).start();
        });
        dlgCard.addView(dlgBtnRow);
        dlgCard.addView(tvDialogueFeed);
        host.layoutTabPanel.addView(dlgCard);

        // 3. Connection & Pairing settings inside drawer
        LinearLayout advConnCard = host.makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        advConnCard.addView(host.makeSectionHeader("连接与配对设置"));
        advConnCard.addView(buildManualConnectionForm(true));
        host.layoutTabPanel.addView(advConnCard);
    }

    void renderPendingQuestionsBox(
            LinearLayout container, ExoRemoteClient.ProbeStatus ps, TextView tvDynSummary) {
        ThemeManager theme = host.currentTheme();
        container.removeAllViews();
        boolean hasRenderable = false;

        // 0. If a previous photo uploaded but coordinator wake failed, surface an honest retry button
        if (lastFailedPhotoWakePrompt != null && !lastFailedPhotoWakePrompt.isEmpty()) {
            hasRenderable = true;
            LinearLayout retryCard = host.makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 10);
            TextView tvWarn = new TextView(host);
            tvWarn.setText("照片已传到电脑预览窗口，但暂未通知电脑助手"
                    + (lastFailedPhotoWakeError.isEmpty() ? "" : "（" + lastFailedPhotoWakeError + "）"));
            tvWarn.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
            tvWarn.setTextSize(12f);
            tvWarn.setPadding(0, 0, 0, host.dp(6));
            retryCard.addView(tvWarn);

            Button btnRetryWake = host.makeActionBtn("重试通知电脑助手", theme.primaryBtnBg, theme.primaryBtnFg);
            btnRetryWake.setTextSize(12f);
            host.applyBtnHeightSpec(btnRetryWake, 36, 10, 6);
            btnRetryWake.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnRetryWake.setOnClickListener(v -> {
                btnRetryWake.setEnabled(false);
                btnRetryWake.setText("正在重试通知电脑助手…");
                retryPhotoCoordinatorWakeAsync(lastFailedPhotoWakePrompt, tvDynSummary, container, ps);
            });
            retryCard.addView(btnRetryWake);
            container.addView(retryCard);
        }

        ExoRemoteClient.RemoteStateSnapshot snap = (ps != null && ps.statePayload != null)
                ? ExoRemoteClient.parseRemoteState(ps.statePayload)
                : null;

        // 1. Render pending approvals
        java.util.LinkedHashMap<String, JSONObject> approvalsById = new java.util.LinkedHashMap<>();
        if (snap != null) {
            for (JSONObject a : snap.pendingApprovals) {
                if (a == null) continue;
                String aid = a.optString("approvalId", a.optString("id", "")).trim();
                if (!aid.isEmpty()) approvalsById.put(aid, a);
            }
        }
        for (CommandCoordinator.RealtimeApprovalRequest r : CommandCoordinator.getActiveApprovalRequests()) {
            if (r != null && !r.approvalId.isEmpty() && !approvalsById.containsKey(r.approvalId)) {
                approvalsById.put(r.approvalId, r.toJson());
            }
        }
        for (JSONObject apr : approvalsById.values()) {
            final String aid = apr.optString("approvalId", apr.optString("id", "")).trim();
            if (aid.isEmpty()) continue;
            hasRenderable = true;
            String risk = apr.optString("riskLevel", apr.optString("risk", "")).trim();
            String riskLabel = OverlayHudManager.formatHumanRiskTag(risk);
            String summary = apr.optString("approvalSummary",
                    apr.optString("summary",
                            apr.optString("command",
                                    apr.optString("title", "电脑端请求执行敏感操作")))).trim();
            String reason = apr.optString("humanReason", apr.optString("reason", "")).trim();
            final String origPrompt = apr.optString("originalPrompt", "").trim();

            LinearLayout aCard = host.makeCard(theme.surface, ThemeManager.SEMANTIC_RED, 10);
            TextView tvTitle = new TextView(host);
            tvTitle.setText("待你审批" + (riskLabel.isEmpty() ? "" : "（" + riskLabel + "）") + "：" + summary);
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setPadding(0, 0, 0, host.dp(4));
            aCard.addView(tvTitle);

            if (!reason.isEmpty() && !reason.equals(summary)) {
                TextView tvReason = new TextView(host);
                tvReason.setText(reason);
                tvReason.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tvReason.setTextSize(11.5f);
                tvReason.setPadding(0, 0, 0, host.dp(6));
                aCard.addView(tvReason);
            }

            LinearLayout btnRow = new LinearLayout(host);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setBaselineAligned(false);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            Button btnApprove = host.makeActionBtn("允许本次执行", theme.primaryBtnBg, theme.primaryBtnFg);
            btnApprove.setTextSize(11.5f);
            host.applyBtnHeightSpec(btnApprove, 36, 8, 6);
            LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lpA.setMarginEnd(host.dp(6));
            btnApprove.setLayoutParams(lpA);

            Button btnReject = host.makeActionBtn("拒绝并拦截", theme.redSoftHex(), theme.redTextHex());
            btnReject.setTextSize(11.5f);
            host.applyBtnHeightSpec(btnReject, 36, 8, 6);
            btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            btnApprove.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnApprove.setText("批准中…");
                ExoRemoteClient.approveRemoteActionAsync(host, aid, true, (resp, expired) ->
                        new Thread(() -> {
                            ExoRemoteClient.ProbeStatus nextPs =
                                    ExoRemoteClient.probeAndFetchState(host.getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            host.runOnUiThread(() -> {
                                host.lastExoProbeStatus = nextPs;
                                host.exoLastDynSummary = nextSummary;
                                if (tvDynSummary != null) tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                if (expired) {
                                    if (!origPrompt.isEmpty()) {
                                        Toast.makeText(host.getApplicationContext(),
                                                "审批已超时，正在自动带一次性授权重跑…", Toast.LENGTH_LONG).show();
                                        CommandCoordinator.dispatchRecoveryToExoAsync(
                                                host, origPrompt, "审批超时自动续跑",
                                                false, false, true, false);
                                    } else {
                                        Toast.makeText(host.getApplicationContext(),
                                                "该审批已超时失效，已自动清理", Toast.LENGTH_LONG).show();
                                    }
                                } else if (resp != null && resp.optBoolean("ok", false)) {
                                    Toast.makeText(host.getApplicationContext(), "已允许本次执行", Toast.LENGTH_SHORT).show();
                                } else {
                                    String err = resp != null ? resp.optString("error", "审批请求失败") : "审批请求失败";
                                    Toast.makeText(host.getApplicationContext(), "" + err, Toast.LENGTH_LONG).show();
                                }
                            });
                        }).start());
            });

            btnReject.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnReject.setText("拦截中…");
                ExoRemoteClient.approveRemoteActionAsync(host, aid, false, (resp, expired) ->
                        new Thread(() -> {
                            ExoRemoteClient.ProbeStatus nextPs =
                                    ExoRemoteClient.probeAndFetchState(host.getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            host.runOnUiThread(() -> {
                                host.lastExoProbeStatus = nextPs;
                                host.exoLastDynSummary = nextSummary;
                                if (tvDynSummary != null) tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                Toast.makeText(host.getApplicationContext(),
                                        expired ? "该审批已过期并清理" : "已拒绝并拦截本次执行",
                                        Toast.LENGTH_SHORT).show();
                            });
                        }).start());
            });

            btnRow.addView(btnApprove);
            btnRow.addView(btnReject);
            aCard.addView(btnRow);
            container.addView(aCard);
        }

        // 2. Render pending questions
        if (snap != null) {
            for (JSONObject q : snap.pendingQuestions) {
                if (q == null) continue;
                final String qid = q.optString("questionId", q.optString("id", "")).trim();
                String prompt = q.optString("question", q.optString("title", "电脑端有事项需要你确认")).trim();
                JSONArray opts = q.optJSONArray("options");
                if (qid.isEmpty() || opts == null || opts.length() == 0) continue;
                hasRenderable = true;

                LinearLayout qCard = host.makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 10);
                TextView tvQ = new TextView(host);
                tvQ.setText("待你确认：" + prompt);
                tvQ.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
                tvQ.setTextSize(12.5f);
                tvQ.setTypeface(null, Typeface.BOLD);
                tvQ.setPadding(0, 0, 0, host.dp(6));
                qCard.addView(tvQ);

                for (int i = 0; i < opts.length(); i++) {
                    final int oneBased = i + 1;
                    Object rawOpt = opts.opt(i);
                    String optLabel = (rawOpt instanceof JSONObject)
                            ? ((JSONObject) rawOpt).optString("label",
                                    ((JSONObject) rawOpt).optString("title", "选项 " + oneBased))
                            : String.valueOf(rawOpt);
                    Button b = host.makeActionBtn("选择：" + oneBased + ". " + optLabel,
                            theme.primaryBtnBg, theme.primaryBtnFg);
                    b.setTextSize(12f);
                    host.applyBtnHeightSpec(b, 36, 10, 7);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    blp.setMargins(0, host.dp(4), 0, 0);
                    b.setLayoutParams(blp);
                    b.setOnClickListener(v -> {
                        b.setEnabled(false);
                        b.setText("正在提交选择…");
                        new Thread(() -> {
                            String res = ExoRemoteClient.decideQuestion(host.getApplicationContext(), qid, oneBased);
                            ExoRemoteClient.ProbeStatus nextPs = ExoRemoteClient.probeAndFetchState(host.getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            host.runOnUiThread(() -> {
                                host.lastExoProbeStatus = nextPs;
                                host.exoLastDynSummary = nextSummary;
                                tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                Toast.makeText(host.getApplicationContext(), "已确认：" + res, Toast.LENGTH_SHORT).show();
                            });
                        }).start();
                    });
                    qCard.addView(b);
                }
                container.addView(qCard);
            }
        }
        container.setVisibility(hasRenderable ? View.VISIBLE : View.GONE);
    }

    String formatHumanExoDynamics(ExoRemoteClient.ProbeStatus ps) {
        List<CommandCoordinator.RealtimeApprovalRequest> liveApprovals =
                CommandCoordinator.getActiveApprovalRequests();
        if (ps == null) {
            if (!liveApprovals.isEmpty()) {
                return "电脑端发来实时审批请求" + MainActivity.formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "暂未拉取到电脑状态，点击「刷新动态」同步。";
        }
        if (!ps.reachable) {
            if (!liveApprovals.isEmpty()) {
                return "收到电脑端待审批请求" + MainActivity.formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "暂未连上电脑端（请确认电脑和手机在同一 Wi-Fi 或热点下，或点「连接设置」重新搜寻）。";
        }
        if (!ps.authorized) {
            return "已探测到电脑端，但需要更新配对密钥，请点「连接设置」重新导入配对。";
        }
        String desktopName = ConfigManager.prefs(host).getString("hub_desktop_name", "").trim();
        String hostText = desktopName.isEmpty() ? "你的电脑" : desktopName;
        if (ps.statePayload == null) {
            if (!liveApprovals.isEmpty()) {
                return "" + hostText + " 在线联动中" + MainActivity.formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "" + hostText + " 在线，随时待命接收指令。";
        }
        ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(ps.statePayload);
        String wsLabel = !snap.workspaceName.isEmpty() ? snap.workspaceName : hostText;

        StringBuilder sb = new StringBuilder();
        sb.append("").append(wsLabel).append(" 在线联动中");
        if (snap.busyWorkers > 0) {
            sb.append(" · 忙碌助手 ").append(snap.busyWorkers).append(" 位");
        }
        if (snap.hasBoardSummary) {
            sb.append("\n看板：待办 ").append(snap.backlog)
                    .append(" · 进行中 ").append(snap.inProgress)
                    .append(" · 待验收 ").append(snap.inReview)
                    .append(" · 已完成 ").append(snap.done);
        }
        if (!snap.activeTickets.isEmpty()) {
            int showCap = Math.min(3, snap.activeTickets.size());
            sb.append("\n当前活跃任务（").append(snap.activeTickets.size()).append(" 项）：");
            for (int i = 0; i < showCap; i++) {
                JSONObject tk = snap.activeTickets.get(i);
                String tTitle = tk.optString("title", tk.optString("summary", tk.optString("id", "任务"))).trim();
                String tStatus = tk.optString("status", tk.optString("column", "")).trim();
                sb.append("\n  • ").append(tTitle.length() > 36 ? tTitle.substring(0, 35) + "…" : tTitle);
                if (!tStatus.isEmpty()) sb.append(" [").append(tStatus).append("]");
            }
        }
        if (!snap.recentEvents.isEmpty()) {
            JSONObject latestEv = snap.recentEvents.get(snap.recentEvents.size() - 1);
            String evKind = ExoRemoteClient.extractEventKind(latestEv);
            String evText = latestEv.optString("summary",
                    latestEv.optString("message", latestEv.optString("title", ""))).trim();
            if (!evText.isEmpty() || !evKind.isEmpty()) {
                sb.append("\n最新动态：")
                        .append(!evText.isEmpty() ? evText : evKind);
            }
        }
        int totalApprovals = MainActivity.countMergedPendingApprovals(snap.pendingApprovals, liveApprovals);
        int totalQuestions = snap.pendingQuestions.size();
        sb.append(MainActivity.formatPendingActionLine(totalApprovals, totalQuestions));
        return sb.toString();
    }

    private void startExoVoiceRemoteCapture(EditText etRemote, Button btnMic, TextView tvStatus) {
        ThemeManager theme = host.currentTheme();
        if (UniversalVoiceEngine.isListening()) {
            host.manualVoiceStop = true;
            UniversalVoiceEngine.finishAndCommitNow(host);
            btnMic.setText("语音");
            btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            return;
        }
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                && !UniversalVoiceEngine.canUseImeWithoutRecordAudio(host.getApplicationContext(), true)) {
            host.requestMicrophonePermission();
            return;
        }
        host.manualVoiceStop = false;
        UniversalVoiceEngine.startDirectListening(host.getApplicationContext(), new UniversalVoiceEngine.VoiceCallback() {
            @Override public void onListeningStarted(String engineBadge) {
                host.runOnUiThread(() -> {
                    ThemeManager t = host.currentTheme();
                    btnMic.setText("停止");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(t.redTextHex(), Color.RED));
                    tvStatus.setText("正在听你说话（" + engineBadge + "）…");
                });
            }
            @Override public void onVolumeLevel(int level0To100) {}
            @Override public void onPartialTranscript(String partialText) {
                host.runOnUiThread(() -> {
                    if (partialText != null && !partialText.trim().isEmpty()) {
                        etRemote.setText(partialText.trim());
                        etRemote.setSelection(etRemote.getText().length());
                    }
                });
            }
            @Override public void onFinalTranscript(String finalText, String engineBadge) {
                host.runOnUiThread(() -> {
                    ThemeManager t = host.currentTheme();
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
                    String clean = finalText != null ? finalText.trim() : "";
                    if (!clean.isEmpty()) {
                        exoRemoteInputDraft = clean;
                        etRemote.setText(clean);
                        etRemote.setSelection(clean.length());
                        tvStatus.setText("已识别语音指令，点击「发给电脑立即执行」即可发送");
                    }
                });
            }
            @Override public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                host.runOnUiThread(() -> {
                    ThemeManager t = host.currentTheme();
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
                    tvStatus.setText("正在上传语音并转交电脑执行…");
                });
                new Thread(() -> {
                    long ts = System.currentTimeMillis();
                    String wavB64 = android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP);
                    JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                            host.getApplicationContext(), wavB64, "audio/wav", "remote_voice_" + ts + ".wav", "语音遥控指令");
                    String cmd = CommandCoordinator.appendArtifactReference(
                            "请听取手机刚录制的语音指令并直接执行与回复",
                            art,
                            "手机遥控录音附件");
                    HarnessSessionStore.SessionMeta meta =
                            HarnessSessionStore.ensureActiveSession(host.getApplicationContext());
                    ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                            host.getApplicationContext(), cmd, meta.id, meta.title);
                    handleCard1DelegateResult(meta.id, dr, tvStatus, false, false);
                }).start();
            }
            @Override public void onSwitchToImeAutoVoice() {
                host.runOnUiThread(() -> {
                    ThemeManager t = host.currentTheme();
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
                    etRemote.requestFocus();
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(etRemote, 0);
                    tvStatus.setText("已打开键盘，正在准备输入法语音...");
                });
            }
            @Override public boolean isImeTargetEditTextFocused() {
                return etRemote != null && etRemote.isFocused() && etRemote.isShown();
            }
            @Override public void onImeAutoVoiceResult(UniversalVoiceEngine.ImeVoiceOutcome outcome, String honestHint) {
                host.runOnUiThread(() -> {
                    if (outcome == UniversalVoiceEngine.ImeVoiceOutcome.CANCELLED) return;
                    if (outcome == UniversalVoiceEngine.ImeVoiceOutcome.CLICKED) {
                        tvStatus.setText("输入法语音已打开，说完确认文字后点发送");
                    } else {
                        tvStatus.setText("键盘已打开，请点输入法语音键说话或直接打字后发送");
                    }
                });
            }
            @Override public void onVoiceError(String errorMsg) {
                host.runOnUiThread(() -> {
                    ThemeManager t = host.currentTheme();
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
                    if (errorMsg != null && !errorMsg.trim().isEmpty()) {
                        Toast.makeText(host.getApplicationContext(), errorMsg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void handleCard1DelegateResult(
            String sid,
            ExoRemoteClient.DelegateResult dr,
            TextView tvStatus,
            boolean appendTimelineEvent,
            boolean showToast
    ) {
        String reqId = dr.requestId != null ? dr.requestId.trim() : "";
        if (dr.accepted && dr.pending) {
            if (!reqId.isEmpty() && CommandCoordinator.isDesktopRequestDelivered(reqId)) {
                host.runOnUiThread(host::syncSessionBarFromDiskQuietly);
                return;
            }
            if (!reqId.isEmpty()) {
                CommandCoordinator.registerDesktopReplyListener(reqId, (id, mSid, ok, replyMd, mTag) ->
                        host.runOnUiThread(() -> {
                            host.exoLastDynSummary = replyMd;
                            if (tvStatus != null) tvStatus.setText(replyMd);
                            host.syncSessionBarFromDiskQuietly();
                        }));
                ExoRemoteClient.watchPendingReplyAsync(host.getApplicationContext(), reqId);
            }
            String waitMsg = (dr.replyMarkdown != null && !dr.replyMarkdown.trim().isEmpty())
                    ? dr.replyMarkdown
                    : "电脑端 AI 正在思考，完成后会自动更新…";
            if (appendTimelineEvent) {
                HarnessSessionStore.appendTimelineEvent(
                        host.getApplicationContext(),
                        sid,
                        HarnessSessionStore.TYPE_SYSTEM,
                        "遥控电脑执行",
                        waitMsg,
                        true,
                        null);
            }
            host.runOnUiThread(() -> {
                host.exoLastDynSummary = waitMsg;
                if (tvStatus != null) tvStatus.setText(waitMsg);
                host.syncSessionBarFromDiskQuietly();
                if (showToast) {
                    Toast.makeText(host.getApplicationContext(), "已发给电脑，思考中…", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }

        // 同步 HTTP 直出与 /companion/reply 推送、/remote/replies 轮询共用同一 requestId 幂等集合，
        // 确保同一 requestId 在对话时间线里严格仅渲染一条最终回复气泡。
        boolean claimedFinalBubble = reqId.isEmpty() || !dr.accepted
                || CommandCoordinator.tryClaimDesktopRequestDelivery(reqId);
        if (appendTimelineEvent && claimedFinalBubble) {
            String evType = dr.accepted ? HarnessSessionStore.TYPE_ASSISTANT : HarnessSessionStore.TYPE_SYSTEM;
            String evTitle = dr.accepted
                    ? ("ShellMind · " + CommandCoordinator.formatExoModelTag(
                            dr.tierUsed, false, dr.desktopModel, dr.desktopSessionScope))
                    : "遥控电脑执行";
            HarnessSessionStore.appendTimelineEvent(
                    host.getApplicationContext(),
                    sid,
                    evType,
                    evTitle,
                    dr.replyMarkdown,
                    dr.accepted,
                    null);
        }
        host.runOnUiThread(() -> {
            host.exoLastDynSummary = dr.replyMarkdown;
            if (tvStatus != null) tvStatus.setText(dr.replyMarkdown);
            host.syncSessionBarFromDiskQuietly();
            if (showToast) {
                Toast.makeText(host.getApplicationContext(),
                        dr.accepted ? "已发给电脑执行" : "发送未成功，请检查电脑连接",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    void openImportPairingDialog() {
        String clipText = host.readClipboardPlainText();
        ExoRemoteClient.PairingParseResult clipParsed = ExoRemoteClient.parsePairingPayload(clipText);
        boolean hasUsableClip = clipParsed != null && clipParsed.ok && !"pairing_code".equals(clipParsed.kind);

        List<String> items = new ArrayList<>();
        if (hasUsableClip) {
            items.add("立即导入剪贴板里的配对信息");
        } else {
            items.add("从剪贴板导入配对信息");
        }
        items.add("手动粘贴电脑发来的配对口令或连接话术");

        String[] itemArr = items.toArray(new String[0]);
        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("导入电脑配对信息")
                .setAdapter(host.createThemedListAdapter(itemArr), (d, which) -> {
                    if (which == 0) {
                        if (clipText.isEmpty()) {
                            Toast.makeText(host.getApplicationContext(), "剪贴板为空，请先在电脑端复制配对信息或引导卡", Toast.LENGTH_LONG).show();
                        } else {
                            importPairingStringAndRefresh(clipText);
                        }
                    } else {
                        showManualPairingPasteDialog();
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void showManualPairingPasteDialog() {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(6));
        EditText et = host.makeStyledEdit("", "粘贴电脑端复制的配对口令、连接链接或连接话术…", false);
        et.setSingleLine(false);
        et.setMinLines(3);
        box.addView(et);
        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("粘贴电脑配对信息")
                .setView(box)
                .setPositiveButton("立即连接", (d, w) -> importPairingStringAndRefresh(et.getText().toString()))
                .setNegativeButton("取消", null));
    }

    private void importPairingStringAndRefresh(String rawText) {
        ExoRemoteClient.PairingParseResult parsed = ExoRemoteClient.parsePairingPayload(rawText);
        if (parsed == null || !parsed.ok) {
            Toast.makeText(host.getApplicationContext(), parsed != null && !parsed.error.isEmpty()
                    ? parsed.error : "未识别到有效配对信息", Toast.LENGTH_LONG).show();
            return;
        }
        if ("pairing_code".equals(parsed.kind)) {
            host.submitDesktopSixDigitCodeAsync(host.exoDiscoveredTargetUrl, parsed.pairingCode);
            return;
        }
        ExoRemoteClient.applyPairingPayload(host, parsed);
        if (!AutoStealthGuard.isLevel1ManualStealthActive(host)) {
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(host.getApplicationContext());
            RemoteRelayCommandPoller.ensureSyncedWithHostState(host.getApplicationContext());
            ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
        }
        host.refreshModelSpinnerBridge();
        Toast.makeText(host.getApplicationContext(), "已导入电脑端配对信息", Toast.LENGTH_SHORT).show();
        host.renderActiveTabPanel();
    }

    private void retryPhotoCoordinatorWakeAsync(
            final String wakePrompt,
            final TextView tvStatus,
            final LinearLayout pendingContainer,
            final ExoRemoteClient.ProbeStatus currentPs
    ) {
        if (wakePrompt == null || wakePrompt.trim().isEmpty()) return;
        new Thread(() -> {
            JSONObject retryRes = ExoRemoteClient.sendRoleDialogue(
                    host.getApplicationContext(), "@coordinator", wakePrompt, "", false);
            boolean wakeOk = retryRes != null && retryRes.optBoolean("ok", false);
            String rawWakeErr = retryRes != null
                    ? retryRes.optString("error", retryRes.optString("reply", "")).trim()
                    : "";
            String wakeErr = (!rawWakeErr.isEmpty() && !rawWakeErr.startsWith("HTTP"))
                    ? rawWakeErr : "电脑暂时没有回应";
            host.runOnUiThread(() -> {
                if (wakeOk) {
                    lastFailedPhotoWakePrompt = "";
                    lastFailedPhotoWakeError = "";
                    String okMsg = "照片已传到电脑预览窗口并通知电脑助手";
                    host.exoLastDynSummary = okMsg;
                    if (tvStatus != null) tvStatus.setText(okMsg);
                    if (pendingContainer != null) {
                        renderPendingQuestionsBox(pendingContainer, currentPs, tvStatus);
                    }
                    Toast.makeText(host.getApplicationContext(), okMsg, Toast.LENGTH_LONG).show();
                } else {
                    lastFailedPhotoWakeError = wakeErr;
                    String failMsg = "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）";
                    host.exoLastDynSummary = failMsg;
                    if (tvStatus != null) tvStatus.setText(failMsg);
                    if (pendingContainer != null) {
                        renderPendingQuestionsBox(pendingContainer, currentPs, tvStatus);
                    }
                    Toast.makeText(host.getApplicationContext(), failMsg, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    void promptNoteAndSendToExo(final String imageB64, final String defaultLabel) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(6));
        final EditText etNote = host.makeStyledEdit("", "可选：写一句说明（如：按这张草图改界面），留空直接发送", false);
        etNote.setSingleLine(false);
        etNote.setMinLines(2);
        box.addView(etNote);
        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("传图到电脑预览窗口")
                .setView(box)
                .setPositiveButton("发送并通知电脑", (d, w) -> {
                    final String note = etNote.getText().toString().trim();
                    Toast.makeText(host.getApplicationContext(), "正在传照片到电脑窗口...", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        ExoRemoteClient.PhotoUploadWakeResult res =
                                ExoRemoteClient.uploadPhotoAndWakeCoordinator(
                                        host.getApplicationContext(),
                                        imageB64,
                                        defaultLabel,
                                        note);
                        host.runOnUiThread(() -> {
                            host.exoLastDynSummary = res.displayMessage;
                            if (res.uploadOk && res.coordinatorWoken) {
                                lastFailedPhotoWakePrompt = "";
                                lastFailedPhotoWakeError = "";
                                Toast.makeText(host.getApplicationContext(),
                                        MonoIcons.stripColorEmoji(res.displayMessage), Toast.LENGTH_LONG).show();
                            } else if (res.uploadOk) {
                                lastFailedPhotoWakePrompt = res.wakePrompt;
                                lastFailedPhotoWakeError = res.wakeError;
                                host.showThemedDialog(host.createThemedDialogBuilder()
                                        .setTitle("照片已传，暂未通知电脑助手")
                                        .setMessage(MonoIcons.stripColorEmoji(res.displayMessage))
                                        .setPositiveButton("重试通知电脑助手", (d2, w2) ->
                                                retryPhotoCoordinatorWakeAsync(
                                                        res.wakePrompt, host.activeExoDynSummaryView,
                                                        host.activeExoPendingQuestionsBox, null))
                                        .setNegativeButton("知道了", null));
                            } else {
                                Toast.makeText(host.getApplicationContext(),
                                        MonoIcons.stripColorEmoji(res.displayMessage), Toast.LENGTH_LONG).show();
                            }
                            if ("exo".equals(host.activeTab)) host.renderActiveTabPanel();
                        });
                    }).start();
                })
                .setNegativeButton("取消", null));
    }

    private void dispatchExoQuickPrefixedCommand(
            String prefix,
            String dialogTitle,
            String hint,
            TextView tvStatus
    ) {
        String existing = host.etInput != null ? host.etInput.getText().toString().trim() : "";
        if (!existing.isEmpty()) {
            host.etInput.setText("");
            sendPrefixedExoCommandAsync(prefix, existing, tvStatus);
            return;
        }
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(12), host.dp(18), host.dp(6));
        EditText et = host.makeStyledEdit("", hint, false);
        et.setSingleLine(false);
        et.setMinLines(2);
        box.addView(et);
        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle(dialogTitle)
                .setView(box)
                .setPositiveButton("发送", (d, w) -> {
                    String raw = et.getText().toString().trim();
                    if (raw.isEmpty()) {
                        Toast.makeText(host.getApplicationContext(), "内容为空，已取消", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    sendPrefixedExoCommandAsync(prefix, raw, tvStatus);
                })
                .setNegativeButton("取消", null));
    }

    private void sendPrefixedExoCommandAsync(String prefix, String rawText, TextView tvStatus) {
        String clean = rawText != null ? rawText.trim() : "";
        if (clean.isEmpty()) return;
        String altPrefix = prefix.replace("：", ":");
        String fullCmd = (clean.startsWith(prefix) || clean.startsWith(altPrefix) || clean.startsWith("⚡"))
                ? clean
                : (prefix + clean);
        if (tvStatus != null) {
            tvStatus.setText("正在发送 " + fullCmd + "...");
        }
        new Thread(() -> {
            String tier = ConfigManager.getExoPreferredTier(host.getApplicationContext());
            String res = ExoRemoteClient.sendRemoteCommand(
                    host.getApplicationContext(), fullCmd, "engineering", tier, null);
            String sid = HarnessSessionStore.ensureActiveSession(host.getApplicationContext()).id;
            boolean ok = res != null && !res.startsWith("❌") && !res.startsWith("⚠")
                    && !res.contains("连接失败") && !res.contains("尚未配对") && !res.contains("返回错误");
            HarnessSessionStore.appendTimelineEvent(
                    host.getApplicationContext(),
                    sid,
                    HarnessSessionStore.TYPE_SYSTEM,
                    "连接电脑 · " + prefix.replace("：", ""),
                    res,
                    ok,
                    null);
            host.runOnUiThread(() -> {
                if (tvStatus != null) tvStatus.setText(res);
                host.syncSessionBarFromDiskQuietly();
                Toast.makeText(host.getApplicationContext(),
                        ok ? "已发往电脑端" : "发送异常，请检查电脑连接",
                        Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    private void uploadArtifactToExoSandbox(
            String imageJpegB64,
            String label,
            String note,
            TextView tvStatus
    ) {
        JSONObject res = ExoRemoteClient.uploadMobileArtifact(
                host.getApplicationContext(), imageJpegB64, label, "", note, null);
        boolean ok = res.optBoolean("ok", false);
        String msg = ok
                ? "照片已送进电脑预览窗口"
                : ("传图到电脑失败：" + res.optString("error", "请确认电脑已在线"));
        host.runOnUiThread(() -> {
            if (tvStatus != null) tvStatus.setText(msg);
            Toast.makeText(host.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
        });
    }

    private interface ChipSelectCallback {
        void onSelect(String value);
    }

    private void addSelectableChipRow(
            LinearLayout parent,
            String[][] options,
            String currentValue,
            ChipSelectCallback callback
    ) {
        ThemeManager theme = host.currentTheme();
        HorizontalScrollView hs = new HorizontalScrollView(host);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setPadding(0, host.dp(4), 0, host.dp(4));
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (String[] opt : options) {
            final String val = opt[0];
            boolean sel = val.equalsIgnoreCase(currentValue);
            Button b = host.makeActionBtn(opt[1],
                    sel ? theme.primaryBtnBg : theme.bg,
                    sel ? theme.primaryBtnFg : theme.textPrimary);
            b.setTextSize(11.5f);
            host.applyBtnHeightSpec(b, 32, 10, 6);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(host.dp(6));
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> callback.onSelect(val));
            row.addView(b);
        }
        hs.addView(row);
        parent.addView(hs);
    }

    static String buildAiOnboardingCardText(Context ctx) {
        int activePort = MobileCompanionServer.getActivePort();
        int port = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray urls = MobileCompanionServer.collectCompanionUrls(port);
        String baseUrl = (urls != null && urls.length() > 0)
                ? urls.optString(0, "http://127.0.0.1:" + port)
                : ("http://127.0.0.1:" + port);
        String token = ConfigManager.getHubToken(ctx);
        String pairCode = ConfigManager.getOrCreateCompanionPairCode(ctx);
        String skillUrl = token.isEmpty()
                ? (baseUrl + "/companion/skill.md")
                : (baseUrl + "/companion/skill.md?token=" + Uri.encode(token));
        String mcpUrl = baseUrl + "/mcp";
        String pairJson = "{\"code\":\"" + pairCode + "\",\"clientName\":\"My-AI\"}";
        String authHint = token.isEmpty()
                ? ("请先调用 POST " + baseUrl + "/companion/pair 并提交 JSON `" + pairJson + "` 换取访问密钥")
                : ("认证 Header: Authorization: Bearer " + token + " 或 X-Companion-Token: " + token
                        + "（也可在 URL 附带 ?token=" + token + "；如需重新配对可向 POST " + baseUrl + "/companion/pair 提交 JSON `" + pairJson + "`）");
        String hubUrl = ConfigManager.getHubUrl(ctx);
        String workbenchNote = (!token.isEmpty() && !hubUrl.isEmpty())
                ? (" 已配对电脑端工作台: " + hubUrl)
                : "";

        return "请连接我的手机 ShellMind：先读取动态说明 " + skillUrl + "（" + authHint + "）了解手机后台小窗与全部操作能力；\n"
                + "请先征得我确认，再将标准 MCP 端点 " + mcpUrl + " 与该说明挂载到你自己的原生 Skill 或 MCP 配置中；\n"
                + "挂载后直接用自然应用名和紧凑参数安全操作手机，并返回精简摘要或截图。" + workbenchNote;
    }

    private static String formatCompanionBanner(int activePort, String pairCode) {
        return ConfigManager.formatCompanionServiceBanner(activePort) + " · 6位配对码: " + pairCode;
    }

    private String formatExoLiveStateSummary(ExoRemoteClient.ProbeStatus ps) {
        String url = ConfigManager.getHubUrl(host);
        boolean hasDiscoveryHints = !ConfigManager.getHubToken(host).isEmpty()
                || !ConfigManager.getHubCandidates(host).isEmpty();
        String hostLabel = ConfigManager.describeHubUrlLabel(url, hasDiscoveryHints);
        String desktopName = ConfigManager.prefs(host).getString("hub_desktop_name", "").trim();
        int activePort = MobileCompanionServer.getActivePort();
        String bridgeState = (MobileCompanionServer.isRunning() && activePort > 0)
                ? ("当前端口 " + activePort + " · 自动分配")
                : "启动中";
        JSONArray companionUrls = activePort > 0
                ? MobileCompanionServer.collectCompanionUrls(activePort)
                : new JSONArray();
        String primaryCompanion = companionUrls.length() > 0 ? companionUrls.optString(0, "") : "";

        StringBuilder sb = new StringBuilder();
        sb.append("直连地址: ").append(hostLabel);
        if (!desktopName.isEmpty()) sb.append(" · 主机: ").append(desktopName);
        sb.append('\n');
        sb.append("伴侣桥接: ").append(bridgeState);
        sb.append(" · 路由: ").append(ConfigManager.getExoRouteMode(host))
                .append(" / ").append(ConfigManager.getExoPreferredTier(host))
                .append(" / ").append(ConfigManager.getExoContextMode(host));
        if (!primaryCompanion.isEmpty()) {
            sb.append('\n').append("MCP: ").append(primaryCompanion).append("/mcp");
            sb.append('\n').append("Skill: ").append(primaryCompanion).append("/companion/skill.md");
        }

        if (ps != null && ps.statePayload != null) {
            ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(ps.statePayload);
            sb.append("\n当前状态：");
            if (!snap.workspaceName.isEmpty()) sb.append("项目 ").append(snap.workspaceName).append(" · ");
            sb.append("忙碌助手 ").append(snap.busyWorkers);
            sb.append(" · 活跃任务 ").append(snap.activeTickets.size());
            if (!snap.pendingApprovals.isEmpty()) {
                sb.append(" · 待审批 ").append(snap.pendingApprovals.size());
            }
            if (!snap.pendingQuestions.isEmpty()) {
                JSONObject firstQ = snap.pendingQuestions.get(0);
                String qTitle = firstQ.optString("question", firstQ.optString("title", "")).trim();
                if (!qTitle.isEmpty()) {
                    sb.append("\n待确认: ").append(qTitle.length() > 60 ? qTitle.substring(0, 60) + "…" : qTitle);
                }
            }
        }
        return sb.toString();
    }

    private String formatDialogueFeed(JSONObject resp) {
        if (resp == null) return "暂无返回数据";
        if (!resp.optBoolean("ok", false)) {
            String err = resp.optString("error", resp.optString("reply", "请求失败"));
            return "暂时没收到电脑端回复：" + err;
        }
        JSONArray items = resp.optJSONArray("items");
        if (items == null) items = resp.optJSONArray("messages");
        if (items == null) items = resp.optJSONArray("dialogue");
        if (items == null) items = resp.optJSONArray("events");
        if (items == null) items = resp.optJSONArray("entries");
        if (items != null) {
            if (items.length() == 0) {
                return "当前暂无角色对话记录。";
            }
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, items.length() - 25);
            for (int i = start; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String from = it.optString("actor", it.optString("fromRole", it.optString("from", "?")));
                String to = it.optString("to", it.optString("target", ""));
                String text = it.optString("message", it.optString("summary", it.optString("text", "")));
                String tid = it.optString("ticketId", "");
                if (sb.length() > 0) sb.append('\n');
                sb.append("[").append(from);
                if (!to.isEmpty()) sb.append(" -> ").append(to);
                if (!tid.isEmpty()) sb.append(" #").append(tid);
                sb.append("] ").append(text);
            }
            return sb.length() > 0 ? sb.toString() : resp.toString();
        }
        String reply = resp.optString("reply", resp.optString("body", "")).trim();
        if (!reply.isEmpty()) return "" + reply;
        return resp.toString();
    }
}
