package io.github.shellmind;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import org.json.JSONObject;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * ShellMind 手机端连接韧性与极端工况核心引擎 (ExoConnectionResilienceEngine)：
 * 1. 受控 Happy Eyeballs 并发竞速（给 LAN 极短领先窗口如 300ms，未通立即并发远程/公网中转，
 *    谁先通过本配对电脑 E2EE 加密验签只读探测就立刻切换并取消其余在途探测）；
 * 2. 严格配对验签拒绝假在线（Captive Portal 200 HTML / 302 重定向 / 通用明文 200 JSON / 同 IP 错电脑一律拒收）；
 * 3. 单调递增 attemptGeneration 乱序防回跳（过期代次迟到探测结果一律丢弃）；
 * 4. 诚实三段连接状态（已配置 / 最近可达 / 已连到配对电脑）及独立时间戳；
 * 5. 按当前 Wi-Fi（SSID/BSSID 或系统网络句柄）的短周期 LAN 熔断（连续 2 次失败熔断 3 分钟或直至切网）；
 * 6. 仅在系统有可用网络时计时的 10 秒诊断提示状态机与 4 跳精准人话故障诊断（严禁触碰系统代理或防火墙）。
 */
public final class ExoConnectionResilienceEngine {

    public static final long DEFAULT_LAN_HEAD_START_MS = 300L;
    public static final long DEFAULT_PROBE_BUDGET_MS = 6_000L;
    public static final int DEFAULT_LAN_FAILURE_THRESHOLD = 2;
    public static final long DEFAULT_LAN_CIRCUIT_OPEN_MS = 180_000L; // 3 分钟
    public static final long UNREACHABLE_NOTICE_THRESHOLD_MS = 10_000L; // 10 秒
    public static final long VERIFIED_CHANNEL_CACHE_TTL_MS = 180_000L; // 同网络获胜通道首跳缓存有效期 3 分钟

    private ExoConnectionResilienceEngine() {}

    // ==================== 1. 诚实三段连接状态模型 ====================

    public enum ConnectionStage {
        /** 尚未配置配对电脑 */
        UNCONFIGURED("未配对电脑"),
        /** 已配置配对电脑，但尚未完成本轮或近期实测验签 */
        CONFIGURED("已配置"),
        /** 最近曾通过配对验签可达，但当前尚未完成实时验签（绝不伪装在线） */
        RECENTLY_REACHABLE("最近可达"),
        /** 本代次已通过本配对电脑 E2EE 验签，确认实时在线 */
        VERIFIED_PAIRED_ONLINE("已连到配对电脑");

        public final String displayLabel;

        ConnectionStage(String displayLabel) {
            this.displayLabel = displayLabel;
        }
    }

    public static final class ConnectionTruthSnapshot {
        public final ConnectionStage stage;
        public final String hostId;
        public final String channel;
        public final String endpoint;
        public final long configuredAtMs;
        public final long lastRecentlyReachableAtMs;
        public final long verifiedOnlineAtMs;
        public final long generation;

        public ConnectionTruthSnapshot(
                ConnectionStage stage,
                String hostId,
                String channel,
                String endpoint,
                long configuredAtMs,
                long lastRecentlyReachableAtMs,
                long verifiedOnlineAtMs,
                long generation
        ) {
            this.stage = stage != null ? stage : ConnectionStage.UNCONFIGURED;
            this.hostId = safe(hostId);
            this.channel = safe(channel);
            this.endpoint = safe(endpoint);
            this.configuredAtMs = Math.max(0L, configuredAtMs);
            this.lastRecentlyReachableAtMs = Math.max(0L, lastRecentlyReachableAtMs);
            this.verifiedOnlineAtMs = Math.max(0L, verifiedOnlineAtMs);
            this.generation = Math.max(0L, generation);
        }

        public boolean isVerifiedPairedOnline() {
            return stage == ConnectionStage.VERIFIED_PAIRED_ONLINE && verifiedOnlineAtMs > 0L;
        }

        public static ConnectionTruthSnapshot resolveHonestStage(
                boolean hasConfiguredHost,
                String hostId,
                long configuredAtMs,
                long lastRecentlyReachableAtMs,
                boolean verifiedPairedOnlineNow,
                long verifiedOnlineAtMs,
                String channel,
                String endpoint,
                long generation
        ) {
            if (!hasConfiguredHost) {
                return new ConnectionTruthSnapshot(
                        ConnectionStage.UNCONFIGURED, "", ExoHostProfileStore.CHANNEL_OFFLINE, "",
                        0L, 0L, 0L, generation);
            }
            if (verifiedPairedOnlineNow && verifiedOnlineAtMs > 0L) {
                long recentMs = Math.max(lastRecentlyReachableAtMs, verifiedOnlineAtMs);
                return new ConnectionTruthSnapshot(
                        ConnectionStage.VERIFIED_PAIRED_ONLINE, hostId, channel, endpoint,
                        configuredAtMs, recentMs, verifiedOnlineAtMs, generation);
            }
            if (lastRecentlyReachableAtMs > 0L) {
                return new ConnectionTruthSnapshot(
                        ConnectionStage.RECENTLY_REACHABLE, hostId, channel, endpoint,
                        configuredAtMs, lastRecentlyReachableAtMs, 0L, generation);
            }
            return new ConnectionTruthSnapshot(
                    ConnectionStage.CONFIGURED, hostId, ExoHostProfileStore.CHANNEL_OFFLINE, "",
                    configuredAtMs, 0L, 0L, generation);
        }
    }

    // ==================== 2. 探测失败细粒度分类与配对验签校验 ====================

    public enum ProbeFailureKind {
        NONE,
        NO_NETWORK,
        CAPTIVE_PORTAL,
        UNVERIFIED_PLAIN_RESPONSE,
        WRONG_HOST_IDENTITY,
        AUTH_KEY_MISMATCH,
        CLOCK_SKEW,
        LAN_TIMEOUT_OR_REFUSED,
        REMOTE_UNREACHABLE,
        CANCELLED
    }

    public static final class CandidateEndpoint {
        public final String url;
        public final String channel; // USB | LAN | REMOTE
        public final boolean preferE2ee;
        public final boolean isFrp;

        public CandidateEndpoint(String url, String channel, boolean preferE2ee, boolean isFrp) {
            this.url = safe(url);
            this.channel = safe(channel);
            this.preferE2ee = preferE2ee;
            this.isFrp = isFrp;
        }
    }

    public static final class ProbeOutcome {
        public final CandidateEndpoint candidate;
        public final boolean verifiedOnline;
        public final int httpStatus;
        public final boolean encrypted;
        public final String verifiedHostId;
        public final String verifiedKeyId;
        public final JSONObject payload;
        public final ProbeFailureKind failureKind;
        public final String errorDetail;
        public final long elapsedMs;

        public ProbeOutcome(
                CandidateEndpoint candidate,
                boolean verifiedOnline,
                int httpStatus,
                boolean encrypted,
                String verifiedHostId,
                String verifiedKeyId,
                JSONObject payload,
                ProbeFailureKind failureKind,
                String errorDetail,
                long elapsedMs
        ) {
            this.candidate = candidate;
            this.verifiedOnline = verifiedOnline;
            this.httpStatus = httpStatus;
            this.encrypted = encrypted;
            this.verifiedHostId = safe(verifiedHostId);
            this.verifiedKeyId = safe(verifiedKeyId).toLowerCase(Locale.ROOT);
            this.payload = payload != null ? payload : new JSONObject();
            this.failureKind = failureKind != null ? failureKind : (verifiedOnline ? ProbeFailureKind.NONE : ProbeFailureKind.REMOTE_UNREACHABLE);
            this.errorDetail = safe(errorDetail);
            this.elapsedMs = Math.max(0L, elapsedMs);
        }

        public static ProbeOutcome verified(
                CandidateEndpoint candidate,
                int httpStatus,
                boolean encrypted,
                String verifiedHostId,
                String verifiedKeyId,
                JSONObject payload,
                long elapsedMs
        ) {
            return new ProbeOutcome(candidate, true, httpStatus, encrypted,
                    verifiedHostId, verifiedKeyId, payload, ProbeFailureKind.NONE, "", elapsedMs);
        }

        public static ProbeOutcome failed(
                CandidateEndpoint candidate,
                int httpStatus,
                boolean encrypted,
                ProbeFailureKind failureKind,
                String errorDetail,
                long elapsedMs
        ) {
            return new ProbeOutcome(candidate, false, httpStatus, encrypted,
                    "", "", new JSONObject(), failureKind, errorDetail, elapsedMs);
        }
    }

    /**
     * 检测 HTTP 响应是否为校园网/公共 Wi-Fi Captive Portal 劫持（3xx 重定向或 200 HTML 认证页）。
     */
    public static boolean looksLikeCaptivePortal(int httpCode, String contentType, String rawBody) {
        if (httpCode == 301 || httpCode == 302 || httpCode == 303 || httpCode == 307 || httpCode == 308 || httpCode == 511) {
            return true;
        }
        String ct = safe(contentType).toLowerCase(Locale.ROOT);
        if (ct.contains("text/html") || ct.contains("application/xhtml")) {
            return true;
        }
        String body = rawBody != null ? rawBody.trim() : "";
        if (body.isEmpty()) return false;
        String head = body.length() > 512 ? body.substring(0, 512).toLowerCase(Locale.ROOT) : body.toLowerCase(Locale.ROOT);
        return head.startsWith("<!doctype html")
                || head.startsWith("<html")
                || head.startsWith("<head")
                || head.startsWith("<script")
                || head.contains("<html")
                || head.contains("captive")
                || head.contains("portal")
                || head.contains("eportal")
                || head.contains("location.href");
    }

    /**
     * 严格校验单次只读探测结果：
     * 1. 若配置了 E2EE，必须为 encrypted==true（严禁把明文 200 HTML、通用明文 200 JSON 或无验签 /ping 当成在线）；
     * 2. 必须同时校验业务 ok==true，且响应内 hostId / keyId 与当前选中电脑严格一致，杜绝同 IP 另一台电脑冒充；
     * 3. 精准区分 401 keyId/密钥不匹配、400 clock skew、Captive Portal、网络超时拒绝等失败类别。
     */
    public static ProbeOutcome verifyStatusResponse(
            ExoHostProfileStore.HostProfile expectedHost,
            CandidateEndpoint candidate,
            ExoRemoteClient.EngineJsonResponse rawResp,
            String rawWireBody,
            String rawContentType,
            long elapsedMs
    ) {
        if (expectedHost == null || candidate == null) {
            return ProbeOutcome.failed(candidate, 0, false, ProbeFailureKind.REMOTE_UNREACHABLE, "missing_host", elapsedMs);
        }
        boolean requireE2ee = expectedHost.hasE2ee();
        if (rawResp == null) {
            ProbeFailureKind fk = ExoHostProfileStore.CHANNEL_LAN.equals(candidate.channel)
                    ? ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED
                    : ProbeFailureKind.REMOTE_UNREACHABLE;
            return ProbeOutcome.failed(candidate, 0, requireE2ee, fk, "null_response", elapsedMs);
        }

        String errLower = safe(rawResp.error).toLowerCase(Locale.ROOT);
        String dataErrLower = rawResp.data != null ? safe(rawResp.data.optString("error", "")).toLowerCase(Locale.ROOT) : "";
        String combinedErr = errLower + " " + dataErrLower;

        if (looksLikeCaptivePortal(rawResp.status, rawContentType, rawWireBody)) {
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                    ProbeFailureKind.CAPTIVE_PORTAL, "captive_portal_detected", elapsedMs);
        }

        if (combinedErr.contains("timestamp_out_of_window")
                || combinedErr.contains("clock_skew")
                || combinedErr.contains("clock skew")
                || (rawResp.status == 400 && (combinedErr.contains("timestamp") || combinedErr.contains("skew") || combinedErr.contains("time")))) {
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                    ProbeFailureKind.CLOCK_SKEW, !rawResp.error.isEmpty() ? rawResp.error : "clock_skew", elapsedMs);
        }

        if (rawResp.status == 401 || rawResp.status == 403
                || combinedErr.contains("unauthorized")
                || combinedErr.contains("keyid")
                || combinedErr.contains("key_id")
                || combinedErr.contains("e2ee_decrypt_failed")
                || combinedErr.contains("invalid_key")) {
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                    ProbeFailureKind.AUTH_KEY_MISMATCH, !rawResp.error.isEmpty() ? rawResp.error : "auth_key_mismatch", elapsedMs);
        }

        if (!rawResp.ok) {
            if (combinedErr.contains("e2ee_malformed") || combinedErr.contains("e2ee_empty") || combinedErr.contains("e2ee_unsupported")) {
                return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                        ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE, rawResp.error, elapsedMs);
            }
            ProbeFailureKind fk = ExoHostProfileStore.CHANNEL_LAN.equals(candidate.channel)
                    ? ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED
                    : ProbeFailureKind.REMOTE_UNREACHABLE;
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted, fk,
                    !rawResp.error.isEmpty() ? rawResp.error : ("http_" + rawResp.status), elapsedMs);
        }

        // 硬性反假在线门禁 1：配置了 E2EE 的主机绝不接受任何明文响应！
        if (requireE2ee && !rawResp.encrypted) {
            return ProbeOutcome.failed(candidate, rawResp.status, false,
                    ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE, "plaintext_response_rejected_for_e2ee_host", elapsedMs);
        }

        JSONObject d = rawResp.data;
        if (d == null || !d.optBoolean("ok", false)) {
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                    ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE, "missing_ok_flag", elapsedMs);
        }

        // 硬性反假在线门禁 2：核对 hostId 与 keyId，拒绝通用 200 JSON 与同 IP 另一台电脑！
        String respHostId = safe(d.optString("hostId", ""));
        String respKeyId = safe(d.optString("keyId", "")).toLowerCase(Locale.ROOT);
        boolean enforceHostId = isStrictHostId(expectedHost.hostId);

        if (enforceHostId) {
            if (respHostId.isEmpty()) {
                return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                        ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE, "missing_host_id", elapsedMs);
            }
            if (!expectedHost.hostId.equals(respHostId)) {
                return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                        ProbeFailureKind.WRONG_HOST_IDENTITY,
                        "host_id_mismatch:expected=" + expectedHost.hostId + ",actual=" + respHostId,
                        elapsedMs);
            }
        }

        if (requireE2ee && !respKeyId.isEmpty() && !expectedHost.keyId.equalsIgnoreCase(respKeyId)) {
            return ProbeOutcome.failed(candidate, rawResp.status, rawResp.encrypted,
                    ProbeFailureKind.AUTH_KEY_MISMATCH,
                    "key_id_mismatch:expected=" + expectedHost.keyId + ",actual=" + respKeyId,
                    elapsedMs);
        }

        return ProbeOutcome.verified(
                candidate,
                rawResp.status,
                rawResp.encrypted,
                !respHostId.isEmpty() ? respHostId : expectedHost.hostId,
                !respKeyId.isEmpty() ? respKeyId : expectedHost.keyId,
                d,
                elapsedMs
        );
    }

    private static boolean isStrictHostId(String hostId) {
        String id = safe(hostId).toLowerCase(Locale.ROOT);
        return !id.isEmpty() && !"legacy-default".equals(id) && !"usb-direct".equals(id);
    }

    // ==================== 3. 按 Wi-Fi / 网络句柄短周期 LAN 熔断器 ====================

    public static final class LanCircuitBreaker {
        private static final class Entry {
            int consecutiveFailures;
            long openUntilMs;
            String lastReason = "";
        }

        private final int failureThreshold;
        private final long openDurationMs;
        private final Map<String, Entry> entries = new ConcurrentHashMap<>();
        private volatile String lastObservedNetworkKey = "";

        public LanCircuitBreaker() {
            this(DEFAULT_LAN_FAILURE_THRESHOLD, DEFAULT_LAN_CIRCUIT_OPEN_MS);
        }

        public LanCircuitBreaker(int failureThreshold, long openDurationMs) {
            this.failureThreshold = Math.max(1, failureThreshold);
            this.openDurationMs = Math.max(1_000L, openDurationMs);
        }

        /** 网络切换通知：清理旧网络的过期记录并确保新网络无残留熔断，立即可重新发起 UDP 8956 / LAN 发现。 */
        public synchronized void onNetworkChanged(String newNetworkKey) {
            String key = normalizeNetworkKey(newNetworkKey);
            if (!key.equals(lastObservedNetworkKey)) {
                if (!lastObservedNetworkKey.isEmpty()) {
                    entries.remove(lastObservedNetworkKey);
                }
                if (!key.isEmpty()) {
                    entries.remove(key);
                }
                lastObservedNetworkKey = key;
            }
        }

        /** 手动重探或网络恢复时立即解除指定网络的 LAN 3 分钟熔断。 */
        public synchronized void resetNetwork(String networkKey) {
            String key = normalizeNetworkKey(networkKey);
            if (!key.isEmpty()) {
                entries.remove(key);
            }
        }

        public synchronized boolean isOpen(String networkKey, long nowMs) {
            String key = normalizeNetworkKey(networkKey);
            if (key.isEmpty()) return false;
            if (!lastObservedNetworkKey.isEmpty() && !key.equals(lastObservedNetworkKey)) {
                // 网络已发生变化：自动失效旧网熔断
                entries.remove(lastObservedNetworkKey);
                lastObservedNetworkKey = key;
            } else if (lastObservedNetworkKey.isEmpty()) {
                lastObservedNetworkKey = key;
            }
            Entry e = entries.get(key);
            if (e == null) return false;
            if (e.openUntilMs <= 0L) return false;
            if (nowMs >= e.openUntilMs) {
                // 短周期已过，自动恢复闭合态供重新探测
                e.openUntilMs = 0L;
                e.consecutiveFailures = 0;
                return false;
            }
            return true;
        }

        public synchronized boolean recordLanFailure(String networkKey, long nowMs, String reason) {
            String key = normalizeNetworkKey(networkKey);
            if (key.isEmpty()) return false;
            onNetworkChanged(key);
            Entry e = entries.computeIfAbsent(key, k -> new Entry());
            e.consecutiveFailures++;
            e.lastReason = safe(reason);
            if (e.consecutiveFailures >= failureThreshold) {
                e.openUntilMs = nowMs + openDurationMs;
                return true;
            }
            return false;
        }

        public synchronized void recordLanSuccess(String networkKey) {
            String key = normalizeNetworkKey(networkKey);
            if (key.isEmpty()) return;
            onNetworkChanged(key);
            entries.remove(key);
        }

        public synchronized int getFailureCount(String networkKey) {
            Entry e = entries.get(normalizeNetworkKey(networkKey));
            return e != null ? e.consecutiveFailures : 0;
        }

        public synchronized long getRemainingOpenMs(String networkKey, long nowMs) {
            Entry e = entries.get(normalizeNetworkKey(networkKey));
            if (e == null || e.openUntilMs <= nowMs) return 0L;
            return e.openUntilMs - nowMs;
        }

        public synchronized void resetAll() {
            entries.clear();
            lastObservedNetworkKey = "";
        }

        private static String normalizeNetworkKey(String raw) {
            return raw != null ? raw.trim() : "";
        }
    }

    // ==================== 4. 4 跳精准人话诊断器 + 10 秒计时器 ====================

    public enum DiagnosticHop {
        NONE,
        HOP_1_NO_NETWORK_OR_PORTAL,
        HOP_2_LAN_ISOLATED_OR_PORT_CLOSED,
        HOP_3_REMOTE_RELAY_UNREACHABLE,
        HOP_4_AUTH_OR_CLOCK_SKEW
    }

    public static final class DiagnosticReport {
        public final DiagnosticHop hop;
        public final String headline;
        public final String detail;
        public final boolean autoSwitchedToRemote;

        public DiagnosticReport(DiagnosticHop hop, String headline, String detail, boolean autoSwitchedToRemote) {
            this.hop = hop != null ? hop : DiagnosticHop.NONE;
            this.headline = safe(headline);
            this.detail = safe(detail);
            this.autoSwitchedToRemote = autoSwitchedToRemote;
        }

        public static DiagnosticReport none() {
            return new DiagnosticReport(DiagnosticHop.NONE, "", "", false);
        }

        public boolean hasIssue() {
            return hop != DiagnosticHop.NONE && !headline.isEmpty();
        }
    }

    /**
     * 按实际失败的链路环节输出精准 4 跳大白话诊断（绝不给出笼统“连不上电脑”，绝不涉及代理/防火墙修改）。
     */
    public static DiagnosticReport diagnoseFailure(
            boolean networkAvailable,
            boolean wifiOrHotspotActive,
            boolean hostHasRemote,
            boolean lanCircuitOpen,
            List<ProbeOutcome> outcomes
    ) {
        if (!networkAvailable) {
            return new DiagnosticReport(
                    DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL,
                    "手机当前没有可用网络",
                    "手机当前无可用网络或处于飞行模式，请恢复 Wi-Fi 或移动网络后重试。",
                    false);
        }

        boolean sawPortal = false;
        boolean sawClockSkew = false;
        boolean sawWrongHost = false;
        boolean sawAuthMismatch = false;
        boolean sawLanFail = lanCircuitOpen;
        boolean sawRemoteFail = false;

        if (outcomes != null) {
            for (ProbeOutcome o : outcomes) {
                if (o == null) continue;
                if (o.verifiedOnline) {
                    if (sawLanFail && ExoHostProfileStore.CHANNEL_REMOTE.equals(o.candidate.channel)) {
                        return new DiagnosticReport(
                                DiagnosticHop.HOP_2_LAN_ISOLATED_OR_PORT_CLOSED,
                                "已自动切到远程中转连接电脑",
                                "当前 Wi-Fi 隔离了局域网设备，已自动切到远程中转继续连接电脑。",
                                true);
                    }
                    return DiagnosticReport.none();
                }
                switch (o.failureKind) {
                    case NO_NETWORK:
                        return new DiagnosticReport(
                                DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL,
                                "手机当前没有可用网络",
                                "手机当前无可用网络或处于飞行模式，请恢复网络后重试。",
                                false);
                    case CAPTIVE_PORTAL:
                        sawPortal = true;
                        break;
                    case CLOCK_SKEW:
                        sawClockSkew = true;
                        break;
                    case WRONG_HOST_IDENTITY:
                        sawWrongHost = true;
                        break;
                    case AUTH_KEY_MISMATCH:
                        sawAuthMismatch = true;
                        break;
                    case LAN_TIMEOUT_OR_REFUSED:
                        sawLanFail = true;
                        break;
                    case REMOTE_UNREACHABLE:
                        sawRemoteFail = true;
                        break;
                    case UNVERIFIED_PLAIN_RESPONSE:
                        if (o.candidate != null && ExoHostProfileStore.CHANNEL_LAN.equals(o.candidate.channel)) {
                            sawLanFail = true;
                        } else {
                            sawRemoteFail = true;
                        }
                        break;
                    default:
                        break;
                }
            }
        }

        // 第 4 跳（确定性安全/时间异常）优先告知，避免误导用户折腾网络
        if (sawClockSkew) {
            return new DiagnosticReport(
                    DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW,
                    "手机与电脑时间偏差过大",
                    "手机或电脑的系统时间偏差过大（400 clock skew），加密校验未通过，请开启自动校准时间后重试。",
                    false);
        }
        if (sawWrongHost) {
            return new DiagnosticReport(
                    DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW,
                    "电脑身份不匹配",
                    "当前响应的不是之前配对的那台电脑，已自动拦截。请确认选对了电脑，或在电脑外骨骼重新扫码配对。",
                    false);
        }
        if (sawAuthMismatch) {
            return new DiagnosticReport(
                    DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW,
                    "电脑配对密钥不匹配",
                    "电脑身份或密钥校验未通过（401 keyId），请在电脑外骨骼重新生成配对码并扫码配对。",
                    false);
        }

        // 第 1 跳：校园网 / 公共 Wi-Fi 认证页拦截
        if (sawPortal) {
            return new DiagnosticReport(
                    DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL,
                    "需先完成校园网或 Wi-Fi 认证",
                    "当前网络被网页认证页拦截，请先打开浏览器完成校园网登录认证，再回到应用连接电脑。",
                    false);
        }

        // 第 3 跳：远程中转 / 公网隧道未连通
        if (sawRemoteFail || (!wifiOrHotspotActive && hostHasRemote)) {
            String detail = sawLanFail
                    ? "当前 Wi-Fi 隔离了局域网，且远程中转暂未连通。请在电脑外骨骼检查公网中转状态是否在线。"
                    : "远程中转或公网隧道暂未连通，请在电脑外骨骼检查中转状态和电脑是否处于开机运行中。";
            return new DiagnosticReport(
                    DiagnosticHop.HOP_3_REMOTE_RELAY_UNREACHABLE,
                    "远程中转暂未连通电脑",
                    detail,
                    false);
        }

        // 第 2 跳：当前 Wi-Fi 隔离了局域网或电脑伴侣端口未开
        if (sawLanFail || wifiOrHotspotActive) {
            String detail = hostHasRemote
                    ? "当前 Wi-Fi 隔离了局域网设备或电脑伴侣端口未开，正在尝试通过远程中转连接。"
                    : "当前 Wi-Fi 可能隔离了局域网设备，或电脑伴侣端口未开启。请确认电脑外骨骼已打开，或配置远程中转。";
            return new DiagnosticReport(
                    DiagnosticHop.HOP_2_LAN_ISOLATED_OR_PORT_CLOSED,
                    "局域网暂不可达",
                    detail,
                    false);
        }

        return new DiagnosticReport(
                DiagnosticHop.HOP_3_REMOTE_RELAY_UNREACHABLE,
                "远程中转暂未连通电脑",
                "请在电脑外骨骼检查中转状态或确认电脑已开机运行。",
                false);
    }

    /**
     * 10 秒连不上诊断计时器：
     * 仅当系统实际有可用网络且已配置目标电脑未连上时累加计时；
     * 断网/飞行模式不累加 10 秒计时（切回有网后重算）；连上即重置清零。
     */
    public static final class DisconnectNoticeTimer {
        private final long thresholdMs;
        private long onlineDisconnectedSinceMs = 0L;
        private boolean noticeTriggered = false;
        private DiagnosticReport lastReport = DiagnosticReport.none();

        public DisconnectNoticeTimer() {
            this(UNREACHABLE_NOTICE_THRESHOLD_MS);
        }

        public DisconnectNoticeTimer(long thresholdMs) {
            this.thresholdMs = Math.max(1_000L, thresholdMs);
        }

        public synchronized DiagnosticReport evaluate(
                boolean hasConfiguredHost,
                boolean networkAvailable,
                boolean verifiedPairedOnline,
                long nowMs,
                DiagnosticReport latestFailureReport
        ) {
            if (!hasConfiguredHost || verifiedPairedOnline) {
                reset();
                return DiagnosticReport.none();
            }
            if (!networkAvailable) {
                // 无网时不累计 10 秒超时计时，直接诚实报告第 1 跳无网
                onlineDisconnectedSinceMs = 0L;
                noticeTriggered = false;
                lastReport = new DiagnosticReport(
                        DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL,
                        "手机当前没有可用网络",
                        "手机当前无可用网络或处于飞行模式，请恢复 Wi-Fi 或移动网络后重试。",
                        false);
                return lastReport;
            }
            if (onlineDisconnectedSinceMs <= 0L) {
                onlineDisconnectedSinceMs = nowMs;
            }
            boolean deterministicImmediate = latestFailureReport != null
                    && (latestFailureReport.hop == DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW
                    || latestFailureReport.hop == DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL);
            long elapsed = Math.max(0L, nowMs - onlineDisconnectedSinceMs);
            if (deterministicImmediate || elapsed >= thresholdMs) {
                noticeTriggered = true;
                lastReport = (latestFailureReport != null && latestFailureReport.hasIssue())
                        ? latestFailureReport
                        : new DiagnosticReport(
                                DiagnosticHop.HOP_3_REMOTE_RELAY_UNREACHABLE,
                                "远程中转暂未连通电脑",
                                "已等待超过 10 秒仍未连上电脑，请在电脑外骨骼检查中转与服务状态。",
                                false);
                return lastReport;
            }
            return DiagnosticReport.none();
        }

        public synchronized long getElapsedWithNetworkMs(long nowMs) {
            return onlineDisconnectedSinceMs > 0L ? Math.max(0L, nowMs - onlineDisconnectedSinceMs) : 0L;
        }

        public synchronized boolean isNoticeTriggered() {
            return noticeTriggered;
        }

        public synchronized DiagnosticReport getLastReport() {
            return lastReport;
        }

        public synchronized void reset() {
            onlineDisconnectedSinceMs = 0L;
            noticeTriggered = false;
            lastReport = DiagnosticReport.none();
        }
    }

    // ==================== 5. 受控 Happy Eyeballs 并发探活 + 代次防回跳 ====================

    public interface EndpointProbeExecutor {
        ProbeOutcome probe(ExoHostProfileStore.HostProfile host, CandidateEndpoint candidate, AtomicBoolean cancelled);
    }

    public static final class RaceResult {
        public final long generation;
        public final boolean connected;
        public final ProbeOutcome winner;
        public final List<ProbeOutcome> attempts;
        public final boolean lanSkippedByCircuitBreaker;
        public final boolean lanCircuitTrippedNow;
        public final DiagnosticReport diagnostic;

        public RaceResult(
                long generation,
                boolean connected,
                ProbeOutcome winner,
                List<ProbeOutcome> attempts,
                boolean lanSkippedByCircuitBreaker,
                boolean lanCircuitTrippedNow,
                DiagnosticReport diagnostic
        ) {
            this.generation = generation;
            this.connected = connected;
            this.winner = winner;
            this.attempts = attempts != null
                    ? Collections.unmodifiableList(new ArrayList<>(attempts))
                    : Collections.emptyList();
            this.lanSkippedByCircuitBreaker = lanSkippedByCircuitBreaker;
            this.lanCircuitTrippedNow = lanCircuitTrippedNow;
            this.diagnostic = diagnostic != null ? diagnostic : DiagnosticReport.none();
        }
    }

    /**
     * 核心连接协调器（可全局单例使用，也可在纯 JVM 单测中按需实例化）：
     * 管理 attemptGeneration、LanCircuitBreaker、诚实三段状态、以及受控 Happy Eyeballs 并发竞速。
     */
    public static final class Coordinator {
        private final LanCircuitBreaker lanBreaker;
        private final DisconnectNoticeTimer noticeTimer;
        private final LongSupplier clockMs;
        private final long lanHeadStartMs;
        private final long probeBudgetMs;
        private final ExecutorService pool;

        private final AtomicLong generationCounter = new AtomicLong(0L);
        private final Object stateLock = new Object();

        private volatile ConnectionTruthSnapshot truthState = new ConnectionTruthSnapshot(
                ConnectionStage.UNCONFIGURED, "", ExoHostProfileStore.CHANNEL_OFFLINE, "",
                0L, 0L, 0L, 0L);
        private volatile DiagnosticReport latestDiagnostic = DiagnosticReport.none();
        private volatile String lastVerifiedEndpoint = "";
        private volatile String lastVerifiedHostId = "";
        private volatile String lastVerifiedChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
        private volatile String lastVerifiedNetworkKey = "";
        private volatile long lastVerifiedAtMs = 0L;

        public Coordinator() {
            this(new LanCircuitBreaker(), new DisconnectNoticeTimer(), System::currentTimeMillis,
                    DEFAULT_LAN_HEAD_START_MS, DEFAULT_PROBE_BUDGET_MS);
        }

        public Coordinator(
                LanCircuitBreaker lanBreaker,
                DisconnectNoticeTimer noticeTimer,
                LongSupplier clockMs,
                long lanHeadStartMs,
                long probeBudgetMs
        ) {
            this.lanBreaker = lanBreaker != null ? lanBreaker : new LanCircuitBreaker();
            this.noticeTimer = noticeTimer != null ? noticeTimer : new DisconnectNoticeTimer();
            this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
            this.lanHeadStartMs = Math.max(0L, lanHeadStartMs);
            this.probeBudgetMs = Math.max(500L, probeBudgetMs);
            this.pool = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "sm-happy-eyeballs");
                t.setDaemon(true);
                return t;
            });
        }

        public long currentGeneration() {
            return generationCounter.get();
        }

        public long advanceGeneration() {
            return generationCounter.incrementAndGet();
        }

        public LanCircuitBreaker getLanBreaker() {
            return lanBreaker;
        }

        public DisconnectNoticeTimer getNoticeTimer() {
            return noticeTimer;
        }

        public ConnectionTruthSnapshot getTruthState() {
            return truthState;
        }

        public DiagnosticReport getLatestDiagnostic() {
            return latestDiagnostic;
        }

        public String getLastVerifiedEndpointForHost(String hostId) {
            String target = safe(hostId);
            if (target.isEmpty() || !target.equals(lastVerifiedHostId)) return "";
            return lastVerifiedEndpoint;
        }

        public String getLastVerifiedChannelForHost(String hostId) {
            String target = safe(hostId);
            if (target.isEmpty() || !target.equals(lastVerifiedHostId)) return ExoHostProfileStore.CHANNEL_OFFLINE;
            return lastVerifiedChannel;
        }

        public long getLastVerifiedAtMsForHost(String hostId) {
            String target = safe(hostId);
            if (target.isEmpty() || !target.equals(lastVerifiedHostId)) return 0L;
            return lastVerifiedAtMs;
        }

        public String getLastVerifiedNetworkKeyForHost(String hostId) {
            String target = safe(hostId);
            if (target.isEmpty() || !target.equals(lastVerifiedHostId)) return "";
            return lastVerifiedNetworkKey;
        }

        /**
         * 业务请求（E2EE 或直连）在某个通道实际成功后同步刷新当前网络下的获胜首跳缓存，
         * 确保群聊、单聊、普通请求与 Happy Eyeballs 探活共享同一获胜通道真值源。
         */
        public void recordVerifiedWinningChannel(
                String hostId,
                String channel,
                String endpoint,
                String networkKey
        ) {
            String cleanHostId = safe(hostId);
            String cleanEp = safe(endpoint);
            String cleanCh = safe(channel);
            if (cleanHostId.isEmpty() || cleanEp.isEmpty() || cleanCh.isEmpty()) return;
            synchronized (stateLock) {
                long now = clockMs.getAsLong();
                lastVerifiedHostId = cleanHostId;
                lastVerifiedEndpoint = cleanEp;
                lastVerifiedChannel = cleanCh;
                lastVerifiedNetworkKey = safe(networkKey);
                lastVerifiedAtMs = now;
            }
        }

        /**
         * 查询当前网络下仍有效且未过期的同配对获胜通道（供统一选路作为首跳）：
         * 切网、过期、非同主机、纯蜂窝态 LAN 或 LAN 已熔断时自动失效返回 null。
         */
        public CandidateEndpoint getFreshVerifiedWinningCandidate(
                ExoHostProfileStore.HostProfile host,
                String networkKey,
                boolean wifiOrHotspotActive,
                boolean usbDetected,
                String usbOriginForHost
        ) {
            if (host == null || host.hostId.isEmpty()) return null;
            String ep;
            String ch;
            String cachedNetKey;
            long verifiedAt;
            synchronized (stateLock) {
                if (!host.hostId.equals(lastVerifiedHostId)) return null;
                ep = lastVerifiedEndpoint;
                ch = lastVerifiedChannel;
                cachedNetKey = lastVerifiedNetworkKey;
                verifiedAt = lastVerifiedAtMs;
            }
            if (ep.isEmpty() || ch.isEmpty() || ExoHostProfileStore.CHANNEL_OFFLINE.equals(ch) || verifiedAt <= 0L) {
                return null;
            }
            long now = clockMs.getAsLong();
            if (now - verifiedAt > VERIFIED_CHANNEL_CACHE_TTL_MS) {
                return null;
            }
            String normCurNet = safe(networkKey);
            if (!cachedNetKey.isEmpty() && !normCurNet.isEmpty() && !cachedNetKey.equals(normCurNet)) {
                return null;
            }
            if (ExoHostProfileStore.CHANNEL_USB.equals(ch)) {
                boolean matchesUsb = ep.equals(host.usbUrl)
                        || (!safe(usbOriginForHost).isEmpty() && ep.equals(safe(usbOriginForHost)));
                if (!usbDetected || !matchesUsb) return null;
                return new CandidateEndpoint(ep, ExoHostProfileStore.CHANNEL_USB, host.hasE2ee(), false);
            }
            if (ExoHostProfileStore.CHANNEL_LAN.equals(ch)) {
                if (!wifiOrHotspotActive || lanBreaker.isOpen(normCurNet, now) || !host.lanUrls.contains(ep)) {
                    return null;
                }
                return new CandidateEndpoint(ep, ExoHostProfileStore.CHANNEL_LAN, host.hasE2ee(), false);
            }
            if (ExoHostProfileStore.CHANNEL_REMOTE.equals(ch)) {
                boolean matchesRemote = host.remoteUrls.contains(ep) || ep.equals(host.customFrpUrl);
                if (!matchesRemote) return null;
                if (!host.hasE2ee() && ExoE2eeCrypto.isPublicPlainHttpUrl(ep)) return null;
                return new CandidateEndpoint(
                        ep, ExoHostProfileStore.CHANNEL_REMOTE, host.hasE2ee(),
                        ExoE2eeCrypto.isFrpPublicEndpoint(ep) || ep.equals(host.customFrpUrl));
            }
            return null;
        }

        /**
         * 唯一统一通道排序规划器（供业务请求、配对 E2EE 请求与探活共用）：
         * 1. 若当前网络存在未过期且有效的同配对获胜通道，直接置为首跳（不再盲撞死链或 32s 公网超时）；
         * 2. 无有效首跳缓存或首跳之后的其余候选，严格按 USB -> LAN（非纯蜂窝且当前 Wi-Fi 未熔断）-> REMOTE(E2EE) 排序。
         */
        public List<CandidateEndpoint> buildUnifiedChannelPlan(
                ExoHostProfileStore.HostProfile host,
                boolean cellularOnly,
                boolean usbDetected,
                String usbOriginForHost,
                String networkKey,
                boolean remoteOnly
        ) {
            List<CandidateEndpoint> plan = new ArrayList<>();
            if (host == null || !host.hasAnyEndpoint()) return plan;
            boolean wifiOrHotspotActive = !cellularOnly;
            long now = clockMs.getAsLong();
            boolean lanCircuitOpen = wifiOrHotspotActive && host.hasRemoteEngine()
                    && lanBreaker.isOpen(networkKey, now);
            Set<String> seen = new LinkedHashSet<>();

            // 1. 同网络已验通获胜通道作为首跳
            if (!remoteOnly) {
                CandidateEndpoint freshWinner = getFreshVerifiedWinningCandidate(
                        host, networkKey, wifiOrHotspotActive, usbDetected, usbOriginForHost);
                if (freshWinner != null && !freshWinner.url.isEmpty() && seen.add(freshWinner.channel + "|" + freshWinner.url)) {
                    plan.add(freshWinner);
                }
            }

            if (!remoteOnly) {
                // 2. USB 通道（仅使用主机自身 usbUrl 与已绑定同 hostId 的 usbOriginForHost）
                List<String> usbUrls = new ArrayList<>();
                if (host.hasUsb()) usbUrls.add(host.usbUrl);
                String normUsb = safe(usbOriginForHost);
                if (!normUsb.isEmpty() && ConfigManager.isUsbLoopbackUrl(normUsb) && !usbUrls.contains(normUsb)) {
                    usbUrls.add(normUsb);
                }
                for (String u : usbUrls) {
                    if (seen.add(ExoHostProfileStore.CHANNEL_USB + "|" + u)) {
                        plan.add(new CandidateEndpoint(u, ExoHostProfileStore.CHANNEL_USB, host.hasE2ee(), false));
                    }
                }

                // 3. LAN 通道（仅非纯蜂窝且当前 Wi-Fi 未熔断）
                if (!lanCircuitOpen) {
                    for (String lanBase : host.lanUrls) {
                        if (lanBase == null || lanBase.isEmpty()) continue;
                        if (ExoRemoteClient.shouldFastSkipLanProbe(cellularOnly, lanBase)) continue;
                        if (seen.add(ExoHostProfileStore.CHANNEL_LAN + "|" + lanBase)) {
                            plan.add(new CandidateEndpoint(lanBase, ExoHostProfileStore.CHANNEL_LAN, host.hasE2ee(), false));
                        }
                    }
                }
            }

            // 4. REMOTE(E2EE) 通道
            for (String remoteBase : host.remoteUrls) {
                if (remoteBase == null || remoteBase.isEmpty()) continue;
                boolean isFrp = ExoE2eeCrypto.isFrpPublicEndpoint(remoteBase) || remoteBase.equals(host.customFrpUrl);
                if (seen.add(ExoHostProfileStore.CHANNEL_REMOTE + "|" + remoteBase)) {
                    plan.add(new CandidateEndpoint(remoteBase, ExoHostProfileStore.CHANNEL_REMOTE, host.hasE2ee(), isFrp));
                }
            }
            return plan;
        }

        public void onNetworkChanged(String newNetworkKey) {
            advanceGeneration();
            lanBreaker.onNetworkChanged(newNetworkKey);
            ExoPairingDiscoveryClient.invalidateHotspotCache();
            String normNew = safe(newNetworkKey);
            synchronized (stateLock) {
                if (!lastVerifiedNetworkKey.isEmpty() && !normNew.isEmpty() && !lastVerifiedNetworkKey.equals(normNew)) {
                    // 切网时清除旧网络的 LAN 首跳绑定（保留非 LAN 历史或由新探活重选）
                    if (ExoHostProfileStore.CHANNEL_LAN.equals(lastVerifiedChannel)) {
                        lastVerifiedEndpoint = "";
                        lastVerifiedChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
                    }
                    lastVerifiedNetworkKey = normNew;
                }
            }
        }

        /**
         * 用户点击零额度「重探连接」或发生网络切换时调用：
         * 立即重置 LAN 3 分钟熔断（彻底解除对 UDP 8956 重发现的锁死）、清空 10s 诊断计时并推进探测代次。
         */
        public long resetCircuitForManualReprobe(String networkKey) {
            long gen = advanceGeneration();
            String normKey = safe(networkKey);
            if (normKey.isEmpty()) {
                lanBreaker.resetAll();
            } else {
                lanBreaker.resetNetwork(normKey);
            }
            ExoPairingDiscoveryClient.invalidateHotspotCache();
            synchronized (stateLock) {
                noticeTimer.reset();
                latestDiagnostic = DiagnosticReport.none();
            }
            return gen;
        }

        public void onHostSwitched(ExoHostProfileStore.HostProfile nextHost) {
            long gen = advanceGeneration();
            synchronized (stateLock) {
                String nextId = nextHost != null ? safe(nextHost.hostId) : "";
                if (!nextId.equals(lastVerifiedHostId)) {
                    lastVerifiedEndpoint = "";
                    lastVerifiedHostId = nextId;
                    lastVerifiedChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
                    lastVerifiedNetworkKey = "";
                    lastVerifiedAtMs = nextHost != null ? nextHost.lastOnlineAtMs : 0L;
                }
                noticeTimer.reset();
                latestDiagnostic = DiagnosticReport.none();
                truthState = ConnectionTruthSnapshot.resolveHonestStage(
                        nextHost != null && nextHost.hasAnyEndpoint(),
                        nextId,
                        nextHost != null ? clockMs.getAsLong() : 0L,
                        lastVerifiedAtMs,
                        false,
                        0L,
                        lastVerifiedChannel,
                        lastVerifiedEndpoint,
                        gen);
            }
        }

        public void clearForStealthOrUnpaired() {
            long gen = advanceGeneration();
            synchronized (stateLock) {
                lastVerifiedEndpoint = "";
                lastVerifiedHostId = "";
                lastVerifiedChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
                lastVerifiedNetworkKey = "";
                lastVerifiedAtMs = 0L;
                noticeTimer.reset();
                latestDiagnostic = DiagnosticReport.none();
                truthState = new ConnectionTruthSnapshot(
                        ConnectionStage.UNCONFIGURED, "", ExoHostProfileStore.CHANNEL_OFFLINE, "",
                        0L, 0L, 0L, gen);
            }
        }

        /**
         * 仅在 generation 仍为当前最新代次且 hostId 匹配时提交探活状态；过期迟到回包一律拒绝并返回 false。
         */
        public boolean commitProbeResult(
                long generation,
                ExoHostProfileStore.HostProfile expectedHost,
                ProbeOutcome outcome,
                DiagnosticReport failureReport
        ) {
            return commitProbeResult(generation, expectedHost, outcome, failureReport, "");
        }

        public boolean commitProbeResult(
                long generation,
                ExoHostProfileStore.HostProfile expectedHost,
                ProbeOutcome outcome,
                DiagnosticReport failureReport,
                String networkKey
        ) {
            synchronized (stateLock) {
                if (generation != generationCounter.get()) {
                    return false;
                }
                long now = clockMs.getAsLong();
                String hostId = expectedHost != null ? safe(expectedHost.hostId) : "";
                if (outcome != null && outcome.verifiedOnline) {
                    lastVerifiedHostId = hostId;
                    lastVerifiedEndpoint = outcome.candidate.url;
                    lastVerifiedChannel = outcome.candidate.channel;
                    if (!safe(networkKey).isEmpty()) {
                        lastVerifiedNetworkKey = safe(networkKey);
                    }
                    lastVerifiedAtMs = now;
                    noticeTimer.reset();
                    latestDiagnostic = failureReport != null ? failureReport : DiagnosticReport.none();
                    truthState = ConnectionTruthSnapshot.resolveHonestStage(
                            true,
                            hostId,
                            truthState.configuredAtMs > 0L ? truthState.configuredAtMs : now,
                            now,
                            true,
                            now,
                            outcome.candidate.channel,
                            outcome.candidate.url,
                            generation);
                    return true;
                }
                // 失败时不抹掉 lastVerifiedEndpoint（保留上次活跃有效端点供下次/回前台复选，除非 401/身份错配）
                if (outcome != null && (outcome.failureKind == ProbeFailureKind.AUTH_KEY_MISMATCH
                        || outcome.failureKind == ProbeFailureKind.WRONG_HOST_IDENTITY)) {
                    if (hostId.equals(lastVerifiedHostId)) {
                        lastVerifiedEndpoint = "";
                        lastVerifiedChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
                    }
                }
                long recentMs = hostId.equals(lastVerifiedHostId)
                        ? Math.max(lastVerifiedAtMs, expectedHost != null ? expectedHost.lastOnlineAtMs : 0L)
                        : (expectedHost != null ? expectedHost.lastOnlineAtMs : 0L);
                latestDiagnostic = failureReport != null ? failureReport : DiagnosticReport.none();
                truthState = ConnectionTruthSnapshot.resolveHonestStage(
                        expectedHost != null && expectedHost.hasAnyEndpoint(),
                        hostId,
                        truthState.configuredAtMs > 0L ? truthState.configuredAtMs : now,
                        recentMs,
                        false,
                        0L,
                        lastVerifiedChannel,
                        lastVerifiedEndpoint,
                        generation);
                return true;
            }
        }

        /**
         * 执行一轮完整的受控 Happy Eyeballs 配对验签并发探活。
         */
        public RaceResult raceConnect(
                ExoHostProfileStore.HostProfile host,
                boolean networkAvailable,
                boolean wifiOrHotspotActive,
                boolean usbDetected,
                String usbOriginUrl,
                String networkKey,
                EndpointProbeExecutor prober
        ) {
            final long generation = advanceGeneration();
            return raceConnectWithGeneration(
                    generation, host, networkAvailable, wifiOrHotspotActive,
                    usbDetected, usbOriginUrl, networkKey, prober);
        }

        /**
         * 允许单测显式传入已分配代次（用于模拟旧代次迟到回包无法覆盖新代次状态）。
         */
        public RaceResult raceConnectWithGeneration(
                long generation,
                ExoHostProfileStore.HostProfile host,
                boolean networkAvailable,
                boolean wifiOrHotspotActive,
                boolean usbDetected,
                String usbOriginUrl,
                String networkKey,
                EndpointProbeExecutor prober
        ) {
            long now = clockMs.getAsLong();
            if (host == null || !host.hasAnyEndpoint() || prober == null) {
                DiagnosticReport diag = diagnoseFailure(networkAvailable, wifiOrHotspotActive, false, false, Collections.emptyList());
                commitProbeResult(generation, host, null, diag);
                return new RaceResult(generation, false, null, Collections.emptyList(), false, false, diag);
            }
            if (!networkAvailable && !usbDetected) {
                DiagnosticReport diag = diagnoseFailure(false, false, host.hasRemoteEngine(), false, Collections.emptyList());
                commitProbeResult(generation, host, null, diag);
                return new RaceResult(generation, false, null, Collections.emptyList(), false, false, diag);
            }

            boolean lanCircuitOpen = wifiOrHotspotActive && lanBreaker.isOpen(networkKey, now);
            CandidateEndpoint freshWinner = getFreshVerifiedWinningCandidate(
                    host, networkKey, wifiOrHotspotActive, usbDetected, usbOriginUrl);
            String rememberedActive = freshWinner != null ? freshWinner.url : "";
            String rememberedChannel = freshWinner != null ? freshWinner.channel : ExoHostProfileStore.CHANNEL_OFFLINE;

            // 分组构造候选池
            List<CandidateEndpoint> usbCandidates = new ArrayList<>();
            List<CandidateEndpoint> lanCandidates = new ArrayList<>();
            List<CandidateEndpoint> remoteCandidates = new ArrayList<>();

            String cleanUsb = !host.usbUrl.isEmpty() ? host.usbUrl
                    : (ConfigManager.isUsbLoopbackUrl(usbOriginUrl) ? ExoE2eeCrypto.normalizeEngineOriginOrBase(usbOriginUrl) : "");
            if (usbDetected && !cleanUsb.isEmpty()) {
                usbCandidates.add(new CandidateEndpoint(cleanUsb, ExoHostProfileStore.CHANNEL_USB, host.hasE2ee(), false));
            }

            if (wifiOrHotspotActive && !lanCircuitOpen) {
                Set<String> lanSet = new LinkedHashSet<>();
                if (ExoHostProfileStore.CHANNEL_LAN.equals(rememberedChannel)
                        && !rememberedActive.isEmpty() && host.lanUrls.contains(rememberedActive)) {
                    lanSet.add(rememberedActive);
                }
                for (String u : host.lanUrls) {
                    if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) {
                        lanSet.add(u);
                    }
                }
                int maxLan = Math.min(ExoHostProfileStore.MAX_LAN_URLS, lanSet.size());
                int idx = 0;
                for (String u : lanSet) {
                    if (idx++ >= maxLan) break;
                    lanCandidates.add(new CandidateEndpoint(u, ExoHostProfileStore.CHANNEL_LAN, host.hasE2ee(), false));
                }
            }

            if (networkAvailable) {
                Set<String> remoteSet = new LinkedHashSet<>();
                if (ExoHostProfileStore.CHANNEL_REMOTE.equals(rememberedChannel)
                        && !rememberedActive.isEmpty()
                        && (host.remoteUrls.contains(rememberedActive) || rememberedActive.equals(host.customFrpUrl))) {
                    remoteSet.add(rememberedActive);
                }
                if (!host.customFrpUrl.isEmpty()) {
                    remoteSet.add(host.customFrpUrl);
                }
                for (String u : host.remoteUrls) {
                    if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) {
                        remoteSet.add(u);
                    }
                }
                for (String u : remoteSet) {
                    if (!host.hasE2ee() && ExoE2eeCrypto.isPublicPlainHttpUrl(u)) {
                        continue;
                    }
                    remoteCandidates.add(new CandidateEndpoint(
                            u, ExoHostProfileStore.CHANNEL_REMOTE, host.hasE2ee(),
                            ExoE2eeCrypto.isFrpPublicEndpoint(u) || u.equals(host.customFrpUrl)));
                }
            }

            // 决定第一梯队（优先快组）与第二梯队（并发补位组）
            List<CandidateEndpoint> primaryBatch = new ArrayList<>();
            List<CandidateEndpoint> secondaryBatch = new ArrayList<>();

            if (!usbCandidates.isEmpty()) {
                primaryBatch.addAll(usbCandidates);
                if (!lanCandidates.isEmpty()) secondaryBatch.addAll(lanCandidates);
                secondaryBatch.addAll(remoteCandidates);
            } else if (lanCircuitOpen || lanCandidates.isEmpty()) {
                // 当前 Wi-Fi LAN 已熔断或无 LAN 候选：0ms 直接全速走远程/公网中转！
                primaryBatch.addAll(remoteCandidates);
            } else if (ExoHostProfileStore.CHANNEL_REMOTE.equals(rememberedChannel)
                    && !rememberedActive.isEmpty() && !remoteCandidates.isEmpty()) {
                // 回前台保留上次活跃且仍有效的远程中转：直接把已验证远程端点和 LAN 零等待并发起跑，绝不回头卡死链 LAN！
                primaryBatch.add(remoteCandidates.get(0));
                primaryBatch.addAll(lanCandidates);
                for (int i = 1; i < remoteCandidates.size(); i++) {
                    secondaryBatch.add(remoteCandidates.get(i));
                }
            } else {
                // 标准受控 Happy Eyeballs：给 LAN 极短领先窗口（300ms），未通立即并发起远程中转
                primaryBatch.addAll(lanCandidates);
                secondaryBatch.addAll(remoteCandidates);
            }

            if (primaryBatch.isEmpty() && secondaryBatch.isEmpty()) {
                DiagnosticReport diag = diagnoseFailure(networkAvailable, wifiOrHotspotActive,
                        host.hasRemoteEngine(), lanCircuitOpen, Collections.emptyList());
                commitProbeResult(generation, host, null, diag);
                return new RaceResult(generation, false, null, Collections.emptyList(), lanCircuitOpen, false, diag);
            }

            final AtomicBoolean cancelled = new AtomicBoolean(false);
            final AtomicBoolean anyLanProbeStarted = new AtomicBoolean(false);
            final AtomicReference<ProbeOutcome> winnerRef = new AtomicReference<>(null);
            final List<ProbeOutcome> outcomes = Collections.synchronizedList(new ArrayList<>());
            final List<Future<?>> futures = Collections.synchronizedList(new ArrayList<>());

            final CountDownLatch primaryDoneLatch = new CountDownLatch(primaryBatch.size());
            final CountDownLatch allDoneLatch = new CountDownLatch(primaryBatch.size() + secondaryBatch.size());
            final CountDownLatch winnerLatch = new CountDownLatch(1);

            for (final CandidateEndpoint cand : primaryBatch) {
                futures.add(pool.submit(() -> {
                    try {
                        if (cancelled.get() || generation != generationCounter.get()) return;
                        if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                            anyLanProbeStarted.set(true);
                        }
                        ProbeOutcome out = prober.probe(host, cand, cancelled);
                        if (out != null) {
                            outcomes.add(out);
                            if (out.verifiedOnline && winnerRef.compareAndSet(null, out)) {
                                cancelled.set(true);
                                winnerLatch.countDown();
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        primaryDoneLatch.countDown();
                        allDoneLatch.countDown();
                    }
                }));
            }

            // 等待极短领先窗口（若第一梯队提前全败或已有胜者则立刻结束等待，不空耗一毫秒）
            if (!secondaryBatch.isEmpty()) {
                long headDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lanHeadStartMs);
                while (winnerRef.get() == null
                        && primaryDoneLatch.getCount() > 0
                        && generation == generationCounter.get()) {
                    long remNs = headDeadline - System.nanoTime();
                    if (remNs <= 0L) break;
                    try {
                        long waitMs = Math.min(20L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNs)));
                        winnerLatch.await(waitMs, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }

                if (winnerRef.get() == null && generation == generationCounter.get()) {
                    for (final CandidateEndpoint cand : secondaryBatch) {
                        futures.add(pool.submit(() -> {
                            try {
                                if (cancelled.get() || generation != generationCounter.get()) return;
                                if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                                    anyLanProbeStarted.set(true);
                                }
                                ProbeOutcome out = prober.probe(host, cand, cancelled);
                                if (out != null) {
                                    outcomes.add(out);
                                    if (out.verifiedOnline && winnerRef.compareAndSet(null, out)) {
                                        cancelled.set(true);
                                        winnerLatch.countDown();
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                allDoneLatch.countDown();
                            }
                        }));
                    }
                } else {
                    for (int i = 0; i < secondaryBatch.size(); i++) {
                        allDoneLatch.countDown();
                    }
                }
            }

            // 等待首位胜者出现或全部探测结束（受总预算上限保护）
            long totalDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(probeBudgetMs);
            while (winnerRef.get() == null
                    && allDoneLatch.getCount() > 0
                    && generation == generationCounter.get()) {
                long remNs = totalDeadline - System.nanoTime();
                if (remNs <= 0L) break;
                try {
                    long waitMs = Math.min(25L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNs)));
                    winnerLatch.await(waitMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            // 立即取消所有剩余在途探测
            cancelled.set(true);
            synchronized (futures) {
                for (Future<?> f : futures) {
                    if (f != null && !f.isDone()) {
                        f.cancel(true);
                    }
                }
            }

            ProbeOutcome winner = winnerRef.get();
            List<ProbeOutcome> snapshotAttempts;
            synchronized (outcomes) {
                snapshotAttempts = new ArrayList<>(outcomes);
            }

            // 更新当前 Wi-Fi 的 LAN 熔断计数（仅当前代次有效且确实发起过 LAN 探测时更新）
            boolean lanTripped = false;
            if (generation == generationCounter.get() && wifiOrHotspotActive
                    && !lanCandidates.isEmpty() && anyLanProbeStarted.get()) {
                boolean lanSucceeded = winner != null && ExoHostProfileStore.CHANNEL_LAN.equals(winner.candidate.channel);
                if (lanSucceeded) {
                    lanBreaker.recordLanSuccess(networkKey);
                } else {
                    boolean anyLanFailedOrTimedOut = false;
                    for (ProbeOutcome o : snapshotAttempts) {
                        if (o != null && o.candidate != null
                                && ExoHostProfileStore.CHANNEL_LAN.equals(o.candidate.channel)
                                && !o.verifiedOnline
                                && (o.failureKind == ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED
                                || o.failureKind == ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE
                                || o.failureKind == ProbeFailureKind.CAPTIVE_PORTAL)) {
                            anyLanFailedOrTimedOut = true;
                            break;
                        }
                    }
                    // 若 REMOTE 已经胜出而 LAN 尚未通（超时滞后），同样记为当前网络下 LAN 不可用失败一次
                    if (!anyLanFailedOrTimedOut && winner != null
                            && ExoHostProfileStore.CHANNEL_REMOTE.equals(winner.candidate.channel)) {
                        anyLanFailedOrTimedOut = true;
                    }
                    if (!anyLanFailedOrTimedOut && winner == null) {
                        anyLanFailedOrTimedOut = true;
                    }
                    if (anyLanFailedOrTimedOut) {
                        lanTripped = lanBreaker.recordLanFailure(networkKey, clockMs.getAsLong(), "lan_probe_failed");
                    }
                }
            }

            DiagnosticReport diag = diagnoseFailure(
                    networkAvailable,
                    wifiOrHotspotActive,
                    host.hasRemoteEngine(),
                    lanCircuitOpen || lanTripped,
                    snapshotAttempts);

            commitProbeResult(generation, host, winner, diag, networkKey);
            return new RaceResult(generation, winner != null, winner, snapshotAttempts,
                    lanCircuitOpen, lanTripped, diag);
        }
    }

    // ==================== 6. Android 运行态全局单例与稳定去抖动网络指纹 ====================

    private static final Coordinator GLOBAL_COORDINATOR = new Coordinator();

    public static Coordinator global() {
        return GLOBAL_COORDINATOR;
    }

    /**
     * 零额度「重探连接」并发三路探活结果：
     * 立即重置当前网络 LAN 熔断并并发探测 USB / UDP 8956 局域网重发现 / 公网中转。
     */
    public static final class ReprobeSummary {
        public final boolean connected;
        public final String channelUsed;
        public final String usbOrigin;
        public final List<ExoRemoteClient.DiscoveredEngineHost> udpDiscoveredHosts;
        public final ExoRemoteClient.EngineStatusResult statusResult;
        public final DiagnosticReport diagnostic;

        public ReprobeSummary(
                boolean connected,
                String channelUsed,
                String usbOrigin,
                List<ExoRemoteClient.DiscoveredEngineHost> udpDiscoveredHosts,
                ExoRemoteClient.EngineStatusResult statusResult,
                DiagnosticReport diagnostic
        ) {
            this.connected = connected;
            this.channelUsed = safe(channelUsed);
            this.usbOrigin = safe(usbOrigin);
            this.udpDiscoveredHosts = udpDiscoveredHosts != null
                    ? Collections.unmodifiableList(new ArrayList<>(udpDiscoveredHosts))
                    : Collections.emptyList();
            this.statusResult = statusResult;
            this.diagnostic = diagnostic != null ? diagnostic : DiagnosticReport.none();
        }
    }

    /**
     * 解除 LAN 3 分钟熔断并并发重探 USB / UDP 8956 / 公网中转（供网络切换与用户点「重探连接」使用）：
     * 1. 立即重置当前网络与全局 LAN 熔断，作废热点缓存，防止旧熔断锁死 UDP 8956 重发现；
     * 2. 在后台并发起 USB 直连探测与 UDP 8956 广播重发现，将新发现的局域网地址合并写入当前电脑档案；
     * 3. 通过标准 E2EE 并发竞速获取最新在线态，同时确保不消耗任何模型额度。
     */
    public static ReprobeSummary forceResetCircuitAndReprobeAllChannels(
            Context ctx,
            ExoHostProfileStore.HostProfile targetHost
    ) {
        if (ctx == null) {
            return new ReprobeSummary(false, ExoHostProfileStore.CHANNEL_OFFLINE, "",
                    Collections.emptyList(), null, DiagnosticReport.none());
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) {
            return new ReprobeSummary(false, ExoHostProfileStore.CHANNEL_OFFLINE, "",
                    Collections.emptyList(), null, DiagnosticReport.none());
        }
        final ExoHostProfileStore.HostProfile host = targetHost != null
                ? targetHost : ExoHostProfileStore.getActiveHost(app);

        // 1. 立即重置熔断（网络切换与手动重探绝不被 3 分钟熔断锁死 UDP 8956）
        String netKey = resolveCurrentNetworkKey(app);
        GLOBAL_COORDINATOR.resetCircuitForManualReprobe(netKey);
        GLOBAL_COORDINATOR.getLanBreaker().resetAll();

        // 2. 并发探测 USB 回环 + UDP 8956 局域网发现
        final AtomicReference<String> usbRef = new AtomicReference<>("");
        final AtomicReference<List<ExoRemoteClient.DiscoveredEngineHost>> udpRef =
                new AtomicReference<>(Collections.emptyList());
        final CountDownLatch parallelLatch = new CountDownLatch(2);

        AppExecutors.runIo(() -> {
            try {
                String usb = ExoRemoteClient.probeUsbDirectEndpoint(app, host);
                if (usb != null && !usb.trim().isEmpty()) {
                    usbRef.set(usb.trim());
                }
            } catch (Throwable ignored) {
            } finally {
                parallelLatch.countDown();
            }
        });

        AppExecutors.runIo(() -> {
            try {
                List<ExoRemoteClient.DiscoveredEngineHost> found =
                        ExoPairingDiscoveryClient.discoverEnginesViaUdp8956(app, 1100);
                if (found != null && !found.isEmpty()) {
                    udpRef.set(found);
                    for (ExoRemoteClient.DiscoveredEngineHost d : found) {
                        ExoPairingDiscoveryClient.matchAndMergeDiscoveredHost(app, d);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                parallelLatch.countDown();
            }
        });

        try {
            parallelLatch.await(1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }

        // 3. 刷新合并后的目标主机并走 USB / 新发现 LAN / 公网中转并发验签探活
        ExoHostProfileStore.HostProfile freshHost = host != null
                ? ExoHostProfileStore.resolveFreshSamePairHost(app, host)
                : ExoHostProfileStore.getActiveHost(app);
        if (freshHost == null) freshHost = host;
        ExoRemoteClient.EngineStatusResult st = freshHost != null
                ? ExoRemoteClient.fetchEngineStatus(app, freshHost)
                : null;
        boolean connected = st != null && st.ok;
        String ch = connected ? safe(st.channelUsed) : ExoHostProfileStore.CHANNEL_OFFLINE;
        return new ReprobeSummary(
                connected,
                ch,
                usbRef.get(),
                udpRef.get(),
                st,
                GLOBAL_COORDINATOR.getLatestDiagnostic()
        );
    }

    /**
     * 单张网络指纹元素（纯 JVM 可单测）：
     * transportKind 优先级固定为 WIFI(0) < ETHERNET(1) < USB(2) < CELLULAR(3) < OTHER(4)，
     * 对所有网络与 IPv4 CIDR 确定性排序后生成稳定指纹，彻底消除 cm.getAllNetworks() 顺序抖动导致自清 3 分钟熔断。
     */
    static final class NetworkFingerprintEntry {
        final String transportKind; // "wifi" | "ethernet" | "usb" | "cellular" | "other"
        final long networkHandle;
        final String interfaceName;
        final List<String> ipv4Cidrs;

        NetworkFingerprintEntry(String transportKind, long networkHandle, String interfaceName, List<String> ipv4Cidrs) {
            this.transportKind = safe(transportKind).toLowerCase(Locale.ROOT);
            this.networkHandle = networkHandle;
            this.interfaceName = safe(interfaceName);
            List<String> sortedCidrs = new ArrayList<>();
            if (ipv4Cidrs != null) {
                for (String c : ipv4Cidrs) {
                    String clean = safe(c);
                    if (!clean.isEmpty() && !sortedCidrs.contains(clean)) {
                        sortedCidrs.add(clean);
                    }
                }
            }
            Collections.sort(sortedCidrs);
            this.ipv4Cidrs = Collections.unmodifiableList(sortedCidrs);
        }

        int transportPriority() {
            if ("wifi".equals(transportKind)) return 0;
            if ("ethernet".equals(transportKind)) return 1;
            if ("usb".equals(transportKind)) return 2;
            if ("cellular".equals(transportKind)) return 3;
            return 4;
        }

        boolean isPhysicalLan() {
            return "wifi".equals(transportKind) || "ethernet".equals(transportKind) || "usb".equals(transportKind);
        }

        boolean isCellular() {
            return "cellular".equals(transportKind);
        }
    }

    /**
     * 纯确定性网络指纹生成器：对输入列表按 (传输优先级, handle 升序, 网卡名升序, CIDR 字典序) 排序，
     * 无论系统 getAllNetworks() 返回顺序如何抖动，输出指纹始终完全恒等。
     */
    static String buildDeterministicNetworkKey(
            List<NetworkFingerprintEntry> entries,
            boolean hotspotActive,
            String wifiTag,
            long activeFallbackHandle
    ) {
        List<NetworkFingerprintEntry> lanEntries = new ArrayList<>();
        List<NetworkFingerprintEntry> cellEntries = new ArrayList<>();
        if (entries != null) {
            for (NetworkFingerprintEntry e : entries) {
                if (e == null) continue;
                if (e.isPhysicalLan()) {
                    lanEntries.add(e);
                } else if (e.isCellular()) {
                    cellEntries.add(e);
                }
            }
        }
        java.util.Comparator<NetworkFingerprintEntry> cmp = (a, b) -> {
            int p = Integer.compare(a.transportPriority(), b.transportPriority());
            if (p != 0) return p;
            int h = Long.compare(a.networkHandle, b.networkHandle);
            if (h != 0) return h;
            int n = a.interfaceName.compareTo(b.interfaceName);
            if (n != 0) return n;
            String ca = a.ipv4Cidrs.isEmpty() ? "" : a.ipv4Cidrs.get(0);
            String cb = b.ipv4Cidrs.isEmpty() ? "" : b.ipv4Cidrs.get(0);
            return ca.compareTo(cb);
        };
        if (!lanEntries.isEmpty()) {
            Collections.sort(lanEntries, cmp);
            NetworkFingerprintEntry primary = lanEntries.get(0);
            StringBuilder sb = new StringBuilder("lan:");
            sb.append(primary.networkHandle);
            if (!primary.interfaceName.isEmpty()) {
                sb.append('|').append(primary.interfaceName);
            }
            if (!primary.ipv4Cidrs.isEmpty()) {
                sb.append('|').append(primary.ipv4Cidrs.get(0));
            }
            String cleanWifiTag = safe(wifiTag);
            if (!cleanWifiTag.isEmpty() && "wifi".equals(primary.transportKind)) {
                sb.append('|').append(cleanWifiTag);
            }
            return sb.toString();
        }
        if (hotspotActive) {
            return "hotspot:active";
        }
        if (!cellEntries.isEmpty()) {
            Collections.sort(cellEntries, cmp);
            return "cell:" + cellEntries.get(0).networkHandle;
        }
        if (activeFallbackHandle > 0L) {
            return "net:" + activeFallbackHandle;
        }
        return "";
    }

    /**
     * 提取当前网络的稳定指纹（对 cm.getAllNetworks() 全部非 VPN 网卡确定性排序去抖动，
     * 避免因网卡枚举顺序抖动误触发切网清掉 3 分钟 LAN 熔断）。
     */
    public static String resolveCurrentNetworkKey(Context ctx) {
        if (ctx == null) return "jvm-default";
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network[] all = cm.getAllNetworks();
                List<NetworkFingerprintEntry> entries = new ArrayList<>();
                if (all != null) {
                    for (Network net : all) {
                        if (net == null) continue;
                        NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                        if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                        String kind = "";
                        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            kind = "wifi";
                        } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                            kind = "ethernet";
                        } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                            kind = "usb";
                        } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                            kind = "cellular";
                        } else {
                            continue;
                        }
                        String ifaceName = "";
                        List<String> cidrs = new ArrayList<>();
                        LinkProperties lp = cm.getLinkProperties(net);
                        if (lp != null) {
                            if (lp.getInterfaceName() != null) {
                                ifaceName = lp.getInterfaceName();
                            }
                            for (LinkAddress la : lp.getLinkAddresses()) {
                                if (la != null && la.getAddress() instanceof Inet4Address) {
                                    cidrs.add(la.getAddress().getHostAddress() + "/" + la.getPrefixLength());
                                }
                            }
                        }
                        entries.add(new NetworkFingerprintEntry(kind, net.getNetworkHandle(), ifaceName, cidrs));
                    }
                }
                boolean hotspot = ExoRemoteClient.isMobileHotspotActive(app);
                String wifiTag = tryReadWifiBssidOrSsidQuietly(app);
                Network active = cm.getActiveNetwork();
                long activeHandle = active != null ? active.getNetworkHandle() : 0L;
                return buildDeterministicNetworkKey(entries, hotspot, wifiTag, activeHandle);
            }
        } catch (Throwable ignored) {}
        return "fallback-net";
    }

    @SuppressWarnings("deprecation")
    private static String tryReadWifiBssidOrSsidQuietly(Context app) {
        try {
            WifiManager wm = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "";
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return "";
            String bssid = info.getBSSID();
            if (bssid != null && !bssid.trim().isEmpty()
                    && !"02:00:00:00:00:00".equals(bssid.trim())) {
                return "bssid=" + bssid.trim().toLowerCase(Locale.ROOT);
            }
            String ssid = info.getSSID();
            if (ssid != null) {
                String s = ssid.trim();
                if (!s.isEmpty() && !"<unknown ssid>".equalsIgnoreCase(s)) {
                    return "ssid=" + s;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String safe(String s) {
        return s != null ? s.trim() : "";
    }
}
