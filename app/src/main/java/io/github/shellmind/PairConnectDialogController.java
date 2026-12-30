package io.github.shellmind;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 电脑配对连接、多主机切换、6 位配对码、自定义远程地址与通道诊断弹窗控制器：
 * 从 {@link MainActivity} 拆出，独立维护连接弹窗生命周期与 Wi-Fi 跳回重开状态。
 */
final class PairConnectDialogController {

    private static final class HostItemViews {
        final View statusDot;
        final TextView tvChannel;

        HostItemViews(View statusDot, TextView tvChannel) {
            this.statusDot = statusDot;
            this.tvChannel = tvChannel;
        }
    }

    private final MainActivity host;
    WeakReference<AlertDialog> activePairConnectDialogRef;
    boolean pairConnectDialogShouldReopenOnResume = false;
    private boolean pairConnectDialogReplacing = false;
    private boolean lastPairConnectLanReady = false;
    private boolean lastPairConnectPreferRemotePrimary = false;
    private volatile AtomicBoolean activePairApprovalCancel = null;
    private volatile AlertDialog activePairApprovalWaitDialog = null;
    private final Map<String, HostItemViews> activeHostItemViews = new HashMap<>();
    private WeakReference<EditText> activeCustomFrpInputRef;
    private WeakReference<View> activeFrpCardRef;
    private WeakReference<TextView> activeFrpStatusRef;
    private String activeCustomFrpInitialText = "";
    private String pendingCustomFrpDraft = null;
    private boolean pendingFrpExpanded = false;

    PairConnectDialogController(MainActivity host) {
        this.host = host;
    }

    void dismissIfShowing() {
        cancelActivePairApprovalPoll();
        AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        if (dlg != null && dlg.isShowing()) {
            try {
                dlg.dismiss();
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PairConnect", "dismissIfShowing", err);
            }
        }
    }

    private void activatePairedBackgroundServices() {
        if (!AutoStealthGuard.isLevel1ManualStealthActive(host)) {
            Context appCtx = host.getApplicationContext();
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(appCtx);
            RemoteRelayCommandPoller.ensureSyncedWithHostState(appCtx);
            ExoStreamHub.ensureSyncedWithHostState(appCtx);
        }
    }

    static boolean shouldUseCustomFrpOnlyShortcut(
            ExoHostProfileStore.HostProfile existingActive,
            String inputName,
            String inputTokenRaw,
            String resolvedKeyB64,
            String resolvedKeyId,
            String safeUrl
    ) {
        if (existingActive == null || !existingActive.hasE2ee()) return false;
        if (resolvedKeyB64 == null || resolvedKeyId == null || safeUrl == null || safeUrl.isEmpty()) return false;
        if (!resolvedKeyB64.equals(existingActive.e2eeKey) || !resolvedKeyId.equals(existingActive.keyId)) {
            return false;
        }
        if (ConfigManager.isUsbLoopbackUrl(safeUrl) || ExoRemoteClient.isRfc1918PrivateLanHost(safeUrl)) {
            return false;
        }
        String cleanName = inputName == null ? "" : inputName.trim();
        String cleanToken = inputTokenRaw == null ? "" : inputTokenRaw.trim();
        boolean nameChanged = !cleanName.isEmpty() && !cleanName.equals(existingActive.hostName);
        boolean tokenChanged = !cleanToken.isEmpty() && !cleanToken.equals(existingActive.token);
        return !nameChanged && !tokenChanged;
    }

    static boolean shouldDeferDialogRebuildForUserInput(
            boolean fromOnResume,
            boolean inputFocused,
            boolean frpExpanded,
            String currentFrpText,
            String initialFrpText
    ) {
        if (fromOnResume) return false;
        if (inputFocused) return true;
        if (!frpExpanded) return false;
        String cur = currentFrpText == null ? "" : currentFrpText.trim();
        String init = initialFrpText == null ? "" : initialFrpText.trim();
        return !cur.equals(init);
    }

    private boolean isEditingCustomAddressInActiveDialog(boolean fromOnResume) {
        EditText et = activeCustomFrpInputRef != null ? activeCustomFrpInputRef.get() : null;
        View card = activeFrpCardRef != null ? activeFrpCardRef.get() : null;
        boolean focused = et != null && et.isAttachedToWindow() && et.hasFocus();
        boolean expanded = card != null && card.getVisibility() == View.VISIBLE;
        String curText = et != null ? et.getText().toString() : "";
        return shouldDeferDialogRebuildForUserInput(
                fromOnResume, focused, expanded, curText, activeCustomFrpInitialText);
    }

    private boolean updateActivePairDialogHostStatusInPlace(
            ExoHostProfileStore.HostProfile targetHost,
            boolean online,
            String channelLabel,
            String errTip
    ) {
        AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        if (dlg == null || !dlg.isShowing() || targetHost == null) return false;
        ThemeManager theme = host.currentTheme();
        int greenColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
        int amberColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.YELLOW);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int redText = ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED);

        HostItemViews rowViews = activeHostItemViews.get(targetHost.hostId);
        if (rowViews != null) {
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(online ? greenColor
                    : (targetHost.hasRemoteEngine() ? amberColor : textMuted));
            rowViews.statusDot.setBackground(dotBg);

            String chText;
            if (!online) {
                chText = "离线";
            } else if (channelLabel != null && channelLabel.contains("USB")) {
                chText = "数据线已连";
            } else if (channelLabel != null && channelLabel.contains("热点")) {
                chText = "热点已连";
            } else if (channelLabel != null && (channelLabel.contains("Wi-Fi") || channelLabel.contains("局域网"))) {
                chText = "局域网已连";
            } else {
                chText = "远程已连";
            }
            rowViews.tvChannel.setText(chText);
            rowViews.tvChannel.setTextColor(online ? greenText : textSub);
            rowViews.tvChannel.setTypeface(null, online ? Typeface.BOLD : Typeface.NORMAL);
        }
        TextView tvFrpStatus = activeFrpStatusRef != null ? activeFrpStatusRef.get() : null;
        if (tvFrpStatus != null && targetHost.samePair(ExoHostProfileStore.getActiveHost(host))) {
            if (online) {
                tvFrpStatus.setText("连接检测通过" + (channelLabel != null && !channelLabel.isEmpty() ? (" · " + channelLabel) : ""));
                tvFrpStatus.setTextColor(greenText);
            } else if (errTip != null && !errTip.isEmpty()) {
                tvFrpStatus.setText(errTip);
                tvFrpStatus.setTextColor(redText);
            }
        }
        return rowViews != null;
    }

    void cancelActivePairApprovalPoll() {
        AtomicBoolean cancel = activePairApprovalCancel;
        activePairApprovalCancel = null;
        if (cancel != null) {
            cancel.set(true);
        }
        AlertDialog dlg = activePairApprovalWaitDialog;
        activePairApprovalWaitDialog = null;
        if (dlg != null) {
            try {
                if (dlg.isShowing()) dlg.dismiss();
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PairConnect", "dismissWaitDialog", err);
            }
        }
    }

    boolean hasLocalLanOrUsbLinkForPairing() {
        if (WirelessAdbPairer.isWifiConnected(host)) return true;
        if (ExoRemoteClient.isMobileHotspotActive(host)) return true;
        String usbUrl = ConfigManager.getEphemeralUsbHubUrl();
        return usbUrl != null && !usbUrl.trim().isEmpty();
    }

    void showNeedWifiForLanPairingDialog() {
        host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("当前未连接 Wi-Fi")
                .setMessage("局域网直连需要手机和电脑连在同一个 Wi-Fi。如果你现在在外面用 4G，可以直接用下方的「出门远程连接」。")
                .setPositiveButton("去连 Wi-Fi", (d, w) -> WirelessAdbPairer.openWifiSettings(host))
                .setNegativeButton("知道了", null));
    }

    static boolean containsExoPairLink(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return false;
        String lower = rawText.toLowerCase(Locale.ROOT);
        return lower.contains("exo://pair") || ExoE2eeCrypto.looksLikePairClipboardText(rawText);
    }

    static String explainInvalidPairInput(String rawInput, ExoE2eeCrypto.PairPayload parsed) {
        String s = rawInput == null ? "" : rawInput.trim();
        if (s.isEmpty()) {
            return "请先粘贴电脑端复制的配对链接（以 exo://pair? 开头）或远程地址。";
        }
        String low = s.toLowerCase(Locale.ROOT);
        if (low.startsWith("exo://pair") || low.contains("exo://pair")) {
            if (!s.contains("?") || s.endsWith("?") || s.endsWith("=")) {
                return "这条 exo://pair 链接不完整，看起来被截断了。请回到电脑端重新点「复制配对链接」后完整粘贴。";
            }
            if (parsed != null && !parsed.error.isEmpty()) {
                return "配对链接校验未通过：" + parsed.error + "。请核对是否漏复制了首尾字符。";
            }
            return "配对链接格式有误或内容损坏，请重新从电脑端复制完整的 exo://pair 链接。";
        }
        if (s.startsWith("{") && !s.endsWith("}")) {
            return "粘贴的配对信息末尾似乎少了一截（缺少结尾花括号），请重新完整复制后再试。";
        }
        if (parsed != null && !parsed.error.isEmpty()) {
            return parsed.error + "。请修改后重试，不会丢失当前内容。";
        }
        return "未识别到有效的配对链接或远程地址。请粘贴完整的 exo://pair?... 链接、6 位数字码或 https:// 地址。";
    }

    void startDirectionBApprovalFlow(String targetUrlHint) {
        if (AutoStealthGuard.isLevel1ManualStealthActive(host)) {
            host.toastLong("当前处于隐私隐身模式，请先退出隐身后再连接电脑");
            return;
        }
        cancelActivePairApprovalPoll();
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activePairApprovalCancel = cancelFlag;

        ThemeManager theme = host.currentTheme();
        final String verifyCode = ExoRemoteClient.generateVerifyCode4();
        final TextView tvWaitMsg = new TextView(host);
        tvWaitMsg.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvWaitMsg.setTextSize(13f);
        tvWaitMsg.setPadding(host.dp(20), host.dp(14), host.dp(20), host.dp(10));
        tvWaitMsg.setText("正在并发探测数据线、局域网与远程通道并向电脑发起确认请求…");

        final AlertDialog waitDialog = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("请求电脑弹窗确认连接")
                .setView(tvWaitMsg)
                .setNegativeButton("取消", (d, w) -> cancelActivePairApprovalPoll())
                .setOnCancelListener(d -> cancelActivePairApprovalPoll()));
        activePairApprovalWaitDialog = waitDialog;

        final Context appCtx = host.getApplicationContext();
        AppExecutors.runIo(() -> {
            ExoConnectionResilienceEngine.global().resetCircuitForManualReprobe(
                    ExoConnectionResilienceEngine.resolveCurrentNetworkKey(appCtx));
            List<String> reachableTargets = ExoPairingDiscoveryClient.discoverAllReachablePairingTargets(
                    appCtx, host.resolvePreferredDesktopTargetUrl(targetUrlHint));
            String target = !reachableTargets.isEmpty()
                    ? reachableTargets.get(0)
                    : host.resolvePreferredDesktopTargetUrl(targetUrlHint);
            if (target.isEmpty()) {
                ExoRemoteClient.discoverDesktopExoUrl(appCtx);
                target = host.resolvePreferredDesktopTargetUrl(targetUrlHint);
            }
            if (cancelFlag.get()) return;
            if (target.isEmpty()) {
                final String guidance = ExoRemoteClient.buildScanNotFoundGuidance(
                        ExoRemoteClient.isMobileHotspotActive(appCtx));
                host.runOnUiThread(() -> {
                    if (activePairApprovalWaitDialog == waitDialog) {
                        cancelActivePairApprovalPoll();
                    }
                    if (!host.isFinishing() && !host.isDestroyed()) {
                        host.showThemedDialog(host.createThemedDialogBuilder()
                                .setTitle("还没找到电脑")
                                .setMessage(guidance)
                                .setPositiveButton("知道了", null)
                                .setNeutralButton("怎么连？问 AI", (d, w) -> host.askAiHowToConnectPc()));
                    }
                });
                return;
            }
            host.exoDiscoveredTargetUrl = target;
            ExoRemoteClient.DesktopPairResult res = ExoRemoteClient.requestDesktopPairApproval(
                    appCtx,
                    target,
                    verifyCode,
                    cancelFlag,
                    confirmedCode -> host.runOnUiThread(() -> {
                        if (!host.isFinishing() && !host.isDestroyed() && waitDialog.isShowing()) {
                            tvWaitMsg.setText("已向电脑发送连接请求，请在电脑右下角弹窗核对码并点「允许」：\n\n"
                                    + "核对码：" + confirmedCode + "\n\n"
                                    + "（最多等待 60 秒，离开本页自动取消）");
                        }
                    }));
            host.runOnUiThread(() -> {
                if (activePairApprovalWaitDialog == waitDialog) {
                    activePairApprovalWaitDialog = null;
                    activePairApprovalCancel = null;
                }
                try {
                    if (waitDialog.isShowing()) waitDialog.dismiss();
                } catch (Throwable err) {
                    ExoRemoteClient.logWarn("PairConnect", "dismissApprovalDialog", err);
                }
                if (host.isFinishing() || host.isDestroyed() || "cancelled".equals(res.status)) return;
                if (res.ok) {
                    String peer = !res.desktopName.isEmpty() ? res.desktopName : "电脑工作台";
                    if (!res.desktopName.isEmpty()) {
                        ConfigManager.saveDesktopName(host.getApplicationContext(), res.desktopName);
                    }
                    activatePairedBackgroundServices();
                    dismissIfShowing();
                    host.desktopConnectedCached = true;
                    host.exoSettingsOpen = false;
                    host.exoSettingsManualOverride = false;
                    host.refreshModelSpinnerBridge();
                    host.updateTopConnectionPill();
                    host.refreshDrawerData();
                    host.warmupAllSpacesInBackgroundAsync(true);
                    host.toast("已连上「" + peer + "」");
                    host.renderActiveTabPanel();
                    host.maybeTriggerFirstAiConsultantGreeting();
                } else if ("rejected".equals(res.status)) {
                    host.toastLong("电脑端已拒绝本次连接请求");
                } else if ("expired".equals(res.status)) {
                    host.toastLong("等待电脑确认已超时，请重试或改用 6 位限时配对码");
                } else {
                    host.toastLong("发起连接确认未成功：" + (res.error.isEmpty() ? "请确认电脑工作台已启动" : res.error));
                }
            });
        });
    }

    void showEnterDesktopSixDigitCodeDialog(String targetUrlHint) {
        if (AutoStealthGuard.isLevel1ManualStealthActive(host)) {
            host.toastLong("当前处于隐私隐身模式，请先退出隐身后再配对");
            return;
        }
        ThemeManager theme = host.currentTheme();
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(20), host.dp(12), host.dp(20), host.dp(6));

        TextView tvHint = new TextView(host);
        tvHint.setText("输入电脑上的 6 位数字配对码（输满自动并发探测 USB、局域网与公网中继，不限 Wi-Fi）：");
        tvHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvHint.setTextSize(12f);
        tvHint.setPadding(0, 0, 0, host.dp(8));
        box.addView(tvHint);

        final EditText etCode = host.makeStyledEdit("", "输入 6 位数字", false);
        etCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
        etCode.setGravity(Gravity.CENTER);
        etCode.setTextSize(20f);
        etCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(etCode);

        final TextView tvCodeProgress = new TextView(host);
        tvCodeProgress.setText("还差 6 位数字（输满 6 位后自动连接）");
        tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        tvCodeProgress.setTextSize(11.5f);
        tvCodeProgress.setGravity(Gravity.CENTER);
        tvCodeProgress.setPadding(0, host.dp(8), 0, 0);
        box.addView(tvCodeProgress);

        final AtomicBoolean submitted = new AtomicBoolean(false);
        final AlertDialog dlg = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("输入电脑的 6 位限时配对码")
                .setView(box)
                .setPositiveButton("立即验证连接", null)
                .setNegativeButton("取消", null));

        final Button btnConfirm = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnConfirm != null) {
            btnConfirm.setEnabled(false);
            btnConfirm.setAlpha(0.42f);
            btnConfirm.setOnClickListener(v -> {
                String rawCode = etCode.getText().toString().replaceAll("[^0-9]", "");
                if (!rawCode.matches("^\\d{6}$")) {
                    tvCodeProgress.setText("请输入完整的 6 位数字配对码");
                    tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                    return;
                }
                if (!submitted.compareAndSet(false, true)) return;
                if (dlg.isShowing()) dlg.dismiss();
                submitDesktopSixDigitCodeAsync(targetUrlHint, rawCode);
            });
        }

        etCode.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String digits = s != null ? s.toString().replaceAll("[^0-9]", "") : "";
                boolean ready = digits.length() == 6;
                if (btnConfirm != null) {
                    btnConfirm.setEnabled(ready);
                    btnConfirm.setAlpha(ready ? 1.0f : 0.42f);
                }
                if (ready) {
                    tvCodeProgress.setText("已输满 6 位，正在全通道探测并校验连接…");
                    tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                    if (submitted.compareAndSet(false, true)) {
                        if (dlg.isShowing()) dlg.dismiss();
                        submitDesktopSixDigitCodeAsync(targetUrlHint, digits);
                    }
                } else {
                    int rem = Math.max(1, 6 - digits.length());
                    tvCodeProgress.setText("还差 " + rem + " 位数字（输满 6 位后自动连接）");
                    tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
                }
            }
        });
    }

    void submitDesktopSixDigitCodeAsync(String targetUrlHint, String sixDigitCode) {
        host.toast("正在并发探测 USB / 局域网 / 公网通道并校验 6 位码…");
        final Context appCtx = host.getApplicationContext();
        AppExecutors.runIo(() -> {
            // 立即重置当前网络熔断，防止 3 分钟熔断阻挡 UDP 8956 / 局域网探测
            ExoConnectionResilienceEngine.global().resetCircuitForManualReprobe(
                    ExoConnectionResilienceEngine.resolveCurrentNetworkKey(appCtx));

            String preferredHint = host.resolvePreferredDesktopTargetUrl(targetUrlHint);
            List<String> targets = ExoPairingDiscoveryClient.discoverAllReachablePairingTargets(appCtx, preferredHint);
            if (targets.isEmpty()) {
                ExoRemoteClient.discoverDesktopExoUrl(appCtx);
                String fallback = host.resolvePreferredDesktopTargetUrl(targetUrlHint);
                if (!fallback.isEmpty()) {
                    targets = Collections.singletonList(fallback);
                }
            }
            if (targets.isEmpty()) {
                final String guidance = "已并发探测数据线（127.0.0.1:18956）、局域网和已保存远程中继，均未连上电脑。\n\n"
                        + ExoRemoteClient.buildScanNotFoundGuidance(ExoRemoteClient.isMobileHotspotActive(appCtx))
                        + "\n如不在同一局域网且未配过远程地址，可直接让电脑复制 exo://pair 配对链接粘贴导入。";
                host.runOnUiThread(() -> {
                    if (!host.isFinishing() && !host.isDestroyed()) {
                        host.showThemedDialog(host.createThemedDialogBuilder()
                                .setTitle("暂未探测到可达的电脑通道")
                                .setMessage(guidance)
                                .setPositiveButton("粘贴配对链接", (d, w) -> showPasteExoPairDialog())
                                .setNegativeButton("知道了", null)
                                .setNeutralButton("怎么连？问 AI", (d, w) -> host.askAiHowToConnectPc()));
                    }
                });
                return;
            }

            ExoRemoteClient.DesktopPairResult finalRes = null;
            String winningTarget = targets.get(0);
            for (String candidate : targets) {
                if (candidate == null || candidate.trim().isEmpty()) continue;
                ExoRemoteClient.DesktopPairResult res =
                        ExoRemoteClient.pairWithDesktopCode(appCtx, candidate, sixDigitCode);
                finalRes = res;
                winningTarget = candidate;
                if (res != null && res.ok) {
                    break;
                }
                if (res != null && ("invalid_pairing_code".equalsIgnoreCase(res.error)
                        || "pairing_code_expired".equalsIgnoreCase(res.error))) {
                    break;
                }
            }

            final ExoRemoteClient.DesktopPairResult res = finalRes != null
                    ? finalRes
                    : new ExoRemoteClient.DesktopPairResult(false, "error", "", "", winningTarget, "", "", null, -1, "未收到电脑验证回应");
            if (res.ok && !winningTarget.isEmpty()) {
                host.exoDiscoveredTargetUrl = winningTarget;
            }
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (res.ok) {
                    String peer = !res.desktopName.isEmpty() ? res.desktopName : "电脑工作台";
                    if (!res.desktopName.isEmpty()) {
                        ConfigManager.saveDesktopName(host.getApplicationContext(), res.desktopName);
                    }
                    activatePairedBackgroundServices();
                    dismissIfShowing();
                    host.desktopConnectedCached = true;
                    host.exoSettingsOpen = false;
                    host.exoSettingsManualOverride = false;
                    host.refreshModelSpinnerBridge();
                    host.updateTopConnectionPill();
                    host.refreshDrawerData();
                    host.warmupAllSpacesInBackgroundAsync(true);
                    host.toast("配对成功，已连上「" + peer + "」");
                    host.renderActiveTabPanel();
                    host.maybeTriggerFirstAiConsultantGreeting();
                } else {
                    String reason = res.error;
                    if ("invalid_pairing_code".equalsIgnoreCase(reason)) {
                        reason = "6 位配对码不正确，请核对电脑屏幕上的最新数字";
                    } else if ("pairing_code_expired".equalsIgnoreCase(reason)) {
                        reason = "电脑端 6 位配对码已过期，请在电脑上刷新后重试";
                    }
                    host.toastLong("配对未通过：" + (reason.isEmpty() ? "请重试" : reason));
                }
            });
        });
    }

    boolean importExoPairUriAndConnect(String rawText, boolean showFeedbackToast) {
        ExoE2eeCrypto.PairPayload parsed = ExoE2eeCrypto.parsePairUri(rawText);
        if (parsed == null || !parsed.ok) {
            if (showFeedbackToast) {
                host.toastLong(parsed != null && !parsed.error.isEmpty()
                        ? parsed.error
                        : "未识别到有效的配对链接或远程地址");
            }
            return false;
        }
        if ("pair_code".equals(parsed.sourceKind)) {
            submitDesktopSixDigitCodeAsync(host.exoDiscoveredTargetUrl, parsed.pairCode);
            return true;
        }
        ExoHostProfileStore.HostProfile imported = ExoHostProfileStore.importPairPayload(host, parsed, true);
        if (imported == null) {
            if (showFeedbackToast) host.toastLong("导入电脑配置失败，请重试");
            return false;
        }
        activatePairedBackgroundServices();
        host.updateTopConnectionPill();
        host.refreshDrawerData();
        if (showFeedbackToast) {
            String suffix = imported.hasE2ee() ? "（端到端加密已就绪）" : "";
            host.toast("已导入主机「" + imported.identityLabel() + "」" + suffix + "，正在测试连接…");
        }
        testHostConnectionAsync(imported, false);
        return true;
    }

    void showPasteExoPairDialog() {
        ThemeManager theme = host.currentTheme();
        int redText = ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(14), host.dp(18), host.dp(8));

        TextView tvTip = new TextView(host);
        tvTip.setText("粘贴电脑端复制的 exo://pair?... 配对链接、配置 JSON 或远程地址。格式有误时会直接提示原因并保留原内容。");
        tvTip.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvTip.setTextSize(12f);
        tvTip.setLineSpacing(host.dp(2), 1.0f);
        tvTip.setPadding(0, 0, 0, host.dp(8));
        box.addView(tvTip);

        String prefillClip = host.readClipboardPlainText();
        String initialText = containsExoPairLink(prefillClip) ? prefillClip.trim() : "";
        final EditText et = host.makeStyledEdit(initialText, "exo://pair?v=1&d=... 或 https://...", false);
        et.setSingleLine(false);
        et.setMinLines(3);
        et.setMaxLines(6);
        box.addView(et);

        final TextView tvInlineError = new TextView(host);
        tvInlineError.setTextColor(redText);
        tvInlineError.setTextSize(12f);
        tvInlineError.setLineSpacing(host.dp(2), 1.0f);
        tvInlineError.setPadding(0, host.dp(8), 0, 0);
        tvInlineError.setVisibility(View.GONE);
        box.addView(tvInlineError);

        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (tvInlineError.getVisibility() == View.VISIBLE) {
                    tvInlineError.setVisibility(View.GONE);
                }
            }
        });

        final AlertDialog dlg = host.showThemedDialog(host.createThemedDialogBuilder()
                .setTitle("粘贴配对链接")
                .setView(box)
                .setPositiveButton("导入并连接", null)
                .setNeutralButton("重贴剪贴板", null)
                .setNegativeButton("取消", null));

        Button btnImport = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnImport != null) {
            btnImport.setOnClickListener(v -> {
                String rawText = et.getText() != null ? et.getText().toString().trim() : "";
                ExoE2eeCrypto.PairPayload parsed = ExoE2eeCrypto.parsePairUri(rawText);
                if (parsed == null || !parsed.ok) {
                    // 绝不静默关窗退回首页：在弹窗内以清晰红字指出具体原因并保留原输入
                    tvInlineError.setText(explainInvalidPairInput(rawText, parsed));
                    tvInlineError.setVisibility(View.VISIBLE);
                    et.requestFocus();
                    return;
                }
                if (importExoPairUriAndConnect(rawText, true)) {
                    if (dlg.isShowing()) dlg.dismiss();
                    refreshPairConnectDialogIfNeeded(false);
                } else {
                    tvInlineError.setText("导入电脑配置失败，请核对配对内容后重试。");
                    tvInlineError.setVisibility(View.VISIBLE);
                }
            });
        }
        Button btnPasteClip = dlg.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (btnPasteClip != null) {
            btnPasteClip.setOnClickListener(v -> {
                String clip = host.readClipboardPlainText();
                if (clip == null || clip.trim().isEmpty()) {
                    tvInlineError.setText("剪贴板当前为空，请先在电脑端点击「复制配对链接」。");
                    tvInlineError.setVisibility(View.VISIBLE);
                    return;
                }
                et.setText(clip.trim());
                et.setSelection(et.getText().length());
                tvInlineError.setVisibility(View.GONE);
            });
        }
    }

    void showRemoteEngineManualDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(8));
        scroll.addView(box);

        TextView tvTitle = new TextView(host);
        tvTitle.setText("远程地址接入");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvDesc = new TextView(host);
        tvDesc.setText("填入你自己的远程中转地址（如个人服务器地址、Tailscale 或 IPv6 地址）。如果电脑已配对过，直接填地址就会自动加密连接。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12f);
        tvDesc.setPadding(0, host.dp(4), 0, host.dp(10));
        box.addView(tvDesc);

        final ExoHostProfileStore.HostProfile existingActive = ExoHostProfileStore.getActiveHost(host);
        final EditText etName = host.makeStyledEdit(
                existingActive != null ? existingActive.hostName : "",
                "电脑名称（如：书房主机）", false);
        final EditText etRemoteUrl = host.makeStyledEdit(
                existingActive != null ? existingActive.primaryFrpUrl() : "",
                "公网中转地址（如 http://公网IP:端口 或 https://域名）", false);
        final EditText etToken = host.makeStyledEdit("",
                existingActive != null && existingActive.hasToken()
                        ? "访问令牌（留空则复用已配对令牌）"
                        : "访问令牌 Token",
                false);
        final EditText etE2eeKey = host.makeStyledEdit("",
                existingActive != null && existingActive.hasE2ee()
                        ? "端到端密钥（留空则复用已配对密钥）"
                        : "端到端密钥 Base64（推荐由配对链接导入）",
                false);
        final EditText etKeyId = host.makeStyledEdit("",
                existingActive != null && existingActive.hasE2ee()
                        ? "密钥 ID（留空则复用已配对密钥 ID）"
                        : "密钥 ID（8 位十六进制，选填）",
                false);

        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fieldLp.topMargin = host.dp(8);
        box.addView(etName);
        box.addView(etRemoteUrl, fieldLp);
        box.addView(etToken, fieldLp);
        box.addView(etE2eeKey, fieldLp);
        box.addView(etKeyId, fieldLp);

        host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setPositiveButton("保存并连接", (d, w) -> {
                    String rawUrl = etRemoteUrl.getText().toString().trim();
                    String safeUrl = ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(rawUrl);
                    if (safeUrl.isEmpty()) {
                        host.toastLong("请输入有效的公网中转地址（http://公网IP:端口 或 https://域名）或局域网地址");
                        return;
                    }
                    String inputName = etName.getText().toString().trim();
                    String inputTokenRaw = etToken.getText().toString().trim();
                    String keyB64 = etE2eeKey.getText().toString().trim();
                    String keyId = etKeyId.getText().toString().trim().toLowerCase(Locale.ROOT);
                    String tokenVal = inputTokenRaw;
                    if (existingActive != null) {
                        if (keyB64.isEmpty() && keyId.isEmpty() && existingActive.hasE2ee()) {
                            keyB64 = existingActive.e2eeKey;
                            keyId = existingActive.keyId;
                        }
                        if (tokenVal.isEmpty() && existingActive.hasToken()) {
                            tokenVal = existingActive.token;
                        }
                    }
                    if (!keyB64.isEmpty() && !ExoE2eeCrypto.isValidKeyBase64(keyB64)) {
                        host.toastLong("端到端密钥格式无效（需 32 字节 Base64）");
                        return;
                    }
                    if (!keyId.isEmpty() && !ExoE2eeCrypto.isValidKeyId(keyId)) {
                        host.toastLong("密钥 ID 格式无效（需 8 位十六进制）");
                        return;
                    }
                    boolean hasValidE2ee = ExoE2eeCrypto.isValidKeyBase64(keyB64) && ExoE2eeCrypto.isValidKeyId(keyId);
                    if (ExoE2eeCrypto.isPublicPlainHttpUrl(safeUrl) && !hasValidE2ee) {
                        host.toastLong("公网 http:// 中转地址必须配合端到端加密密钥使用，请先粘贴配对链接完成一次配对");
                        return;
                    }
                    if (shouldUseCustomFrpOnlyShortcut(
                            existingActive, inputName, inputTokenRaw, keyB64, keyId, safeUrl)) {
                        ExoHostProfileStore.HostProfile updated = ExoHostProfileStore.updateHostCustomFrpUrl(
                                host, existingActive.hostId, safeUrl);
                        if (updated != null) {
                            activatePairedBackgroundServices();
                            host.updateTopConnectionPill();
                            host.refreshDrawerData();
                            host.toast("已更新「" + updated.hostName + "」公网中转地址，正在加密测通…");
                            testHostConnectionAsync(updated, true);
                            return;
                        }
                    }
                    String name = inputName;
                    if (name.isEmpty()) {
                        String hostStr = ExoRemoteClient.extractHostFromUrlOrHost(safeUrl);
                        name = !hostStr.isEmpty() ? hostStr : "远程主机";
                    }
                    boolean samePairedExisting = existingActive != null
                            && hasValidE2ee
                            && existingActive.hasE2ee()
                            && keyB64.equals(existingActive.e2eeKey)
                            && keyId.equals(existingActive.keyId);
                    List<String> lanUrls = new ArrayList<>();
                    List<String> remoteUrls = new ArrayList<>();
                    String usbUrl = "";
                    String customFrp = "";
                    String hostIdToSave = "";
                    String selectedAgentId = ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
                    String selectedAgentName = ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME;
                    if (samePairedExisting) {
                        hostIdToSave = existingActive.hostId;
                        usbUrl = existingActive.usbUrl;
                        lanUrls.addAll(existingActive.lanUrls);
                        remoteUrls.addAll(existingActive.remoteUrls);
                        selectedAgentId = existingActive.selectedAgentHostId;
                        selectedAgentName = existingActive.selectedAgentHostName;
                    }
                    if (ConfigManager.isUsbLoopbackUrl(safeUrl)) {
                        usbUrl = safeUrl;
                    } else if (ExoRemoteClient.isRfc1918PrivateLanHost(safeUrl)) {
                        if (!lanUrls.contains(safeUrl)) lanUrls.add(0, safeUrl);
                    } else {
                        if (!remoteUrls.contains(safeUrl)) remoteUrls.add(0, safeUrl);
                        if (ExoE2eeCrypto.isFrpPublicEndpoint(safeUrl)) {
                            customFrp = safeUrl;
                        } else if (samePairedExisting) {
                            customFrp = existingActive.customFrpUrl;
                        }
                    }
                    ExoHostProfileStore.HostProfile profile = new ExoHostProfileStore.HostProfile(
                            hostIdToSave,
                            name,
                            usbUrl,
                            lanUrls,
                            remoteUrls,
                            tokenVal,
                            keyB64,
                            keyId,
                            selectedAgentId,
                            selectedAgentName,
                            ExoHostProfileStore.CHANNEL_OFFLINE,
                            0L,
                            customFrp
                    );
                    ExoHostProfileStore.HostProfile saved = ExoHostProfileStore.upsertHost(host, profile, true);
                    activatePairedBackgroundServices();
                    host.updateTopConnectionPill();
                    host.refreshDrawerData();
                    if (saved != null) {
                        host.toast("已保存「" + saved.hostName + "」，正在测通…");
                        testHostConnectionAsync(saved, true);
                    }
                })
                .setNegativeButton("取消", null));
    }

    void testHostConnectionAsync(final ExoHostProfileStore.HostProfile targetHost, final boolean reopenConnectDialogOnDone) {
        if (targetHost == null) return;
        AppExecutors.runIo(() -> {
            // 用户主动测试/重探连接时立即解除 3 分钟 LAN 熔断并三路并发探测（USB / UDP 8956 / 公网）
            ExoConnectionResilienceEngine.ReprobeSummary summary =
                    ExoConnectionResilienceEngine.forceResetCircuitAndReprobeAllChannels(
                            host.getApplicationContext(), targetHost);
            ExoRemoteClient.EngineStatusResult st = summary.statusResult != null
                    ? summary.statusResult
                    : ExoRemoteClient.fetchEngineStatus(host.getApplicationContext(), targetHost);
            if (!summary.udpDiscoveredHosts.isEmpty()) {
                host.cachedUdpDiscoveredHosts = summary.udpDiscoveredHosts;
            }
            boolean online = st.ok;
            boolean viaRemote = online && ExoHostProfileStore.CHANNEL_REMOTE.equals(st.channelUsed);
            final boolean finalOnline = online;
            final boolean finalViaRemote = viaRemote;
            final String chLabel = st.ok
                    ? (ExoHostProfileStore.CHANNEL_USB.equals(st.channelUsed) ? "USB 有线直连"
                            : (ExoHostProfileStore.CHANNEL_REMOTE.equals(st.channelUsed)
                                    ? (st.encrypted
                                            ? ConnectionStateEngine.resolveRemoteChannelLabel(
                                                    ExoRemoteClient.getLastActiveEngineEndpoint(),
                                                    targetHost.hasFrpRemote() ? "frp" : "")
                                            : "远程直连")
                                    : "Wi-Fi 局域网直连"))
                    : "";
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (!targetHost.samePair(ExoHostProfileStore.getActiveHost(host))) {
                    host.toast(targetHost.identityLabel() + (finalOnline ? " · 测试成功" : " · 未确认连接"));
                    return;
                }
                if (st.ok) {
                    host.lastEngineStatusSuccessMs = System.currentTimeMillis();
                    if (!st.hosts.isEmpty()) {
                        host.cachedEngineHosts = st.hosts;
                        host.syncSelectedAgentHostDisplayNameFromLiveHosts(targetHost, st.hosts);
                    }
                }
                if (st.ok) {
                    host.applySuccessfulEngineStatusOnUiThread(st);
                } else {
                    if (!finalOnline) {
                        host.cachedEngineHosts = Collections.emptyList();
                        host.lastEngineStatusSuccessMs = 0L;
                    }
                    host.usbConnectedCached = false;
                    host.desktopConnectedCached = finalOnline && !finalViaRemote;
                    host.remoteEngineOnlineCached = finalViaRemote;
                    host.updateTopConnectionPill();
                    host.refreshDrawerData();
                }
                String errTip = "";
                if (finalOnline) {
                    host.toast("已连上「" + targetHost.identityLabel() + "」" + (!chLabel.isEmpty() ? (" · " + chLabel) : ""));
                    host.syncRemoteMemoryCardsAsync();
                    host.maybeTriggerFirstAiConsultantGreeting();
                } else {
                    ExoConnectionResilienceEngine.DiagnosticReport diag =
                            ExoConnectionResilienceEngine.global().getLatestDiagnostic();
                    if (diag != null && diag.hasIssue() && !diag.detail.isEmpty()) {
                        errTip = diag.detail;
                    } else if (st.status == 401 || st.status == 403) {
                        errTip = "电脑身份或密钥校验未通过（401 keyId），请在电脑外骨骼重新生成配对码并扫码配对。";
                    } else if (st.error != null && !st.error.trim().isEmpty()
                            && !st.error.startsWith("http_") && !"unreachable".equals(st.error)) {
                        errTip = st.error;
                    } else {
                        errTip = "暂未连上「" + targetHost.identityLabel() + "」，请在电脑外骨骼检查服务与中转状态。";
                    }
                    host.toastLong(errTip);
                }
                AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
                if (dlg != null && dlg.isShowing()) {
                    // 就地刷新状态与通道文本，绝不暴力销毁重弹 AlertDialog 闪屏
                    updateActivePairDialogHostStatusInPlace(targetHost, finalOnline, chLabel, errTip);
                } else if (reopenConnectDialogOnDone) {
                    showPairConnectDialog();
                }
            });
        });
    }

    void refreshPairConnectDialogIfNeeded(boolean fromOnResume) {
        if (host.isFinishing() || host.isDestroyed()) return;
        AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        boolean showing = dlg != null && dlg.isShowing();
        boolean shouldReopen = fromOnResume && pairConnectDialogShouldReopenOnResume;
        if (fromOnResume) {
            pairConnectDialogShouldReopenOnResume = false;
        }
        if (!showing && !shouldReopen) {
            return;
        }
        ConnectionStateEngine.Snapshot latest = host.captureCurrentConnectionSnapshot();
        boolean layoutChanged = latest.lanDirectGate.isReady() != lastPairConnectLanReady
                || latest.preferRemotePrimary != lastPairConnectPreferRemotePrimary;
        if (showing && isEditingCustomAddressInActiveDialog(fromOnResume)) {
            // Wi-Fi 抖动时不销毁重建正在手填远程地址的配对窗，仅就地同步当前主机在线态
            ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(host);
            if (active != null) {
                updateActivePairDialogHostStatusInPlace(
                        active, latest.isEngineConnected(), latest.activeLinkDisplayLabel, "");
            }
            return;
        }
        if (!shouldReopen && !layoutChanged) {
            if (showing) {
                ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(host);
                if (active != null) {
                    updateActivePairDialogHostStatusInPlace(
                            active, latest.isEngineConnected(), latest.activeLinkDisplayLabel, "");
                }
            }
            return;
        }
        if (showing) {
            EditText curFrp = activeCustomFrpInputRef != null ? activeCustomFrpInputRef.get() : null;
            View curFrpCard = activeFrpCardRef != null ? activeFrpCardRef.get() : null;
            if (curFrp != null) {
                pendingCustomFrpDraft = curFrp.getText().toString();
            }
            pendingFrpExpanded = curFrpCard != null && curFrpCard.getVisibility() == View.VISIBLE;
            pairConnectDialogReplacing = true;
            try {
                dlg.dismiss();
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PairConnect", "dismissForRefresh", err);
            }
            pairConnectDialogReplacing = false;
        }
        activePairConnectDialogRef = null;
        showPairConnectDialog();
    }

    void showPairConnectDialog() {
        AlertDialog existing = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        if (existing != null && existing.isShowing()) {
            pairConnectDialogReplacing = true;
            try {
                existing.dismiss();
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PairConnect", "dismissExistingDialog", err);
            }
            pairConnectDialogReplacing = false;
        }
        final ConnectionStateEngine.Snapshot snap = host.captureCurrentConnectionSnapshot();
        lastPairConnectLanReady = snap.lanDirectGate.isReady();
        lastPairConnectPreferRemotePrimary = snap.preferRemotePrimary;
        pairConnectDialogShouldReopenOnResume = false;
        activeHostItemViews.clear();
        activeCustomFrpInputRef = null;
        activeFrpCardRef = null;
        activeFrpStatusRef = null;

        ThemeManager theme = host.currentTheme();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int greenColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int amberText = ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(14));
        scroll.addView(box);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        // 弹窗主标题
        TextView tvDialogTitle = new TextView(host);
        tvDialogTitle.setText("连接我的电脑");
        tvDialogTitle.setTextColor(textPrimary);
        tvDialogTitle.setTextSize(17f);
        tvDialogTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvDialogTitle);

        TextView tvDialogSub = new TextView(host);
        tvDialogSub.setText("把手机和电脑连起来，插数据线、连同一 Wi-Fi 或出门用移动网络都能直接配合。");
        tvDialogSub.setTextColor(textSub);
        tvDialogSub.setTextSize(12f);
        tvDialogSub.setLineSpacing(host.dp(2), 1.0f);
        tvDialogSub.setPadding(0, host.dp(3), 0, host.dp(12));
        box.addView(tvDialogSub);

        // 顶部剪贴板自动嗅探：发现 exo://pair 配对链接时浮现一键连接横条
        final String clipText = host.readClipboardPlainText();
        final boolean hasExoPairUri = clipText != null && clipText.toLowerCase(Locale.ROOT).contains("exo://pair");
        final boolean hasPairClip = hasExoPairUri || ExoE2eeCrypto.looksLikePairClipboardText(clipText);
        if (hasPairClip) {
            LinearLayout clipBanner = new LinearLayout(host);
            clipBanner.setOrientation(LinearLayout.VERTICAL);
            clipBanner.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
            GradientDrawable cBg = new GradientDrawable();
            cBg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), surfaceColor));
            cBg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.accent, greenColor));
            cBg.setCornerRadius(host.dp(12));
            clipBanner.setBackground(cBg);

            TextView tvClipMsg = new TextView(host);
            tvClipMsg.setText("检测到电脑配对链接，可直接一键完成配对和连接");
            tvClipMsg.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), greenText));
            tvClipMsg.setTextSize(12.2f);
            tvClipMsg.setTypeface(null, Typeface.BOLD);
            tvClipMsg.setPadding(0, 0, 0, host.dp(8));
            clipBanner.addView(tvClipMsg);

            Button btnOneTapClip = host.makeActionBtn("检测到电脑配对链接 · 一键连接", theme.primaryBtnBg, theme.primaryBtnFg);
            host.applyBtnHeightSpec(btnOneTapClip, 38, 12, 6);
            btnOneTapClip.setOnClickListener(v -> {
                if (importExoPairUriAndConnect(clipText, true)) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                } else {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showPasteExoPairDialog();
                }
            });
            clipBanner.addView(btnOneTapClip, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cbLp.bottomMargin = host.dp(10);
            box.addView(clipBanner, cbLp);
        }

        // 顶部 USB 有线直连高亮条
        if (snap.usbTunnelReady) {
            LinearLayout usbBanner = new LinearLayout(host);
            usbBanner.setOrientation(LinearLayout.HORIZONTAL);
            usbBanner.setBaselineAligned(false);
            usbBanner.setGravity(Gravity.CENTER_VERTICAL);
            usbBanner.setPadding(host.dp(12), host.dp(9), host.dp(10), host.dp(9));
            GradientDrawable uBg = new GradientDrawable();
            uBg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), surfaceColor));
            uBg.setStroke(Math.max(1, host.dp(1) / 2), greenColor);
            uBg.setCornerRadius(host.dp(12));
            usbBanner.setBackground(uBg);

            View uDot = new View(host);
            int uDotPx = host.dp(7);
            GradientDrawable udBg = new GradientDrawable();
            udBg.setShape(GradientDrawable.OVAL);
            udBg.setColor(greenColor);
            uDot.setBackground(udBg);
            LinearLayout.LayoutParams udlp = new LinearLayout.LayoutParams(uDotPx, uDotPx);
            udlp.setMarginEnd(host.dp(8));
            usbBanner.addView(uDot, udlp);

            TextView tvUsb = new TextView(host);
            tvUsb.setText("已检测到 USB 有线直连");
            tvUsb.setTextColor(greenText);
            tvUsb.setTextSize(12.5f);
            tvUsb.setTypeface(null, Typeface.BOLD);
            tvUsb.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            usbBanner.addView(tvUsb);

            Button btnUsbNow = host.makeActionBtn("一键连接", theme.primaryBtnBg, theme.primaryBtnFg);
            btnUsbNow.setTextSize(11.5f);
            host.applyBtnHeightSpec(btnUsbNow, 30, 11, 5);
            btnUsbNow.setOnClickListener(v -> {
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(host);
                if (cur != null) {
                    testHostConnectionAsync(cur, true);
                } else {
                    String usbOrigin = ExoRemoteClient.getLastDetectedUsbOrigin();
                    if (usbOrigin.isEmpty()) usbOrigin = "http://127.0.0.1:" + ExoRemoteClient.DEFAULT_ENGINE_PORT;
                    ExoHostProfileStore.HostProfile usbHost = ExoHostProfileStore.upsertHost(host,
                            new ExoHostProfileStore.HostProfile(
                                    "usb-direct", "有线连接电脑", usbOrigin,
                                    Collections.emptyList(), Collections.emptyList(),
                                    ConfigManager.getHubToken(host), "", "",
                                    ExoHostProfileStore.DEFAULT_AGENT_HOST_ID), true);
                    if (usbHost != null) testHostConnectionAsync(usbHost, true);
                }
            });
            usbBanner.addView(btnUsbNow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ubLp.bottomMargin = host.dp(10);
            box.addView(usbBanner, ubLp);
        }

        // ==================== 区块 1：已连接的电脑 ====================
        LinearLayout hostsCard = host.makeCard(theme.bg, theme.borderStrong, 14);
        hostsCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hostsCard.setLayoutParams(hclp);

        LinearLayout hostsHeadRow = new LinearLayout(host);
        hostsHeadRow.setOrientation(LinearLayout.HORIZONTAL);
        hostsHeadRow.setBaselineAligned(false);
        hostsHeadRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvHostsHead = new TextView(host);
        tvHostsHead.setText("已连接的电脑");
        tvHostsHead.setTextColor(textPrimary);
        tvHostsHead.setTextSize(14.5f);
        tvHostsHead.setTypeface(null, Typeface.BOLD);
        tvHostsHead.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        hostsHeadRow.addView(tvHostsHead);

        final ExoHostProfileStore.HostProfile activeHostForReprobe = ExoHostProfileStore.getActiveHost(host);
        if (activeHostForReprobe != null) {
            Button btnReprobe = host.makeActionBtn("重探连接", theme.surface, theme.textPrimary);
            btnReprobe.setTextSize(11.5f);
            btnReprobe.setSingleLine(true);
            host.applyBtnHeightSpec(btnReprobe, 30, 10, 4);
            btnReprobe.setOnClickListener(v -> {
                host.toast("已重置通道缓存，正在并发重探 USB / 局域网 / 公网…");
                testHostConnectionAsync(activeHostForReprobe, false);
            });
            hostsHeadRow.addView(btnReprobe, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        hostsCard.addView(hostsHeadRow);

        List<ExoHostProfileStore.HostProfile> savedHosts = ExoHostProfileStore.listHosts(host);
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(host);
        String activeHostId = activeHost != null ? activeHost.hostId : "";

        if (savedHosts.isEmpty()) {
            TextView tvEmpty = new TextView(host);
            tvEmpty.setText("还没有保存电脑，从下方粘贴配对链接或用 6 位码一键连接。");
            tvEmpty.setTextColor(textSub);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(0, host.dp(6), 0, host.dp(2));
            hostsCard.addView(tvEmpty);
        } else {
            for (final ExoHostProfileStore.HostProfile savedHost : savedHosts) {
                boolean isCurrent = savedHost.hostId.equals(activeHostId);
                boolean isOnlineNow = isCurrent && snap.isEngineConnected();

                LinearLayout itemCard = new LinearLayout(host);
                itemCard.setOrientation(LinearLayout.VERTICAL);
                itemCard.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
                GradientDrawable icBg = new GradientDrawable();
                icBg.setColor(surfaceColor);
                icBg.setStroke(isCurrent ? Math.max(2, host.dp(1)) : Math.max(1, host.dp(1) / 2),
                        isCurrent ? borderStrong : borderColor);
                icBg.setCornerRadius(host.dp(11));
                itemCard.setBackground(icBg);
                LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                icLp.topMargin = host.dp(8);
                itemCard.setLayoutParams(icLp);

                LinearLayout topRow = new LinearLayout(host);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setBaselineAligned(false);
                topRow.setGravity(Gravity.CENTER_VERTICAL);

                View stDot = new View(host);
                int stDotPx = host.dp(7);
                GradientDrawable stDotBg = new GradientDrawable();
                stDotBg.setShape(GradientDrawable.OVAL);
                stDotBg.setColor(isOnlineNow ? greenColor
                        : (savedHost.hasRemoteEngine() || (isCurrent && snap.usbTunnelReady)
                                ? ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.YELLOW)
                                : textMuted));
                stDot.setBackground(stDotBg);
                LinearLayout.LayoutParams sdl = new LinearLayout.LayoutParams(stDotPx, stDotPx);
                sdl.setMarginEnd(host.dp(8));
                topRow.addView(stDot, sdl);

                TextView tvName = new TextView(host);
                tvName.setText((isCurrent ? "当前 · " : "") + savedHost.identityLabel());
                tvName.setTextColor(textPrimary);
                tvName.setTextSize(13.5f);
                tvName.setTypeface(null, Typeface.BOLD);
                tvName.setSingleLine(true);
                tvName.setEllipsize(TextUtils.TruncateAt.END);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                topRow.addView(tvName);

                String rawChText = isOnlineNow
                        ? (!snap.activeLinkDisplayLabel.isEmpty() ? snap.activeLinkDisplayLabel
                                : (snap.engineChannelLabel.isEmpty() ? savedHost.channelDisplayLabel() : snap.engineChannelLabel))
                        : "离线";
                String chText;
                if (!isOnlineNow) {
                    chText = "离线";
                } else if (rawChText.contains("USB")) {
                    chText = "数据线已连";
                } else if (rawChText.contains("热点")) {
                    chText = "热点已连";
                } else if (rawChText.contains("Wi-Fi") || rawChText.contains("局域网")) {
                    chText = "局域网已连";
                } else {
                    chText = "远程已连";
                }
                TextView tvCh = new TextView(host);
                tvCh.setText(chText);
                tvCh.setTextColor(isOnlineNow ? greenText : textSub);
                tvCh.setTextSize(11.5f);
                tvCh.setTypeface(null, isOnlineNow ? Typeface.BOLD : Typeface.NORMAL);
                topRow.addView(tvCh);
                itemCard.addView(topRow);
                activeHostItemViews.put(savedHost.hostId, new HostItemViews(stDot, tvCh));

                StringBuilder subInfo = new StringBuilder();
                if (savedHost.hasE2ee()) subInfo.append("已加密保护");
                if (savedHost.hasFrpRemote() || savedHost.hasRemoteEngine()) {
                    if (subInfo.length() > 0) subInfo.append(" · ");
                    subInfo.append("支持出门远程连接");
                }
                if (savedHost.hasLan()) {
                    if (subInfo.length() > 0) subInfo.append(" · ");
                    subInfo.append("支持局域网直连");
                }
                if (subInfo.length() > 0) {
                    TextView tvMeta = new TextView(host);
                    tvMeta.setText(subInfo.toString());
                    tvMeta.setTextColor(textMuted);
                    tvMeta.setTextSize(11.2f);
                    tvMeta.setPadding(host.dp(15), host.dp(3), 0, 0);
                    itemCard.addView(tvMeta);
                }

                LinearLayout actRow = new LinearLayout(host);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                actRow.setBaselineAligned(false);
                actRow.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                arLp.topMargin = host.dp(8);
                actRow.setLayoutParams(arLp);

                if (!isCurrent) {
                    host.addFlexBtnHelper(actRow, "切换使用", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                        ExoHostProfileStore.HostProfile target = ExoHostProfileStore.setActiveHost(host, savedHost.hostId);
                        if (!savedHost.samePair(target)) {
                            host.toastLong("电脑身份已变化，请重新打开电脑列表。");
                            return;
                        }
                        RemoteRelayCommandPoller.ensureSyncedWithHostState(host.getApplicationContext());
                        ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
                        host.cachedEngineHosts = Collections.emptyList();
                        host.lastEngineStatusSuccessMs = 0L;
                        host.usbConnectedCached = false;
                        host.desktopConnectedCached = false;
                        host.remoteEngineOnlineCached = false;
                        host.updateTopConnectionPill();
                        showPairConnectDialog();
                        testHostConnectionAsync(savedHost, false);
                    });
                } else {
                    host.addFlexBtnHelper(actRow, "切换助手", theme.bg, theme.textPrimary, v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        host.openAgentHostSwitcherDialog();
                    });
                }
                host.addFlexBtnHelper(actRow, "测试连接", theme.bg, theme.textPrimary, v -> {
                    host.toast("正在检测「" + savedHost.identityLabel() + "」…");
                    testHostConnectionAsync(savedHost, true);
                });
                host.addFlexBtnHelper(actRow, "删除", theme.surface, theme.redTextHex(), v -> {
                    host.showThemedDialog(host.createThemedDialogBuilder()
                            .setTitle("删除电脑")
                            .setMessage("确定移除「" + savedHost.identityLabel() + "」的连接记录吗？")
                            .setPositiveButton("删除", (d2, w2) -> {
                                host.disposeConversationStateForHost(savedHost);
                                ExoHostProfileStore.removeHost(host, savedHost.hostId);
                                host.desktopConnectedCached = false;
                                host.remoteEngineOnlineCached = false;
                                host.updateTopConnectionPill();
                                host.refreshDrawerData();
                                showPairConnectDialog();
                            })
                            .setNegativeButton("取消", null));
                });
                itemCard.addView(actRow);
                Button usbCheck = host.makeActionBtn("只测 USB", theme.bg, theme.textPrimary);
                usbCheck.setOnClickListener(v -> {
                    usbCheck.setEnabled(false);
                    usbCheck.setText("正在核对数据线…");
                    AppExecutors.runIo(() -> {
                        String result = ExoRemoteClient.checkPairedUsb(host.getApplicationContext(), savedHost);
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            usbCheck.setEnabled(true);
                            usbCheck.setText("只测 USB");
                            host.showThemedDialog(host.createThemedDialogBuilder()
                                    .setTitle("USB 连接检查").setMessage(result).setPositiveButton("知道了", null));
                        });
                    });
                });
                itemCard.addView(usbCheck);
                itemCard.addView(host.remoteCodexButton(savedHost));
                itemCard.addView(host.projectRoomButton(savedHost));
                hostsCard.addView(itemCard);
            }
        }
        box.addView(hostsCard);

        // ==================== 区块 2：添加新电脑（突出最常用的扫一扫 / 6 位码 / 粘贴链接） ====================
        LinearLayout addCard = host.makeCard(theme.bg, theme.borderStrong, 14);
        addCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aclp.topMargin = host.dp(12);
        addCard.setLayoutParams(aclp);

        TextView tvAddHead = new TextView(host);
        tvAddHead.setText("添加新电脑");
        tvAddHead.setTextColor(textPrimary);
        tvAddHead.setTextSize(14.5f);
        tvAddHead.setTypeface(null, Typeface.BOLD);
        addCard.addView(tvAddHead);

        TextView tvAddSub = new TextView(host);
        if (hasPairClip) {
            tvAddSub.setText("已检测到剪贴板配对链接，可直接粘贴导入，或使用扫一扫与 6 位码。");
            tvAddSub.setTextColor(greenText);
        } else {
            tvAddSub.setText("常用三种连接方式：直接粘贴链接、扫一扫或输入 6 位码，USB、局域网与移动网络都能连。");
            tvAddSub.setTextColor(textSub);
        }
        tvAddSub.setTextSize(12f);
        tvAddSub.setLineSpacing(host.dp(2), 1.0f);
        tvAddSub.setPadding(0, host.dp(4), 0, host.dp(10));
        addCard.addView(tvAddSub);

        Button btnPasteLink = host.makeActionBtn("粘贴配对链接", theme.primaryBtnBg, theme.primaryBtnFg);
        btnPasteLink.setSingleLine(true);
        host.applyBtnHeightSpec(btnPasteLink, 42, 12, 8);
        btnPasteLink.setOnClickListener(v -> {
            String curClip = host.readClipboardPlainText();
            if (containsExoPairLink(curClip)) {
                if (importExoPairUriAndConnect(curClip, true)) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    return;
                }
            }
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showPasteExoPairDialog();
        });
        addCard.addView(btnPasteLink, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout subAddRow = new LinearLayout(host);
        subAddRow.setOrientation(LinearLayout.HORIZONTAL);
        subAddRow.setBaselineAligned(false);
        subAddRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sarLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sarLp.topMargin = host.dp(8);
        subAddRow.setLayoutParams(sarLp);

        final String targetLanUrl = !snap.discoveredLanUrl.isEmpty()
                ? snap.discoveredLanUrl
                : host.exoDiscoveredTargetUrl;
        Button btnScanQr = host.addFlexBtnRet(subAddRow, "扫一扫", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            host.launchUnifiedCameraEntry(true);
        });
        btnScanQr.setSingleLine(true);
        Button btnSixCode = host.addFlexBtnRet(subAddRow, "输入电脑 6 位码", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showEnterDesktopSixDigitCodeDialog(targetLanUrl);
        });
        btnSixCode.setSingleLine(true);
        addCard.addView(subAddRow);
        box.addView(addCard);

        // ==================== 区块 3：高级连接选项（默认折叠收起，减少主画面入口打架） ====================
        LinearLayout frpToggle = new LinearLayout(host);
        frpToggle.setOrientation(LinearLayout.HORIZONTAL);
        frpToggle.setBaselineAligned(false);
        frpToggle.setGravity(Gravity.CENTER_VERTICAL);
        frpToggle.setPadding(host.dp(14), host.dp(11), host.dp(14), host.dp(11));
        GradientDrawable ftBg = new GradientDrawable();
        ftBg.setColor(surfaceColor);
        ftBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        ftBg.setCornerRadius(host.dp(14));
        frpToggle.setBackground(ftBg);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = host.dp(12);
        frpToggle.setLayoutParams(ftLp);

        TextView tvFrpToggle = new TextView(host);
        String savedFrpPreview = activeHost != null ? activeHost.primaryFrpUrl() : "";
        tvFrpToggle.setText(savedFrpPreview.isEmpty()
                ? "更多连接方式（局域网 / 高级远程地址）"
                : "更多连接方式（已配置远程中转）");
        tvFrpToggle.setTextColor(textSub);
        tvFrpToggle.setTextSize(13f);
        tvFrpToggle.setTypeface(null, Typeface.BOLD);
        tvFrpToggle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        frpToggle.addView(tvFrpToggle);

        ImageView ivFrpChev = new ImageView(host);
        ivFrpChev.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CHEVRON_DOWN, 14, textSub));
        frpToggle.addView(ivFrpChev, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(frpToggle);

        final LinearLayout advancedContainer = new LinearLayout(host);
        advancedContainer.setOrientation(LinearLayout.VERTICAL);
        advancedContainer.setVisibility(View.GONE);

        final LinearLayout frpCard = host.makeCard(theme.bg, theme.borderStrong, 14);
        frpCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        LinearLayout.LayoutParams frpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        frpLp.topMargin = host.dp(8);
        frpCard.setLayoutParams(frpLp);

        frpToggle.setOnClickListener(v -> {
            boolean open = advancedContainer.getVisibility() != View.VISIBLE;
            advancedContainer.setVisibility(open ? View.VISIBLE : View.GONE);
            ivFrpChev.setRotation(open ? 180f : 0f);
        });

        TextView tvFrpHead = new TextView(host);
        tvFrpHead.setText("自定义远程中转地址（可选）");
        tvFrpHead.setTextColor(textPrimary);
        tvFrpHead.setTextSize(14.5f);
        tvFrpHead.setTypeface(null, Typeface.BOLD);
        frpCard.addView(tvFrpHead);

        TextView tvFrpSub = new TextView(host);
        tvFrpSub.setText("连着同一 Wi-Fi 自动走局域网，出门切 4G/5G 自动走这里填的远程地址，全程加密传输。");
        tvFrpSub.setTextColor(textSub);
        tvFrpSub.setTextSize(12f);
        tvFrpSub.setLineSpacing(host.dp(2), 1.0f);
        tvFrpSub.setPadding(0, host.dp(4), 0, host.dp(8));
        frpCard.addView(tvFrpSub);

        final String currentFrpPrefill = activeHost != null ? activeHost.primaryFrpUrl() : "";
        final String initialFrpInput = pendingCustomFrpDraft != null ? pendingCustomFrpDraft : currentFrpPrefill;
        final boolean restoreFrpExpanded = pendingFrpExpanded;
        pendingCustomFrpDraft = null;
        pendingFrpExpanded = false;
        activeCustomFrpInitialText = currentFrpPrefill;
        if (restoreFrpExpanded) {
            advancedContainer.setVisibility(View.VISIBLE);
            ivFrpChev.setRotation(180f);
        }
        final EditText etCustomFrp = host.makeStyledEdit(
                initialFrpInput,
                "http://公网IP:端口 或 https://你的域名",
                false);
        etCustomFrp.setSingleLine(true);
        frpCard.addView(etCustomFrp);
        activeCustomFrpInputRef = new WeakReference<>(etCustomFrp);
        activeFrpCardRef = new WeakReference<>(advancedContainer);

        final TextView tvFrpProbeStatus = new TextView(host);
        activeFrpStatusRef = new WeakReference<>(tvFrpProbeStatus);
        if (activeHost == null || !activeHost.hasE2ee()) {
            tvFrpProbeStatus.setText("提示：先通过配对链接配对一次电脑获取加密密钥，即可加密直连公网中转。");
            tvFrpProbeStatus.setTextColor(amberText);
        } else if (!currentFrpPrefill.isEmpty()) {
            tvFrpProbeStatus.setText("已保存远程地址，可点「实测连通」验证当前网络");
            tvFrpProbeStatus.setTextColor(textMuted);
        } else {
            tvFrpProbeStatus.setText("已配对密钥就绪，填入公网地址即可 4G/5G 双向加密控制。");
            tvFrpProbeStatus.setTextColor(textMuted);
        }
        tvFrpProbeStatus.setTextSize(11.5f);
        tvFrpProbeStatus.setPadding(0, host.dp(6), 0, host.dp(8));
        frpCard.addView(tvFrpProbeStatus);

        LinearLayout frpBtnRow = new LinearLayout(host);
        frpBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        frpBtnRow.setBaselineAligned(false);
        frpBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        frpBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        host.addFlexBtnHelper(frpBtnRow, "实测连通", theme.surface, theme.textPrimary, v -> {
            final String inputFrp = etCustomFrp.getText().toString().trim();
            final ExoHostProfileStore.HostProfile targetHost = ExoHostProfileStore.getActiveHost(host);
            if (inputFrp.isEmpty()) {
                tvFrpProbeStatus.setText("请先输入公网中转地址（如 http://公网IP:端口 或 https://域名）");
                tvFrpProbeStatus.setTextColor(amberText);
                return;
            }
            tvFrpProbeStatus.setText("正在通过端到端加密网关实测连通性…");
            tvFrpProbeStatus.setTextColor(textSub);
            AppExecutors.runIo(() -> {
                ExoRemoteClient.FrpProbeResult pr = ExoRemoteClient.testFrpRemoteEndpoint(
                        host.getApplicationContext(), targetHost, inputFrp);
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (pr.ok) {
                        String hostTag = !pr.hostName.isEmpty() ? (" · " + pr.hostName) : "";
                        tvFrpProbeStatus.setText("已加密连通 · 延迟 " + pr.latencyMs + "ms" + hostTag);
                        tvFrpProbeStatus.setTextColor(greenText);
                    } else {
                        tvFrpProbeStatus.setText("测通失败：" + pr.error);
                        tvFrpProbeStatus.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                    }
                });
            });
        });

        host.addFlexBtnHelper(frpBtnRow, "保存并启用", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            final String inputFrp = etCustomFrp.getText().toString().trim();
            final ExoHostProfileStore.HostProfile targetHost = ExoHostProfileStore.getActiveHost(host);
            if (targetHost == null) {
                host.toastLong("请先通过配对链接或 6 位码配对一台电脑");
                return;
            }
            if (inputFrp.isEmpty()) {
                ExoHostProfileStore.updateHostCustomFrpUrl(host, targetHost.hostId, "");
                RemoteRelayCommandPoller.ensureSyncedWithHostState(host.getApplicationContext());
                ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
                tvFrpProbeStatus.setText("已清除自建公网中转地址");
                tvFrpProbeStatus.setTextColor(textMuted);
                host.updateTopConnectionPill();
                return;
            }
            if (!targetHost.hasE2ee()) {
                tvFrpProbeStatus.setText("缺少端到端加密密钥，请先通过配对链接配对电脑后再启用公网中转");
                tvFrpProbeStatus.setTextColor(amberText);
                return;
            }
            String norm = ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(inputFrp);
            if (norm.isEmpty() || ConfigManager.isUsbLoopbackUrl(norm)) {
                tvFrpProbeStatus.setText("地址格式有误，请输入 http://公网IP:端口 或 https://域名");
                tvFrpProbeStatus.setTextColor(amberText);
                return;
            }
            ExoHostProfileStore.HostProfile updated = ExoHostProfileStore.updateHostCustomFrpUrl(
                    host, targetHost.hostId, norm);
            if (updated != null) {
                RemoteRelayCommandPoller.ensureSyncedWithHostState(host.getApplicationContext());
                ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
                host.updateTopConnectionPill();
                host.toast("已保存公网中转地址，正在检测连接…");
                testHostConnectionAsync(updated, true);
            }
        });
        frpCard.addView(frpBtnRow);

        Button btnManualRemote = host.makeActionBtn("远程地址接入", theme.surface, theme.textPrimary);
        btnManualRemote.setSingleLine(true);
        host.applyBtnHeightSpec(btnManualRemote, 36, 12, 6);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = host.dp(8);
        btnManualRemote.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showRemoteEngineManualDialog();
        });
        frpCard.addView(btnManualRemote, mrLp);
        advancedContainer.addView(frpCard);

        // 同局域网 / 个人热点快速配对（折叠归入高级区）
        final boolean lanPairReady = snap.lanCapable;
        final boolean hotspotOnlyLan = snap.hotspotActive && !snap.wifiConnected;

        LinearLayout lanCard = host.makeCard(
                lanPairReady ? theme.bg : theme.surface,
                lanPairReady ? theme.borderStrong : theme.border,
                14);
        lanCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        LinearLayout.LayoutParams lanCardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lanCardLp.topMargin = host.dp(10);
        lanCard.setLayoutParams(lanCardLp);

        if (hotspotOnlyLan) {
            LinearLayout hsBanner = new LinearLayout(host);
            hsBanner.setOrientation(LinearLayout.HORIZONTAL);
            hsBanner.setBaselineAligned(false);
            hsBanner.setGravity(Gravity.CENTER_VERTICAL);
            hsBanner.setPadding(host.dp(10), host.dp(7), host.dp(10), host.dp(7));
            GradientDrawable hbBg = new GradientDrawable();
            hbBg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), surfaceColor));
            hbBg.setStroke(Math.max(1, host.dp(1) / 2), greenColor);
            hbBg.setCornerRadius(host.dp(10));
            hsBanner.setBackground(hbBg);

            TextView tvHs = new TextView(host);
            tvHs.setText("个人热点局域网已就绪 · 自动发现连上热点的电脑");
            tvHs.setTextColor(greenText);
            tvHs.setTextSize(11.8f);
            tvHs.setTypeface(null, Typeface.BOLD);
            hsBanner.addView(tvHs);

            LinearLayout.LayoutParams hbp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hbp.bottomMargin = host.dp(9);
            lanCard.addView(hsBanner, hbp);
        } else if (!lanPairReady && !snap.isEngineConnected()) {
            LinearLayout lockBanner = new LinearLayout(host);
            lockBanner.setOrientation(LinearLayout.HORIZONTAL);
            lockBanner.setBaselineAligned(false);
            lockBanner.setGravity(Gravity.CENTER_VERTICAL);
            lockBanner.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
            GradientDrawable lbBg = new GradientDrawable();
            lbBg.setColor(ThemeManager.parseColorSafe(theme.amberSoftHex(), surfaceColor));
            lbBg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, borderColor));
            lbBg.setCornerRadius(host.dp(10));
            lockBanner.setBackground(lbBg);

            TextView tvLockReason = new TextView(host);
            tvLockReason.setText("当前未连 Wi-Fi 或个人热点 · 连上后自动亮起\n不影响 USB 与远程直连");
            tvLockReason.setTextColor(amberText);
            tvLockReason.setTextSize(11.5f);
            tvLockReason.setTypeface(null, Typeface.BOLD);
            tvLockReason.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            lockBanner.addView(tvLockReason);

            Button btnGoWifi = host.makeActionBtn("去连 Wi-Fi", theme.bg, theme.textPrimary);
            btnGoWifi.setTextSize(11.2f);
            btnGoWifi.setSingleLine(true);
            host.applyBtnHeightSpec(btnGoWifi, 30, 10, 4);
            LinearLayout.LayoutParams gwLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            gwLp.setMarginStart(host.dp(8));
            btnGoWifi.setLayoutParams(gwLp);
            btnGoWifi.setOnClickListener(v -> {
                pairConnectDialogShouldReopenOnResume = true;
                WirelessAdbPairer.openWifiSettings(host);
            });
            lockBanner.addView(btnGoWifi);

            LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lbp.bottomMargin = host.dp(10);
            lanCard.addView(lockBanner, lbp);
        }

        LinearLayout lanInner = new LinearLayout(host);
        lanInner.setOrientation(LinearLayout.VERTICAL);
        if (!lanPairReady) {
            lanInner.setAlpha(0.72f);
        }

        TextView tvLanTitle = new TextView(host);
        tvLanTitle.setText(hotspotOnlyLan ? "热点局域网快速配对" : "同局域网快速配对");
        tvLanTitle.setTextColor(textPrimary);
        tvLanTitle.setTextSize(14.5f);
        tvLanTitle.setTypeface(null, Typeface.BOLD);
        lanInner.addView(tvLanTitle);

        TextView tvLanDesc = new TextView(host);
        tvLanDesc.setText("同一 Wi-Fi 或个人热点下，可把下方 6 位码填入电脑，或直接点击搜到的电脑发起确认。");
        tvLanDesc.setTextColor(textSub);
        tvLanDesc.setTextSize(12f);
        tvLanDesc.setLineSpacing(host.dp(2), 1.0f);
        tvLanDesc.setPadding(0, host.dp(4), 0, host.dp(10));
        lanInner.addView(tvLanDesc);

        List<ExoRemoteClient.DiscoveredEngineHost> foundHosts = !host.cachedUdpDiscoveredHosts.isEmpty()
                ? host.cachedUdpDiscoveredHosts : ExoRemoteClient.getLastDiscoveredEngineHosts();
        if (lanPairReady && !foundHosts.isEmpty()) {
            for (final ExoRemoteClient.DiscoveredEngineHost found : foundHosts) {
                LinearLayout foundRow = new LinearLayout(host);
                foundRow.setOrientation(LinearLayout.HORIZONTAL);
                foundRow.setBaselineAligned(false);
                foundRow.setGravity(Gravity.CENTER_VERTICAL);
                foundRow.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
                GradientDrawable frBg = new GradientDrawable();
                frBg.setColor(surfaceColor);
                frBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                frBg.setCornerRadius(host.dp(10));
                foundRow.setBackground(frBg);
                LinearLayout.LayoutParams frlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                frlp.bottomMargin = host.dp(8);
                foundRow.setLayoutParams(frlp);

                TextView tvFoundName = new TextView(host);
                tvFoundName.setText("发现电脑：" + found.hostName);
                tvFoundName.setTextColor(textPrimary);
                tvFoundName.setTextSize(12.5f);
                tvFoundName.setTypeface(null, Typeface.BOLD);
                tvFoundName.setSingleLine(true);
                tvFoundName.setEllipsize(TextUtils.TruncateAt.END);
                tvFoundName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                foundRow.addView(tvFoundName);

                Button btnPickFound = host.makeActionBtn("点击配对", theme.primaryBtnBg, theme.primaryBtnFg);
                btnPickFound.setTextSize(11.2f);
                btnPickFound.setSingleLine(true);
                host.applyBtnHeightSpec(btnPickFound, 30, 10, 4);
                btnPickFound.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    startDirectionBApprovalFlow(ExoRemoteClient.normalizeExoBaseUrl(found.primaryLanUrl()));
                });
                foundRow.addView(btnPickFound, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                lanInner.addView(foundRow);
            }
        }

        String pairCode = snap.precomputedPairCode;
        String formattedCode = pairCode.length() == 6
                ? (pairCode.substring(0, 3) + " " + pairCode.substring(3))
                : pairCode;
        TextView tvCode = new TextView(host);
        tvCode.setText(formattedCode);
        tvCode.setTextColor(textPrimary);
        tvCode.setTextSize(24f);
        tvCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCode.setGravity(Gravity.CENTER);
        tvCode.setPadding(host.dp(12), host.dp(11), host.dp(12), host.dp(11));
        GradientDrawable codeBg = new GradientDrawable();
        codeBg.setColor(lanPairReady ? surfaceColor : inputBgColor);
        codeBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        codeBg.setCornerRadius(host.dp(12));
        tvCode.setBackground(codeBg);
        lanInner.addView(tvCode);

        LinearLayout lanBtnRow = new LinearLayout(host);
        lanBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        lanBtnRow.setBaselineAligned(false);
        lanBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lbrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lbrLp.topMargin = host.dp(10);
        lanBtnRow.setLayoutParams(lbrLp);

        Button btnOneTap = host.addFlexBtnRet(lanBtnRow, "请求电脑确认", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            startDirectionBApprovalFlow(targetLanUrl);
        });
        btnOneTap.setSingleLine(true);

        Button btnScanLan = host.addFlexBtnRet(lanBtnRow, "刷新发现", theme.surface, theme.textPrimary, v -> {
            host.toast("已重置局域网缓存，正在重新搜寻电脑…");
            AppExecutors.runIo(() -> {
                ExoConnectionResilienceEngine.global().resetCircuitForManualReprobe(
                        ExoConnectionResilienceEngine.resolveCurrentNetworkKey(host.getApplicationContext()));
                host.runOnUiThread(() -> host.probeDesktopConnectionStatusAsync());
            });
        });
        btnScanLan.setSingleLine(true);
        lanInner.addView(lanBtnRow);

        lanCard.addView(lanInner);
        advancedContainer.addView(lanCard);
        box.addView(advancedContainer);

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
        activePairConnectDialogRef = new java.lang.ref.WeakReference<>(dlgRef[0]);
        dlgRef[0].setOnDismissListener(d -> {
            if (!pairConnectDialogReplacing) {
                if (activePairConnectDialogRef != null && activePairConnectDialogRef.get() == d) {
                    activePairConnectDialogRef = null;
                    activeHostItemViews.clear();
                    activeCustomFrpInputRef = null;
                    activeFrpCardRef = null;
                    activeFrpStatusRef = null;
                    pendingCustomFrpDraft = null;
                    pendingFrpExpanded = false;
                }
                pairConnectDialogShouldReopenOnResume = false;
            }
        });
    }
}
