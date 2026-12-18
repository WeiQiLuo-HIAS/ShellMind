package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/**
 * ShellMind v4.2.0 单一物理状态真值、五态自动路由与能力门控引擎 (ConnectionStateEngine)：
 * 1. 五态严格自动路由优先级：USB_DIRECT > LAN_WIFI > REMOTE_TUNNEL > LOCAL_AI > OFFLINE；
 * 2. 彻底修复无 Wi-Fi 误锁死：USB 有线直连、个人热点局域网、4G/5G 远程加密直连均不受「未连 Wi-Fi」锁死；
 * 3. 顶栏状态胶囊严格去重（杜绝「远程通道 · 远程通道」重复拼接），支持多宿主目标清晰展示；
 * 4. 纯函数 evaluate(RawInputs) 100% 脱离 Android 框架，支持全场景纯 JVM 单测。
 */
public final class ConnectionStateEngine {

    public static final String INPUT_HINT_BRAIN_READY = "说点什么，或发张图…";
    public static final String INPUT_HINT_OFFLINE_BARE =
            "记取件码、整理文字或开开关（点顶部连电脑可问答）";

    private static final SecureRandom FALLBACK_CODE_RNG = new SecureRandom();

    public enum RouteTier {
        /** 1. USB 有线直连（最高优先级，插线即用，不受无 Wi-Fi 影响） */
        USB_DIRECT,
        /** 2. 局域网 Wi-Fi 或个人热点直连 */
        LAN_WIFI,
        /** 3. 远程加密直连引擎（Tailscale / IPv6 / Cloudflare 隧道，4G/5G 畅通） */
        REMOTE_TUNNEL,
        /** 4. 手机独立本地模型 */
        LOCAL_AI,
        /** 5. 纯离线快反 */
        OFFLINE
    }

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

        // v4.2.0 外骨骼引擎多主机 + 远程加密直连 + 多宿主选择真值字段
        public final boolean remoteEngineConfigured;
        public final boolean remoteEngineOnline;
        public final String activeHostName;
        public final String selectedAgentHostId;
        public final String selectedAgentHostLabel;
        public final int savedHostCount;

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
                    devOptionsEnabled, false, precomputedPairCode,
                    false, false, "", "", "", 0);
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
            this(wifiConnected, hotspotActive, usbTunnelReady, desktopPaired, desktopOnline,
                    desktopName, discoveredLanUrl, remoteChannelConfigured, remoteChannelLabel,
                    localModelConfigured, bgDisplayReady, overlayPermGranted, notifPermGranted,
                    devOptionsEnabled, usageStatsPermGranted, precomputedPairCode,
                    false, false, "", "", "", 0);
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
                String precomputedPairCode,
                boolean remoteEngineConfigured,
                boolean remoteEngineOnline,
                String activeHostName,
                String selectedAgentHostId,
                String selectedAgentHostLabel,
                int savedHostCount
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
            this.remoteEngineConfigured = remoteEngineConfigured;
            this.remoteEngineOnline = remoteEngineOnline;
            this.activeHostName = cleanText(activeHostName);
            this.selectedAgentHostId = cleanText(selectedAgentHostId);
            this.selectedAgentHostLabel = cleanText(selectedAgentHostLabel);
            this.savedHostCount = Math.max(0, savedHostCount);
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
            private boolean remoteEngineConfigured;
            private boolean remoteEngineOnline;
            private String activeHostName = "";
            private String selectedAgentHostId = "";
            private String selectedAgentHostLabel = "";
            private int savedHostCount;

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
            public Builder remoteEngineConfigured(boolean val) { this.remoteEngineConfigured = val; return this; }
            public Builder remoteEngineOnline(boolean val) { this.remoteEngineOnline = val; return this; }
            public Builder activeHostName(String val) { this.activeHostName = val; return this; }
            public Builder selectedAgentHostId(String val) { this.selectedAgentHostId = val; return this; }
            public Builder selectedAgentHostLabel(String val) { this.selectedAgentHostLabel = val; return this; }
            public Builder savedHostCount(int val) { this.savedHostCount = val; return this; }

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
                        precomputedPairCode,
                        remoteEngineConfigured,
                        remoteEngineOnline,
                        activeHostName,
                        selectedAgentHostId,
                        selectedAgentHostLabel,
                        savedHostCount
                );
            }
        }
    }

    public static final class Snapshot {
        // ---- 物理事实字段 ----
        public final boolean wifiConnected;
        public final boolean hotspotActive;
        public final boolean lanCapable;
        public final boolean usbTunnelReady;
        public final boolean desktopPaired;
        public final boolean desktopOnline;
        public final String desktopName;
        public final String discoveredLanUrl;
        public final boolean remoteChannelConfigured;
        public final String remoteChannelLabel;
        public final boolean remoteEngineConfigured;
        public final boolean remoteEngineOnline;
        public final String activeHostName;
        public final String selectedAgentHostId;
        public final String selectedAgentHostLabel;
        public final int savedHostCount;
        public final boolean localModelConfigured;
        public final boolean bgDisplayReady;
        public final boolean overlayPermGranted;
        public final boolean notifPermGranted;
        public final boolean devOptionsEnabled;
        public final boolean usageStatsPermGranted;
        public final String precomputedPairCode;

        // ---- 派生路由与能力门控字段 ----
        public final RouteTier activeRouteTier;
        public final String engineChannelLabel;
        public final CapabilityGate usbDirectGate;
        public final CapabilityGate lanDirectGate;
        public final CapabilityGate lanPairingGate;
        public final CapabilityGate remoteEngineGate;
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
                boolean lanCapable,
                RouteTier activeRouteTier,
                String engineChannelLabel,
                CapabilityGate usbDirectGate,
                CapabilityGate lanDirectGate,
                CapabilityGate lanPairingGate,
                CapabilityGate remoteEngineGate,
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
            this.lanCapable = lanCapable;
            this.usbTunnelReady = raw.usbTunnelReady;
            this.desktopPaired = raw.desktopPaired;
            this.desktopOnline = raw.desktopOnline;
            this.desktopName = raw.desktopName;
            this.discoveredLanUrl = raw.discoveredLanUrl;
            this.remoteChannelConfigured = raw.remoteChannelConfigured;
            this.remoteChannelLabel = raw.remoteChannelLabel;
            this.remoteEngineConfigured = raw.remoteEngineConfigured;
            this.remoteEngineOnline = raw.remoteEngineOnline;
            this.activeHostName = raw.activeHostName;
            this.selectedAgentHostId = raw.selectedAgentHostId;
            this.selectedAgentHostLabel = raw.selectedAgentHostLabel;
            this.savedHostCount = raw.savedHostCount;
            this.localModelConfigured = raw.localModelConfigured;
            this.bgDisplayReady = raw.bgDisplayReady;
            this.overlayPermGranted = raw.overlayPermGranted;
            this.notifPermGranted = raw.notifPermGranted;
            this.devOptionsEnabled = raw.devOptionsEnabled;
            this.usageStatsPermGranted = raw.usageStatsPermGranted;
            this.precomputedPairCode = raw.precomputedPairCode;

            this.activeRouteTier = activeRouteTier != null ? activeRouteTier : RouteTier.OFFLINE;
            this.engineChannelLabel = engineChannelLabel != null ? engineChannelLabel : "";
            this.usbDirectGate = usbDirectGate;
            this.lanDirectGate = lanDirectGate;
            this.lanPairingGate = lanPairingGate;
            this.remoteEngineGate = remoteEngineGate;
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

        public boolean isEngineConnected() {
            return desktopOnline || remoteEngineOnline;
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
     * 拼接顶栏两段短文案并严格去重（杜绝「远程通道 · 远程通道」重复显示）。
     */
    public static String formatDedupedPill(String primary, String secondary) {
        String a = cleanText(primary);
        String b = cleanText(secondary);
        if (a.isEmpty()) return b;
        if (b.isEmpty() || a.equalsIgnoreCase(b)) return a;
        return a + " · " + b;
    }

    /**
     * 纯函数求值入口：根据物理事实一次性推导出五态自动路由、全部能力门控、顶栏与输入栏诚实文案。
     */
    public static Snapshot evaluate(RawInputs rawInput) {
        RawInputs raw = rawInput != null ? rawInput : RawInputs.builder().build();

        // 0. 局域网能力判定：Wi-Fi 或 个人热点开启 均视为同网局域网就绪！
        boolean lanCapable = raw.wifiConnected || raw.hotspotActive;
        boolean hotspotOnlyLan = raw.hotspotActive && !raw.wifiConnected;

        // 1. USB 有线直连门控（完全独立于 Wi-Fi 状态）
        CapabilityGate usbDirectGate = raw.usbTunnelReady
                ? CapabilityGate.ready("已检测到 USB 有线直连，无需 Wi-Fi")
                : CapabilityGate.locked("插上数据线并开启端口转发后自动亮起", "");

        // 2. 局域网/热点/有线直连门控（插 USB 或开热点均不锁死！）
        CapabilityGate lanDirectGate;
        if (raw.usbTunnelReady) {
            lanDirectGate = CapabilityGate.ready("已检测到 USB 有线直连");
        } else if (hotspotOnlyLan) {
            String hsReason = !raw.discoveredLanUrl.isEmpty()
                    ? "个人热点已发现电脑"
                    : "个人热点局域网已就绪";
            lanDirectGate = CapabilityGate.ready(hsReason);
        } else if (raw.wifiConnected) {
            String lanReason = !raw.discoveredLanUrl.isEmpty() ? "已发现同网电脑" : "已就绪";
            lanDirectGate = CapabilityGate.ready(lanReason);
        } else {
            lanDirectGate = CapabilityGate.locked("当前未连 Wi-Fi，连上 Wi-Fi 后自动亮起", "去连 Wi-Fi");
        }

        // 2.5 同局域网快速配对门控（明确说明不影响 USB 与远程直连）
        CapabilityGate lanPairingGate;
        if (hotspotOnlyLan) {
            lanPairingGate = CapabilityGate.ready("个人热点局域网已就绪");
        } else if (raw.wifiConnected) {
            lanPairingGate = CapabilityGate.ready(!raw.discoveredLanUrl.isEmpty() ? "已发现同网电脑" : "同局域网已就绪");
        } else {
            lanPairingGate = CapabilityGate.locked("需连 Wi-Fi · 不影响 USB 与远程直连", "去连 Wi-Fi");
        }

        // 3. 外骨骼远程加密直连门控（4G/5G/Wi-Fi 全场景永远 READY，绝不受无 Wi-Fi 锁死）
        CapabilityGate remoteEngineGate = (raw.remoteEngineOnline || raw.remoteEngineConfigured)
                ? CapabilityGate.ready(raw.remoteEngineOnline
                        ? "远程加密直连在线，4G/5G 原生对话可用"
                        : "已配置远程加密地址，4G/5G 下可直接连接")
                : CapabilityGate.ready("支持 4G/5G 远程加密直连，不依赖 Wi-Fi");

        // 3.5 旧版远程网页书签通道兼容门控（保留兼容以不破坏既有单测）
        CapabilityGate remoteChannelGate = raw.remoteChannelConfigured
                ? CapabilityGate.ready("已就绪，4G 在外可直接免密打开")
                : CapabilityGate.ready("贴入官方远程地址，4G 出门免服务器直连");

        // 4. 后台副屏中继门控
        CapabilityGate bgRelayGate = raw.bgDisplayReady
                ? CapabilityGate.ready("后台副屏已就绪，允许家里电脑安全回呼")
                : CapabilityGate.locked("激活后台副屏后解锁", "去激活");

        // 5. 悬浮球门控
        CapabilityGate overlayBallGate = raw.overlayPermGranted
                ? CapabilityGate.ready("悬浮球已授权，可随时开启贴边呼出")
                : CapabilityGate.locked("允许「显示在其他应用上层」后启用", "去开启");

        // 5.5 两级银行/游戏自动隐身门控
        CapabilityGate autoStealthGate = raw.usageStatsPermGranted
                ? CapabilityGate.ready("已授权使用情况访问，进入银行或游戏时自动真隐身")
                : CapabilityGate.locked("授权「使用情况访问」后自动隐身（未授权时可点下方手动一键隐身）", "去开启");

        // 6. 纯手机无线调试配对 3 关前置门控（系统无线调试确实要求 Wi-Fi）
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

        // 7. 严格五态自动路由优先级：USB_DIRECT > LAN_WIFI > REMOTE_TUNNEL > LOCAL_AI > OFFLINE
        RouteTier routeTier;
        String channelLabel;
        if (raw.usbTunnelReady) {
            routeTier = RouteTier.USB_DIRECT;
            channelLabel = "USB 有线";
        } else if (raw.desktopOnline && lanCapable) {
            routeTier = RouteTier.LAN_WIFI;
            channelLabel = hotspotOnlyLan ? "热点直连" : "局域网直连";
        } else if (raw.desktopOnline && !raw.remoteEngineOnline && !raw.remoteEngineConfigured) {
            routeTier = RouteTier.LAN_WIFI;
            channelLabel = "局域网直连";
        } else if (raw.remoteEngineOnline || raw.remoteEngineConfigured) {
            routeTier = RouteTier.REMOTE_TUNNEL;
            channelLabel = "远程加密直连";
        } else if (lanCapable && !raw.discoveredLanUrl.isEmpty()) {
            routeTier = RouteTier.LAN_WIFI;
            channelLabel = hotspotOnlyLan ? "热点局域网" : "局域网";
        } else if (raw.localModelConfigured) {
            routeTier = RouteTier.LOCAL_AI;
            channelLabel = "本机模型";
        } else {
            routeTier = RouteTier.OFFLINE;
            channelLabel = "纯离线";
        }

        boolean preferRemotePrimary = !lanDirectGate.isReady();
        boolean hasAnyBrain = raw.desktopOnline
                || raw.remoteEngineOnline
                || raw.remoteEngineConfigured
                || raw.remoteChannelConfigured
                || raw.localModelConfigured;

        // 8. 顶栏状态胶囊文案（严格单一真值优先级 + 防重复拼接）
        String topPillText;
        String dotColorHex;
        boolean showBorder;
        String agentLabel = raw.selectedAgentHostLabel;

        if (raw.usbTunnelReady && (raw.desktopOnline || raw.remoteEngineOnline)) {
            topPillText = !agentLabel.isEmpty()
                    ? formatDedupedPill("USB 直连", agentLabel)
                    : "已连电脑 · 有线";
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (raw.desktopOnline && hotspotOnlyLan) {
            String tail = !agentLabel.isEmpty()
                    ? agentLabel
                    : (!raw.desktopName.isEmpty() ? raw.desktopName : "已连接");
            topPillText = formatDedupedPill("热点直连", tail);
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (raw.desktopOnline) {
            if (!agentLabel.isEmpty()) {
                topPillText = formatDedupedPill("已连电脑", agentLabel);
            } else {
                topPillText = !raw.desktopName.isEmpty()
                        ? formatDedupedPill("已连电脑", raw.desktopName)
                        : "已连电脑 · 局域网";
            }
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (raw.remoteEngineOnline) {
            String tail = !agentLabel.isEmpty()
                    ? agentLabel
                    : (!raw.activeHostName.isEmpty() ? raw.activeHostName : "远程加密");
            topPillText = formatDedupedPill("已连电脑", tail);
            dotColorHex = ThemeManager.SEMANTIC_GREEN;
            showBorder = true;
        } else if (raw.usbTunnelReady) {
            topPillText = "USB 已就绪 · 点此连接";
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (!raw.discoveredLanUrl.isEmpty() && lanDirectGate.isReady()) {
            topPillText = hotspotOnlyLan ? "热点发现电脑 · 点此连接" : "发现电脑 · 点此连接";
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (raw.remoteEngineConfigured) {
            String hostTail = !raw.activeHostName.isEmpty() ? raw.activeHostName : "点此连接";
            topPillText = formatDedupedPill("远程引擎", hostTail);
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (!lanDirectGate.isReady() && raw.remoteChannelConfigured) {
            topPillText = formatDedupedPill("远程通道", raw.remoteChannelLabel);
            dotColorHex = ThemeManager.SEMANTIC_AMBER;
            showBorder = true;
        } else if (raw.remoteChannelConfigured) {
            topPillText = formatDedupedPill("远程通道", raw.remoteChannelLabel);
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

        String inputHintText = hasAnyBrain ? INPUT_HINT_BRAIN_READY : INPUT_HINT_OFFLINE_BARE;

        return new Snapshot(
                raw,
                lanCapable,
                routeTier,
                channelLabel,
                usbDirectGate,
                lanDirectGate,
                lanPairingGate,
                remoteEngineGate,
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
     * 运行态采集入口：统一从系统、多主机档案库与探活真值抓取物理事实并生成不可变快照。
     */
    public static Snapshot capture(
            Context ctx,
            boolean desktopOnline,
            String discoveredLanUrl,
            String discoveredDesktopName
    ) {
        return capture(ctx, desktopOnline, false, discoveredLanUrl, discoveredDesktopName);
    }

    public static Snapshot capture(
            Context ctx,
            boolean desktopOnline,
            boolean remoteEngineOnline,
            String discoveredLanUrl,
            String discoveredDesktopName
    ) {
        String cleanDiscoveredUrl = cleanText(discoveredLanUrl);
        String cleanDiscoveredName = cleanText(discoveredDesktopName);

        boolean wifiConnected = false;
        boolean hotspotActive = false;
        boolean usbTunnelReady = !ConfigManager.getEphemeralUsbHubUrl().isEmpty()
                || ConfigManager.isUsbLoopbackUrl(cleanDiscoveredUrl)
                || ExoRemoteClient.isUsbDirectDetected();
        boolean desktopPaired = false;
        String desktopName = cleanDiscoveredName;
        boolean remoteChannelConfigured = false;
        String remoteChannelLabel = RemoteWebChannelManager.DEFAULT_LABEL;
        boolean remoteEngineConfigured = false;
        String activeHostName = "";
        String selectedAgentHostId = "";
        String selectedAgentHostLabel = "";
        int savedHostCount = 0;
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

            java.util.List<ExoHostProfileStore.HostProfile> hosts = ExoHostProfileStore.listHosts(app);
            savedHostCount = hosts.size();
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
            if (activeHost != null) {
                activeHostName = activeHost.hostName;
                if (desktopName.isEmpty()) desktopName = activeHost.hostName;
                remoteEngineConfigured = activeHost.hasRemoteEngine();
                if (activeHost.hasToken() || activeHost.hasAnyEndpoint()) {
                    desktopPaired = true;
                }
                if (desktopOnline || remoteEngineOnline) {
                    selectedAgentHostId = activeHost.selectedAgentHostId;
                    selectedAgentHostLabel = activeHost.selectedAgentHostName;
                }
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
                precomputedPairCode,
                remoteEngineConfigured,
                remoteEngineOnline,
                activeHostName,
                selectedAgentHostId,
                selectedAgentHostLabel,
                savedHostCount
        );
        return evaluate(raw);
    }

    /**
     * 便捷运行态采集重载：自动沿用最近发现的同网电脑地址与已存电脑名。
     */
    public static Snapshot capture(Context ctx, boolean desktopOnline) {
        String discoveredUrl = desktopOnline ? "" : ExoRemoteClient.getLastDiscoveredHubUrl();
        String savedDesktopName = ctx != null ? ConfigManager.getDesktopName(ctx) : "";
        return capture(ctx, desktopOnline, false, discoveredUrl, savedDesktopName);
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
