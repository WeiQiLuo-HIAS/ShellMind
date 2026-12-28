package io.github.shellmind;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台副屏无线调试一步步配对向导、USB 免 Wi-Fi 激活与运行中状态管理弹窗控制器：
 * 从 {@link MainActivity} 拆出，独立维护向导弹窗弱引用、实时 NSD 端口监听与重试唤醒流程。
 */
final class WirelessPairingWizardDialog {

    private final MainActivity host;
    private WeakReference<AlertDialog> wizardDialogRef;
    private Runnable wizardRefreshAction;

    WirelessPairingWizardDialog(MainActivity host) {
        this.host = host;
    }

    boolean isShowing() {
        AlertDialog dlg = wizardDialogRef != null ? wizardDialogRef.get() : null;
        return dlg != null && dlg.isShowing();
    }

    void refreshIfShowing() {
        if (wizardDialogRef == null || wizardRefreshAction == null) return;
        AlertDialog dlg = wizardDialogRef.get();
        if (dlg != null && dlg.isShowing()) {
            wizardRefreshAction.run();
        }
    }

    boolean isWifiAdbEnabledNow() {
        try {
            return "1".equals(Settings.Global.getString(host.getContentResolver(), "adb_wifi_enabled"));
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("WirelessWizard", "readAdbWifiEnabled", err);
            return false;
        }
    }

    static String sanitizeChannelLabelForUser(String rawChannel) {
        String s = rawChannel == null ? "" : rawChannel.trim();
        if (s.isEmpty()) return "本机后台服务";
        s = s.replaceAll("(?i)\\(\\s*uid\\s*=\\s*\\d+\\s*\\)", "")
                .replaceAll("(?i)uid\\s*=\\s*\\d+", "本机后台授权")
                .replaceAll("(?i)sm_shz_hub", "本机后台服务")
                .replaceAll("(?i)shizuku", "本机后台服务")
                .replaceAll("\\s{2,}", " ")
                .trim();
        return s.isEmpty() ? "本机后台服务" : s;
    }

    static String sanitizeDiagForUser(String rawDiag) {
        String s = rawDiag == null ? "" : rawDiag.trim();
        if (s.isEmpty()) return "";
        s = s.replaceAll("(?i)virtual\\s*display", "后台小屏")
                .replaceAll("(?i)display\\s*id\\s*=\\s*-?\\d+", "后台小屏已分配")
                .replaceAll("(?i)uid\\s*=\\s*\\d+", "本机后台授权")
                .replaceAll("(?i)sm_shz_hub", "后台服务")
                .replaceAll("\\s{2,}", " ")
                .trim();
        return s;
    }

    static String formatBgDisplayStatusCard(String rawChannel, int activeScreenNumber, String rawDiag) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前通道：").append(sanitizeChannelLabelForUser(rawChannel));
        sb.append("\n后台小屏：").append(activeScreenNumber > 0
                ? "已就绪并运行中"
                : "待命（需要查软件时自动开启，点下方测试可立即检查）");
        String cleanDiag = sanitizeDiagForUser(rawDiag);
        if (!cleanDiag.isEmpty()) {
            sb.append("\n状态说明：").append(cleanDiag);
        }
        return sb.toString();
    }

    static String formatBgDisplayTestFeedback(boolean ok, String rawDiag) {
        String cleanDiag = sanitizeDiagForUser(rawDiag);
        if (ok) {
            return cleanDiag.isEmpty()
                    ? "后台副屏测试通过，后台小屏已就绪，可以静默帮你查软件。"
                    : ("后台副屏测试通过，后台小屏已就绪（" + cleanDiag + "）。");
        }
        return "后台服务已在线，但本次没能开启后台小屏："
                + (cleanDiag.isEmpty() ? "受当前系统限制，请稍后重试" : cleanDiag);
    }

    /**
     * 当后台副屏已就绪时，点击卡片直接展示「后台副屏运行中」状态卡（含「测试副屏」与「关闭副屏」），不再跳回 6 位码配对向导。
     */
    void showBgDisplayRunningStatusDialog() {
        if (host.isFinishing() || host.isDestroyed()) return;
        ThemeManager t = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);
        int redText = ThemeManager.parseColorSafe(t.redTextHex(), Color.RED);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout container = new LinearLayout(host);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(10));
        scroll.addView(container);

        TextView tvHeader = new TextView(host);
        tvHeader.setText("后台副屏运行中");
        tvHeader.setTextColor(greenText);
        tvHeader.setTextSize(16f);
        tvHeader.setTypeface(null, Typeface.BOLD);
        container.addView(tvHeader);

        TextView tvDesc = new TextView(host);
        tvDesc.setText("本机后台服务已在线。助手查软件时会在后台不可见小屏里静默完成，不打断你正常使用主屏。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.5f);
        tvDesc.setLineSpacing(host.dp(2), 1.0f);
        tvDesc.setPadding(0, host.dp(6), 0, host.dp(10));
        container.addView(tvDesc);

        LinearLayout infoCard = host.makeCard(t.surface, t.border, 12);
        infoCard.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
        final TextView tvDiag = new TextView(host);
        int activeId = PrivilegeExecutor.getActiveBgDisplayId();
        String initDiag = PrivilegeExecutor.getBgDisplayDiag();
        tvDiag.setText(formatBgDisplayStatusCard(
                PrivilegeSeedManager.describeInternalPrivilegeTag(host), activeId, initDiag));
        tvDiag.setTextColor(textPrimary);
        tvDiag.setTextSize(12.2f);
        tvDiag.setLineSpacing(host.dp(2), 1.0f);
        infoCard.addView(tvDiag);
        container.addView(infoCard);

        final TextView tvTestFeedback = new TextView(host);
        tvTestFeedback.setTextSize(12.2f);
        tvTestFeedback.setLineSpacing(host.dp(2), 1.0f);
        tvTestFeedback.setPadding(0, host.dp(10), 0, 0);
        tvTestFeedback.setVisibility(View.GONE);
        container.addView(tvTestFeedback);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        Button btnTest = host.makeActionBtn("测试副屏（立即创建并检查）", t.primaryBtnBg, t.primaryBtnFg);
        host.applyBtnHeightSpec(btnTest, 42, 12, 8);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = host.dp(12);
        btnTest.setLayoutParams(tlp);
        btnTest.setOnClickListener(v -> {
            btnTest.setEnabled(false);
            btnTest.setText("正在创建并检测后台副屏…");
            tvTestFeedback.setText("正在请系统开启后台小屏并检查连通状态…");
            tvTestFeedback.setTextColor(textSub);
            tvTestFeedback.setVisibility(View.VISIBLE);
            AppExecutors.runIo(() -> {
                int did = PrivilegeExecutor.ensureBgDisplay(720, 1600, 320);
                String diag = PrivilegeExecutor.getBgDisplayDiag();
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    btnTest.setEnabled(true);
                    btnTest.setText("测试副屏（立即创建并检查）");
                    tvTestFeedback.setText(formatBgDisplayTestFeedback(did > 0, diag));
                    tvTestFeedback.setTextColor(did > 0 ? greenText : redText);
                    tvDiag.setText(formatBgDisplayStatusCard(
                            PrivilegeSeedManager.describeInternalPrivilegeTag(host), did, diag));
                });
            });
        });
        container.addView(btnTest);

        Button btnStop = host.makeActionBtn("关闭副屏（释放后台小屏与服务）", t.surface, t.redTextHex());
        host.applyBtnHeightSpec(btnStop, 40, 12, 7);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = host.dp(8);
        btnStop.setLayoutParams(slp);
        btnStop.setOnClickListener(v -> {
            btnStop.setEnabled(false);
            btnStop.setText("正在关闭后台副屏…");
            AppExecutors.runIo(() -> {
                PrivilegeExecutor.releaseBgDisplay();
                ShizukuCompatHub.stopHubQuietly();
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    host.onPrivilegeHubStateChangedUi();
                    host.refreshDrawerData();
                    host.toast("后台副屏已关闭");
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                });
            });
        });
        container.addView(btnStop);

        AlertDialog dlg = host.createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭窗口", null)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
        host.styleRoundedDialog(dlg);
    }

    /**
     * 后台副屏激活与一键连接向导（打破 6 位码无限循环）。
     */
    public void showWirelessPairingStepWizard() {
        if (host.isFinishing() || host.isDestroyed()) return;
        if (host.captureCurrentConnectionSnapshot().bgDisplayReady) {
            showBgDisplayRunningStatusDialog();
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            host.showThemedDialog(host.createThemedDialogBuilder()
                    .setTitle("当前系统版本不支持无线调试配对")
                    .setMessage("纯手机无线调试配对需要 Android 11 及以上系统。当前系统可在设置里的「设备状态体检」查看基础权限引导。")
                    .setPositiveButton("知道了", null));
            return;
        }
        if (wizardDialogRef != null) {
            AlertDialog prev = wizardDialogRef.get();
            if (prev != null && prev.isShowing()) {
                try {
                    prev.dismiss();
                } catch (Throwable err) {
                    ExoRemoteClient.logWarn("WirelessWizard", "dismissPreviousDialog", err);
                }
            }
        }

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final boolean[] inDirectInputMode = {false};
        final WirelessAdbPairer.EndpointListener[] activeEndpointListener = {null};
        final TextView[] livePortBannerRef = {null};
        final int[] latestDetectedPort = {0};
        final AtomicBoolean autoDirectWakeStarted = new AtomicBoolean(false);
        final AtomicBoolean directWakeRunning = new AtomicBoolean(false);
        final boolean[] usbIgniteActive = {false};
        final String[] usbIgniteStatusText = {""};
        final boolean[] usbIgniteSucceeded = {false};
        final String[] directWakeStatusText = {""};
        final boolean[] directWakeSucceeded = {false};
        final boolean[] manualConnectPortExpanded = {false};
        final String[] manualConnectPortDraft = {""};
        final EditText[] activeManualPortEditRef = {null};
        final LinearLayout[] activeManualPortPanelRef = {null};
        final TextView[] activeManualPortToggleRef = {null};
        final TextView[] activeDirectWakeMsgRef = {null};
        final Button[] activeDirectWakeBtnRef = {null};
        final Button[] activeConnectByPortBtnRef = {null};
        final Button[] activeUsbIgniteBtnRef = {null};
        final TextView[] activeUsbStatusRef = {null};

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        final LinearLayout container = new LinearLayout(host);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(host.dp(20), host.dp(16), host.dp(20), host.dp(10));
        scroll.addView(container);

        final Runnable[] renderDirectInputRef = new Runnable[1];
        final Runnable[] renderStepHolder = new Runnable[1];

        final java.util.function.Supplier<ExoRemoteClient.UsbIgniteResult> invokeDesktopUsbIgniteSync = () -> {
            Context appCtx = host.getApplicationContext();
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(appCtx);
            if (activeHost == null || !activeHost.hasAnyEndpoint()) {
                return new ExoRemoteClient.UsbIgniteResult(false, 0, "no_host", "", false, 0, false,
                        "", "尚未连上电脑外骨骼中枢，请先在顶栏连上电脑后再使用免 Wi-Fi USB 激活");
            }
            if (ExoStreamHub.isStreamConnected()) {
                JSONObject payload = new JSONObject();
                try {
                    payload.put("enableTcpip5555", true);
                } catch (Throwable err) {
                    ExoRemoteClient.logWarn("WirelessWizard", "usbIgnitePayload", err);
                }
                ExoStreamHub.ControlActionResult ctl = ExoStreamHub.sendControlActionSync(
                        ExoStreamHub.ACTION_USB_IGNITE_BG_DISPLAY, payload, 22_000L);
                if (ctl != null && ctl.sentOverStream) {
                    ExoRemoteClient.UsbIgniteResult parsed = ExoRemoteClient.parseUsbIgniteJson(
                            ctl.result, ctl.ok ? 200 : 400, ctl.ok,
                            !ctl.error.isEmpty() ? ctl.error : ctl.message);
                    if (parsed.ok || !"stream_control_timeout".equals(ctl.error)) {
                        return parsed;
                    }
                }
            }
            return ExoRemoteClient.requestDesktopUsbIgniteBgDisplay(appCtx, activeHost);
        };

        final java.util.function.BooleanSupplier waitForLocalHubAliveSync = () -> {
            PrivilegeExecutor.ensureUserServiceAsync();
            for (int i = 0; i < 14; i++) {
                if (BgBrowserRelayController.isBgDisplayReady(host.getApplicationContext())
                        || ShizukuCompatHub.isHubAlive()) {
                    return true;
                }
                try {
                    Thread.sleep(400L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return BgBrowserRelayController.isBgDisplayReady(host.getApplicationContext())
                    || ShizukuCompatHub.isHubAlive();
        };

        final Runnable onBgDisplayIgnitedSuccessUi = () -> {
            if (usbIgniteActive[0]) {
                usbIgniteSucceeded[0] = true;
                usbIgniteStatusText[0] = "后台副屏已激活上线（已开启脱机保活，拔掉 USB 后纯 4G/5G 仍可保持）！";
            } else {
                directWakeSucceeded[0] = true;
                directWakeStatusText[0] = "后台副屏已激活上线！";
            }
            boolean autoResumed = host.maybeResumePendingBgRetryTaskIfReady(true);
            host.onPrivilegeHubStateChangedUi();
            host.refreshDrawerData();
            host.updateTopConnectionPill();
            if (!autoResumed) {
                host.toast("后台副屏已激活");
            }
            if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                dlgRef[0].dismiss();
                if (!autoResumed) {
                    showBgDisplayRunningStatusDialog();
                }
            }
        };

        final Runnable triggerDesktopUsbIgnite = () -> {
            if (!directWakeRunning.compareAndSet(false, true)) return;
            usbIgniteActive[0] = true;
            usbIgniteStatusText[0] = "正在请已连电脑通过 USB 免 Wi-Fi 点亮后台副屏（约 3~5 秒）…";
            usbIgniteSucceeded[0] = false;
            if (renderStepHolder[0] != null) renderStepHolder[0].run();
            AppExecutors.runIo(() -> {
                ExoRemoteClient.UsbIgniteResult uRes = null;
                boolean aliveNow = false;
                Throwable ioErr = null;
                try {
                    uRes = invokeDesktopUsbIgniteSync.get();
                    aliveNow = uRes != null && uRes.ok && waitForLocalHubAliveSync.getAsBoolean();
                    if (!aliveNow && uRes != null && uRes.hubAlive) {
                        aliveNow = waitForLocalHubAliveSync.getAsBoolean();
                    }
                } catch (Throwable err) {
                    ioErr = err;
                    ExoRemoteClient.logWarn("WirelessWizard", "usbIgniteIo", err);
                } finally {
                    directWakeRunning.set(false);
                }
                final ExoRemoteClient.UsbIgniteResult finalURes = uRes;
                final boolean finalAlive = aliveNow;
                final Throwable finalErr = ioErr;
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (finalAlive) {
                        onBgDisplayIgnitedSuccessUi.run();
                    } else if (finalURes != null && finalURes.ok) {
                        usbIgniteSucceeded[0] = false;
                        usbIgniteStatusText[0] = "电脑已通过数据线启动后台服务，但手机暂时还没连上；请点上方按钮再刷新一次。";
                        if (renderStepHolder[0] != null) renderStepHolder[0].run();
                    } else {
                        usbIgniteSucceeded[0] = false;
                        usbIgniteStatusText[0] = (finalURes != null && finalURes.error != null && !finalURes.error.isEmpty())
                                ? finalURes.error
                                : (finalErr != null
                                        ? "通过电脑 USB 激活时发生异常，请确认数据线稳定后重试。"
                                        : "电脑端暂未检测到已授权的 USB 手机，请插稳数据线并确认「允许 USB 调试」后重试。");
                        if (renderStepHolder[0] != null) renderStepHolder[0].run();
                    }
                });
            });
        };

        final java.util.function.BiConsumer<Integer, Boolean> triggerDirectConnectWake = (explicitPortObj, interactiveObj) -> {
            final int explicitPort = explicitPortObj != null ? explicitPortObj : 0;
            final boolean interactiveKeyBind = interactiveObj != null && interactiveObj;
            if (explicitPort < 0 || explicitPort > 65535) {
                directWakeSucceeded[0] = false;
                directWakeStatusText[0] = "连接端口号无效，请输入 1~65535 之间的 5 位数字（在系统「无线调试」主页的「IP 地址和端口」冒号后面查看）。";
                manualConnectPortExpanded[0] = true;
                if (renderStepHolder[0] != null) renderStepHolder[0].run();
                return;
            }
            if (!directWakeRunning.compareAndSet(false, true)) return;
            usbIgniteActive[0] = false;
            boolean usbPluggedNow = host.isUsbDataOrChargePlugged();
            ExoHostProfileStore.HostProfile hostNow = ExoHostProfileStore.getActiveHost(host.getApplicationContext());
            boolean canTryDesktopUsb = hostNow != null && hostNow.hasAnyEndpoint();
            directWakeStatusText[0] = explicitPort > 0
                    ? ("正在直连本机调试端口 " + explicitPort + " 唤醒后台副屏…")
                    : (interactiveKeyBind
                            ? "正在直连本机调试端口唤醒后台副屏（若弹出「允许 USB 调试吗？」请勾选「一律允许」并确认）…"
                            : "正在自动探测本机调试端口唤醒后台副屏（免输 6 位码）…");
            directWakeSucceeded[0] = false;
            if (renderStepHolder[0] != null) renderStepHolder[0].run();
            AppExecutors.runIo(() -> {
                SelfAdbReviver.ReviveResult r = null;
                boolean hubReady = false;
                ExoRemoteClient.UsbIgniteResult usbFallbackRes = null;
                Throwable ioErr = null;
                try {
                    r = explicitPort > 0
                            ? SelfAdbReviver.autoEnsureShizukuHubOnPort(
                                    host.getApplicationContext(), explicitPort, null, interactiveKeyBind)
                            : SelfAdbReviver.autoEnsureShizukuHub(
                                    host.getApplicationContext(), interactiveKeyBind);
                    hubReady = r != null && r.hubAlive;
                    if (!hubReady && explicitPort <= 0 && canTryDesktopUsb && usbPluggedNow
                            && (r == null || !r.portFound)) {
                        usbFallbackRes = invokeDesktopUsbIgniteSync.get();
                        if (usbFallbackRes != null && (usbFallbackRes.ok || usbFallbackRes.hubAlive)) {
                            hubReady = waitForLocalHubAliveSync.getAsBoolean();
                        }
                    }
                } catch (Throwable err) {
                    ioErr = err;
                    ExoRemoteClient.logWarn("WirelessWizard", "directConnectWakeIo", err);
                } finally {
                    directWakeRunning.set(false);
                }
                final SelfAdbReviver.ReviveResult finalR = r;
                final boolean finalHubReady = hubReady;
                final ExoRemoteClient.UsbIgniteResult finalUsbRes = usbFallbackRes;
                final Throwable finalErr = ioErr;
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (finalHubReady) {
                        onBgDisplayIgnitedSuccessUi.run();
                    } else {
                        directWakeSucceeded[0] = false;
                        String raw;
                        if (finalR != null && finalR.detail != null && !finalR.detail.trim().isEmpty()) {
                            raw = finalR.detail.trim();
                            if (finalUsbRes != null && !finalUsbRes.error.isEmpty()
                                    && !"no_usb_device".equals(finalUsbRes.status)) {
                                raw += "\n（USB 备用通道：" + finalUsbRes.error + "）";
                            }
                        } else if (finalUsbRes != null && !finalUsbRes.error.isEmpty()
                                && !"no_usb_device".equals(finalUsbRes.status)) {
                            raw = finalUsbRes.error;
                        } else if (finalErr != null) {
                            raw = "直连调试端口时发生异常，请确认已开启系统无线调试后重试。";
                        } else {
                            raw = "暂未连上调试端口：请确认已连接 Wi-Fi 并开启系统无线调试，或在下方手动填 5 位连接端口重试。";
                        }
                        if (explicitPort <= 0 && (finalR == null || !finalR.portFound)) {
                            manualConnectPortExpanded[0] = true;
                        }
                        directWakeStatusText[0] = raw;
                        if (renderStepHolder[0] != null) renderStepHolder[0].run();
                    }
                });
            });
        };

        final Runnable renderStep = new Runnable() {
            @Override
            public void run() {
                if (host.isFinishing() || host.isDestroyed()) return;
                ConnectionStateEngine.Snapshot liveSnap = host.captureCurrentConnectionSnapshot();
                if (liveSnap.bgDisplayReady) {
                    boolean autoResumed = host.maybeResumePendingBgRetryTaskIfReady(true);
                    if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                        dlgRef[0].dismiss();
                        if (!autoResumed) {
                            showBgDisplayRunningStatusDialog();
                        }
                    }
                    return;
                }
                if (inDirectInputMode[0]) {
                    WirelessAdbPairer.DiscoveredEndpoint ep = WirelessAdbPairer.getDiscoveredEndpoint();
                    if (ep != null && ep.port > 0) {
                        latestDetectedPort[0] = ep.port;
                    }
                    if (livePortBannerRef[0] != null) {
                        updateWirelessPairPortBanner(livePortBannerRef[0], ep);
                    }
                    return;
                }
                // 若用户正在输入手动 5 位连接端口，就地更新按钮/状态文案，绝不 removeAllViews() 打断焦点与软键盘
                if (activeManualPortEditRef[0] != null
                        && activeManualPortEditRef[0].isAttachedToWindow()
                        && activeManualPortEditRef[0].hasFocus()) {
                    ThemeManager curTheme = host.currentTheme();
                    int curSub = ThemeManager.parseColorSafe(curTheme.textSecondary, Color.GRAY);
                    int curGreen = ThemeManager.parseColorSafe(curTheme.greenTextHex(), Color.DKGRAY);
                    int curAmber = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, 0xFFD97706);
                    boolean runningNow = directWakeRunning.get();
                    if (activeManualPortPanelRef[0] != null) {
                        activeManualPortPanelRef[0].setVisibility(manualConnectPortExpanded[0] ? View.VISIBLE : View.GONE);
                    }
                    if (activeManualPortToggleRef[0] != null) {
                        activeManualPortToggleRef[0].setText(manualConnectPortExpanded[0]
                                ? "收起手动填 5 位连接端口 ▴"
                                : "自动扫不到？手动填 5 位连接端口 ▾");
                    }
                    if (activeDirectWakeBtnRef[0] != null) {
                        activeDirectWakeBtnRef[0].setEnabled(!runningNow);
                        activeDirectWakeBtnRef[0].setAlpha(runningNow ? 0.6f : 1.0f);
                        activeDirectWakeBtnRef[0].setText((runningNow && !usbIgniteActive[0])
                                ? "正在直接连接唤醒后台副屏…"
                                : "已开启无线调试？直接连接唤醒（免输 6 位码）");
                    }
                    if (activeConnectByPortBtnRef[0] != null) {
                        activeConnectByPortBtnRef[0].setEnabled(!runningNow);
                        activeConnectByPortBtnRef[0].setAlpha(runningNow ? 0.6f : 1.0f);
                    }
                    if (activeUsbIgniteBtnRef[0] != null) {
                        activeUsbIgniteBtnRef[0].setEnabled(!runningNow);
                        activeUsbIgniteBtnRef[0].setAlpha(runningNow ? 0.6f : 1.0f);
                    }
                    if (activeDirectWakeMsgRef[0] != null) {
                        boolean hasMsg = directWakeStatusText[0] != null && !directWakeStatusText[0].isEmpty();
                        activeDirectWakeMsgRef[0].setVisibility(hasMsg ? View.VISIBLE : View.GONE);
                        if (hasMsg) {
                            activeDirectWakeMsgRef[0].setText(directWakeStatusText[0]);
                            activeDirectWakeMsgRef[0].setTextColor(directWakeSucceeded[0] ? curGreen
                                    : ((runningNow && !usbIgniteActive[0]) ? curSub : curAmber));
                        }
                    }
                    if (activeUsbStatusRef[0] != null) {
                        boolean hasUsbMsg = usbIgniteStatusText[0] != null && !usbIgniteStatusText[0].isEmpty();
                        activeUsbStatusRef[0].setVisibility(hasUsbMsg ? View.VISIBLE : View.GONE);
                        if (hasUsbMsg) {
                            activeUsbStatusRef[0].setText(usbIgniteStatusText[0]);
                            activeUsbStatusRef[0].setTextColor(usbIgniteSucceeded[0] ? curGreen
                                    : ((runningNow && usbIgniteActive[0]) ? curSub : curAmber));
                        }
                    }
                    return;
                }
                activeManualPortEditRef[0] = null;
                activeManualPortPanelRef[0] = null;
                activeManualPortToggleRef[0] = null;
                activeDirectWakeMsgRef[0] = null;
                activeDirectWakeBtnRef[0] = null;
                activeConnectByPortBtnRef[0] = null;
                activeUsbIgniteBtnRef[0] = null;
                activeUsbStatusRef[0] = null;
                container.removeAllViews();

                ThemeManager t = host.currentTheme();
                int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
                int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
                int textMuted = ThemeManager.parseColorSafe(t.textMuted, Color.GRAY);
                int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);
                int amberText = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, 0xFFD97706);

                ConnectionStateEngine.Snapshot snap = liveSnap;
                boolean wifiOk = snap.wifiConnected;
                boolean devOk = snap.devOptionsEnabled;
                boolean notifOk = snap.notifPermGranted;
                boolean allReady = snap.wirelessPairLaunchGate.isReady();
                int readyCount = snap.wirelessPairReadyStepsCount();
                boolean pairedBefore = ConfigManager.isWirelessAdbPaired(host);
                boolean wifiAdbOn = isWifiAdbEnabledNow();
                boolean usbCablePlugged = host.isUsbDataOrChargePlugged();
                ExoHostProfileStore.HostProfile activeHostForUsb = ExoHostProfileStore.getActiveHost(host.getApplicationContext());
                boolean hasDesktopHost = activeHostForUsb != null && activeHostForUsb.hasAnyEndpoint();

                TextView tvHeader = new TextView(host);
                tvHeader.setText("开启后台副屏向导");
                tvHeader.setTextColor(textPrimary);
                tvHeader.setTextSize(16f);
                tvHeader.setTypeface(null, Typeface.BOLD);
                container.addView(tvHeader);

                TextView tvSub = new TextView(host);
                tvSub.setText((usbCablePlugged && hasDesktopHost && !wifiOk)
                        ? "检测到已连电脑 USB 线：无需连 Wi-Fi、无需输 6 位码，点下方按钮即可直接点亮后台副屏（拔线后纯 4G/5G 仍有效）。"
                        : (pairedBefore
                                ? "检测到本机之前已配对过：插电脑 USB 或打开无线调试后可直接一键连接唤醒，无需反复输入 6 位码。"
                                : "插电脑 USB 可免 Wi-Fi 一键激活；若纯手机无电脑操作，完成下方 3 关前置即可（" + readyCount + " / 3）。"));
                tvSub.setTextColor(textSub);
                tvSub.setTextSize(12.2f);
                tvSub.setPadding(0, host.dp(4), 0, host.dp(10));
                container.addView(tvSub);

                // 免 Wi-Fi 电脑 USB 一键激活区
                if (hasDesktopHost) {
                    boolean emphasizeUsb = usbCablePlugged || !wifiOk;
                    LinearLayout usbIgniteCard = host.makeCard(t.bg, emphasizeUsb ? t.borderStrong : t.border, 14);
                    usbIgniteCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
                    LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    ulp.bottomMargin = host.dp(10);
                    usbIgniteCard.setLayoutParams(ulp);

                    Button btnUsbIgnite = host.makeActionBtn(
                            (directWakeRunning.get() && usbIgniteActive[0])
                                    ? "正在通过电脑 USB 激活后台副屏…"
                                    : (usbCablePlugged
                                            ? "已插电脑 USB：免 Wi-Fi 一键激活后台副屏"
                                            : "插着电脑 USB 线？免 Wi-Fi 一键激活后台副屏"),
                            emphasizeUsb ? t.primaryBtnBg : t.surface,
                            emphasizeUsb ? t.primaryBtnFg : t.textPrimary);
                    host.applyBtnHeightSpec(btnUsbIgnite, 44, 12, 8);
                    btnUsbIgnite.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnUsbIgnite.setEnabled(!directWakeRunning.get());
                    btnUsbIgnite.setAlpha(directWakeRunning.get() ? 0.6f : 1.0f);
                    btnUsbIgnite.setOnClickListener(v -> triggerDesktopUsbIgnite.run());
                    activeUsbIgniteBtnRef[0] = btnUsbIgnite;
                    usbIgniteCard.addView(btnUsbIgnite);

                    TextView tvUsbHint = new TextView(host);
                    tvUsbHint.setText("由已连电脑直接通过数据线启动后台服务并开启离线保活，拔线出门用 4G/5G 依然有效。");
                    tvUsbHint.setTextColor(textMuted);
                    tvUsbHint.setTextSize(11.3f);
                    tvUsbHint.setPadding(0, host.dp(6), 0, 0);
                    usbIgniteCard.addView(tvUsbHint);

                    TextView tvUsbStatus = new TextView(host);
                    tvUsbStatus.setTextSize(11.8f);
                    tvUsbStatus.setLineSpacing(host.dp(2), 1.0f);
                    tvUsbStatus.setPadding(0, host.dp(7), 0, 0);
                    tvUsbStatus.setTextIsSelectable(true);
                    if (usbIgniteStatusText[0] != null && !usbIgniteStatusText[0].isEmpty()) {
                        tvUsbStatus.setText(usbIgniteStatusText[0]);
                        tvUsbStatus.setTextColor(usbIgniteSucceeded[0] ? greenText
                                : ((directWakeRunning.get() && usbIgniteActive[0]) ? textSub : amberText));
                        tvUsbStatus.setVisibility(View.VISIBLE);
                    } else {
                        tvUsbStatus.setVisibility(View.GONE);
                    }
                    activeUsbStatusRef[0] = tvUsbStatus;
                    usbIgniteCard.addView(tvUsbStatus);
                    container.addView(usbIgniteCard);
                    // 打开向导绝不未经点击擅自触发 triggerDesktopUsbIgnite，由用户主动点击按钮确认触发
                }

                // 常驻免输 6 位码直连唤醒区
                LinearLayout quickWakeCard = host.makeCard(t.bg, (!hasDesktopHost && pairedBefore) ? t.borderStrong : t.border, 14);
                quickWakeCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
                LinearLayout.LayoutParams qwlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                qwlp.bottomMargin = host.dp(10);
                quickWakeCard.setLayoutParams(qwlp);

                final Runnable submitManualOrAutoConnect = () -> {
                    String digits = manualConnectPortDraft[0] != null
                            ? manualConnectPortDraft[0].replaceAll("[^0-9]", "")
                            : "";
                    if (digits.isEmpty()) {
                        triggerDirectConnectWake.accept(0, true);
                        return;
                    }
                    int parsedPort = -1;
                    try {
                        parsedPort = Integer.parseInt(digits);
                    } catch (NumberFormatException nfe) {
                        ExoRemoteClient.logWarn("WirelessWizard", "parseManualConnectPort", nfe);
                    }
                    triggerDirectConnectWake.accept(parsedPort, true);
                };

                Button btnDirectWake = host.makeActionBtn(
                        (directWakeRunning.get() && !usbIgniteActive[0])
                                ? "正在直接连接唤醒后台副屏…"
                                : "已开启无线调试？直接连接唤醒（免输 6 位码）",
                        (!hasDesktopHost && pairedBefore) ? t.primaryBtnBg : t.surface,
                        (!hasDesktopHost && pairedBefore) ? t.primaryBtnFg : t.textPrimary);
                host.applyBtnHeightSpec(btnDirectWake, 42, 12, 8);
                btnDirectWake.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnDirectWake.setEnabled(!directWakeRunning.get());
                btnDirectWake.setAlpha(directWakeRunning.get() ? 0.6f : 1.0f);
                btnDirectWake.setOnClickListener(v -> submitManualOrAutoConnect.run());
                activeDirectWakeBtnRef[0] = btnDirectWake;
                quickWakeCard.addView(btnDirectWake);

                // 可选折叠/紧凑的「手动填 5 位连接端口」操作区：局部切换 visibility，不 removeAllViews() 丢焦点
                final TextView tvManualPortToggle = new TextView(host);
                tvManualPortToggle.setText(manualConnectPortExpanded[0]
                        ? "收起手动填 5 位连接端口 ▴"
                        : "自动扫不到？手动填 5 位连接端口 ▾");
                tvManualPortToggle.setTextColor(textMuted);
                tvManualPortToggle.setTextSize(11.6f);
                tvManualPortToggle.setGravity(Gravity.CENTER_HORIZONTAL);
                tvManualPortToggle.setClickable(true);
                tvManualPortToggle.setPadding(host.dp(6), host.dp(8), host.dp(6), host.dp(2));
                activeManualPortToggleRef[0] = tvManualPortToggle;
                quickWakeCard.addView(tvManualPortToggle);

                final LinearLayout manualPortPanel = new LinearLayout(host);
                manualPortPanel.setOrientation(LinearLayout.VERTICAL);
                manualPortPanel.setVisibility(manualConnectPortExpanded[0] ? View.VISIBLE : View.GONE);
                activeManualPortPanelRef[0] = manualPortPanel;

                int rememberedPort = ConfigManager.getLastWirelessAdbPort(host);
                String portHint = rememberedPort > 0
                        ? ("5 位连接端口（上次 " + rememberedPort + "，留空自动探测）")
                        : "5 位连接端口（留空自动探测）";

                TextView tvManualHint = new TextView(host);
                tvManualHint.setText("在系统「无线调试」主页的「IP 地址和端口」冒号后查看 5 位数字；留空将自动探测。");
                tvManualHint.setTextColor(textMuted);
                tvManualHint.setTextSize(11.2f);
                tvManualHint.setPadding(0, host.dp(4), 0, host.dp(6));
                manualPortPanel.addView(tvManualHint);

                LinearLayout manualPortRow = new LinearLayout(host);
                manualPortRow.setOrientation(LinearLayout.HORIZONTAL);
                manualPortRow.setGravity(Gravity.CENTER_VERTICAL);
                manualPortRow.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                final EditText etManualConnectPort = host.makeStyledEdit(manualConnectPortDraft[0], portHint, false);
                etManualConnectPort.setSingleLine(true);
                etManualConnectPort.setInputType(InputType.TYPE_CLASS_NUMBER);
                etManualConnectPort.setFilters(new android.text.InputFilter[]{
                        new android.text.InputFilter.LengthFilter(5)
                });
                LinearLayout.LayoutParams eplp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
                eplp.rightMargin = host.dp(8);
                etManualConnectPort.setLayoutParams(eplp);
                etManualConnectPort.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override
                    public void afterTextChanged(Editable s) {
                        manualConnectPortDraft[0] = s != null ? s.toString().trim() : "";
                    }
                });
                activeManualPortEditRef[0] = etManualConnectPort;
                manualPortRow.addView(etManualConnectPort);

                Button btnConnectByPort = host.makeActionBtn("按端口连接唤醒", t.surface, t.textPrimary);
                host.applyBtnHeightSpec(btnConnectByPort, 40, 12, 8);
                btnConnectByPort.setEnabled(!directWakeRunning.get());
                btnConnectByPort.setAlpha(directWakeRunning.get() ? 0.6f : 1.0f);
                btnConnectByPort.setOnClickListener(v -> submitManualOrAutoConnect.run());
                activeConnectByPortBtnRef[0] = btnConnectByPort;
                manualPortRow.addView(btnConnectByPort);
                manualPortPanel.addView(manualPortRow);
                quickWakeCard.addView(manualPortPanel);

                tvManualPortToggle.setOnClickListener(v -> {
                    manualConnectPortExpanded[0] = !manualConnectPortExpanded[0];
                    tvManualPortToggle.setText(manualConnectPortExpanded[0]
                            ? "收起手动填 5 位连接端口 ▴"
                            : "自动扫不到？手动填 5 位连接端口 ▾");
                    manualPortPanel.setVisibility(manualConnectPortExpanded[0] ? View.VISIBLE : View.GONE);
                    if (manualConnectPortExpanded[0]) {
                        etManualConnectPort.requestFocus();
                        etManualConnectPort.setSelection(etManualConnectPort.getText().length());
                    }
                });

                TextView tvWakeMsg = new TextView(host);
                tvWakeMsg.setTextSize(11.8f);
                tvWakeMsg.setLineSpacing(host.dp(2), 1.0f);
                tvWakeMsg.setPadding(0, host.dp(7), 0, 0);
                tvWakeMsg.setTextIsSelectable(true);
                if (directWakeStatusText[0] != null && !directWakeStatusText[0].isEmpty()) {
                    tvWakeMsg.setText(directWakeStatusText[0]);
                    tvWakeMsg.setTextColor(directWakeSucceeded[0] ? greenText
                            : ((directWakeRunning.get() && !usbIgniteActive[0]) ? textSub : amberText));
                    tvWakeMsg.setVisibility(View.VISIBLE);
                } else {
                    tvWakeMsg.setVisibility(View.GONE);
                }
                activeDirectWakeMsgRef[0] = tvWakeMsg;
                quickWakeCard.addView(tvWakeMsg);
                container.addView(quickWakeCard);

                if ((pairedBefore || wifiAdbOn) && wifiOk && autoDirectWakeStarted.compareAndSet(false, true)) {
                    container.post(() -> triggerDirectConnectWake.accept(0, false));
                }

                // 清爽 3 关前置状态清单
                LinearLayout progressCard = host.makeCard(t.surface, t.border, 12);
                progressCard.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
                String[] stageTitles = {
                        "1. 连着任意 Wi-Fi",
                        "2. 已开开发者选项",
                        "3. 已允许通知权限"
                };
                boolean[] stageDone = {wifiOk, devOk, notifOk};
                ConnectionStateEngine.WirelessPairBlocker[] stageBlockers = {
                        ConnectionStateEngine.WirelessPairBlocker.WIFI,
                        ConnectionStateEngine.WirelessPairBlocker.DEV_OPTIONS,
                        ConnectionStateEngine.WirelessPairBlocker.NOTIFICATION
                };
                for (int i = 0; i < stageTitles.length; i++) {
                    boolean done = stageDone[i];
                    boolean active = (snap.wirelessPairBlocker == stageBlockers[i]);
                    TextView tvRow = new TextView(host);
                    String prefix = done ? "[已完成] " : (active ? "[进行中] " : "[未完成] ");
                    tvRow.setText(prefix + stageTitles[i]);
                    tvRow.setTextSize(12.8f);
                    if (done) {
                        tvRow.setTextColor(greenText);
                        tvRow.setTypeface(null, Typeface.BOLD);
                    } else if (active) {
                        tvRow.setTextColor(textPrimary);
                        tvRow.setTypeface(null, Typeface.BOLD);
                    } else {
                        tvRow.setTextColor(textMuted);
                    }
                    tvRow.setPadding(0, host.dp(4), 0, host.dp(4));
                    progressCard.addView(tvRow);
                }
                container.addView(progressCard);

                // 若还有缺失关，仅高亮展示当前唯一待解锁的那 1 关
                if (!allReady) {
                    LinearLayout stepCard = host.makeCard(t.bg, t.borderStrong, 14);
                    stepCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
                    LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    sclp.topMargin = host.dp(10);
                    stepCard.setLayoutParams(sclp);

                    TextView tvStageTitle = new TextView(host);
                    tvStageTitle.setTextColor(textPrimary);
                    tvStageTitle.setTextSize(13.8f);
                    tvStageTitle.setTypeface(null, Typeface.BOLD);
                    stepCard.addView(tvStageTitle);

                    TextView tvStageDesc = new TextView(host);
                    tvStageDesc.setTextColor(textSub);
                    tvStageDesc.setTextSize(12.3f);
                    tvStageDesc.setLineSpacing(host.dp(2), 1.0f);
                    tvStageDesc.setPadding(0, host.dp(5), 0, host.dp(10));
                    stepCard.addView(tvStageDesc);

                    if (snap.wirelessPairBlocker == ConnectionStateEngine.WirelessPairBlocker.WIFI) {
                        tvStageTitle.setText("当前第 1 关：连着任意 Wi-Fi");
                        tvStageDesc.setText("系统无线调试必须连着任意 Wi-Fi（纯 4G/5G 流量下系统会灰显无线调试开关）。");
                        Button btnUnlock = host.makeActionBtn("去连 Wi-Fi", t.primaryBtnBg, t.primaryBtnFg);
                        host.applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> WirelessAdbPairer.openWifiSettings(host));
                        stepCard.addView(btnUnlock);
                    } else if (snap.wirelessPairBlocker == ConnectionStateEngine.WirelessPairBlocker.DEV_OPTIONS) {
                        tvStageTitle.setText("当前第 2 关：开启开发者选项");
                        tvStageDesc.setText("进入「关于手机」连续点击「版本号」7 次，提示已进入开发者模式后再切回这里。");
                        Button btnUnlock = host.makeActionBtn("打开关于手机", t.primaryBtnBg, t.primaryBtnFg);
                        host.applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> WirelessAdbPairer.openAboutPhoneSettings(host));
                        stepCard.addView(btnUnlock);
                    } else {
                        tvStageTitle.setText("当前第 3 关：允许通知权限");
                        tvStageDesc.setText("允许通知权限后，未分屏时看到 6 位码可直接点顶部弹出的通知横幅填码，不怕切屏丢码。");
                        Button btnUnlock = host.makeActionBtn("允许通知权限", t.primaryBtnBg, t.primaryBtnFg);
                        host.applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> {
                            host.pendingAutoOpenWirelessPairAfterNotifPerm = true;
                            host.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, MainActivity.REQ_POST_NOTIFICATIONS);
                        });
                        stepCard.addView(btnUnlock);
                    }

                    Button btnRefresh = host.makeActionBtn("我已完成，刷新检查", t.surface, t.textPrimary);
                    host.applyBtnHeightSpec(btnRefresh, 36, 10, 6);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = host.dp(7);
                    btnRefresh.setLayoutParams(rlp);
                    btnRefresh.setOnClickListener(v -> run());
                    stepCard.addView(btnRefresh);
                    container.addView(stepCard);
                }

                // 终点主操作区：始终可见，未完成 3 关前物理置灰锁禁，3 关全绿自动点亮
                LinearLayout launchCard = host.makeCard(
                        allReady ? t.bg : t.surface,
                        allReady ? t.borderStrong : t.border,
                        14);
                launchCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
                LinearLayout.LayoutParams lclp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lclp.topMargin = host.dp(10);
                launchCard.setLayoutParams(lclp);

                Button btnLaunch = host.makeActionBtn("前往无线调试并点出 6 位码", t.primaryBtnBg, t.primaryBtnFg);
                host.applyBtnHeightSpec(btnLaunch, 44, 12, 8);
                btnLaunch.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnLaunch.setEnabled(allReady);
                btnLaunch.setAlpha(allReady ? 1.0f : 0.42f);
                if (allReady) {
                    btnLaunch.setOnClickListener(v -> {
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.launchSplitScreenPairing(host, false);
                        inDirectInputMode[0] = true;
                        if (renderDirectInputRef[0] != null) {
                            renderDirectInputRef[0].run();
                        }
                    });
                }
                launchCard.addView(btnLaunch);

                TextView tvLaunchSub = new TextView(host);
                boolean largeOrSplit = WirelessAdbPairer.isInMultiWindowOrLargeScreen(host);
                tvLaunchSub.setText(allReady
                        ? WirelessAdbPairer.buildSplitPairingGuidanceText(largeOrSplit)
                        : "完成上面 3 关后自动点亮");
                tvLaunchSub.setTextColor(allReady ? greenText : textMuted);
                tvLaunchSub.setTextSize(11.8f);
                tvLaunchSub.setGravity(Gravity.CENTER);
                tvLaunchSub.setPadding(0, host.dp(7), 0, 0);
                launchCard.addView(tvLaunchSub);

                if (allReady) {
                    TextView btnOptionalHud = new TextView(host);
                    btnOptionalHud.setText("我已开设置页叠层，同时挂悬浮小卡");
                    btnOptionalHud.setTextColor(textMuted);
                    btnOptionalHud.setTextSize(11.5f);
                    btnOptionalHud.setGravity(Gravity.CENTER);
                    btnOptionalHud.setClickable(true);
                    btnOptionalHud.setPadding(host.dp(8), host.dp(9), host.dp(8), host.dp(2));
                    btnOptionalHud.setOnClickListener(v -> {
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.launchSplitScreenPairing(host, true);
                        inDirectInputMode[0] = true;
                        if (renderDirectInputRef[0] != null) {
                            renderDirectInputRef[0].run();
                        }
                    });
                    launchCard.addView(btnOptionalHud);
                }
                container.addView(launchCard);
            }
        };

        renderDirectInputRef[0] = () -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            container.removeAllViews();

            ThemeManager t = host.currentTheme();
            int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
            int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
            int textMuted = ThemeManager.parseColorSafe(t.textMuted, Color.GRAY);
            int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);
            int redText = ThemeManager.parseColorSafe(t.redTextHex(), Color.RED);

            TextView tvTitle = new TextView(host);
            tvTitle.setText("同屏输入 6 位无线调试配对码");
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(15.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            container.addView(tvTitle);

            // 顶部实时 NSD 端口状态条
            final TextView tvPortStatus = new TextView(host);
            tvPortStatus.setTextSize(12.2f);
            tvPortStatus.setLineSpacing(host.dp(2), 1.0f);
            tvPortStatus.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
            LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pslp.topMargin = host.dp(10);
            tvPortStatus.setLayoutParams(pslp);
            livePortBannerRef[0] = tvPortStatus;
            updateWirelessPairPortBanner(tvPortStatus, WirelessAdbPairer.getDiscoveredEndpoint());
            container.addView(tvPortStatus);

            if (activeEndpointListener[0] == null) {
                activeEndpointListener[0] = ep -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (ep != null && ep.port > 0) {
                        latestDetectedPort[0] = ep.port;
                    }
                    if (livePortBannerRef[0] != null) {
                        updateWirelessPairPortBanner(livePortBannerRef[0], ep);
                    }
                };
                WirelessAdbPairer.addEndpointListener(activeEndpointListener[0]);
            }

            // 中间 6 位数字直输卡片
            LinearLayout inputCard = host.makeCard(t.surface, t.border, 14);
            inputCard.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
            LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            iclp.topMargin = host.dp(10);
            inputCard.setLayoutParams(iclp);

            TextView tvCodeLbl = new TextView(host);
            tvCodeLbl.setText("系统弹出 6 位配对码后直接填在这里（输满 6 位自动配对）");
            tvCodeLbl.setTextColor(textSub);
            tvCodeLbl.setTextSize(12f);
            tvCodeLbl.setPadding(0, 0, 0, host.dp(8));
            inputCard.addView(tvCodeLbl);

            final EditText etPairCode = host.makeStyledEdit("", "输入 6 位数字配对码", false);
            etPairCode.setInputType(InputType.TYPE_CLASS_NUMBER);
            etPairCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
            etPairCode.setGravity(Gravity.CENTER);
            etPairCode.setTextSize(22f);
            etPairCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            inputCard.addView(etPairCode);

            // 可选手动端口输入
            final EditText etManualPort = host.makeStyledEdit("", "5 位配对端口号（如 39123，自动发现时无需填写）", false);
            etManualPort.setInputType(InputType.TYPE_CLASS_NUMBER);
            etManualPort.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(5)});
            LinearLayout.LayoutParams mplp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mplp.topMargin = host.dp(8);
            etManualPort.setLayoutParams(mplp);
            etManualPort.setVisibility(View.GONE);
            inputCard.addView(etManualPort);

            final TextView tvPairFeedback = new TextView(host);
            tvPairFeedback.setTextSize(12f);
            tvPairFeedback.setLineSpacing(host.dp(2), 1.0f);
            tvPairFeedback.setPadding(0, host.dp(8), 0, 0);
            tvPairFeedback.setVisibility(View.GONE);
            inputCard.addView(tvPairFeedback);

            final Button btnConfirmPair = host.makeActionBtn("确认配对", t.primaryBtnBg, t.primaryBtnFg);
            host.applyBtnHeightSpec(btnConfirmPair, 42, 12, 8);
            LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cplp.topMargin = host.dp(10);
            btnConfirmPair.setLayoutParams(cplp);
            btnConfirmPair.setEnabled(false);
            btnConfirmPair.setAlpha(0.42f);
            inputCard.addView(btnConfirmPair);

            final AtomicBoolean pairingInFlight = new AtomicBoolean(false);
            final String[] lastAutoTriedCode = {""};
            final Runnable triggerPair = () -> {
                String digits = etPairCode.getText().toString().replaceAll("[^0-9]", "");
                if (digits.length() != 6) return;
                if (!pairingInFlight.compareAndSet(false, true)) return;

                int explicitPort = 0;
                if (etManualPort.getVisibility() == View.VISIBLE) {
                    String rawP = etManualPort.getText().toString().replaceAll("[^0-9]", "");
                    if (!rawP.isEmpty()) {
                        try {
                            explicitPort = Integer.parseInt(rawP);
                        } catch (NumberFormatException nfe) {
                            ExoRemoteClient.logWarn("WirelessWizard", "parseManualPairPort", nfe);
                        }
                    }
                }
                if (explicitPort <= 0 && latestDetectedPort[0] > 0) {
                    explicitPort = latestDetectedPort[0];
                }

                btnConfirmPair.setEnabled(false);
                btnConfirmPair.setAlpha(0.55f);
                btnConfirmPair.setText("配对与唤醒中…");
                tvPairFeedback.setText("正在核验 6 位配对码并唤醒后台副屏…");
                tvPairFeedback.setTextColor(textSub);
                tvPairFeedback.setVisibility(View.VISIBLE);

                WirelessAdbPairer.pairWithCodeAsync(host.getApplicationContext(), digits, explicitPort,
                        new WirelessAdbPairer.PairCallback() {
                            @Override
                            public void onProgress(String stageText) {
                                if (host.isFinishing() || host.isDestroyed()) return;
                                tvPairFeedback.setText(stageText);
                                tvPairFeedback.setTextColor(textSub);
                                tvPairFeedback.setVisibility(View.VISIBLE);
                            }

                            @Override
                            public void onSuccess(
                                    WirelessAdbPairer.PairResult pairResult,
                                    boolean hubAlive,
                                    int connectPort,
                                    String summary
                            ) {
                                pairingInFlight.set(false);
                                if (host.isFinishing() || host.isDestroyed()) return;
                                if (hubAlive) {
                                    tvPairFeedback.setText("后台副屏已激活！" + (summary != null && !summary.isEmpty() ? "\n" + summary : ""));
                                    tvPairFeedback.setTextColor(greenText);
                                    tvPairFeedback.setVisibility(View.VISIBLE);
                                    btnConfirmPair.setText("后台副屏已激活 · 完成");
                                    btnConfirmPair.setEnabled(true);
                                    btnConfirmPair.setAlpha(1.0f);
                                    btnConfirmPair.setOnClickListener(v -> {
                                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                                    });
                                    boolean autoResumed = host.maybeResumePendingBgRetryTaskIfReady(true);
                                    host.onPrivilegeHubStateChangedUi();
                                    host.refreshDrawerData();
                                    if (autoResumed) {
                                        if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                                            dlgRef[0].dismiss();
                                        }
                                    } else {
                                        host.toast("后台副屏已激活");
                                    }
                                } else {
                                    int amberCol = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, 0xFFD97706);
                                    String honestReason = (summary != null && !summary.trim().isEmpty())
                                            ? summary.trim()
                                            : "配对已完成，但本机连接无线调试端口失败，请确认「无线调试」仍开着后点击下方按钮重试。";
                                    tvPairFeedback.setText(honestReason);
                                    tvPairFeedback.setTextColor(amberCol);
                                    tvPairFeedback.setVisibility(View.VISIBLE);
                                    btnConfirmPair.setText("重试一键连接唤醒");
                                    btnConfirmPair.setEnabled(true);
                                    btnConfirmPair.setAlpha(1.0f);
                                    btnConfirmPair.setOnClickListener(v -> {
                                        if (!pairingInFlight.compareAndSet(false, true)) return;
                                        btnConfirmPair.setEnabled(false);
                                        btnConfirmPair.setAlpha(0.55f);
                                        btnConfirmPair.setText("正在重试一键连接唤醒…");
                                        tvPairFeedback.setText("正在直连无线调试端口唤醒后台副屏…");
                                        tvPairFeedback.setTextColor(textSub);
                                        AppExecutors.runIo(() -> {
                                            SelfAdbReviver.ReviveResult retryRes = null;
                                            try {
                                                retryRes = connectPort > 0
                                                        ? SelfAdbReviver.autoEnsureShizukuHubOnPort(host.getApplicationContext(), connectPort, null, true)
                                                        : SelfAdbReviver.autoEnsureShizukuHub(host.getApplicationContext(), true);
                                            } catch (Throwable err) {
                                                ExoRemoteClient.logWarn("WirelessWizard", "retryDirectWakeIo", err);
                                            } finally {
                                                pairingInFlight.set(false);
                                            }
                                            final SelfAdbReviver.ReviveResult finalRetryRes = retryRes;
                                            host.runOnUiThread(() -> {
                                                if (host.isFinishing() || host.isDestroyed()) return;
                                                if (finalRetryRes != null && finalRetryRes.hubAlive) {
                                                    tvPairFeedback.setText("后台副屏已激活！" + (finalRetryRes.detail != null ? "\n" + finalRetryRes.detail : ""));
                                                    tvPairFeedback.setTextColor(greenText);
                                                    btnConfirmPair.setText("后台副屏已激活 · 完成");
                                                    btnConfirmPair.setEnabled(true);
                                                    btnConfirmPair.setAlpha(1.0f);
                                                    btnConfirmPair.setOnClickListener(v2 -> {
                                                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                                                    });
                                                    boolean autoResumed = host.maybeResumePendingBgRetryTaskIfReady(true);
                                                    host.onPrivilegeHubStateChangedUi();
                                                    host.refreshDrawerData();
                                                    if (autoResumed) {
                                                        if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                                                            dlgRef[0].dismiss();
                                                        }
                                                    } else {
                                                        host.toast("后台副屏已激活");
                                                    }
                                                } else {
                                                    String failDetail = (finalRetryRes != null && finalRetryRes.detail != null && !finalRetryRes.detail.trim().isEmpty())
                                                            ? finalRetryRes.detail.trim()
                                                            : "仍未连上本机无线调试端口，请确认无线调试开关已打开后重试。";
                                                    tvPairFeedback.setText("配对已完成，但本机连接无线调试端口失败：" + failDetail);
                                                    tvPairFeedback.setTextColor(redText);
                                                    btnConfirmPair.setText("重试一键连接唤醒");
                                                    btnConfirmPair.setEnabled(true);
                                                    btnConfirmPair.setAlpha(1.0f);
                                                }
                                            });
                                        });
                                    });
                                    host.onPrivilegeHubStateChangedUi();
                                    host.refreshDrawerData();
                                }
                            }

                            @Override
                            public void onFailure(String humanReason, boolean needManualPort) {
                                pairingInFlight.set(false);
                                lastAutoTriedCode[0] = "";
                                if (host.isFinishing() || host.isDestroyed()) return;
                                tvPairFeedback.setText(humanReason);
                                tvPairFeedback.setTextColor(redText);
                                tvPairFeedback.setVisibility(View.VISIBLE);
                                if (needManualPort) {
                                    etManualPort.setVisibility(View.VISIBLE);
                                }
                                btnConfirmPair.setText("确认配对");
                                String cur = etPairCode.getText().toString().replaceAll("[^0-9]", "");
                                boolean still6 = cur.length() == 6;
                                btnConfirmPair.setEnabled(still6);
                                btnConfirmPair.setAlpha(still6 ? 1.0f : 0.42f);
                            }
                        });
            };

            btnConfirmPair.setOnClickListener(v -> triggerPair.run());
            etPairCode.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (pairingInFlight.get()) return;
                    String digits = s != null ? s.toString().replaceAll("[^0-9]", "") : "";
                    boolean full6 = digits.length() == 6;
                    btnConfirmPair.setEnabled(full6);
                    btnConfirmPair.setAlpha(full6 ? 1.0f : 0.42f);
                    if (full6 && !digits.equals(lastAutoTriedCode[0])) {
                        lastAutoTriedCode[0] = digits;
                        triggerPair.run();
                    }
                }
            });
            container.addView(inputCard);

            // 底部轻量操作：重新打开无线调试页 + 可选叠加悬浮小卡
            LinearLayout footerUtilRow = new LinearLayout(host);
            footerUtilRow.setOrientation(LinearLayout.HORIZONTAL);
            footerUtilRow.setBaselineAligned(false);
            footerUtilRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams fulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            fulp.topMargin = host.dp(10);
            footerUtilRow.setLayoutParams(fulp);
            host.addFlexBtnHelper(footerUtilRow, "重新打开无线调试", t.surface, t.textPrimary,
                    v -> WirelessAdbPairer.launchSplitScreenPairing(host, false));
            host.addFlexBtnHelper(footerUtilRow, "手动填端口", t.surface, t.textSecondary,
                    v -> etManualPort.setVisibility(View.VISIBLE));
            container.addView(footerUtilRow);

            TextView btnOptionalHud = new TextView(host);
            btnOptionalHud.setText("我已开设置页叠层，同时挂悬浮小卡");
            btnOptionalHud.setTextColor(textMuted);
            btnOptionalHud.setTextSize(11.5f);
            btnOptionalHud.setGravity(Gravity.CENTER);
            btnOptionalHud.setClickable(true);
            btnOptionalHud.setPadding(host.dp(8), host.dp(10), host.dp(8), host.dp(2));
            btnOptionalHud.setOnClickListener(v ->
                    WirelessAdbPairer.launchSplitScreenPairing(host, true));
            container.addView(btnOptionalHud);
        };

        renderStepHolder[0] = renderStep;
        renderStep.run();
        wizardRefreshAction = renderStep;
        AlertDialog dlg = host.createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("稍后再说", null)
                .create();
        dlgRef[0] = dlg;
        wizardDialogRef = new WeakReference<>(dlg);
        dlg.setOnDismissListener(d -> {
            if (activeEndpointListener[0] != null) {
                WirelessAdbPairer.removeEndpointListener(activeEndpointListener[0]);
                activeEndpointListener[0] = null;
            }
            livePortBannerRef[0] = null;
            if (wizardDialogRef != null && wizardDialogRef.get() == dlg) {
                wizardDialogRef = null;
                wizardRefreshAction = null;
            }
        });
        dlg.show();
        host.styleRoundedDialog(dlg);
    }

    private void updateWirelessPairPortBanner(TextView tvPortStatus, WirelessAdbPairer.DiscoveredEndpoint ep) {
        if (tvPortStatus == null) return;
        ThemeManager t = host.currentTheme();
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(host.dp(10));
        if (ep != null && ep.port > 0) {
            bg.setColor(ThemeManager.parseColorSafe(t.greenSoftHex(), Color.LTGRAY));
            bg.setStroke(Math.max(1, host.dp(1)), ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
            tvPortStatus.setBackground(bg);
            tvPortStatus.setTextColor(ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY));
            tvPortStatus.setTypeface(null, Typeface.BOLD);
            tvPortStatus.setText("已发现配对端口 " + ep.port + "，直接输入下方 6 位数字");
        } else {
            bg.setColor(ThemeManager.parseColorSafe(t.surface, Color.LTGRAY));
            bg.setStroke(Math.max(1, host.dp(1)), ThemeManager.parseColorSafe(t.border, Color.GRAY));
            tvPortStatus.setBackground(bg);
            tvPortStatus.setTextColor(ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY));
            tvPortStatus.setTypeface(null, Typeface.NORMAL);
            tvPortStatus.setText("系统点出 6 位码后会自动识别端口；未分屏时直接点顶部弹出的通知横幅填码");
        }
    }
}
