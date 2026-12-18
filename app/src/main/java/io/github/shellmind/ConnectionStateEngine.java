package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/**
 * ShellMind v4.1.0 单一物理状态真值与能力门控引擎 (ConnectionStateEngine)：
 * 1. 全应用唯一采集与推导 Wi-Fi/热点/USB/配对/远程通道/本地模型/副屏/权限状态的真值底座，消除多真值打架；
 * 2. 严格贯彻「可见但防误触」原则：每一项受限能力均明确输出 READY 或 LOCKED_VISIBLE + 唯一解锁提示；
 * 3. 纯函数 evaluate(RawInputs) 100% 脱离 Android 框架，可直接纯 JVM 单元测试。
 */
public final class ConnectionStateEngine {

    public static final String INPUT_HINT_BRAIN_READY = "说点什么，或发张图…";
    public static final String INPUT_HINT_OFFLINE_BARE =
            "记取件码、整理文字或开开关（点顶部连电脑可问答）";

    private static final SecureRandom FALLBACK_CODE_RNG = new SecureRandom();

    public enum GateStatus {
        /** 当前物理条件全部满足，界面亮起可直接操作。 */
        READY,
        /** 入口保持可见但灰显防误触，附带唯一物理条件说明与直达解锁文案。 */
        LOCKED_VISIBLE
    }

    public enum WirelessPairBlocker {
        NONE,
        WIFI,
        DEV_OPTIONS,
        NOTIFICATION
    }

    public static final class CapabilityGate {
        public final GateStatus status;
        public final String reason;
        public final String unlockActionLabel;

        public CapabilityGate(GateStatus status, String reason, String unlockActionLabel) {
            this.status = status != null ? status : GateStatus.LOCKED_VISIBLE;
            this.reason = reason != null ? reason.trim() : "";
            this.unlockActionLabel = unlockActionLabel != null ? unlockActionLabel.trim() : "";
        }

        public boolean isReady() {
            return status == GateStatus.READY;
        }

        public boolean isLocked() {
            return status == GateStatus.LOCKED_VISIBLE;
        }

        public static CapabilityGate ready(String reason) {
            return new CapabilityGate(GateStatus.READY, reason, "");
        }

        public static CapabilityGate locked(String reason, String unlockActionLabel) {
            return new CapabilityGate(GateStatus.LOCKED_VISIBLE, reason, unlockActionLabel);
        }
    }

    public static final class RawInputs {
        public final boolean wifiConnected;
        public final boolean hotspotActive;
        public final boolean usbTunnelReady;
        public final boolean desktopPaired;
        public final boolean desktopOnline;
        public final String desktopName;
        public final String discoveredLanUrl;
        public final boolean remoteChannelConfigured;
        public final String remoteChannelLabel;
        public final boolean localModelConfigured;
        public final boolean bgDisplayReady;
        public final boolean overlayPermGranted;
        public final boolean notifPermGranted;
        public final boolean devOptionsEnabled;
        public final boolean usageStatsPermGranted;
        public final String precomputedPairCode;

        public RawInputs(
                boolean wifiConnected,
                boolean hotspotActive,
                boolean usbTunnelReady,
                boolean desktopPaired,
                boolean desktopOnline,
                String desktopName,
                String discoveredLanUrl,
                boolean remoteChannelConfigured,
                String remoteChannelLabel,
                boolean localModelConfigured,
                boolean bgDisplayReady,
                boolean overlayPermGranted,
                boolean notifPermGranted,
                boolean devOptionsEnabled,
                String precomputedPairCode
        ) {
            this(wifiConnected, hotspotActive, usbTunnelReady, desktopPaired, desktopOnline,
                    desktopName, discoveredLanUrl, remoteChannelConfigured, remoteChannelLabel,
                    localModelConfigured, bgDisplayReady, overlayPermGranted, notifPermGranted,
                    devOptionsEnabled, false, precomputedPairCode);
        }

        public RawInputs(
                boolean wifiConnected,
                boolean hotspotActive,
                boolean usbTunnelReady,
                boolean desktopPaired,
                boolean desktopOnline,
                String desktopName,
                String discoveredLanUrl,
                boolean remoteChannelConfigured,
                String remoteChannelLabel,
                boolean localModelConfigured,
                boolean bgDisplayReady,
                boolean overlayPermGranted,
                boolean notifPermGranted,
                boolean devOptionsEnabled,
                boolean usageStatsPermGranted,
                String precomputedPairCode
        ) {
            this.wifiConnected = wifiConnected;
            this.hotspotActive = hotspotActive;
            this.usbTunnelReady = usbTunnelReady;
            this.desktopPaired = desktopPaired;
            this.desktopOnline = desktopOnline;
            this.desktopName = cleanText(desktopName);
            this.discoveredLanUrl = cleanText(discoveredLanUrl);
            this.remoteChannelConfigured = remoteChannelConfigured;
            String cleanRemoteLabel = cleanText(remoteChannelLabel);
            this.remoteChannelLabel = cleanRemoteLabel.isEmpty()
                    ? RemoteWebChannelManager.DEFAULT_LABEL
                    : cleanRemoteLabel;
            this.localModelConfigured = localModelConfigured;
            this.bgDisplayReady = bgDisplayReady;
            this.overlayPermGranted = overlayPermGranted;
            this.notifPermGranted = notifPermGranted;
            this.devOptionsEnabled = devOptionsEnabled;
            this.usageStatsPermGranted = usageStatsPermGranted;
            this.precomputedPairCode = ensureNonEmptyPairCode(precomputedPairCode);
        }

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private boolean wifiConnected;
            private boolean hotspotActive;
            private boolean usbTunnelReady;
            private boolean desktopPaired;
            private boolean desktopOnline;
            private String desktopName = "";
            private String discoveredLanUrl = "";
            private boolean remoteChannelConfigured;
            private String remoteChannelLabel = RemoteWebChannelManager.DEFAULT_LABEL;
            private boolean localModelConfigured;
            private boolean bgDisplayReady;
            private boolean overlayPermGranted;
            private boolean notifPermGranted;
            private boolean devOptionsEnabled;
            private boolean usageStatsPermGranted;
            private String precomputedPairCode = "";

            public Builder wifiConnected(boolean val) { this.wifiConnected = val; return this; }
            public Builder hotspotActive(boolean val) { this.hotspotActive = val; return this; }
            public Builder usbTunnelReady(boolean val) { this.usbTunnelReady = val; return this; }
            public Builder desktopPaired(boolean val) { this.desktopPaired = val; return this; }
            public Builder desktopOnline(boolean val) { this.desktopOnline = val; return this; }
            public Builder desktopName(String val) { this.desktopName = val; return this; }
            public Builder discoveredLanUrl(String val) { this.discoveredLanUrl = val; return this; }
            public Builder remoteChannelConfigured(boolean val) { this.remoteChannelConfigured = val; return this; }
            public Builder remoteChannelLabel(String val) { this.remoteChannelLabel = val; return this; }
            public Builder localModelConfigured(boolean val) { this.localModelConfigured = val; return this; }
            public Builder bgDisplayReady(boolean val) { this.bgDisplayReady = val; return this; }
            public Builder overlayPermGranted(boolean val) { this.overlayPermGranted = val; return this; }
            public Builder notifPermGranted(boolean val) { this.notifPermGranted = val; return this; }
            public Builder devOptionsEnabled(boolean val) { this.devOptionsEnabled = val; return this; }
            public Builder usageStatsPermGranted(boolean val) { this.usageStatsPermGranted = val; return this; }
            public Builder precomputedPairCode(String val) { this.precomputedPairCode = val; return this; }

            public RawInputs build() {
                return new RawInputs(
                        wifiConnected,
                        hotspotActive,
                        usbTunnelReady,
                        desktopPaired,
                        desktopOnline,
                        desktopName,
                        discoveredLanUrl,
                        remoteChannelConfigured,
                        remoteChannelLabel,
                        localModelConfigured,
                        bgDisplayReady,
                        overlayPermGranted,
                        notifPermGranted,
                        devOptionsEnabled,
                        usageStatsPermGranted,
                        precomputedPairCode
                );
            }
        }
    }

    public static final class Snapshot {
        // ---- 物理事实字段 ----
        public final boolean wifiConnected;
        public final boolean hotspotActive;
        public final boolean usbTunnelReady;
        public final boolean desktopPaired;
        public final boolean desktopOnline;
        public final String desktopName;
        public final String discoveredLanUrl;
        public final boolean remoteChannelConfigured;
        public final String remoteChannelLabel;
        public final boolean localModelConfigured;
        public final boolean bgDisplayReady;
        public final boolean overlayPermGranted;
        public final boolean notifPermGranted;
        public final boolean devOptionsEnabled;
        public final boolean usageStatsPermGranted;
        public final String precomputedPairCode;

        // ---- 派生能力门控字段 ----
        public final CapabilityGate lanDirectGate;
        public final CapabilityGate remoteChannelGate;
        public final CapabilityGate bgRelayGate;
        public final CapabilityGate overlayBallGate;
        public final CapabilityGate autoStealthGate;
        public final CapabilityGate wirelessPairLaunchGate;
        public final WirelessPairBlocker wirelessPairBlocker;
        public final boolean preferRemotePrimary;
        public final boolean hasAnyBrain;
        public final String topPillText;
        public final String topPillDotColorHex;
        public final boolean showTopPillBorder;
        public final String inputHintText;

        public Snapshot(
                RawInputs raw,
                CapabilityGate lanDirectGate,
                CapabilityGate remoteChannelGate,
                CapabilityGate bgRelayGate,
                CapabilityGate overlayBallGate,
                CapabilityGate autoStealthGate,
                CapabilityGate wirelessPairLaunchGate,
                WirelessPairBlocker wirelessPairBlocker,
                boolean preferRemotePrimary,
                boolean hasAnyBrain,
                String topPillText,
                String topPillDotColorHex,
                boolean showTopPillBorder,
                String inputHintText
        ) {
            this.wifiConnected = raw.wifiConnected;
            this.hotspotActive = raw.hotspotActive;
            this.usbTunnelReady = raw.usbTunnelReady;
            this.desktopPaired = raw.desktopPaired;
            this.desktopOnline = raw.desktopOnline;
            this.desktopName = raw.desktopName;
            this.discoveredLanUrl = raw.discoveredLanUrl;
            this.remoteChannelConfigured = raw.remoteChannelConfigured;
            this.remoteChannelLabel = raw.remoteChannelLabel;
            this.localModelConfigured = raw.localModelConfigured;
            this.bgDisplayReady = raw.bgDisplayReady;
            this.overlayPermGranted = raw.overlayPermGranted;
            this.notifPermGranted = raw.notifPermGranted;
            this.devOptionsEnabled = raw.devOptionsEnabled;
            this.usageStatsPermGranted = raw.usageStatsPermGranted;
            this.precomputedPairCode = raw.precomputedPairCode;

            this.lanDirectGate = lanDirectGate;
            this.remoteChannelGate = remoteChannelGate;
            this.bgRelayGate = bgRelayGate;
            this.overlayBallGate = overlayBallGate;
            this.autoStealthGate = autoStealthGate;
            this.wirelessPairLaunchGate = wirelessPairLaunchGate;
            this.wirelessPairBlocker = wirelessPairBlocker != null ? wirelessPairBlocker : WirelessPairBlocker.NONE;
            this.preferRemotePrimary = preferRemotePrimary;
            this.hasAnyBrain = hasAnyBrain;
            this.topPillText = topPillText;
            this.topPillDotColorHex = topPillDotColorHex != null ? topPillDotColorHex : "";
            this.showTopPillBorder = showTopPillBorder;
            this.inputHintText = inputHintText;
        }

        public int wirelessPairReadyStepsCount() {
            int count = 0;
            if (wifiConnected) count++;
            if (devOptionsEnabled) count++;
            if (notifPermGranted) count++;
            return count;
        }
    }

    private ConnectionStateEngine() {}

    /**
     * 纯函数求值入口：根据物理事实一次性推导出所有能力门控、排序策略、顶栏与输入栏诚实文案。
     */
    public static Snapshot evaluate(RawInputs rawInput) {
        RawInputs raw = rawInput != null ? rawInput : RawInputs.builder().build();

        // 1. 局域网/同网直连门控
        CapabilityGate lanDirectGate;
        if (raw.wifiConnected || raw.hotspotActive || raw.usbTunnelReady) {
            String lanReason = !raw.discoveredLanUrl.isEmpty() ? "已发现同网电脑" : "已就绪";
            lanDirectGate = CapabilityGate.ready(lanReason);
        } else {
            lanDirectGate = CapabilityGate.locked("当前未连 Wi-Fi，连上 Wi-Fi 后自动亮起", "去连 Wi-Fi");
        }

        // 2. 远程通道门控（永远 READY）
        CapabilityGate remoteChannelGate = raw.remoteChannelConfigured
                ? CapabilityGate.ready("已就绪，4G 在外可直接免密打开")
                : CapabilityGate.ready("贴入官方远程地址，4G 出门免服务器直连");

        // 3. 后台副屏中继门控
        CapabilityGate bgRelayGate = raw.bgDisplayReady
                ? CapabilityGate.ready("后台副屏已就绪，允许家里电脑安全回呼")
                : CapabilityGate.locked("激活后台副屏后解锁", "去激活");

        // 4. 悬浮球门控
        CapabilityGate overlayBallGate = raw.overlayPermGranted
                ? CapabilityGate.ready("悬浮球已授权，可随时开启贴边呼出")
                : CapabilityGate.locked("允许「显示在其他应用上层」后启用", "去开启");

        // 4.5 两级银行/游戏自动隐身门控（2 级自动隐身必须获 PACKAGE_USAGE_STATS 授权，未授权物理置灰）
        CapabilityGate autoStealthGate = raw.usageStatsPermGranted
                ? CapabilityGate.ready("已授权使用情况访问，进入银行或游戏时自动真隐身")
                : CapabilityGate.locked("授权「使用情况访问」后自动隐身（未授权时可点下方手动一键隐身）", "去开启");

        // 5. 纯手机无线调试配对 3 关前置门控（严格按序指出当前唯一缺失的第 1 关）
        CapabilityGate wirelessPairLaunchGate;
        WirelessPairBlocker blocker;
        if (raw.wifiConnected && raw.devOptionsEnabled && raw.notifPermGranted) {
            wirelessPairLaunchGate = CapabilityGate.ready("3 关前置全部就绪，可前往点出 6 位配对码");
            blocker = WirelessPairBlocker.NONE;
        } else if (!raw.wifiConnected) {
            wirelessPairLaunchGate = CapabilityGate.locked("先连任意 Wi-Fi 后自动亮起", "去连 Wi-Fi");
            blocker = WirelessPairBlocker.WIFI;
        } else if (!raw.devOptionsEnabled) {
            wirelessPairLaunchGate = CapabilityGate.locked(
                    "先在关于手机连点 7 次版本号开启开发者选项", "打开关于手机");
            blocker = WirelessPairBlocker.DEV_OPTIONS;
        } else {
            wirelessPairLaunchGate = CapabilityGate.locked("先允许通知权限后自动亮起", "允许通知权限");
            blocker = WirelessPairBlocker.NOTIFICATION;
        }

        // 6. 排序策略与大脑状态
        boolean preferRemotePrimary = !lanDirectGate.isReady();
        boolean hasAnyBrain = raw.desktopOnline || raw.remoteChannelConfigured || raw.localModelConfigured;

        // 7. 顶栏状态胶囊文案（单一真值优先级）
        String topPillText;
        String dotColorHex;
        boolean showBorder;
        if (raw.usbTunnelReady && raw.desktopOnline) {
            topPillText = "已连电脑 · 有线";
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (raw.desktopOnline) {
            topPillText = !raw.desktopName.isEmpty()
                    ? ("已连电脑 · " + raw.desktopName)
                    : "已连电脑 · 局域网";
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (!lanDirectGate.isReady() && raw.remoteChannelConfigured) {
            topPillText = "远程通道 · " + raw.remoteChannelLabel;
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (!raw.discoveredLanUrl.isEmpty() && lanDirectGate.isReady()) {
            topPillText = "发现电脑 · 点此连接";
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (raw.remoteChannelConfigured) {
            topPillText = "远程通道 · " + raw.remoteChannelLabel;
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (raw.localModelConfigured) {
            topPillText = "随身助理";
            dotColorHex = "";
            showBorder = false;
        } else {
            topPillText = "离线可用 · 点此连电脑";
            dotColorHex = "";
            showBorder = true;
        }

        // 8. 输入框前置诚实引导文案
        String inputHintText = hasAnyBrain ? INPUT_HINT_BRAIN_READY : INPUT_HINT_OFFLINE_BARE;

        return new Snapshot(
                raw,
                lanDirectGate,
                remoteChannelGate,
                bgRelayGate,
                overlayBallGate,
                autoStealthGate,
                wirelessPairLaunchGate,
                blocker,
                preferRemotePrimary,
                hasAnyBrain,
                topPillText,
                dotColorHex,
                showBorder,
                inputHintText
        );
    }

    /**
     * 运行态采集入口：统一从系统与配置中心抓取物理事实并生成不可变快照。
     */
    public static Snapshot capture(
            Context ctx,
            boolean desktopOnline,
            String discoveredLanUrl,
            String discoveredDesktopName
    ) {
        String cleanDiscoveredUrl = cleanText(discoveredLanUrl);
        String cleanDiscoveredName = cleanText(discoveredDesktopName);

        boolean wifiConnected = false;
        boolean hotspotActive = false;
        boolean usbTunnelReady = !ConfigManager.getEphemeralUsbHubUrl().isEmpty()
                || ConfigManager.isUsbLoopbackUrl(cleanDiscoveredUrl);
        boolean desktopPaired = false;
        String desktopName = cleanDiscoveredName;
        boolean remoteChannelConfigured = false;
        String remoteChannelLabel = RemoteWebChannelManager.DEFAULT_LABEL;
        boolean localModelConfigured = false;
        boolean bgDisplayReady = false;
        boolean overlayPermGranted = false;
        boolean notifPermGranted = false;
        boolean devOptionsEnabled = false;
        boolean usageStatsPermGranted = false;
        String precomputedPairCode = ConfigManager.ensurePrecomputedPairCode(ctx);

        if (ctx != null) {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            wifiConnected = WirelessAdbPairer.isWifiConnected(app);
            hotspotActive = ExoRemoteClient.isMobileHotspotActive(app);
            desktopPaired = ConfigManager.isExoPaired(app);
            if (desktopName.isEmpty()) {
                desktopName = ConfigManager.getDesktopName(app);
            }

            RemoteWebChannelManager.Config remoteCfg = RemoteWebChannelManager.loadConfig(app);
            if (remoteCfg != null) {
                remoteChannelConfigured = remoteCfg.hasValidUrl();
                remoteChannelLabel = remoteCfg.effectiveLabel();
            }

            localModelConfigured = hasLocalModelApiKey(app);
            bgDisplayReady = BgBrowserRelayController.isBgDisplayReady(app);
            overlayPermGranted = WirelessAdbPairer.canDrawOverlays(app);
            notifPermGranted = WirelessAdbPairer.hasNotificationPermission(app);
            devOptionsEnabled = WirelessAdbPairer.isDeveloperOptionsEnabled(app);
            usageStatsPermGranted = AutoStealthGuard.hasUsageStatsPermission(app);
        }

        RawInputs raw = new RawInputs(
                wifiConnected,
                hotspotActive,
                usbTunnelReady,
                desktopPaired,
                desktopOnline,
                desktopName,
                cleanDiscoveredUrl,
                remoteChannelConfigured,
                remoteChannelLabel,
                localModelConfigured,
                bgDisplayReady,
                overlayPermGranted,
                notifPermGranted,
                devOptionsEnabled,
                usageStatsPermGranted,
                precomputedPairCode
        );
        return evaluate(raw);
    }

    /**
     * 便捷运行态采集重载：自动沿用最近发现的同网电脑地址与已存电脑名。
     */
    public static Snapshot capture(Context ctx, boolean desktopOnline) {
        String discoveredUrl = desktopOnline ? "" : ExoRemoteClient.getLastDiscoveredHubUrl();
        String savedDesktopName = ctx != null ? ConfigManager.getDesktopName(ctx) : "";
        return capture(ctx, desktopOnline, discoveredUrl, savedDesktopName);
    }

    private static boolean hasLocalModelApiKey(Context ctx) {
        if (ctx == null) return false;
        try {
            if (!ModelProfileManager.getApiKeyForSlot(ctx, "primary").isEmpty()) {
                return true;
            }
            SharedPreferences sp = ConfigManager.prefs(ctx);
            if (sp != null && !sp.getString("helper_api_key", "").trim().isEmpty()) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static String cleanText(String raw) {
        if (raw == null) return "";
        return MonoIcons.stripColorEmoji(raw).trim();
    }

    private static String ensureNonEmptyPairCode(String rawCode) {
        if (rawCode != null) {
            String clean = rawCode.trim();
            if (clean.matches("^\\d{6}$")) {
                return clean;
            }
        }
        return String.valueOf(100000 + FALLBACK_CODE_RNG.nextInt(900000));
    }
}
