package io.github.shellmind;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 桌面端 DSH 外骨骼工作台 (dsh-exoskeleton /api/workbench-v2) 双向无线联动客户端 (Joint Contract v2)：
 * 1. 支持同 Wi-Fi / 手机开热点免数据线自动发现（UDP 广播 + mDNS _dsh-exoskeleton._tcp. + ARP 邻居表 + 动态端口回退探测 + candidateUrls）；
 * 2. 支持手机端 0 付费 API 委托桌面端「四级算力调度（L1 网页 / L2 氢快反 / L3 主脑）」及「🧠 升维去草稿」；
 * 3. 支持后台长轮询拉取桌面外勤工单，调用 BgVirtualDisplayManager 在隐身副屏跑原生 App 并回传结果。
 */
public class ExoRemoteClient {

    static final int DEFAULT_PORT = 18956;
    static final int[] FALLBACK_EXO_PORTS = {
            18956, 8955, 8956, 8957, 8958, 8959, 8960, 8961, 8962, 8952
    };
    static final int HUB_UDP_DISCOVERY_PORT = 8954;
    static final String HUB_NSD_SERVICE_TYPE = "_dsh-exoskeleton._tcp.";
    static final String UDP_PROBE_FIND_HUB = "DSH_EXOSKELETON_FIND_HUB";
    static final String UDP_PROBE_DISCOVER = "DSH_EXOSKELETON_DISCOVER";
    private static final int POLL_OK_HANDLED = 1;
    private static final int POLL_OK_IDLE = 0;
    private static final int POLL_AUTH_FAIL = -1;
    private static final int POLL_HTTP_404 = -2;
    private static final int POLL_HTTP_ERR = -3;
    private static volatile long lastSeq = 0;
    static volatile Context sAppContext;
    static volatile boolean lastDiscoveryNeedsAuth = false;
    static volatile String lastDiscoveredHubUrl = "";
    private static volatile boolean lastKnownDesktopOffline = false;
    private static final AtomicBoolean workerLoopStarted = new AtomicBoolean(false);
    private static volatile Thread mobileWorkerThread;
    private static volatile ConnectivityManager.NetworkCallback activeNetworkCallback;
    private static volatile ConnectivityManager activeNetworkCm;
    private static volatile Runnable pendingNetworkChangeRunnable;
    private static volatile Handler networkDebounceHandler;
    static final SecureRandom PAIR_RNG = new SecureRandom();
    static final Set<String> ACTIVE_REPLY_WATCHERS = ConcurrentHashMap.newKeySet();
    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b((?:\\d{1,3}\\.){3}\\d{1,3})\\b");
    static final long BOOTSTRAP_SILENT_SYNC_COOLDOWN_MS = 60_000L;
    static final Map<String, Long> LAST_BOOTSTRAP_SYNC_MS = new ConcurrentHashMap<>();
    static final ExecutorService BOOTSTRAP_SYNC_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sm-bootstrap-sync");
        t.setDaemon(true);
        return t;
    });

    /**
     * JVM 单测安全诊断日志：Android 真机写入 Logcat，纯 JVM 单测环境安全降级无异常。
     */
    static void logWarn(String area, String op, Throwable err) {
        if (err == null) return;
        String detail = err.getClass().getSimpleName()
                + (err.getMessage() != null && !err.getMessage().trim().isEmpty()
                        ? (": " + err.getMessage().trim()) : "");
        try {
            android.util.Log.w("ExoRemoteClient", "[" + area + "] " + op + " -> " + detail);
        } catch (Throwable logFallback) {
            // Pure JVM environment without Android Log framework
            if (logFallback.getMessage() == null) {
                return;
            }
        }
    }

    public static final class BootstrapBundleResult {
        public final boolean applied;
        public final String lanUrl;
        public final boolean tokenUpdated;
        public final String desktopName;
        public final String remoteWebUrl;
        public final boolean remoteWebUrlRejected;
        public final int httpCode;

        public BootstrapBundleResult(
                boolean applied,
                String lanUrl,
                boolean tokenUpdated,
                String desktopName,
                String remoteWebUrl,
                boolean remoteWebUrlRejected,
                int httpCode
        ) {
            this.applied = applied;
            this.lanUrl = lanUrl != null ? lanUrl : "";
            this.tokenUpdated = tokenUpdated;
            this.desktopName = desktopName != null ? desktopName : "";
            this.remoteWebUrl = remoteWebUrl != null ? remoteWebUrl : "";
            this.remoteWebUrlRejected = remoteWebUrlRejected;
            this.httpCode = httpCode;
        }
    }

    public static boolean isLastDiscoveryNeedsAuth() {
        return lastDiscoveryNeedsAuth;
    }

    public static String getLastDiscoveredHubUrl() {
        return lastDiscoveredHubUrl != null ? lastDiscoveredHubUrl : "";
    }

    static boolean isLastKnownDesktopOffline() {
        return lastKnownDesktopOffline;
    }

    static void setLastKnownDesktopOfflineForTest(boolean offline) {
        lastKnownDesktopOffline = offline;
    }

    static void markDesktopOnline() {
        lastKnownDesktopOffline = false;
    }

    public static void markDesktopOffline() {
        lastKnownDesktopOffline = true;
    }

    public static class LocalLanInterface {
        public final String name;
        public final Inet4Address inet4;
        public final int prefixLen;
        public final InetAddress broadcast;

        public LocalLanInterface(String name, Inet4Address inet4, int prefixLen, InetAddress broadcast) {
            this.name = name != null ? name : "";
            this.inet4 = inet4;
            this.prefixLen = prefixLen;
            this.broadcast = broadcast;
        }
    }

    public static class LiveConnectionProbe {
        public final String status; // "ONLINE", "AUTH_REQUIRED", "OFFLINE", "UNPAIRED"
        public final String hubUrl;
        public final String desktopName;
        public final String summary;
        public final ProbeStatus probeStatus;
        public final JSONObject statePayload;
        public final boolean viaReverseRelay;

        public LiveConnectionProbe(String status, String hubUrl, String desktopName, String summary) {
            this(status, hubUrl, desktopName, summary, null, false);
        }

        public LiveConnectionProbe(
                String status,
                String hubUrl,
                String desktopName,
                String summary,
                ProbeStatus probeStatus,
                boolean viaReverseRelay
        ) {
            this.status = status != null ? status : "OFFLINE";
            this.hubUrl = hubUrl != null ? hubUrl : "";
            this.desktopName = desktopName != null ? desktopName : "";
            this.summary = summary != null ? summary : "";
            this.probeStatus = probeStatus;
            this.statePayload = probeStatus != null ? probeStatus.statePayload : null;
            this.viaReverseRelay = viaReverseRelay;
        }
    }

    public static class DesktopPairResult {
        public final boolean ok;
        public final String status; // "approved", "rejected", "expired", "cancelled", "error"
        public final String requestId;
        public final String verifyCode;
        public final String hubUrl;
        public final String hubToken;
        public final String desktopName;
        public final List<String> hubUrls;
        public final int httpCode;
        public final String error;

        public DesktopPairResult(
                boolean ok,
                String status,
                String requestId,
                String verifyCode,
                String hubUrl,
                String hubToken,
                String desktopName,
                List<String> hubUrls,
                int httpCode,
                String error
        ) {
            this.ok = ok;
            this.status = status != null ? status : (ok ? "approved" : "error");
            this.requestId = requestId != null ? requestId : "";
            this.verifyCode = verifyCode != null ? verifyCode : "";
            this.hubUrl = hubUrl != null ? hubUrl : "";
            this.hubToken = hubToken != null ? hubToken : "";
            this.desktopName = desktopName != null ? desktopName : "";
            this.hubUrls = hubUrls != null ? hubUrls : Collections.emptyList();
            this.httpCode = httpCode;
            this.error = error != null ? error : "";
        }
    }

    static void captureAppContext(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            sAppContext = (app != null) ? app : ctx;
        }
    }

    public static class ProbeStatus {
        public final boolean reachable;
        public final boolean authorized;
        public final int httpCode;
        public final String message;
        public final JSONObject statePayload;

        public ProbeStatus(boolean reachable, boolean authorized, int httpCode, String message, JSONObject statePayload) {
            this.reachable = reachable;
            this.authorized = authorized;
            this.httpCode = httpCode;
            this.message = message;
            this.statePayload = statePayload;
        }
    }

    public static class DelegateOptions {
        public boolean escalateToMainBrain;
        public String mobileSessionId;
        public String mobileSessionTitle;
        public String contextModeOverride;
        public boolean preferFallbackFlash;
        public boolean skipMobileTools;
        public boolean userApprovedOnce;
        public boolean resumeAfterHandoff;

        public DelegateOptions() {}

        public DelegateOptions(boolean escalateToMainBrain, String mobileSessionId, String mobileSessionTitle) {
            this.escalateToMainBrain = escalateToMainBrain;
            this.mobileSessionId = mobileSessionId;
            this.mobileSessionTitle = mobileSessionTitle;
        }
    }

    public static class RemoteStateSnapshot {
        public final long latestSeq;
        public final String workspaceName;
        public final int backlog;
        public final int inProgress;
        public final int inReview;
        public final int done;
        public final int busyWorkers;
        public final boolean hasBoardSummary;
        public final List<JSONObject> activeTickets;
        public final List<JSONObject> pendingQuestions;
        public final List<JSONObject> pendingApprovals;
        public final List<JSONObject> recentEvents;

        public RemoteStateSnapshot(
                long latestSeq,
                String workspaceName,
                int backlog,
                int inProgress,
                int inReview,
                int done,
                int busyWorkers,
                boolean hasBoardSummary,
                List<JSONObject> activeTickets,
                List<JSONObject> pendingQuestions,
                List<JSONObject> pendingApprovals,
                List<JSONObject> recentEvents
        ) {
            this.latestSeq = latestSeq;
            this.workspaceName = workspaceName != null ? workspaceName : "";
            this.backlog = backlog;
            this.inProgress = inProgress;
            this.inReview = inReview;
            this.done = done;
            this.busyWorkers = busyWorkers;
            this.hasBoardSummary = hasBoardSummary;
            this.activeTickets = activeTickets != null ? activeTickets : Collections.emptyList();
            this.pendingQuestions = pendingQuestions != null ? pendingQuestions : Collections.emptyList();
            this.pendingApprovals = pendingApprovals != null ? pendingApprovals : Collections.emptyList();
            this.recentEvents = recentEvents != null ? recentEvents : Collections.emptyList();
        }
    }

    public static class PhotoUploadWakeResult {
        public final boolean uploadOk;
        public final boolean coordinatorWoken;
        public final JSONObject artifactResp;
        public final JSONObject wakeResp;
        public final String wakePrompt;
        public final String wakeError;
        public final String displayMessage;

        public PhotoUploadWakeResult(
                boolean uploadOk,
                boolean coordinatorWoken,
                JSONObject artifactResp,
                JSONObject wakeResp,
                String wakePrompt,
                String wakeError,
                String displayMessage
        ) {
            this.uploadOk = uploadOk;
            this.coordinatorWoken = coordinatorWoken;
            this.artifactResp = artifactResp;
            this.wakeResp = wakeResp;
            this.wakePrompt = wakePrompt != null ? wakePrompt : "";
            this.wakeError = wakeError != null ? wakeError : "";
            this.displayMessage = displayMessage != null ? displayMessage : "";
        }
    }

    public interface ApprovalActionCallback {
        void onApprovalResult(JSONObject resp, boolean expiredOrMissing);
    }

    public static class DelegateResult {
        public final boolean accepted;
        public final String replyMarkdown;
        public final String tierUsed;
        public final int httpCode;
        public final boolean pending;
        public final String requestId;
        public final String desktopSessionId;
        public final String desktopSessionScope;
        public final String desktopModel;
        public final String failureKind;
        public final String stepReached;
        public final String humanReason;
        public final String handoffPackage;
        public final String approvalId;

        public DelegateResult(boolean accepted, String replyMarkdown, String tierUsed) {
            this(accepted, replyMarkdown, tierUsed, 0);
        }

        public DelegateResult(boolean accepted, String replyMarkdown, String tierUsed, int httpCode) {
            this(accepted, replyMarkdown, tierUsed, httpCode, false, "", "", "", "", "", "", "", "", "");
        }

        public DelegateResult(
                boolean accepted,
                String replyMarkdown,
                String tierUsed,
                int httpCode,
                boolean pending,
                String requestId,
                String desktopSessionId,
                String desktopSessionScope,
                String desktopModel
        ) {
            this(accepted, replyMarkdown, tierUsed, httpCode, pending, requestId,
                    desktopSessionId, desktopSessionScope, desktopModel,
                    "", "", "", "", "");
        }

        public DelegateResult(
                boolean accepted,
                String replyMarkdown,
                String tierUsed,
                int httpCode,
                boolean pending,
                String requestId,
                String desktopSessionId,
                String desktopSessionScope,
                String desktopModel,
                String failureKind,
                String stepReached,
                String humanReason,
                String handoffPackage,
                String approvalId
        ) {
            this.accepted = accepted;
            this.replyMarkdown = replyMarkdown;
            this.tierUsed = tierUsed;
            this.httpCode = httpCode;
            this.pending = pending;
            this.requestId = requestId != null ? requestId : "";
            this.desktopSessionId = desktopSessionId != null ? desktopSessionId : "";
            this.desktopSessionScope = desktopSessionScope != null ? desktopSessionScope : "";
            this.desktopModel = desktopModel != null ? desktopModel : "";
            this.failureKind = failureKind != null ? failureKind : "";
            this.stepReached = stepReached != null ? stepReached : "";
            this.humanReason = humanReason != null ? humanReason : "";
            this.handoffPackage = handoffPackage != null ? handoffPackage : "";
            this.approvalId = approvalId != null ? approvalId : "";
        }
    }

    public static class PairingParseResult {
        public final boolean ok;
        public final String kind;
        public final String hubUrl;
        public final String hubToken;
        public final String workspaceDir;
        public final String desktopName;
        public final String pairingCode;
        public final List<String> candidateUrls;
        public final String error;

        public PairingParseResult(
                boolean ok,
                String kind,
                String hubUrl,
                String hubToken,
                String workspaceDir,
                String desktopName,
                String pairingCode,
                List<String> candidateUrls,
                String error
        ) {
            this.ok = ok;
            this.kind = kind != null ? kind : "";
            this.hubUrl = hubUrl != null ? hubUrl : "";
            this.hubToken = hubToken != null ? hubToken : "";
            this.workspaceDir = workspaceDir != null ? workspaceDir : "";
            this.desktopName = desktopName != null ? desktopName : "";
            this.pairingCode = pairingCode != null ? pairingCode : "";
            this.candidateUrls = candidateUrls != null ? candidateUrls : Collections.emptyList();
            this.error = error != null ? error : "";
        }
    }

    static boolean isPrivateLanOrLoopbackHost(String host) {
        return isLocalOrVirtualLanHost(host);
    }

    static volatile Boolean testCellularOnlyOverride = null;
    static volatile boolean testDisableLocalhostDefaultPortsDiscovery = false;

    static String extractHostFromUrlOrHost(String urlOrHost) {
        if (urlOrHost == null) return "";
        String s = urlOrHost.trim();
        if (s.isEmpty()) return "";
        if (s.contains("://")) {
            try {
                String h = new URL(s).getHost();
                return h != null ? h.trim() : "";
            } catch (Throwable ignored) {
                return "";
            }
        }
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            return close > 1 ? s.substring(1, close) : s;
        }
        int colon = s.indexOf(':');
        if (colon > 0 && s.indexOf(':', colon + 1) < 0) {
            s = s.substring(0, colon);
        }
        return s.trim();
    }

    static boolean isTailscaleOrLoopbackHost(String urlOrHost) {
        String h = extractHostFromUrlOrHost(urlOrHost).toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return false;
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h)) return true;
        if (h.endsWith(".ts.net")) return true;
        String[] parts = h.split("\\.");
        if (parts.length == 4) {
            try {
                int a = Integer.parseInt(parts[0]);
                int b = Integer.parseInt(parts[1]);
                int c = Integer.parseInt(parts[2]);
                int d = Integer.parseInt(parts[3]);
                if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) return false;
                if (a == 127) return true;
                if (a == 100 && b >= 64 && b <= 127) return true;
            } catch (NumberFormatException nfe) {
                return false;
            }
        }
        return false;
    }

    /**
     * 仅匹配局域网私网地址（192.168.0.0/16、10.0.0.0/8、172.16.0.0/12、169.254.0.0/16、.local/.lan/.home），
     * 明确排除 127.0.0.1 USB 隧道与 Tailscale 100.64.0.0/10 (.ts.net)。
     */
    static boolean isRfc1918PrivateLanHost(String urlOrHost) {
        String h = extractHostFromUrlOrHost(urlOrHost).toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return false;
        int zoneIdx = h.indexOf('%');
        if (zoneIdx > 0) h = h.substring(0, zoneIdx);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (isTailscaleOrLoopbackHost(h)) return false;
        if (h.contains(":")) {
            return h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80:");
        }
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home")) {
            return true;
        }
        String[] parts = h.split("\\.");
        if (parts.length != 4) return false;
        try {
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            int c = Integer.parseInt(parts[2]);
            int d = Integer.parseInt(parts[3]);
            if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) return false;
            if (a == 10) return true;
            if (a == 192 && b == 168) return true;
            if (a == 172 && b >= 16 && b <= 31) return true;
            if (a == 169 && b == 254) return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
        return false;
    }

    static boolean shouldFastSkipLanProbe(boolean cellularOnlyNoHotspot, String urlOrHost) {
        return cellularOnlyNoHotspot && isRfc1918PrivateLanHost(urlOrHost);
    }

    static boolean isCellularOnlyWithoutLanOrHotspot(Context ctx) {
        Boolean override = testCellularOnlyOverride;
        if (override != null) return override;
        if (ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            boolean hasCellular = false;
            boolean hasPhysicalLan = false;
            Network active = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                active = cm.getActiveNetwork();
            }
            if (active != null) {
                NetworkCapabilities anc = cm.getNetworkCapabilities(active);
                if (anc != null) {
                    if (anc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || anc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                            || anc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                        hasPhysicalLan = true;
                    }
                    if (anc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        hasCellular = true;
                    }
                }
            }
            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network net : all) {
                    if (net == null) continue;
                    NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                    if (nc == null) continue;
                    if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                            || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                        hasPhysicalLan = true;
                    }
                    if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        hasCellular = true;
                    }
                }
            }
            if (!hasCellular || hasPhysicalLan) return false;
            if (isMobileHotspotActive(ctx)) return false;
            return listActiveLocalLanInterfaces().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isLocalOrVirtualLanHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return false;
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        int zoneIdx = h.indexOf('%');
        if (zoneIdx > 0) {
            h = h.substring(0, zoneIdx);
        }
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h)) return true;
        if (h.contains(":")) {
            return "::1".equals(h) || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80:");
        }
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home")
                || h.endsWith(".internal") || h.endsWith(".ts.net")) {
            return true;
        }
        String[] parts = h.split("\\.");
        if (parts.length != 4) return false;
        try {
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            int c = Integer.parseInt(parts[2]);
            int d = Integer.parseInt(parts[3]);
            if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) return false;
            if (a == 127 || a == 10 || a == 25 || a == 26) return true;
            if (a == 192 && b == 168) return true;
            if (a == 172 && b >= 16 && b <= 31) return true;
            if (a == 100 && b >= 64 && b <= 127) return true;
            if (a == 169 && b == 254) return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
        return false;
    }

    private static Integer parseIpv4Int(String ip) {
        if (ip == null) return null;
        String trimmed = ip.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 4) return null;
        int acc = 0;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return null;
            for (int i = 0; i < p.length(); i++) {
                char ch = p.charAt(i);
                if (ch < '0' || ch > '9') return null;
            }
            int v;
            try {
                v = Integer.parseInt(p);
            } catch (NumberFormatException ignored) {
                return null;
            }
            if (v < 0 || v > 255) return null;
            acc = (acc << 8) | (v & 0xFF);
        }
        return acc;
    }

    static boolean ipv4InCidr(String targetIp, String ifaceIp, int prefixLen) {
        if (prefixLen < 1 || prefixLen > 32) return false;
        Integer a = parseIpv4Int(targetIp);
        Integer b = parseIpv4Int(ifaceIp);
        if (a == null || b == null) return false;
        int mask = (prefixLen == 32) ? -1 : (~0 << (32 - prefixLen));
        return (a & mask) == (b & mask);
    }

    static boolean isSkippedVirtualOrCellularIface(String name) {
        if (name == null) return true;
        String n = name.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.isEmpty() || "lo".equals(n)) return true;
        return n.startsWith("tun")
                || n.startsWith("ppp")
                || n.startsWith("dummy")
                || n.startsWith("rmnet")
                || n.startsWith("ccmni")
                || n.startsWith("v4-rmnet");
    }

    private static InetAddress computeIpv4Broadcast(Inet4Address addr, int prefixLen) {
        if (addr == null || prefixLen < 1 || prefixLen > 32) return null;
        try {
            byte[] raw = addr.getAddress();
            int ipInt = ((raw[0] & 0xFF) << 24) | ((raw[1] & 0xFF) << 16)
                    | ((raw[2] & 0xFF) << 8) | (raw[3] & 0xFF);
            int mask = (prefixLen == 32) ? -1 : (~0 << (32 - prefixLen));
            int bcast = (ipInt & mask) | (~mask);
            return InetAddress.getByAddress(new byte[]{
                    (byte) ((bcast >> 24) & 0xFF),
                    (byte) ((bcast >> 16) & 0xFF),
                    (byte) ((bcast >> 8) & 0xFF),
                    (byte) (bcast & 0xFF)
            });
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<LocalLanInterface> listActiveLocalLanInterfaces() {
        List<LocalLanInterface> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName();
                if (isSkippedVirtualOrCellularIface(name)) continue;
                List<InterfaceAddress> ifAddrs = nif.getInterfaceAddresses();
                if (ifAddrs == null) continue;
                for (InterfaceAddress ia : ifAddrs) {
                    if (ia == null || !(ia.getAddress() instanceof Inet4Address)) continue;
                    Inet4Address v4 = (Inet4Address) ia.getAddress();
                    if (v4.isLoopbackAddress()) continue;
                    String ip = v4.getHostAddress();
                    if (!isLocalOrVirtualLanHost(ip)) continue;
                    int prefix = ia.getNetworkPrefixLength();
                    if (prefix <= 0 || prefix > 32) prefix = 24;
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast == null) {
                        bcast = computeIpv4Broadcast(v4, prefix);
                    }
                    out.add(new LocalLanInterface(name, v4, prefix, bcast));
                }
            }
        } catch (Throwable err) {
            logWarn("CoreNet", "networkOrJsonOp_2", err);
        }
        return out;
    }

    private static boolean hasPhysicalConnectivityNetworkForHost(Context ctx, String host) {
        if (ctx == null || host == null || host.startsWith("127.") || parseIpv4Int(host) == null) {
            return false;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return false;
            for (Network net : networks) {
                if (net == null) continue;
                NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                boolean isPhysicalLan = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB);
                if (!isPhysicalLan) continue;
                LinkProperties lp = cm.getLinkProperties(net);
                if (lp == null) continue;
                List<LinkAddress> linkAddrs = lp.getLinkAddresses();
                if (linkAddrs == null) continue;
                for (LinkAddress la : linkAddrs) {
                    if (la == null || !(la.getAddress() instanceof Inet4Address)) continue;
                    if (ipv4InCidr(host, la.getAddress().getHostAddress(), la.getPrefixLength())) {
                        return true;
                    }
                }
            }
        } catch (Throwable err) {
            logWarn("CoreNet", "networkOrJsonOp_3", err);
        }
        return false;
    }

    static LocalLanInterface findUnregisteredSoftApInterface(Context ctx, String host) {
        if (host == null || host.startsWith("127.") || parseIpv4Int(host) == null) {
            return null;
        }
        if (hasPhysicalConnectivityNetworkForHost(ctx, host)) {
            return null;
        }
        for (LocalLanInterface iface : listActiveLocalLanInterfaces()) {
            if (iface.inet4 != null && ipv4InCidr(host, iface.inet4.getHostAddress(), iface.prefixLen)) {
                return iface;
            }
        }
        return null;
    }

    static final class HttpWireResponse {
        final int code;
        final String body;
        final String contentType;
        HttpWireResponse(int code, String body) {
            this(code, body, "");
        }
        HttpWireResponse(int code, String body, String contentType) {
            this.code = code;
            this.body = body != null ? body : "";
            this.contentType = contentType != null ? contentType : "";
        }
    }

    private static final class HttpDispatchException extends IOException {
        final boolean requestSent;

        HttpDispatchException(boolean requestSent, Throwable cause) {
            super(cause != null && cause.getMessage() != null
                    ? cause.getMessage()
                    : (cause != null ? cause.getClass().getSimpleName() : "http_io_error"), cause);
            this.requestSent = requestSent;
        }
    }

    static boolean isIdempotentReadMethod(String method) {
        if (method == null) return true;
        String m = method.trim().toUpperCase(java.util.Locale.ROOT);
        return "GET".equals(m) || "HEAD".equals(m) || "OPTIONS".equals(m);
    }

    private static HttpWireResponse executeBoundInterfaceHttp(
            URL url,
            String method,
            Map<String, String> headers,
            byte[] body,
            LocalLanInterface iface,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        int port = url.getPort() > 0 ? url.getPort() : ("https".equalsIgnoreCase(url.getProtocol()) ? 443 : 80);
        String hostHeader = url.getPort() > 0 ? (url.getHost() + ":" + port) : url.getHost();
        String path = url.getFile();
        if (path == null || path.isEmpty()) path = "/";

        boolean requestSent = false;
        try (Socket sock = new Socket()) {
            sock.bind(new InetSocketAddress(iface.inet4, 0));
            sock.connect(new InetSocketAddress(url.getHost(), port), connectTimeoutMs);
            sock.setSoTimeout(readTimeoutMs);

            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("Connection: close\r\n");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                    }
                }
            }
            if (body != null) {
                req.append("Content-Length: ").append(body.length).append("\r\n");
            }
            req.append("\r\n");

            byte[] headerBytes = req.toString().getBytes(StandardCharsets.US_ASCII);
            OutputStream os = sock.getOutputStream();
            // 写入首字节前即标记 requestSent=true，防止半发断链触发非幂等 POST 重发
            requestSent = true;
            os.write(headerBytes);
            if (body != null && body.length > 0) {
                os.write(body);
            }
            os.flush();

            BufferedInputStream bis = new BufferedInputStream(sock.getInputStream());
            String statusLine = readHttpLine(bis);
            if (statusLine == null || statusLine.isEmpty()) {
                throw new IOException("Empty HTTP status line from " + hostHeader);
            }
            String[] statusParts = statusLine.trim().split("\\s+");
            int code = -1;
            if (statusParts.length >= 2) {
                try {
                    code = Integer.parseInt(statusParts[1]);
                } catch (NumberFormatException err) {
                    logWarn("CoreNet", "parseHttpStatusCode", err);
                }
            }
            if (code <= 0) {
                throw new IOException("Invalid HTTP status line: " + statusLine);
            }

            int contentLength = -1;
            boolean chunked = false;
            String contentType = "";
            String headerLine;
            while ((headerLine = readHttpLine(bis)) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon <= 0) continue;
                String name = headerLine.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT);
                String val = headerLine.substring(colon + 1).trim();
                if ("content-length".equals(name)) {
                    try {
                        contentLength = Integer.parseInt(val);
                    } catch (NumberFormatException err) {
                        logWarn("CoreNet", "parseContentLength", err);
                    }
                } else if ("transfer-encoding".equals(name) && val.toLowerCase(java.util.Locale.ROOT).contains("chunked")) {
                    chunked = true;
                } else if ("content-type".equals(name)) {
                    contentType = val;
                }
            }

            byte[] respBytes;
            if (chunked) {
                respBytes = readHttpChunkedBody(bis);
            } else if (contentLength >= 0) {
                respBytes = readHttpExactOrEof(bis, contentLength);
            } else {
                respBytes = readAllBytes(bis);
            }
            return new HttpWireResponse(code, new String(respBytes, StandardCharsets.UTF_8), contentType);
        } catch (Throwable t) {
            if (t instanceof HttpDispatchException) throw (HttpDispatchException) t;
            throw new HttpDispatchException(requestSent, t);
        }
    }

    static HttpWireResponse executeHttpRequest(
            Context ctx,
            String urlStr,
            String method,
            Map<String, String> headers,
            byte[] body,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        URL u = new URL(urlStr);
        Context effectiveCtx = ctx != null ? ctx : sAppContext;
        if ("http".equalsIgnoreCase(u.getProtocol())) {
            LocalLanInterface softAp = findUnregisteredSoftApInterface(effectiveCtx, u.getHost());
            if (softAp != null) {
                return executeBoundInterfaceHttp(u, method, headers, body, softAp, connectTimeoutMs, readTimeoutMs);
            }
        }
        HttpURLConnection conn = null;
        boolean requestSent = false;
        try {
            conn = openLanAwareConnection(u);
            if (ConfigManager.isUsbLoopbackUrl(urlStr)
                    || !isIdempotentReadMethod(method)
                    || (urlStr != null && (urlStr.contains("/api/exoskeleton/mobile/status")
                            || urlStr.contains(ExoE2eeCrypto.E2EE_ENDPOINT_PATH)))) {
                conn.setInstanceFollowRedirects(false);
            }
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                if (!isIdempotentReadMethod(method)) {
                    // 禁用 JDK HttpURLConnection 在服务端读完 POST 后断链时的底层静默自动重发！
                    conn.setFixedLengthStreamingMode(body.length);
                    if (headers == null || !headers.containsKey("Connection")) {
                        conn.setRequestProperty("Connection", "close");
                    }
                }
                conn.connect();
                try (OutputStream os = conn.getOutputStream()) {
                    // A partial write or a close failure can still reach the other end.
                    requestSent = true;
                    os.write(body);
                    os.flush();
                }
            } else {
                conn.connect();
                if (!isIdempotentReadMethod(method)) {
                    requestSent = true;
                }
            }
            int code = conn.getResponseCode();
            String contentType = conn.getContentType();
            String respBody = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            return new HttpWireResponse(code, respBody, contentType);
        } catch (Throwable t) {
            if (t instanceof HttpDispatchException) throw (HttpDispatchException) t;
            throw new HttpDispatchException(requestSent, t);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] arr = baos.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.US_ASCII);
            }
            baos.write(b);
            prev = b;
        }
        if (baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] readHttpExactOrEof(InputStream in, int len) throws IOException {
        if (len <= 0) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(len, 65536));
        byte[] buf = new byte[4096];
        int remaining = len;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
        return out.toByteArray();
    }

    private static byte[] readHttpChunkedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readHttpLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hex.isEmpty()) continue;
            int size = Integer.parseInt(hex, 16);
            if (size <= 0) {
                readHttpLine(in);
                break;
            }
            out.write(readHttpExactOrEof(in, size));
            readHttpLine(in);
        }
        return out.toByteArray();
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /**
     * 物理网络候选描述（纯 JVM 可单测）：用于在不依赖 Android ConnectivityManager 的情况下，
     * 验证对局域网目标严格跳过 TRANSPORT_VPN 并命中同网段物理网卡。
     */
    static final class PhysicalLanNetworkDesc {
        final String id;
        final boolean isVpn;
        final boolean isPhysicalLan;
        final List<String> ipv4Cidrs; // e.g. "192.168.1.25/24"
        final javax.net.SocketFactory socketFactory;

        PhysicalLanNetworkDesc(
                String id,
                boolean isVpn,
                boolean isPhysicalLan,
                List<String> ipv4Cidrs,
                javax.net.SocketFactory socketFactory
        ) {
            this.id = id != null ? id : "";
            this.isVpn = isVpn;
            this.isPhysicalLan = isPhysicalLan;
            this.ipv4Cidrs = ipv4Cidrs != null ? ipv4Cidrs : Collections.emptyList();
            this.socketFactory = socketFactory;
        }
    }

    /**
     * 纯算法选择绕过 TRANSPORT_VPN 的物理局域网 SocketFactory 候选：
     * 1. 仅对 RFC1918 私网局域网 IPv4（排除 127.x 回环与公网/中转目标）执行绕过；
     * 2. 严格跳过所有 TRANSPORT_VPN 网络；
     * 3. 优先匹配同 CIDR 网段的物理局域网（Wi-Fi / 以太网 / USB），无匹配返回 null 安全回退。
     */
    static PhysicalLanNetworkDesc selectPhysicalLanNetworkDesc(
            String host,
            List<PhysicalLanNetworkDesc> candidates
    ) {
        if (host == null || host.startsWith("127.") || parseIpv4Int(host) == null
                || !isRfc1918PrivateLanHost(host) || candidates == null || candidates.isEmpty()) {
            return null;
        }
        PhysicalLanNetworkDesc fallbackPhysical = null;
        for (PhysicalLanNetworkDesc desc : candidates) {
            if (desc == null || desc.isVpn || !desc.isPhysicalLan) continue;
            if (fallbackPhysical == null && desc.socketFactory != null) {
                fallbackPhysical = desc;
            }
            for (String cidr : desc.ipv4Cidrs) {
                if (cidr == null) continue;
                int slash = cidr.indexOf('/');
                if (slash <= 0 || slash + 1 >= cidr.length()) continue;
                String ifaceIp = cidr.substring(0, slash).trim();
                int prefixLen;
                try {
                    prefixLen = Integer.parseInt(cidr.substring(slash + 1).trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (ipv4InCidr(host, ifaceIp, prefixLen)) {
                    return desc;
                }
            }
        }
        return fallbackPhysical;
    }

    enum LanSocketRouteKind {
        EXACT_PHYSICAL_NET,
        SOFT_AP_INTERFACE,
        FALLBACK_WIFI_NET,
        DEFAULT_SOCKET
    }

    /**
     * 纯算法决策局域网 Raw Socket 选路优先级（纯 JVM 可单测）：
     * 1. ConnectivityManager 中非 VPN 且精确 CIDR 匹配的物理局域网；
     * 2. SoftAP / 手机热点网段 CIDR 匹配的本地接口（必须排在家用 Wi-Fi 兜底之前，防止 Wi-Fi+热点混开时 WS 掉进黑洞）；
     * 3. 家用 Wi-Fi 兜底网络；
     * 4. 默认 Socket。
     */
    static LanSocketRouteKind decideLanRawSocketRoute(
            String host,
            List<PhysicalLanNetworkDesc> cmNetworks,
            List<LocalLanInterface> localIfaces
    ) {
        if (host == null || host.startsWith("127.") || parseIpv4Int(host) == null
                || !isRfc1918PrivateLanHost(host)) {
            return LanSocketRouteKind.DEFAULT_SOCKET;
        }
        boolean hasFallbackWifi = false;
        if (cmNetworks != null) {
            for (PhysicalLanNetworkDesc desc : cmNetworks) {
                if (desc == null || desc.isVpn || !desc.isPhysicalLan) continue;
                if (desc.socketFactory != null) {
                    hasFallbackWifi = true;
                }
                for (String cidr : desc.ipv4Cidrs) {
                    if (cidr == null) continue;
                    int slash = cidr.indexOf('/');
                    if (slash <= 0 || slash + 1 >= cidr.length()) continue;
                    String ifaceIp = cidr.substring(0, slash).trim();
                    int prefixLen;
                    try {
                        prefixLen = Integer.parseInt(cidr.substring(slash + 1).trim());
                    } catch (NumberFormatException ignored) {
                        continue;
                    }
                    if (ipv4InCidr(host, ifaceIp, prefixLen)) {
                        return LanSocketRouteKind.EXACT_PHYSICAL_NET;
                    }
                }
            }
        }
        if (localIfaces != null) {
            for (LocalLanInterface iface : localIfaces) {
                if (iface != null && iface.inet4 != null
                        && ipv4InCidr(host, iface.inet4.getHostAddress(), iface.prefixLen)) {
                    return LanSocketRouteKind.SOFT_AP_INTERFACE;
                }
            }
        }
        return hasFallbackWifi ? LanSocketRouteKind.FALLBACK_WIFI_NET : LanSocketRouteKind.DEFAULT_SOCKET;
    }

    private static Network findMatchingPhysicalLanNetwork(Context ctx, String host) {
        return findMatchingPhysicalLanNetwork(ctx, host, true);
    }

    private static Network findMatchingPhysicalLanNetwork(Context ctx, String host, boolean allowWifiFallback) {
        if (ctx == null || host == null || host.startsWith("127.")
                || parseIpv4Int(host) == null || !isRfc1918PrivateLanHost(host)) {
            return null;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return null;
            Network fallbackWifiNet = null;
            for (Network net : networks) {
                if (net == null) continue;
                NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    continue;
                }
                boolean isPhysicalLan = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB);
                if (!isPhysicalLan) continue;
                if (fallbackWifiNet == null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    fallbackWifiNet = net;
                }

                LinkProperties lp = cm.getLinkProperties(net);
                if (lp == null) continue;
                List<LinkAddress> linkAddrs = lp.getLinkAddresses();
                if (linkAddrs == null) continue;
                for (LinkAddress la : linkAddrs) {
                    if (la == null || !(la.getAddress() instanceof Inet4Address)) continue;
                    String ifaceIp = la.getAddress().getHostAddress();
                    if (ipv4InCidr(host, ifaceIp, la.getPrefixLength())) {
                        return net;
                    }
                }
            }
            return allowWifiFallback ? fallbackWifiNet : null;
        } catch (Throwable err) {
            logWarn("CoreNet", "findMatchingPhysicalLanNetwork", err);
            return null;
        }
    }

    /**
     * 对齐 openLanAwareConnection 的局域网绕过 TRANSPORT_VPN 底层 TCP Socket 工厂（供 ExoE2eeStreamClient 复用）：
     * 1. 目标为局域网私网 IP 时，优先通过精确 CIDR 匹配的非 VPN 物理 Network.getSocketFactory() 建连；
     * 2. Wi-Fi 与手机热点混开时，将 SoftAP 热点网段接口排在家用 Wi-Fi 兜底之前，防止 WS 掉进黑洞；
     * 3. 其次尝试家用 Wi-Fi 兜底物理网络；
     * 4. 非局域网目标、低版本系统、无权限或物理工厂异常时，安全无缝回退至标准 Socket。
     */
    static Socket openLanAwareRawSocket(Context ctx, String host, int port, int connectTimeoutMs) throws IOException {
        Context effectiveCtx = ctx != null ? ctx : sAppContext;
        if (host != null && !host.startsWith("127.") && parseIpv4Int(host) != null && isRfc1918PrivateLanHost(host)) {
            Network exactPhysicalNet = findMatchingPhysicalLanNetwork(effectiveCtx, host, false);
            if (exactPhysicalNet != null) {
                Socket netSock = null;
                try {
                    javax.net.SocketFactory sf = exactPhysicalNet.getSocketFactory();
                    if (sf != null) {
                        netSock = sf.createSocket();
                        netSock.setTcpNoDelay(true);
                        netSock.connect(new InetSocketAddress(host, port), connectTimeoutMs);
                        return netSock;
                    }
                } catch (Throwable err) {
                    if (netSock != null) {
                        try { netSock.close(); } catch (Throwable ignored) {}
                    }
                    logWarn("CoreNet", "openLanAwareRawSocket:exactPhysicalFallback", err);
                }
            }
            // SoftAP 热点网段接口排在家用 Wi-Fi 兜底之前，防止 Wi-Fi+热点混开时误绑家用 Wi-Fi 掉进黑洞
            LocalLanInterface softAp = findUnregisteredSoftApInterface(effectiveCtx, host);
            if (softAp != null && softAp.inet4 != null) {
                Socket apSock = new Socket();
                try {
                    apSock.setTcpNoDelay(true);
                    apSock.bind(new InetSocketAddress(softAp.inet4, 0));
                    apSock.connect(new InetSocketAddress(host, port), connectTimeoutMs);
                    return apSock;
                } catch (Throwable err) {
                    try { apSock.close(); } catch (Throwable ignored) {}
                    if (err instanceof IOException) throw (IOException) err;
                    throw new IOException(err);
                }
            }
            Network fallbackWifiNet = findMatchingPhysicalLanNetwork(effectiveCtx, host, true);
            if (fallbackWifiNet != null) {
                Socket wifiSock = null;
                try {
                    javax.net.SocketFactory sf = fallbackWifiNet.getSocketFactory();
                    if (sf != null) {
                        wifiSock = sf.createSocket();
                        wifiSock.setTcpNoDelay(true);
                        wifiSock.connect(new InetSocketAddress(host, port), connectTimeoutMs);
                        return wifiSock;
                    }
                } catch (Throwable err) {
                    if (wifiSock != null) {
                        try { wifiSock.close(); } catch (Throwable ignored) {}
                    }
                    logWarn("CoreNet", "openLanAwareRawSocket:wifiFallback", err);
                }
            }
        }
        Socket raw = new Socket();
        try {
            raw.setTcpNoDelay(true);
            raw.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            return raw;
        } catch (Throwable err) {
            try { raw.close(); } catch (Throwable ignored) {}
            if (err instanceof IOException) throw (IOException) err;
            throw new IOException(err);
        }
    }

    private static HttpURLConnection openLanAwareConnection(URL url) throws Exception {
        String host = url != null ? url.getHost() : null;
        Context app = sAppContext;
        if (app != null && host != null && !host.startsWith("127.") && parseIpv4Int(host) != null) {
            Network exactNet = findMatchingPhysicalLanNetwork(app, host, false);
            Network chosen = exactNet;
            if (chosen == null && findUnregisteredSoftApInterface(app, host) == null) {
                chosen = findMatchingPhysicalLanNetwork(app, host, true);
            }
            if (chosen != null) {
                try {
                    return (HttpURLConnection) chosen.openConnection(url, Proxy.NO_PROXY);
                } catch (Throwable err) {
                    logWarn("CoreNet", "openLanAwareConnection", err);
                }
            }
        }
        return (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
    }

    static boolean shouldReadProcNetArp(int sdkInt) {
        return sdkInt < 29;
    }

    static List<String> parseNeighborIpsFromArpAndIpNeigh(String procArpText, String ipNeighText) {
        Set<String> ips = new LinkedHashSet<>();
        for (String src : new String[]{procArpText, ipNeighText}) {
            if (src == null || src.isEmpty()) continue;
            for (String line : src.split("\\r?\\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("IP address")) continue;
                if (trimmed.contains("00:00:00:00:00:00") || trimmed.contains("FAILED") || trimmed.contains("INCOMPLETE")) {
                    continue;
                }
                Matcher m = IPV4_PATTERN.matcher(trimmed);
                if (m.find()) {
                    String ip = m.group(1);
                    if (!"0.0.0.0".equals(ip) && isLocalOrVirtualLanHost(ip)) {
                        ips.add(ip);
                    }
                }
            }
        }
        return new ArrayList<>(ips);
    }

    static boolean isUrgentCommandText(String cmd) {
        if (cmd == null) return false;
        String trimmed = cmd.trim();
        if (trimmed.isEmpty()) return false;
        return trimmed.startsWith("⚡")
                || trimmed.contains("急单：")
                || trimmed.contains("急单:")
                || trimmed.contains("加急：")
                || trimmed.contains("加急:");
    }

    static JSONObject buildContractV2CommandPayload(
            String text,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey
    ) {
        return buildContractV2CommandPayload(
                text, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey, false);
    }

    static JSONObject buildContractV2CommandPayload(
            String text,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            boolean urgent
    ) {
        return buildContractV2CommandPayload(
                text, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey, urgent,
                null, null, null, 0);
    }

    static JSONObject buildContractV2CommandPayload(
            String text,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            boolean urgent,
            String requestId,
            String mobileSessionId,
            String mobileSessionTitle,
            int waitMs
    ) {
        return buildContractV2CommandPayload(
                text, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey,
                urgent, requestId, mobileSessionId, mobileSessionTitle, waitMs, null);
    }

    static JSONObject buildContractV2CommandPayload(
            String text,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            boolean urgent,
            String requestId,
            String mobileSessionId,
            String mobileSessionTitle,
            int waitMs,
            DelegateOptions options
    ) {
        JSONObject payload = new JSONObject();
        try {
            String cmd = text != null ? text.trim() : "";
            String resolvedReqId = (requestId != null && !requestId.trim().isEmpty())
                    ? requestId.trim() : UUID.randomUUID().toString();
            payload.put("path", "/remote/command");
            payload.put("method", "POST");
            payload.put("text", cmd);
            payload.put("command", cmd);
            payload.put("channel", "shellmind");
            payload.put("contractVersion", 2);
            payload.put("contextMode", contextMode != null && !contextMode.isEmpty() ? contextMode : "life");
            payload.put("tier", tier != null && !tier.isEmpty() ? tier : "auto");
            payload.put("escalateToMainBrain", escalateToMainBrain);
            payload.put("stripL1DraftAdvice", stripL1DraftAdvice);
            payload.put("urgent", urgent || isUrgentCommandText(cmd));
            payload.put("requestId", resolvedReqId);
            if (mobileSessionId != null && !mobileSessionId.trim().isEmpty()) {
                payload.put("mobileSessionId", mobileSessionId.trim());
            }
            if (mobileSessionTitle != null && !mobileSessionTitle.trim().isEmpty()) {
                payload.put("mobileSessionTitle", mobileSessionTitle.trim());
            }
            if (waitMs > 0) {
                payload.put("waitMs", waitMs);
            }
            if (options != null) {
                if (options.preferFallbackFlash) {
                    payload.put("preferFallbackFlash", true);
                }
                if (options.skipMobileTools) {
                    payload.put("skipMobileTools", true);
                }
                if (options.userApprovedOnce) {
                    payload.put("userApprovedOnce", true);
                }
                if (options.resumeAfterHandoff) {
                    payload.put("resumeAfterHandoff", true);
                }
            }
            try {
                if (android.os.Build.MODEL != null) payload.put("senderId", android.os.Build.MODEL);
            } catch (Throwable err) {
                logWarn("CoreNet", "putSenderId", err);
            }
            payload.put("idempotencyKey", (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                    ? idempotencyKey.trim() : ("cmd:" + UUID.randomUUID().toString()));
        } catch (Throwable err) {
            logWarn("CoreNet", "buildCommandPayload", err);
        }
        return payload;
    }

    static List<String> parseHubDiscoveryReply(String jsonBody, String senderIp) {
        return ExoPairingDiscoveryClient.parseHubDiscoveryReply(jsonBody, senderIp, null);
    }

    static List<String> parseHubDiscoveryReply(String jsonBody, String senderIp, String localDeviceId) {
        return ExoPairingDiscoveryClient.parseHubDiscoveryReply(jsonBody, senderIp, localDeviceId);
    }

    static void mergeAndSaveCandidateUrls(Context ctx, List<String> newUrls) {
        ExoPairingDiscoveryClient.mergeAndSaveCandidateUrls(ctx, newUrls);
    }

    static String resolveLocalDeviceId(Context ctx) {
        String name = resolveLocalDeviceName();
        if (ctx == null) return "shellmind-android";
        String id = "";
        try {
            id = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
        } catch (Throwable err) {
            logWarn("CoreNet", "resolveAndroidId", err);
        }
        if (id == null || id.trim().isEmpty()) {
            id = "shellmind-" + Math.abs(name.hashCode());
        }
        return id.trim();
    }

    static String resolveLocalDeviceName() {
        try {
            if (Build.MODEL != null && !Build.MODEL.trim().isEmpty()) {
                return Build.MODEL.trim();
            }
        } catch (Throwable err) {
            logWarn("CoreNet", "resolveDeviceName", err);
        }
        return "Android-Phone";
    }

    static boolean isHotspotInterfaceName(String ifName) {
        return ExoPairingDiscoveryClient.isHotspotInterfaceName(ifName);
    }

    static boolean isWlanOrHotspotInterfaceName(String ifName) {
        return ExoPairingDiscoveryClient.isWlanOrHotspotInterfaceName(ifName);
    }

    public static boolean isMobileHotspotActive(Context ctx) {
        return ExoPairingDiscoveryClient.isMobileHotspotActive(ctx);
    }

    static String buildScanNotFoundGuidance(boolean isHotspotActive) {
        return ExoPairingDiscoveryClient.buildScanNotFoundGuidance(isHotspotActive);
    }

    static List<Integer> collectFallbackProbePorts(String savedUrl, String savedCandidatesCsv) {
        return ExoPairingDiscoveryClient.collectFallbackProbePorts(savedUrl, savedCandidatesCsv);
    }

    public static String discoverDesktopExoUrl(Context ctx) {
        return ExoPairingDiscoveryClient.discoverDesktopExoUrl(ctx);
    }

    static boolean isDiscoverySuccessText(String disc) {
        return ExoPairingDiscoveryClient.isDiscoverySuccessText(disc);
    }

    static boolean isValidPingBody(String body) {
        return ExoPairingDiscoveryClient.isValidPingBody(body);
    }

    public static String generateVerifyCode4() {
        return ExoPairingDiscoveryClient.generateVerifyCode4();
    }

    public static DesktopPairResult requestDesktopPairApproval(Context ctx, String baseUrl, String verifyCode) {
        return ExoPairingDiscoveryClient.requestDesktopPairApproval(ctx, baseUrl, verifyCode, null, null, 1500L, 60_000L);
    }

    public static DesktopPairResult requestDesktopPairApproval(
            Context ctx, String baseUrl, String verifyCode, AtomicBoolean cancelFlag,
            java.util.function.Consumer<String> onPendingCodeCallback) {
        return ExoPairingDiscoveryClient.requestDesktopPairApproval(
                ctx, baseUrl, verifyCode, cancelFlag, onPendingCodeCallback, 1500L, 60_000L);
    }

    static DesktopPairResult requestDesktopPairApproval(
            Context ctx, String baseUrl, String verifyCode, AtomicBoolean cancelFlag,
            java.util.function.Consumer<String> onPendingCodeCallback, long pollIntervalMs, long maxWaitMs) {
        return ExoPairingDiscoveryClient.requestDesktopPairApproval(
                ctx, baseUrl, verifyCode, cancelFlag, onPendingCodeCallback, pollIntervalMs, maxWaitMs);
    }

    public static DesktopPairResult pairWithDesktopCode(Context ctx, String baseUrl, String sixDigitCode) {
        return ExoPairingDiscoveryClient.pairWithDesktopCode(ctx, baseUrl, sixDigitCode);
    }

    static JSONObject parseJsonSafe(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw.trim());
        } catch (Throwable err) {
            logWarn("Json", "parseJsonSafe", err);
            return null;
        }
    }

    public static synchronized void registerNetworkChangeListener(Context ctx, Runnable onNetworkChanged) {
        if (ctx == null || onNetworkChanged == null) return;
        Context app = ctx.getApplicationContext();
        captureAppContext(app);
        if (!ConfigManager.isPartEnabled(app, "exo-remote") || ConfigManager.isCleanShieldStealthActive(app)) {
            unregisterNetworkChangeListener(app);
            return;
        }
        unregisterNetworkChangeListener(app);
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            final Handler handler = new Handler(Looper.getMainLooper());
            networkDebounceHandler = handler;
            final long registeredAtMs = System.currentTimeMillis();
            final String[] lastSignature = {""};

            final Runnable dispatchDebounced = () -> {
                if (ConfigManager.isCleanShieldStealthActive(app)
                        || !ConfigManager.isPartEnabled(app, "exo-remote")) {
                    return;
                }
                if (System.currentTimeMillis() - registeredAtMs < 1000L) {
                    return;
                }
                Runnable prev = pendingNetworkChangeRunnable;
                if (prev != null) {
                    handler.removeCallbacks(prev);
                }
                Runnable next = () -> {
                    if (ConfigManager.isCleanShieldStealthActive(app)
                            || !ConfigManager.isPartEnabled(app, "exo-remote")) {
                        return;
                    }
                    try {
                        onNetworkChanged.run();
                    } catch (Throwable err) {
                        logWarn("CoreNet", "onNetworkChangedCallback", err);
                    }
                };
                pendingNetworkChangeRunnable = next;
                handler.postDelayed(next, 800L);
            };

            ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    dispatchDebounced.run();
                }

                @Override
                public void onLost(Network network) {
                    dispatchDebounced.run();
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities nc) {
                    if (nc == null) return;
                    String sig = (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "W" : "")
                            + (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "C" : "")
                            + (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "E" : "")
                            + (nc.hasTransport(NetworkCapabilities.TRANSPORT_USB) ? "U" : "")
                            + (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "V" : "");
                    if (!sig.equals(lastSignature[0])) {
                        boolean hadPrev = !lastSignature[0].isEmpty();
                        lastSignature[0] = sig;
                        if (hadPrev) {
                            dispatchDebounced.run();
                        }
                    }
                }

                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    if (lp == null) return;
                    dispatchDebounced.run();
                }
            };

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(cb);
            } else {
                cm.registerNetworkCallback(new NetworkRequest.Builder().build(), cb);
            }
            activeNetworkCallback = cb;
            activeNetworkCm = cm;
        } catch (Throwable err) {
            logWarn("CoreNet", "registerNetworkCallback", err);
        }
    }

    public static synchronized void unregisterNetworkChangeListener(Context ctx) {
        try {
            if (networkDebounceHandler != null && pendingNetworkChangeRunnable != null) {
                networkDebounceHandler.removeCallbacks(pendingNetworkChangeRunnable);
            }
            pendingNetworkChangeRunnable = null;
        } catch (Throwable err) {
            logWarn("CoreNet", "cancelNetworkDebounce", err);
        }
        ConnectivityManager.NetworkCallback cb = activeNetworkCallback;
        ConnectivityManager cm = activeNetworkCm;
        activeNetworkCallback = null;
        activeNetworkCm = null;
        if (cb != null) {
            try {
                if (cm == null && ctx != null) {
                    cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
                }
                if (cm != null) {
                    cm.unregisterNetworkCallback(cb);
                }
            } catch (Throwable err) {
                logWarn("CoreNet", "unregisterNetworkCallback", err);
            }
        }
    }

    public static synchronized void stopBackgroundNetworkActivity(Context ctx) {
        unregisterNetworkChangeListener(ctx);
        workerLoopStarted.set(false);
        Thread t = mobileWorkerThread;
        mobileWorkerThread = null;
        if (t != null) {
            try {
                t.interrupt();
            } catch (Throwable err) {
                logWarn("CoreNet", "interruptWorkerThread", err);
            }
        }
        ExoStreamHub.stopQuietly();
        RemoteRelayCommandPoller.stopQuietly();
        MobileCompanionServer.stopQuietly();
    }

    private static boolean isDeviceInteractive(Context ctx) {
        if (ctx == null) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static LiveConnectionProbe probeLiveConnectionWithAutoHeal(Context ctx) {
        captureAppContext(ctx);
        if (ctx == null) {
            return new LiveConnectionProbe("UNPAIRED", "", "", "尚未初始化上下文");
        }
        if (ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new LiveConnectionProbe("OFFLINE", "", ConfigManager.getHubDesktopName(ctx),
                    "隐私隐身模式已开启（已暂停所有网络探测，0 流量）");
        }
        String token = ConfigManager.getHubToken(ctx);
        boolean hasToken = !token.isEmpty();
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedUrl = trimSlash(ConfigManager.getHubUrl(ctx));
        String desktopName = ConfigManager.getHubDesktopName(ctx);
        String ws = ConfigManager.getHubWorkspace(ctx);
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        int probeConnMs = cellularOnly ? 900 : 1000;
        int probeReadMs = cellularOnly ? 1200 : 2200;

        // 1a. 优先探测存活的内存易失 USB 隧道；一旦探测不可达立即清空，回退持久 LAN 地址
        if (!ephemeralUsb.isEmpty()) {
            ProbeStatus usbDirect = fetchRemoteStateOnce(ctx, ephemeralUsb, token, ws, probeConnMs, probeReadMs);
            if (usbDirect.httpCode == 404 && !ws.isEmpty()) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
                ws = "";
                usbDirect = fetchRemoteStateOnce(ctx, ephemeralUsb, token, "", probeConnMs, probeReadMs);
            }
            if (usbDirect.authorized) {
                markDesktopOnline();
                if (hasExplicitBootstrapBundle(usbDirect.statePayload)) {
                    applyBootstrapBundle(ctx, usbDirect.statePayload);
                } else if (ConfigManager.getHubUrl(ctx).isEmpty()
                        || !RemoteWebChannelManager.loadConfig(ctx).hasValidUrl()) {
                    maybeSyncBootstrapBundleSilentlyAsync(ctx, ephemeralUsb, token);
                }
                String dn = extractDesktopName(usbDirect.statePayload, ConfigManager.getDesktopName(ctx));
                if (!dn.isEmpty()) ConfigManager.saveDesktopName(ctx, dn);
                ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                return new LiveConnectionProbe("ONLINE", ephemeralUsb, dn,
                        "电脑无线联动在线已连接" + (dn.isEmpty() ? "" : "（" + dn + "）"),
                        usbDirect, false);
            }
            if (usbDirect.httpCode == 401 || usbDirect.httpCode == 403) {
                lastDiscoveryNeedsAuth = true;
                lastDiscoveredHubUrl = ephemeralUsb;
                return new LiveConnectionProbe("AUTH_REQUIRED", ephemeralUsb, desktopName,
                        "已发现电脑端（" + ephemeralUsb + "），等待确认配对完成授权", usbDirect, false);
            }
            if (!usbDirect.reachable) {
                ConfigManager.clearEphemeralUsbHubUrl();
            }
        }

        // 1b. 尝试持久局域网主地址（纯 4G 无热点态直接快跳过局域网私网 IP，保留 Tailscale 快速探测）
        if (!savedUrl.isEmpty() && !shouldFastSkipLanProbe(cellularOnly, savedUrl)) {
            ProbeStatus direct = fetchRemoteStateOnce(ctx, savedUrl, token, ws, probeConnMs, probeReadMs);
            if (direct.httpCode == 404 && !ws.isEmpty()) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
                ws = "";
                direct = fetchRemoteStateOnce(ctx, savedUrl, token, "", probeConnMs, probeReadMs);
            }
            if (direct.authorized) {
                markDesktopOnline();
                String dn = extractDesktopName(direct.statePayload, desktopName);
                if (!dn.isEmpty()) ConfigManager.setHubDesktopName(ctx, dn);
                ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                return new LiveConnectionProbe("ONLINE", savedUrl, dn,
                        "电脑无线联动在线已连接" + (dn.isEmpty() ? "" : "（" + dn + "）"),
                        direct, false);
            }
            if (direct.httpCode == 401 || direct.httpCode == 403) {
                lastDiscoveryNeedsAuth = true;
                lastDiscoveredHubUrl = savedUrl;
                return new LiveConnectionProbe("AUTH_REQUIRED", savedUrl, desktopName,
                        "已发现电脑端（" + savedUrl + "），等待确认配对完成授权", direct, false);
            }
        }

        // 2. 敲不通主地址时，1 秒快速降级尝试已分离保存的其余无线/热点及有线候选地址（互不覆盖）
        String secondaryAuthUrl = "";
        ProbeStatus secondaryAuthProbe = null;
        if (hasToken) {
            List<String> otherCandidates = ConfigManager.getAllSeparatedHubCandidates(ctx);
            for (String cand : otherCandidates) {
                String normCand = trimSlash(cand);
                if (normCand.isEmpty() || normCand.equals(savedUrl) || normCand.equals(ephemeralUsb)) continue;
                if (shouldFastSkipLanProbe(cellularOnly, normCand)) continue;
                ProbeStatus candProbe = fetchRemoteStateOnce(
                        ctx, normCand, token, ws, cellularOnly ? 900 : 1000, cellularOnly ? 1200 : 1500);
                if (candProbe.httpCode == 404 && !ws.isEmpty()) {
                    ConfigManager.saveHubConfig(ctx, null, null, "", null);
                    ws = "";
                    candProbe = fetchRemoteStateOnce(
                            ctx, normCand, token, "", cellularOnly ? 900 : 1000, cellularOnly ? 1200 : 1500);
                }
                if (candProbe.authorized) {
                    markDesktopOnline();
                    ConfigManager.saveExoPairing(ctx, normCand, null, null);
                    String dn = extractDesktopName(candProbe.statePayload, desktopName);
                    if (!dn.isEmpty()) ConfigManager.setHubDesktopName(ctx, dn);
                    ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                    return new LiveConnectionProbe("ONLINE", normCand, dn,
                            "已自动切换至可用电脑连接" + (dn.isEmpty() ? "" : "（" + dn + "）"),
                            candProbe, false);
                }
                if ((candProbe.httpCode == 401 || candProbe.httpCode == 403) && secondaryAuthUrl.isEmpty()) {
                    secondaryAuthUrl = normCand;
                    secondaryAuthProbe = candProbe;
                }
            }
        }

        if (!hasToken) {
            if (lastDiscoveryNeedsAuth && !lastDiscoveredHubUrl.isEmpty()
                    && !shouldFastSkipLanProbe(cellularOnly, lastDiscoveredHubUrl)) {
                ProbeStatus discProbe = fetchRemoteStateOnce(
                        ctx, lastDiscoveredHubUrl, token, "", cellularOnly ? 900 : 1000, cellularOnly ? 1200 : 1800);
                if (discProbe.httpCode == 401 || discProbe.httpCode == 403) {
                    return new LiveConnectionProbe("AUTH_REQUIRED", lastDiscoveredHubUrl, desktopName,
                            "已发现电脑端（" + lastDiscoveredHubUrl + "），等待确认配对完成授权", discProbe, false);
                }
            }
            return new LiveConnectionProbe("UNPAIRED", "", desktopName,
                    "尚未与电脑端配对（点击自动搜寻、1 步弹窗确认或输入 6 位限时配对码即可连接）");
        }

        // 3. 所有历史候选均不通，现场重搜（纯 4G 蜂窝态仅快探 127.0.0.1 USB 隧道与 Tailscale，不扫局域网）
        String disc = discoverDesktopExoUrl(ctx);
        String newUrl = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
        if (!newUrl.isEmpty() && isDiscoverySuccessText(disc)) {
            ProbeStatus healed = fetchRemoteStateOnce(
                    ctx, newUrl, token, ConfigManager.getHubWorkspace(ctx),
                    cellularOnly ? 900 : 1200, cellularOnly ? 1200 : 2500);
            if (healed.authorized) {
                markDesktopOnline();
                String dn = extractDesktopName(healed.statePayload, desktopName);
                if (!dn.isEmpty()) ConfigManager.setHubDesktopName(ctx, dn);
                ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                return new LiveConnectionProbe("ONLINE", newUrl, dn,
                        "已自动切换至可用电脑连接" + (dn.isEmpty() ? "" : "（" + dn + "）"),
                        healed, false);
            }
            if (healed.httpCode == 401 || healed.httpCode == 403) {
                return new LiveConnectionProbe("AUTH_REQUIRED", newUrl, desktopName,
                        "已发现电脑端（" + newUrl + "），需确认配对完成授权", healed, false);
            }
        }

        // 4. 直连全部被防火墙拦截时（如热点撞 Windows Public 防火墙），优先经 :8953 反向中继拉取 /remote/state
        // 纯 4G 无热点态若近期无电脑接入过反向通道，直接跳过 4.5s 等待确保 2 秒内诚实落定离线
        boolean allowReverseProbe = MobileCompanionServer.isRunning()
                && (!cellularOnly || MobileCompanionServer.hasRecentDesktopContact(60_000L));
        if (allowReverseProbe) {
            ProbeStatus rev = fetchRemoteStateViaReverseRelay(ctx, ConfigManager.getHubWorkspace(ctx));
            if (rev != null && rev.authorized) {
                markDesktopOnline();
                String dn = extractDesktopName(rev.statePayload, desktopName);
                if (!dn.isEmpty()) ConfigManager.setHubDesktopName(ctx, dn);
                ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                return new LiveConnectionProbe("ONLINE", !newUrl.isEmpty() ? newUrl : savedUrl, dn,
                        "已通过反向通道连接电脑" + (dn.isEmpty() ? "" : "（" + dn + "）"),
                        rev, true);
            }
            if (rev != null && (rev.httpCode == 401 || rev.httpCode == 403)) {
                return new LiveConnectionProbe("AUTH_REQUIRED", !newUrl.isEmpty() ? newUrl : savedUrl, desktopName,
                        "已通过反向通道连接电脑，需确认配对完成授权", rev, true);
            }
        }

        if (!secondaryAuthUrl.isEmpty()) {
            lastDiscoveryNeedsAuth = true;
            lastDiscoveredHubUrl = secondaryAuthUrl;
            return new LiveConnectionProbe("AUTH_REQUIRED", secondaryAuthUrl, desktopName,
                    "已发现电脑端（" + secondaryAuthUrl + "），等待确认配对完成授权", secondaryAuthProbe, false);
        }

        if (lastDiscoveryNeedsAuth) {
            String authUrl = !lastDiscoveredHubUrl.isEmpty() ? lastDiscoveredHubUrl : newUrl;
            return new LiveConnectionProbe("AUTH_REQUIRED", authUrl, desktopName,
                    "已发现电脑端（" + authUrl + "），需确认配对完成授权");
        }

        markDesktopOffline();
        return new LiveConnectionProbe("OFFLINE", !newUrl.isEmpty() ? newUrl : savedUrl, desktopName,
                "电脑端当前离线或不在同一局域网/热点内");
    }

    private static String extractDesktopName(JSONObject statePayload, String fallback) {
        if (statePayload != null) {
            JSONObject board = statePayload.optJSONObject("board");
            String dn = firstNonEmpty(
                    statePayload.optString("desktopName", ""),
                    statePayload.optString("hostName", ""),
                    statePayload.optString("machineName", ""),
                    board != null ? board.optString("desktopName", "") : "");
            if (!dn.isEmpty()) return dn;
        }
        return fallback != null ? fallback : "";
    }

    static JSONObject buildFetchRemoteStateRelayPayload(long sinceSeq, String workspaceDir) {
        long safeSeq = Math.max(0L, sinceSeq);
        String relPath = appendWorkspaceQuery("/remote/state?sinceSeq=" + safeSeq, workspaceDir);
        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "GET");
            relayPayload.put("sinceSeq", safeSeq);
            if (workspaceDir != null && !workspaceDir.trim().isEmpty()) {
                relayPayload.put("workspaceDir", workspaceDir.trim());
            }
        } catch (Throwable err) {
            logWarn("CoreNet", "buildFetchRemoteStateRelayPayload", err);
        }
        return relayPayload;
    }

    static ProbeStatus parseReverseStateResponse(Context ctx, JSONObject revResp) {
        if (revResp == null) return null;
        JSONObject normalized = normalizeReverseDialogueResponse(revResp);
        if (normalized == null) return null;
        int code = normalized.optInt("httpCode", 200);
        if (code == 401 || code == 403) {
            return new ProbeStatus(true, false, code,
                    "桌面端在线（反向通道已通，等待更新配对密钥）", null);
        }
        if (normalized.optBoolean("ok", false) && code >= 200 && code < 300) {
            long seq = extractStateLatestSeq(normalized, lastSeq);
            if (seq > lastSeq) lastSeq = seq;
            if (ctx != null) {
                if (hasExplicitBootstrapBundle(normalized)) {
                    applyBootstrapBundle(ctx, normalized);
                }
                List<JSONObject> approvals = extractPendingApprovals(normalized);
                if (!approvals.isEmpty()) {
                    OverlayHudManager.renderExoApproval(ctx, approvals.get(0));
                }
                JSONObject activeQ = extractOpenQuestion(normalized);
                if (activeQ != null) {
                    OverlayHudManager.renderExoQuestion(ctx, activeQ);
                }
            }
            return new ProbeStatus(true, true, code,
                    "桌面端经反向通道在线已连接 (seq=" + lastSeq + ")", normalized);
        }
        return new ProbeStatus(true, false, code,
                "桌面端反向通道返回 HTTP " + code + ": " + normalized.optString("error", ""), normalized);
    }

    static ProbeStatus fetchRemoteStateViaReverseRelay(Context ctx, String ws) {
        if (!MobileCompanionServer.isRunning()) return null;
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) return null;
        if (ctx != null && ConfigManager.getHubToken(ctx).isEmpty()) return null;
        JSONObject relayPayload = buildFetchRemoteStateRelayPayload(lastSeq, ws);
        JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 4500L);
        ProbeStatus first = parseReverseStateResponse(ctx, revResp);
        if (first != null && first.httpCode == 404 && ws != null && !ws.trim().isEmpty()) {
            if (ctx != null) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
            }
            JSONObject retryPayload = buildFetchRemoteStateRelayPayload(lastSeq, "");
            JSONObject retryResp = MobileCompanionServer.enqueueReverseCommandAndAwait(retryPayload, 4500L);
            ProbeStatus retry = parseReverseStateResponse(ctx, retryResp);
            if (retry != null) return retry;
        }
        return first;
    }

    public static ProbeStatus probeAndFetchState(Context ctx, boolean resetSeq) {
        captureAppContext(ctx);
        if (ctx == null) {
            return new ProbeStatus(false, false, 0,
                    "尚未配对电脑（可在" + ProductTruthRegistry.PATH_MY_PC + "完成配对）", null);
        }
        if (!ConfigManager.isPartEnabled(ctx, "exo-remote")) {
            return new ProbeStatus(false, false, 0, "电脑无线联动开关已关闭", null);
        }
        if (ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ProbeStatus(false, false, 0, "隐私隐身模式已开启，已暂停网络探测", null);
        }
        if (resetSeq) lastSeq = 0;
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedLan = trimSlash(ConfigManager.getHubUrl(ctx));
        String token = ConfigManager.getHubToken(ctx);
        String ws = ConfigManager.getHubWorkspace(ctx);
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        boolean allowReverseWhenNeeded = !token.isEmpty() && MobileCompanionServer.isRunning()
                && (!cellularOnly || MobileCompanionServer.hasRecentDesktopContact(60_000L));

        ProbeStatus first = null;
        if (!ephemeralUsb.isEmpty()) {
            first = fetchRemoteStateOnce(ctx, ephemeralUsb, token, ws,
                    cellularOnly ? 900 : 1500, cellularOnly ? 1200 : 3500);
            if (first.httpCode == 404 && !ws.isEmpty()) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
                ws = "";
                first = fetchRemoteStateOnce(ctx, ephemeralUsb, token, "",
                        cellularOnly ? 900 : 1500, cellularOnly ? 1200 : 3500);
            }
            if (first.authorized) {
                markDesktopOnline();
                ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                return first;
            }
            if (!first.reachable) {
                ConfigManager.clearEphemeralUsbHubUrl();
            } else {
                return first;
            }
        }

        String base = savedLan;
        if (base.isEmpty()) {
            if (allowReverseWhenNeeded) {
                ProbeStatus rev = fetchRemoteStateViaReverseRelay(ctx, ws);
                if (rev != null) {
                    if (rev.authorized) markDesktopOnline();
                    return rev;
                }
            }
            if (lastDiscoveryNeedsAuth && !lastDiscoveredHubUrl.isEmpty()
                    && !shouldFastSkipLanProbe(cellularOnly, lastDiscoveredHubUrl)) {
                return fetchRemoteStateOnce(ctx, lastDiscoveredHubUrl, token, "",
                        cellularOnly ? 900 : 1500, cellularOnly ? 1200 : 3500);
            }
            if (first != null) return first;
            return new ProbeStatus(false, false, 0,
                    "尚未配对电脑（可在" + ProductTruthRegistry.PATH_MY_PC + "完成配对）", null);
        }

        if (shouldFastSkipLanProbe(cellularOnly, base)) {
            first = new ProbeStatus(false, false, -1,
                    "当前仅使用移动网络且未连同一局域网/热点，暂未连上电脑", null);
        } else {
            first = fetchRemoteStateOnce(ctx, base, token, ws,
                    cellularOnly ? 900 : 1500, cellularOnly ? 1200 : 3500);
            if (first.httpCode == 404 && !ws.isEmpty()) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
                first = fetchRemoteStateOnce(ctx, base, token, "",
                        cellularOnly ? 900 : 1500, cellularOnly ? 1200 : 3500);
            }
        }
        if (first.authorized) {
            markDesktopOnline();
            ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
            return first;
        }
        boolean allowReverse = (!first.reachable || first.httpCode == 404 || first.httpCode >= 500)
                && allowReverseWhenNeeded;
        if (allowReverse) {
            ProbeStatus rev = fetchRemoteStateViaReverseRelay(ctx, ConfigManager.getHubWorkspace(ctx));
            if (rev != null) {
                if (rev.authorized) {
                    markDesktopOnline();
                    ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
                }
                return rev;
            }
        }
        return first;
    }

    private static ProbeStatus fetchRemoteStateOnce(Context ctx, String base, String token, String ws) {
        return fetchRemoteStateOnce(ctx, base, token, ws, 1500, 3500);
    }

    private static ProbeStatus fetchRemoteStateOnce(
            Context ctx, String base, String token, String ws, int connectTimeoutMs, int readTimeoutMs) {
        StringBuilder urlSb = new StringBuilder(base)
                .append("/remote/state?sinceSeq=").append(lastSeq);
        if (ws != null && !ws.isEmpty()) {
            urlSb.append("&workspaceDir=").append(encodeQueryParam(ws));
        }

        try {
            Map<String, String> headers = new LinkedHashMap<>();
            if (token != null && !token.isEmpty()) {
                headers.put("Authorization", "Bearer " + token);
            }
            HttpWireResponse resp = executeHttpRequest(
                    ctx, urlSb.toString(), "GET", headers, null, connectTimeoutMs, readTimeoutMs);
            int code = resp.code;
            String body = resp.body;

            if (code >= 200 && code < 300) {
                JSONObject json = body.isEmpty() ? new JSONObject() : new JSONObject(body);
                long seq = extractStateLatestSeq(json, lastSeq);
                if (seq > lastSeq) lastSeq = seq;

                if (ctx != null) {
                    if (hasExplicitBootstrapBundle(json)) {
                        applyBootstrapBundle(ctx, json);
                    }
                    List<JSONObject> approvals = extractPendingApprovals(json);
                    if (!approvals.isEmpty()) {
                        OverlayHudManager.renderExoApproval(ctx, approvals.get(0));
                    }
                    JSONObject activeQ = extractOpenQuestion(json);
                    if (activeQ != null) {
                        OverlayHudManager.renderExoQuestion(ctx, activeQ);
                    }
                }
                return new ProbeStatus(true, true, code,
                        "桌面端 dsh-exoskeleton 在线已连接 (seq=" + lastSeq + ")", json);
            }

            if (code == 401 || code == 403) {
                return new ProbeStatus(true, false, code,
                        "桌面端 dsh-exoskeleton 在线（端口已通，等待填写或更新配对 Token）", null);
            }

            return new ProbeStatus(true, false, code, "桌面端返回 HTTP " + code + ": " + body, null);
        } catch (Throwable e) {
            return new ProbeStatus(false, false, -1,
                    "未连上电脑工作台 (" + base + ": " + e.getMessage() + ")", null);
        }
    }

    static String encodeQueryParam(String val) {
        if (val == null) return "";
        try {
            String androidEncoded = Uri.encode(val);
            if (androidEncoded != null) return androidEncoded;
        } catch (Throwable err) {
            logWarn("CoreNet", "androidUriEncodeFallback", err);
        }
        try {
            return URLEncoder.encode(val, "UTF-8").replace("+", "%20");
        } catch (Throwable ignored) {
            return val;
        }
    }

    public static String sendRemoteCommand(Context ctx, String command, String idempotencyKey) {
        return sendRemoteCommand(ctx, command, "life", "auto", idempotencyKey);
    }

    public static String sendRemoteCommand(
            Context ctx,
            String command,
            String contextMode,
            String tier,
            String idempotencyKey
    ) {
        captureAppContext(ctx);
        String cleanCtx = (contextMode != null && !contextMode.trim().isEmpty()) ? contextMode.trim() : "life";
        String cleanTier = (tier != null && !tier.trim().isEmpty()) ? tier.trim() : "auto";
        DelegateResult res = sendContractCommandInternal(ctx, command, cleanCtx, cleanTier, false, false, idempotencyKey);
        return res.replyMarkdown;
    }

    static String inferRequestedTier(String prompt, boolean escalateToMainBrain) {
        return escalateToMainBrain ? "l3_main" : "auto";
    }

    public static DelegateResult delegatePromptToExo(Context ctx, String prompt, boolean escalateToMainBrain) {
        return delegatePromptToExo(ctx, prompt, escalateToMainBrain, null, null);
    }

    public static DelegateResult delegatePromptToExo(
            Context ctx,
            String prompt,
            boolean escalateToMainBrain,
            String mobileSessionId,
            String mobileSessionTitle
    ) {
        DelegateOptions opts = new DelegateOptions(escalateToMainBrain, mobileSessionId, mobileSessionTitle);
        return delegatePromptWithOptions(ctx, prompt, opts);
    }

    public static DelegateResult delegateEngineeringCommandToExo(
            Context ctx,
            String prompt,
            String mobileSessionId,
            String mobileSessionTitle
    ) {
        DelegateOptions opts = new DelegateOptions(false, mobileSessionId, mobileSessionTitle);
        opts.contextModeOverride = "engineering";
        return delegatePromptWithOptions(ctx, prompt, opts);
    }

    public static DelegateResult delegatePromptWithOptions(
            Context ctx,
            String prompt,
            DelegateOptions options
    ) {
        captureAppContext(ctx);
        DelegateOptions safeOpts = options != null ? options : new DelegateOptions();
        String configuredTier = (ctx != null) ? ConfigManager.getExoPreferredTier(ctx) : "auto";
        String tier = safeOpts.escalateToMainBrain
                ? "l3_main"
                : ((configuredTier != null && !configuredTier.trim().isEmpty()) ? configuredTier.trim() : "auto");
        if (safeOpts.preferFallbackFlash && !safeOpts.escalateToMainBrain) {
            tier = "flash";
        }
        String contextMode = (safeOpts.contextModeOverride != null && !safeOpts.contextModeOverride.trim().isEmpty())
                ? safeOpts.contextModeOverride.trim()
                : ((ctx != null) ? ConfigManager.getExoContextMode(ctx) : "life");
        return sendContractCommandInternal(
                ctx, prompt, contextMode, tier, safeOpts.escalateToMainBrain, false, null,
                safeOpts.mobileSessionId, safeOpts.mobileSessionTitle, safeOpts);
    }

    private static DelegateResult sendContractCommandInternal(
            Context ctx,
            String command,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey
    ) {
        return sendContractCommandInternal(
                ctx, command, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey, null, null, null);
    }

    private static DelegateResult sendContractCommandInternal(
            Context ctx,
            String command,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            String mobileSessionId,
            String mobileSessionTitle,
            DelegateOptions options
    ) {
        if (command == null || command.trim().isEmpty()) {
            return new DelegateResult(false, "空远控命令", tier);
        }
        final String requestId = UUID.randomUUID().toString();
        final String effectiveIdemKey = (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                ? idempotencyKey.trim()
                : ("cmd:" + UUID.randomUUID().toString());
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedLan = trimSlash(ConfigManager.getHubUrl(ctx));
        String base = !ephemeralUsb.isEmpty() ? ephemeralUsb : savedLan;
        boolean tryingEphemeralUsb = !ephemeralUsb.isEmpty();
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        if (base.isEmpty()) {
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                base = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                tryingEphemeralUsb = !base.isEmpty() && ConfigManager.isUsbLoopbackUrl(base);
            }
        }
        if (base.isEmpty()) {
            if (MobileCompanionServer.isRunning()) {
                JSONObject payload = buildContractV2CommandPayload(
                        command, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, effectiveIdemKey,
                        false, requestId, mobileSessionId, mobileSessionTitle, 8000, options);
                String curWs = ConfigManager.getHubWorkspace(ctx);
                if (!curWs.isEmpty()) {
                    try { payload.put("workspaceDir", curWs); } catch (Throwable err) {
     logWarn("CoreNet", "networkOrJsonOp_4", err);
 }
                }
                DelegateResult rev = tryReverseRelay(payload, command, tier, escalateToMainBrain);
                if (rev != null) {
                    return rev;
                }
            }
            return new DelegateResult(false, "尚未配对电脑（可在" + ProductTruthRegistry.PATH_MY_PC + "完成配对）", tier);
        }
        String token = ConfigManager.getHubToken(ctx);
        String ws = ConfigManager.getHubWorkspace(ctx);

        DelegateResult firstAttempt;
        if (!tryingEphemeralUsb && shouldFastSkipLanProbe(cellularOnly, base)) {
            firstAttempt = new DelegateResult(false, "当前仅使用移动网络且未连同一局域网/热点，暂未连上电脑", tier);
        } else {
            firstAttempt = postCommandToBase(ctx, base, token, ws, command,
                    contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, effectiveIdemKey,
                    requestId, mobileSessionId, mobileSessionTitle, false, options);
        }
        if (firstAttempt.accepted) {
            markDesktopOnline();
            return firstAttempt;
        }
        if (tryingEphemeralUsb && firstAttempt.httpCode <= 0) {
            // 临时 USB 隧道已失效：立即清掉易失地址，若有持久 LAN 地址且非纯 4G 立即回退一次
            ConfigManager.clearEphemeralUsbHubUrl();
            if (!savedLan.isEmpty() && !savedLan.equals(base) && !shouldFastSkipLanProbe(cellularOnly, savedLan)) {
                DelegateResult lanRetry = postCommandToBase(ctx, savedLan, token, ConfigManager.getHubWorkspace(ctx),
                        command, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, effectiveIdemKey,
                        requestId, mobileSessionId, mobileSessionTitle, false, options);
                if (lanRetry.accepted) {
                    markDesktopOnline();
                    return lanRetry;
                }
                firstAttempt = lanRetry;
            }
        }
        boolean shouldDiscoverOrRelay = (!firstAttempt.accepted && firstAttempt.httpCode <= 0)
                || firstAttempt.replyMarkdown.startsWith("❌")
                || firstAttempt.httpCode >= 500
                || firstAttempt.httpCode == 408
                || firstAttempt.httpCode == 404
                || firstAttempt.replyMarkdown.contains("HTTP 5")
                || firstAttempt.replyMarkdown.contains("HTTP 408")
                || firstAttempt.replyMarkdown.contains("HTTP 404");
        if (shouldDiscoverOrRelay) {
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                String newBase = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                String freshWs = ConfigManager.getHubWorkspace(ctx);
                DelegateResult retry = postCommandToBase(ctx, newBase, token, freshWs, command,
                        contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, effectiveIdemKey,
                        requestId, mobileSessionId, mobileSessionTitle, false, options);
                if (retry.accepted) {
                    markDesktopOnline();
                    return retry;
                }
                firstAttempt = retry;
            }
            if (MobileCompanionServer.isRunning()) {
                JSONObject payload = buildContractV2CommandPayload(
                        command, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, effectiveIdemKey,
                        false, requestId, mobileSessionId, mobileSessionTitle, 8000, options);
                String freshWs = ConfigManager.getHubWorkspace(ctx);
                if (!freshWs.isEmpty()) {
                    try { payload.put("workspaceDir", freshWs); } catch (Throwable err) {
     logWarn("CoreNet", "networkOrJsonOp_5", err);
 }
                }
                DelegateResult rev = tryReverseRelay(payload, command, tier, escalateToMainBrain);
                if (rev != null) {
                    markDesktopOnline();
                    return rev;
                }
            }
        }
        return firstAttempt;
    }

    static String summarizeCommandPreview(String command) {
        if (command == null) return "";
        String s = command.trim();
        if (s.isEmpty()) return "";
        boolean hadAudioHint = s.contains("语音") || s.contains("audio/wav") || s.contains("录音");
        boolean hadImageHint = s.contains("图片") || s.contains("image/jpeg");
        // Strip internal bracketed upload wrappers and artifact reference lines
        int bracketIdx = s.indexOf("\n\n[");
        if (bracketIdx >= 0) {
            s = s.substring(0, bracketIdx).trim();
        }
        s = s.replaceAll("(?m)^\\s*(artifactPath|previewUrl|artifactId):.*$", "").trim();
        s = s.replaceAll("(?s)\\[手机已上传[^\\]]*\\]", "").trim();
        s = s.replaceAll("请结合本机资产卡[^。\\n]*[。.]?", "").trim();
        s = s.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            if (hadAudioHint) return "语音指令";
            if (hadImageHint) return "图片指令";
            return "";
        }
        if (s.length() > 36) {
            return s.substring(0, 35) + "…";
        }
        return s;
    }

    static DelegateResult formatCommandSuccess(
            String command, String tier, boolean escalateToMainBrain, JSONObject obj, String rawFallback) {
        String shown = rawFallback != null ? rawFallback : "";
        String respTier = tier;
        boolean pending = false;
        boolean hasPendingField = false;
        String requestId = "";
        String desktopSessionId = "";
        String desktopSessionScope = "";
        String desktopModel = "";
        String failureKind = "";
        String stepReached = "";
        String humanReason = "";
        String handoffPackage = "";
        String approvalId = "";
        boolean okFlag = true;
        String status = "";
        if (obj != null) {
            String topTier = firstNonEmpty(
                    obj.optString("effectiveTier", ""),
                    obj.optString("tier", ""));
            JSONObject dataObj = obj.optJSONObject("data");
            String dataTier = dataObj != null
                    ? firstNonEmpty(dataObj.optString("effectiveTier", ""), dataObj.optString("tier", ""))
                    : "";
            if (!dataTier.isEmpty() && (topTier.isEmpty()
                    || "remote".equalsIgnoreCase(topTier)
                    || "route".equalsIgnoreCase(topTier)
                    || "auto".equalsIgnoreCase(topTier))) {
                respTier = dataTier;
            } else if (!topTier.isEmpty()) {
                respTier = topTier;
            }
            okFlag = !obj.has("ok") || obj.optBoolean("ok", true);
            status = firstNonEmpty(
                    obj.optString("status", ""),
                    dataObj != null ? dataObj.optString("status", "") : "").toLowerCase(java.util.Locale.ROOT);
            hasPendingField = obj.has("pending") || (dataObj != null && dataObj.has("pending"));
            pending = obj.has("pending")
                    ? obj.optBoolean("pending", false)
                    : (dataObj != null && dataObj.optBoolean("pending", false));
            requestId = firstNonEmpty(
                    obj.optString("requestId", ""),
                    dataObj != null ? dataObj.optString("requestId", "") : "");
            desktopSessionId = firstNonEmpty(
                    obj.optString("sessionId", ""),
                    dataObj != null ? dataObj.optString("sessionId", "") : "");
            desktopSessionScope = firstNonEmpty(
                    obj.optString("sessionScope", ""),
                    dataObj != null ? dataObj.optString("sessionScope", "") : "");
            desktopModel = firstNonEmpty(
                    obj.optString("model", ""),
                    dataObj != null ? dataObj.optString("model", "") : "");
            failureKind = firstNonEmpty(
                    obj.optString("failureKind", ""),
                    dataObj != null ? dataObj.optString("failureKind", "") : "");
            stepReached = firstNonEmpty(
                    obj.optString("stepReached", ""),
                    dataObj != null ? dataObj.optString("stepReached", "") : "");
            humanReason = firstNonEmpty(
                    obj.optString("humanReason", ""),
                    obj.optString("error", ""),
                    dataObj != null ? dataObj.optString("humanReason", "") : "",
                    dataObj != null ? dataObj.optString("error", "") : "");
            handoffPackage = extractHandoffPackage(sAppContext, obj, dataObj);
            approvalId = firstNonEmpty(
                    obj.optString("approvalId", ""),
                    dataObj != null ? dataObj.optString("approvalId", "") : "");
            String txt = firstNonEmpty(
                    obj.optString("reply", ""),
                    obj.optString("answer", ""),
                    obj.optString("summary", ""),
                    obj.optString("message", ""),
                    dataObj != null ? dataObj.optString("reply", "") : "",
                    dataObj != null ? dataObj.optString("answer", "") : "",
                    dataObj != null ? dataObj.optString("summary", "") : "",
                    dataObj != null ? dataObj.optString("message", "") : "");
            if (!txt.isEmpty()) shown = txt;
        }
        boolean isFailure = !okFlag || "error".equals(status) || "input_required".equals(status);
        if (isFailure) {
            failureKind = CommandCoordinator.normalizeFailureKind(failureKind, approvalId, handoffPackage);
            String errText = !humanReason.isEmpty() ? humanReason : (!shown.isEmpty() ? shown : "电脑端未能完成执行");
            return new DelegateResult(false, errText, respTier, 200,
                    false, requestId, desktopSessionId, desktopSessionScope, desktopModel,
                    failureKind, stepReached, humanReason, handoffPackage, approvalId);
        }
        boolean isRealAiReply = !pending && ("life".equals(desktopSessionScope) || hasPendingField);
        String finalMarkdown;
        if (pending) {
            finalMarkdown = !shown.isEmpty() ? shown : "电脑端 AI 正在思考中…";
        } else if (isRealAiReply) {
            finalMarkdown = !shown.isEmpty() ? shown : "已完成";
        } else {
            String preview = summarizeCommandPreview(command);
            String prefix = escalateToMainBrain
                    ? "已发送给电脑端仔细思考：\n"
                    : (!preview.isEmpty()
                            ? ("电脑工作台已接收 `" + preview + "`：\n")
                            : "电脑工作台已接收指令：\n");
            finalMarkdown = shown.isEmpty() ? prefix + "OK" : (prefix + shown);
        }
        return new DelegateResult(true, finalMarkdown, respTier, 200,
                pending, requestId, desktopSessionId, desktopSessionScope, desktopModel,
                failureKind, stepReached, humanReason, handoffPackage, approvalId);
    }

    static DelegateResult parseReverseRelayResult(
            String command, String tier, boolean escalateToMainBrain, JSONObject revResp) {
        if (revResp == null) return null;
        JSONObject dataObj = revResp.optJSONObject("data");
        String err = firstNonEmpty(
                revResp.optString("error", ""),
                dataObj != null ? dataObj.optString("error", "") : "");
        Object rawOuterStatus = revResp.opt("status");
        String outerStatusStr = (rawOuterStatus instanceof String) ? ((String) rawOuterStatus).trim() : "";
        int httpStatus = (rawOuterStatus instanceof Number) ? ((Number) rawOuterStatus).intValue() : 200;
        String dataStatusStr = dataObj != null ? dataObj.optString("status", "").trim() : "";
        boolean outerOk = !revResp.has("ok") || revResp.optBoolean("ok", true);
        boolean dataOk = dataObj == null || !dataObj.has("ok") || dataObj.optBoolean("ok", true);

        boolean isFailure = !err.isEmpty()
                || !outerOk
                || !dataOk
                || httpStatus >= 400
                || "error".equalsIgnoreCase(outerStatusStr)
                || "failed".equalsIgnoreCase(outerStatusStr)
                || "input_required".equalsIgnoreCase(outerStatusStr)
                || "error".equalsIgnoreCase(dataStatusStr)
                || "failed".equalsIgnoreCase(dataStatusStr)
                || "input_required".equalsIgnoreCase(dataStatusStr);
        if (isFailure) {
            String reqId = firstNonEmpty(
                    revResp.optString("requestId", ""),
                    dataObj != null ? dataObj.optString("requestId", "") : "");
            String sessId = firstNonEmpty(
                    revResp.optString("sessionId", ""),
                    dataObj != null ? dataObj.optString("sessionId", "") : "");
            String sessScope = firstNonEmpty(
                    revResp.optString("sessionScope", ""),
                    dataObj != null ? dataObj.optString("sessionScope", "") : "");
            String model = firstNonEmpty(
                    revResp.optString("model", ""),
                    dataObj != null ? dataObj.optString("model", "") : "");
            String stepReached = firstNonEmpty(
                    revResp.optString("stepReached", ""),
                    dataObj != null ? dataObj.optString("stepReached", "") : "");
            String approvalId = firstNonEmpty(
                    revResp.optString("approvalId", ""),
                    dataObj != null ? dataObj.optString("approvalId", "") : "");
            String handoffPkg = extractHandoffPackage(sAppContext, revResp, dataObj);
            String rawFailureKind = firstNonEmpty(
                    revResp.optString("failureKind", ""),
                    dataObj != null ? dataObj.optString("failureKind", "") : "");
            String normalizedKind = CommandCoordinator.normalizeFailureKind(rawFailureKind, approvalId, handoffPkg);
            String detail = firstNonEmpty(
                    revResp.optString("humanReason", ""),
                    dataObj != null ? dataObj.optString("humanReason", "") : "",
                    err,
                    revResp.optString("reply", ""),
                    dataObj != null ? dataObj.optString("reply", "") : "",
                    dataObj != null ? dataObj.optString("message", "") : "",
                    dataStatusStr,
                    outerStatusStr);
            return new DelegateResult(false,
                    "电脑工作台反向通道返回错误: " + (detail.isEmpty() ? "unknown" : detail),
                    tier, httpStatus,
                    false, reqId, sessId, sessScope, model,
                    normalizedKind,
                    stepReached,
                    detail,
                    handoffPkg,
                    approvalId);
        }
        return formatCommandSuccess(command, tier, escalateToMainBrain, revResp, "");
    }

    private static DelegateResult tryReverseRelay(
            JSONObject payload, String command, String tier, boolean escalateToMainBrain) {
        if (!MobileCompanionServer.isRunning()) return null;
        try {
            if (payload != null) payload.put("waitMs", 8000);
        } catch (Throwable err) {
            logWarn("CoreNet", "putReverseRelayWaitMs", err);
        }
        JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(payload, 16000L);
        return parseReverseRelayResult(command, tier, escalateToMainBrain, revResp);
    }

    private static DelegateResult postCommandToBase(
            Context ctx,
            String base,
            String token,
            String ws,
            String command,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            String requestId,
            String mobileSessionId,
            String mobileSessionTitle,
            boolean allowReverseRelay,
            DelegateOptions options
    ) {
        String cleanWs = ws != null ? ws.trim() : "";
        DelegateResult first = postCommandToBaseOnce(base, token, cleanWs, command,
                contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey,
                requestId, mobileSessionId, mobileSessionTitle, allowReverseRelay, options);
        if (!first.accepted && first.httpCode == 404 && !cleanWs.isEmpty()) {
            if (ctx != null) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
            }
            return postCommandToBaseOnce(base, token, "", command,
                    contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey,
                    requestId, mobileSessionId, mobileSessionTitle, allowReverseRelay, options);
        }
        return first;
    }

    private static DelegateResult postCommandToBaseOnce(
            String base,
            String token,
            String ws,
            String command,
            String contextMode,
            String tier,
            boolean escalateToMainBrain,
            boolean stripL1DraftAdvice,
            String idempotencyKey,
            String requestId,
            String mobileSessionId,
            String mobileSessionTitle,
            boolean allowReverseRelay,
            DelegateOptions options
    ) {
        StringBuilder urlSb = new StringBuilder(base).append("/remote/command");
        if (ws != null && !ws.isEmpty()) {
            urlSb.append("?workspaceDir=").append(encodeQueryParam(ws));
        }

        JSONObject payload = buildContractV2CommandPayload(
                command, contextMode, tier, escalateToMainBrain, stripL1DraftAdvice, idempotencyKey,
                false, requestId, mobileSessionId, mobileSessionTitle, 10000, options);
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("x-workbench-remote", "1");
            if (token != null && !token.isEmpty()) {
                headers.put("Authorization", "Bearer " + token);
            }
            HttpWireResponse resp = executeHttpRequest(
                    sAppContext, urlSb.toString(), "POST", headers,
                    payload.toString().getBytes(StandardCharsets.UTF_8), 2200, 18000);
            int code = resp.code;
            String body = resp.body;
            if (code >= 200 && code < 300) {
                JSONObject obj = null;
                try {
                    obj = new JSONObject(body);
                } catch (Throwable err) {
                    logWarn("CoreNet", "parseCommandSuccessJson", err);
                }
                return formatCommandSuccess(command, tier, escalateToMainBrain, obj, body);
            }
            JSONObject errObj = null;
            try {
                errObj = new JSONObject(body);
            } catch (Throwable err) {
                logWarn("CoreNet", "parseCommandErrorJson", err);
            }
            if (errObj != null) {
                JSONObject errData = errObj.optJSONObject("data");
                String errApprovalId = firstNonEmpty(
                        errObj.optString("approvalId", ""),
                        errData != null ? errData.optString("approvalId", "") : "");
                String errHandoffPkg = extractHandoffPackage(sAppContext, errObj, errData);
                String rawKind = firstNonEmpty(
                        errObj.optString("failureKind", ""),
                        errData != null ? errData.optString("failureKind", "") : "");
                String normKind = CommandCoordinator.normalizeFailureKind(rawKind, errApprovalId, errHandoffPkg);
                return new DelegateResult(
                        false,
                        "电脑工作台返回 HTTP " + code + ": " + body,
                        tier,
                        code,
                        false,
                        firstNonEmpty(errObj.optString("requestId", ""),
                                errData != null ? errData.optString("requestId", "") : "", requestId),
                        firstNonEmpty(errObj.optString("sessionId", ""),
                                errData != null ? errData.optString("sessionId", "") : ""),
                        firstNonEmpty(errObj.optString("sessionScope", ""),
                                errData != null ? errData.optString("sessionScope", "") : ""),
                        firstNonEmpty(errObj.optString("model", ""),
                                errData != null ? errData.optString("model", "") : ""),
                        normKind,
                        firstNonEmpty(errObj.optString("stepReached", ""),
                                errData != null ? errData.optString("stepReached", "") : ""),
                        firstNonEmpty(errObj.optString("humanReason", ""),
                                errData != null ? errData.optString("humanReason", "") : "",
                                errObj.optString("error", ""),
                                errData != null ? errData.optString("error", "") : ""),
                        errHandoffPkg,
                        errApprovalId
                );
            }
            return new DelegateResult(false, "电脑工作台返回 HTTP " + code + ": " + body, tier, code);
        } catch (IOException ioe) {
            if (allowReverseRelay && MobileCompanionServer.isRunning()) {
                DelegateResult rev = tryReverseRelay(payload, command, tier, escalateToMainBrain);
                if (rev != null) return rev;
            }
            return new DelegateResult(false, "电脑工作台连接失败: " + ioe.getMessage(), tier, -1);
        } catch (Throwable e) {
            return new DelegateResult(false, "电脑工作台连接失败: " + e.getMessage(), tier, -1);
        }
    }

    public static void startOrEnsureMobileWorkerLoop(Context ctx) {
        captureAppContext(ctx);
        if (ctx == null || !ConfigManager.isPartEnabled(ctx, "exo-remote")) return;
        final Context app = ctx.getApplicationContext();
        if (ConfigManager.isCleanShieldStealthActive(app)) return;
        MobileCompanionServer.ensureStarted(app);
        String token = ConfigManager.getHubToken(ctx);
        if (token.isEmpty()) return;
        if (!workerLoopStarted.compareAndSet(false, true)) return;

        Thread t = new Thread(() -> {
            int backoffMs = 4000;
            int consecutiveNetFailures = 0;
            while (workerLoopStarted.get()
                    && ConfigManager.isPartEnabled(app, "exo-remote")
                    && !ConfigManager.isCleanShieldStealthActive(app)) {
                try {
                    String tkn = ConfigManager.getHubToken(app);
                    if (tkn.isEmpty()) {
                        Thread.sleep(15000);
                        continue;
                    }
                    // 后台锁屏 0 高频心跳：非前台或锁屏且伴侣被动服务已就绪时，不做主动定时轮询与局域网扫街
                    if ((!isDeviceInteractive(app) || !MainActivity.isActivityVisible())
                            && MobileCompanionServer.isRunning()) {
                        Thread.sleep(30000);
                        continue;
                    }
                    int pollState = pollAndExecuteOnce(app);
                    if (pollState == POLL_OK_HANDLED || pollState == POLL_OK_IDLE) {
                        consecutiveNetFailures = 0;
                        backoffMs = (pollState == POLL_OK_HANDLED) ? 300 : 3500;
                    } else if (pollState == POLL_AUTH_FAIL) {
                        consecutiveNetFailures = 0;
                        backoffMs = 12000;
                    } else {
                        consecutiveNetFailures++;
                        if (consecutiveNetFailures >= 2 && MainActivity.isActivityVisible()) {
                            try {
                                discoverDesktopExoUrl(app);
                            } catch (Throwable err) {
                                logWarn("CoreNet", "workerRediscoverDesktop", err);
                            }
                            consecutiveNetFailures = 0;
                        }
                        backoffMs = (pollState == POLL_HTTP_404)
                                ? 15000
                                : Math.min(30000, backoffMs + 5000);
                    }
                    Thread.sleep(backoffMs);
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable err) {
                    consecutiveNetFailures++;
                    if (consecutiveNetFailures >= 2 && MainActivity.isActivityVisible()) {
                        try {
                            discoverDesktopExoUrl(app);
                        } catch (Throwable rediscoverErr) {
                            logWarn("CoreNet", "workerRediscoverDesktop", rediscoverErr);
                        }
                        consecutiveNetFailures = 0;
                    }
                    backoffMs = Math.min(30000, backoffMs + 5000);
                    try { Thread.sleep(backoffMs); } catch (InterruptedException ignored) { break; }
                }
            }
            workerLoopStarted.set(false);
            if (mobileWorkerThread == Thread.currentThread()) {
                mobileWorkerThread = null;
            }
        }, "sm_exo_mobile_worker");
        t.setDaemon(true);
        mobileWorkerThread = t;
        t.start();
    }

    private static int pollAndExecuteOnce(Context app) throws Exception {
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        boolean usingEphemeralUsb = !ephemeralUsb.isEmpty();
        String base = usingEphemeralUsb ? ephemeralUsb : trimSlash(ConfigManager.getHubUrl(app));
        if (base.isEmpty()) {
            return POLL_HTTP_ERR;
        }
        String token = ConfigManager.getHubToken(app);
        String deviceName = android.os.Build.MODEL != null && !android.os.Build.MODEL.trim().isEmpty()
                ? android.os.Build.MODEL.trim() : "Android-Phone";
        String deviceId = "";
        try {
            deviceId = android.provider.Settings.Secure.getString(
                    app.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
        } catch (Throwable err) {
            logWarn("CoreNet", "resolveAndroidId", err);
        }
        if (deviceId == null || deviceId.trim().isEmpty()) {
            deviceId = "shellmind-" + Math.abs(deviceName.hashCode());
        }
        JSONArray capList = new JSONArray();
        if (PrivilegeExecutor.isShizukuGranted()) capList.put("virtual_display");
        capList.put("a11y_enhanced_web");
        capList.put("app_recipes");
        capList.put("handoff_human");

        int activeCompanionPort = MobileCompanionServer.getActivePort();
        JSONArray companionUrls = MobileCompanionServer.collectCompanionUrls(activeCompanionPort);
        JSONObject manifest = BgVirtualDisplayManager.buildCompanionManifest(
                app, activeCompanionPort, companionUrls);

        JSONObject caps = new JSONObject()
                .put("contractVersion", 2)
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("capabilities", capList)
                .put("virtualDisplayReady", PrivilegeExecutor.isShizukuGranted())
                .put("activeBgDisplayId", PrivilegeExecutor.getActiveBgDisplayId())
                .put("a11yEnhancedWebReady", true)
                .put("hasLocalApiKey", !ModelProfileManager.getApiKeyForSlot(app, "primary").isEmpty())
                .put("appRecipes", AppRecipeVault.listRecipesSummary(app))
                .put("companionPort", activeCompanionPort)
                .put("companionUrls", companionUrls)
                .put("manifest", manifest)
                .put("waitMs", 12000);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        HttpWireResponse wire;
        try {
            wire = executeHttpRequest(
                    app, base + "/remote/mobile/poll", "POST", headers,
                    caps.toString().getBytes(StandardCharsets.UTF_8), 2000, 15000);
        } catch (IOException ioErr) {
            if (usingEphemeralUsb) {
                ConfigManager.clearEphemeralUsbHubUrl();
            }
            throw ioErr;
        }
        int code = wire.code;
        if (code == 401 || code == 403) {
            return POLL_AUTH_FAIL;
        }
        if (code == 404) {
            // 兼容尚未升级 /remote/mobile/poll 的 v1 桌面端
            return POLL_HTTP_404;
        }
        if (code < 200 || code >= 300) return POLL_HTTP_ERR;
        markDesktopOnline();
        String body = wire.body;
        if (body.isEmpty()) return POLL_OK_IDLE;
        JSONObject resp = new JSONObject(body);
        JSONObject action = resp.has("op") ? resp : resp.optJSONObject("action");
        if (action == null || !action.has("op")) return POLL_OK_IDLE;

        String actionId = action.optString("actionId", "");
        String taskId = action.optString("taskId", "");
        String ticketId = action.optString("ticketId", "");
        String op = action.optString("op", "");
        JSONObject args = action.optJSONObject("params");
        if (args == null) args = action.optJSONObject("args");
        if (args == null) args = action;
        JSONObject res = BgVirtualDisplayManager.executeMobileOp(app, op, args);
        res.put("actionId", actionId);
        if (!taskId.isEmpty()) res.put("taskId", taskId);
        if (!ticketId.isEmpty()) res.put("ticketId", ticketId);
        String currentApp = res.optString("currentApp",
                res.optString("packageName", res.optString("pkg", "")));
        if (!currentApp.isEmpty()) res.put("currentApp", currentApp);
        postMobileResult(app, base, token, res);
        return POLL_OK_HANDLED;
    }

    private static void postMobileResult(Context app, String base, String token, JSONObject resultPayload) {
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("x-workbench-remote", "1");
            if (token != null && !token.isEmpty()) {
                headers.put("Authorization", "Bearer " + token);
            }
            executeHttpRequest(app, base + "/remote/mobile/result", "POST", headers,
                    resultPayload.toString().getBytes(StandardCharsets.UTF_8), 2000, 6000);
        } catch (Throwable err) {
            logWarn("CoreNet", "postMobileResult", err);
        }
    }

    public static String decideQuestion(Context ctx, String questionId, int oneBasedOptionIndex) {
        String cmd = "/decide " + questionId + " " + oneBasedOptionIndex;
        String idem = "q:" + questionId + ":" + oneBasedOptionIndex;
        return sendRemoteCommand(ctx, cmd, idem);
    }

    public static JSONObject uploadMobileArtifact(
            Context ctx, String mediaBase64, String mimeType, String filename, String note) {
        return ExoMobileFilesClient.uploadMobileArtifact(ctx, mediaBase64, mimeType, filename, note);
    }

    public static JSONObject uploadMobileArtifact(
            Context ctx, String imageJpegB64, String label, String ticketId, String note, String html) {
        return ExoMobileFilesClient.uploadMobileArtifactInternal(ctx, imageJpegB64, label, ticketId, note, html, false, "");
    }

    public static JSONObject uploadMobileArtifactAndWake(
            Context ctx, String imageJpegB64, String label, String ticketId, String note,
            boolean wakeCoordinator, String wakeText) {
        return ExoMobileFilesClient.uploadMobileArtifactInternal(
                ctx, imageJpegB64, label, ticketId, note, null, wakeCoordinator, wakeText);
    }

    static PhotoUploadWakeResult evaluatePhotoUploadWake(
            JSONObject artResp, String wakePrompt,
            java.util.function.Supplier<JSONObject> legacyDialogueFallback) {
        return ExoMobileFilesClient.evaluatePhotoUploadWake(artResp, wakePrompt, legacyDialogueFallback);
    }

    public static PhotoUploadWakeResult uploadPhotoAndWakeCoordinator(
            Context ctx, String imageJpegB64, String label, String note) {
        return ExoMobileFilesClient.uploadPhotoAndWakeCoordinator(ctx, imageJpegB64, label, note);
    }

    static JSONObject buildArtifactReverseRelayPayload(JSONObject body, String workspaceDir) {
        return ExoMobileFilesClient.buildArtifactReverseRelayPayload(body, workspaceDir);
    }

    static JSONObject postJsonWithHeaders(
            String urlStr,
            String token,
            JSONObject body,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        HttpWireResponse resp = executeHttpRequest(
                sAppContext, urlStr, "POST", headers,
                body.toString().getBytes(StandardCharsets.UTF_8), connectTimeoutMs, readTimeoutMs);
        return ExoApprovalAndStatusClient.parseDialogueResponse(resp);
    }

    static String appendWorkspaceQuery(String relPath, String workspaceDir) {
        return ExoApprovalAndStatusClient.appendWorkspaceQuery(relPath, workspaceDir);
    }

    static String stripWorkspaceQuery(String relPath) {
        return ExoApprovalAndStatusClient.stripWorkspaceQuery(relPath);
    }

    static String buildRoleDialogueGetPath(String target, String ticketId, int limit, String workspaceDir) {
        return ExoApprovalAndStatusClient.buildRoleDialogueGetPath(target, ticketId, limit, workspaceDir);
    }

    public static JSONObject sendRoleDialogue(
            Context ctx, String target, String message, String ticketId, boolean urgent) {
        return ExoApprovalAndStatusClient.sendRoleDialogue(ctx, target, message, ticketId, urgent);
    }

    public static JSONObject fetchRoleDialogue(Context ctx, String target, String ticketId, int limit) {
        return ExoApprovalAndStatusClient.fetchRoleDialogue(ctx, target, ticketId, limit);
    }

    static JSONObject buildApprovePayload(String approvalId, boolean approved, String idempotencyKey) {
        return ExoApprovalAndStatusClient.buildApprovePayload(approvalId, approved, idempotencyKey);
    }

    public static boolean isApprovalExpiredOrMissing(JSONObject resp) {
        return ExoApprovalAndStatusClient.isApprovalExpiredOrMissing(resp);
    }

    public static JSONObject approveRemoteAction(Context ctx, String approvalId, boolean approved) {
        return ExoApprovalAndStatusClient.approveRemoteAction(ctx, approvalId, approved);
    }

    public static void approveRemoteActionAsync(Context ctx, String approvalId, boolean approved) {
        ExoApprovalAndStatusClient.approveRemoteActionAsync(ctx, approvalId, approved, null);
    }

    public static void approveRemoteActionAsync(
            Context ctx, String approvalId, boolean approved, ApprovalActionCallback callback) {
        ExoApprovalAndStatusClient.approveRemoteActionAsync(ctx, approvalId, approved, callback);
    }

    static JSONObject buildFetchRemoteReplyRelayPayload(String requestId) {
        return ExoApprovalAndStatusClient.buildFetchRemoteReplyRelayPayload(requestId);
    }

    public static JSONObject fetchRemoteReply(Context ctx, String requestId) {
        return ExoApprovalAndStatusClient.fetchRemoteReply(ctx, requestId);
    }

    public static void watchPendingReplyAsync(Context app, String requestId) {
        ExoApprovalAndStatusClient.watchPendingReplyAsync(app, requestId);
    }

    static JSONObject normalizeReverseDialogueResponse(JSONObject revResp) {
        return ExoApprovalAndStatusClient.normalizeReverseDialogueResponse(revResp);
    }

    static long extractStateLatestSeq(JSONObject state, long fallbackSeq) {
        return ExoApprovalAndStatusClient.extractStateLatestSeq(state, fallbackSeq);
    }

    static String extractEventKind(JSONObject ev) {
        return ExoApprovalAndStatusClient.extractEventKind(ev);
    }

    public static List<JSONObject> extractPendingApprovals(JSONObject state) {
        return ExoApprovalAndStatusClient.extractPendingApprovals(state);
    }

    public static RemoteStateSnapshot parseRemoteState(JSONObject state) {
        return ExoApprovalAndStatusClient.parseRemoteState(state);
    }

    static List<JSONObject> extractPendingQuestions(JSONObject state) {
        return ExoApprovalAndStatusClient.extractPendingQuestions(state);
    }

    static JSONObject extractOpenQuestion(JSONObject state) {
        return ExoApprovalAndStatusClient.extractOpenQuestion(state);
    }

    private static boolean looksLikeAndroidPackageName(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.isEmpty() || !s.contains(".")) return false;
        if (s.startsWith("{") || s.startsWith("[") || s.contains(" ") || s.contains("\"")) return false;
        return PrivilegeExecutor.isValidPackageOrComponent(s);
    }

    public static String resolveHandoffPackageString(Context ctx, String rawValue) {
        if (rawValue == null) return "";
        String trimmed = rawValue.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("{")) {
            try {
                JSONObject parsed = new JSONObject(trimmed);
                String direct = firstNonEmpty(
                        parsed.optString("packageName", ""),
                        parsed.optString("pkg", ""),
                        parsed.optString("package", ""));
                if (looksLikeAndroidPackageName(direct)) {
                    int slashIdx = direct.indexOf('/');
                    return slashIdx > 0 ? direct.substring(0, slashIdx) : direct;
                }
                return extractHandoffPackage(ctx, parsed);
            } catch (Throwable err) {
                logWarn("CoreNet", "parseHandoffJson", err);
            }
        }
        if (looksLikeAndroidPackageName(trimmed)) {
            int slashIdx = trimmed.indexOf('/');
            return slashIdx > 0 ? trimmed.substring(0, slashIdx) : trimmed;
        }
        if (ctx != null) {
            String resolved = BgVirtualDisplayManager.resolvePackageOrAppName(ctx, trimmed);
            if (resolved != null && !resolved.trim().isEmpty()) {
                return resolved.trim();
            }
        }
        return trimmed;
    }

    public static String extractHandoffPackage(Context ctx, JSONObject... sources) {
        if (sources == null || sources.length == 0) return "";
        String fallbackAppName = "";

        // Pass 1: priority handoffTarget.packageName
        for (JSONObject src : sources) {
            if (src == null) continue;
            Object rawTarget = src.opt("handoffTarget");
            JSONObject targetObj = null;
            if (rawTarget instanceof JSONObject) {
                targetObj = (JSONObject) rawTarget;
            } else if (rawTarget instanceof String) {
                String ts = ((String) rawTarget).trim();
                if (ts.startsWith("{")) {
                    try { targetObj = new JSONObject(ts); } catch (Throwable err) {
     logWarn("CoreNet", "networkOrJsonOp_6", err);
 }
                } else if (looksLikeAndroidPackageName(ts)) {
                    return ts;
                } else if (!ts.isEmpty() && fallbackAppName.isEmpty()) {
                    fallbackAppName = ts;
                }
            }
            if (targetObj != null) {
                String tp = firstNonEmpty(
                        targetObj.optString("packageName", ""),
                        targetObj.optString("pkg", ""),
                        targetObj.optString("package", ""));
                if (looksLikeAndroidPackageName(tp)) {
                    int slashIdx = tp.indexOf('/');
                    return slashIdx > 0 ? tp.substring(0, slashIdx) : tp;
                }
                if (fallbackAppName.isEmpty()) {
                    fallbackAppName = firstNonEmpty(
                            targetObj.optString("appName", ""),
                            targetObj.optString("app", ""),
                            tp);
                }
            }
        }

        // Pass 2: pure string handoffPackage (or JSON-serialized handoffPackage fallback)
        for (JSONObject src : sources) {
            if (src == null) continue;
            Object rawPkgObj = src.opt("handoffPackage");
            if (rawPkgObj instanceof JSONObject) {
                JSONObject hpObj = (JSONObject) rawPkgObj;
                String p = firstNonEmpty(
                        hpObj.optString("packageName", ""),
                        hpObj.optString("pkg", ""),
                        hpObj.optString("package", ""));
                if (looksLikeAndroidPackageName(p)) {
                    int slashIdx = p.indexOf('/');
                    return slashIdx > 0 ? p.substring(0, slashIdx) : p;
                }
                if (fallbackAppName.isEmpty()) {
                    fallbackAppName = firstNonEmpty(
                            hpObj.optString("appName", ""),
                            hpObj.optString("app", ""),
                            p);
                }
            } else if (rawPkgObj instanceof String) {
                String rawStr = ((String) rawPkgObj).trim();
                if (rawStr.isEmpty()) continue;
                if (rawStr.startsWith("{")) {
                    try {
                        JSONObject parsed = new JSONObject(rawStr);
                        String p = firstNonEmpty(
                                parsed.optString("packageName", ""),
                                parsed.optString("pkg", ""),
                                parsed.optString("package", ""));
                        if (looksLikeAndroidPackageName(p)) {
                            int slashIdx = p.indexOf('/');
                            return slashIdx > 0 ? p.substring(0, slashIdx) : p;
                        }
                        if (fallbackAppName.isEmpty()) {
                            fallbackAppName = firstNonEmpty(
                                    parsed.optString("appName", ""),
                                    parsed.optString("app", ""),
                                    p);
                        }
                    } catch (Throwable err) {
                        logWarn("CoreNet", "networkOrJsonOp_7", err);
                    }
                } else if (looksLikeAndroidPackageName(rawStr)) {
                    int slashIdx = rawStr.indexOf('/');
                    return slashIdx > 0 ? rawStr.substring(0, slashIdx) : rawStr;
                } else if (fallbackAppName.isEmpty()) {
                    fallbackAppName = rawStr;
                }
            }
        }

        // Pass 3: direct packageName on source object (e.g. direct handoffTarget JSON passed in)
        for (JSONObject src : sources) {
            if (src == null) continue;
            String directPkg = firstNonEmpty(
                    src.optString("packageName", ""),
                    src.optString("pkg", ""));
            if (looksLikeAndroidPackageName(directPkg)
                    && (src.has("handoffTarget") || src.has("handoffPackage")
                            || src.has("handedOff") || src.has("appName"))) {
                int slashIdx = directPkg.indexOf('/');
                return slashIdx > 0 ? directPkg.substring(0, slashIdx) : directPkg;
            }
            if (fallbackAppName.isEmpty()) {
                fallbackAppName = firstNonEmpty(src.optString("appName", ""), src.optString("app", ""));
            }
        }

        // Pass 4: resolve appName dynamically via device PackageManager (zero hardcoding)
        if (!fallbackAppName.isEmpty()) {
            if (ctx != null) {
                String resolved = BgVirtualDisplayManager.resolvePackageOrAppName(ctx, fallbackAppName);
                if (resolved != null && !resolved.trim().isEmpty()) {
                    return resolved.trim();
                }
            }
            return fallbackAppName;
        }
        return "";
    }

    static PairingParseResult parsePairingPayload(String rawInput) {
        return ExoPairingDiscoveryClient.parsePairingPayload(rawInput);
    }

    static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    static void applyPairingPayload(Context ctx, PairingParseResult parsed) {
        ExoPairingDiscoveryClient.applyPairingPayload(ctx, parsed);
    }

    static String normalizeExoBaseUrl(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return "";
        int hashIdx = trimmed.indexOf('#');
        if (hashIdx >= 0) trimmed = trimmed.substring(0, hashIdx);
        int qIdx = trimmed.indexOf('?');
        if (qIdx >= 0) trimmed = trimmed.substring(0, qIdx);
        if (!trimmed.contains("://")) {
            trimmed = "http://" + trimmed;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String[] stripSuffixes = {
                "/remote/skill.md", "/remote/mcp", "/remote/ui",
                "/companion/skill.md", "/skill.md", "/mcp", "/ui", "/remote"
        };
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String sfx : stripSuffixes) {
                if (trimmed.endsWith(sfx)) {
                    trimmed = trimmed.substring(0, trimmed.length() - sfx.length());
                    while (trimmed.endsWith("/")) {
                        trimmed = trimmed.substring(0, trimmed.length() - 1);
                    }
                    stripped = true;
                    break;
                }
            }
        }
        try {
            URL u = new URL(trimmed);
            String proto = u.getProtocol().toLowerCase(java.util.Locale.ROOT);
            if (!"http".equals(proto) && !"https".equals(proto)) {
                return "";
            }
            String host = u.getHost();
            if (host == null || host.isEmpty()) {
                return "";
            }
            int port = u.getPort();
            String path = u.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) {
                path = "/api/workbench-v2";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(proto).append("://").append(host);
            if (port > 0) {
                sb.append(':').append(port);
            }
            sb.append(path);
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String trimSlash(String url) {
        return normalizeExoBaseUrl(url);
    }

    static String readFileTextQuietly(String path) {
        try (FileInputStream fis = new FileInputStream(path);
             BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    // ==================== 外置皮层双向记忆同步 (/api/exoskeleton/memory/*) ====================

    public static final class MemoryCardsSyncResult {
        public final boolean ok;
        public final boolean fallbackLocal;
        public final int httpCode;
        public final List<DualMemoryVault.MemoryCard> cards;
        public final String message;

        public MemoryCardsSyncResult(
                boolean ok,
                boolean fallbackLocal,
                int httpCode,
                List<DualMemoryVault.MemoryCard> cards,
                String message
        ) {
            this.ok = ok;
            this.fallbackLocal = fallbackLocal;
            this.httpCode = httpCode;
            this.cards = cards != null ? cards : Collections.emptyList();
            this.message = message != null ? message : "";
        }
    }

    public static final class MemoryMarkStaleResult {
        public final boolean synced;
        public final boolean fallbackLocal;
        public final int httpCode;
        public final String message;

        public MemoryMarkStaleResult(boolean synced, boolean fallbackLocal, int httpCode, String message) {
            this.synced = synced;
            this.fallbackLocal = fallbackLocal;
            this.httpCode = httpCode;
            this.message = message != null ? message : "";
        }
    }

    /**
     * 将工作台 hubUrl（如 http://192.168.1.8:8952/api/workbench-v2）规范提取为根地址（http://192.168.1.8:8952），
     * 供外置皮层接口 /api/exoskeleton/memory/cards 与 /api/exoskeleton/memory/mark-stale 拼接。
     */
    public static String resolveExoskeletonOriginUrl(String hubUrl) {
        return ExoMemorySyncClient.resolveExoskeletonOriginUrl(hubUrl);
    }

    public static boolean canSyncDesktopMemory(Context ctx) {
        return ExoMemorySyncClient.canSyncDesktopMemory(ctx);
    }

    public static MemoryCardsSyncResult fetchExoskeletonMemoryCards(Context ctx) {
        return ExoMemorySyncClient.fetchExoskeletonMemoryCards(ctx);
    }

    public static MemoryCardsSyncResult fetchExoskeletonMemoryCardsFromUrl(Context ctx, String hubUrl, String token) {
        return ExoMemorySyncClient.fetchExoskeletonMemoryCardsFromUrl(ctx, hubUrl, token);
    }

    public static JSONObject buildMemoryMarkStalePayload(
            String remotePath, String cardId, String cardText, boolean stale) {
        return ExoMemorySyncClient.buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, false, "human");
    }

    public static JSONObject buildMemoryMarkStalePayload(
            String remotePath, String cardId, String cardText, boolean stale, boolean confirmed, String actor) {
        return ExoMemorySyncClient.buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, confirmed, actor);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx, String cardId, String cardText, boolean stale) {
        return ExoMemorySyncClient.syncMemoryCardMarkStale(ctx, cardId, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx, String remotePath, String cardId, String cardText, boolean stale) {
        return ExoMemorySyncClient.syncMemoryCardMarkStale(ctx, remotePath, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx, String remotePath, String cardId, String cardText, boolean stale, boolean confirmed) {
        return ExoMemorySyncClient.syncMemoryCardMarkStale(ctx, remotePath, cardId, cardText, stale, confirmed);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx, String hubUrl, String token, String cardId, String cardText, boolean stale) {
        return ExoMemorySyncClient.syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, cardId, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx, String hubUrl, String token, String remotePath, String cardId, String cardText, boolean stale) {
        return ExoMemorySyncClient.syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, remotePath, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx, String hubUrl, String token,
            String remotePath, String cardId, String cardText, boolean stale, boolean confirmed) {
        return ExoMemorySyncClient.syncMemoryCardMarkStaleToUrl(
                ctx, hubUrl, token, remotePath, cardId, cardText, stale, confirmed);
    }

    public static final class MemoryProposeResult {
        public final boolean synced;
        public final boolean fallbackLocal;
        public final int httpCode;
        public final String message;

        public MemoryProposeResult(boolean synced, boolean fallbackLocal, int httpCode, String message) {
            this.synced = synced;
            this.fallbackLocal = fallbackLocal;
            this.httpCode = httpCode;
            this.message = message != null ? message : "";
        }
    }

    public static JSONObject buildMemoryProposePayload(String domain, String title, String content) {
        return ExoMemorySyncClient.buildMemoryProposePayload(domain, title, content);
    }

    public static JSONObject buildMemoryProposePayload(
            String domain, String title, String content,
            String sourceRoomId, String sourceThreadId, String sourceMessageId) {
        return ExoMemorySyncClient.buildMemoryProposePayload(
                domain, title, content,
                new ExoMemorySyncClient.MemorySourceProvenance(sourceRoomId, sourceThreadId, sourceMessageId));
    }

    public static MemoryProposeResult proposeMemoryCardToDesktopUrl(
            Context ctx, String hubUrl, String token, String domain, String title, String content) {
        return ExoMemorySyncClient.proposeMemoryCardToDesktopUrl(ctx, hubUrl, token, domain, title, content);
    }

    public static MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx, String domain, String title, String content) {
        return ExoMemorySyncClient.proposeMemoryCardToDesktop(ctx, domain, title, content);
    }

    public static MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx, String domain, String title, String content,
            String sourceRoomId, String sourceThreadId, String sourceMessageId) {
        return ExoMemorySyncClient.proposeMemoryCardToDesktop(
                ctx, domain, title, content, sourceRoomId, sourceThreadId, sourceMessageId);
    }

    public static void proposeMemoryCardToDesktopAsync(
            Context ctx, String domain, String title, String content) {
        ExoMemorySyncClient.proposeMemoryCardToDesktopAsync(ctx, domain, title, content);
    }

    // ==================== 一次连接/USB 整包灌入 (Bootstrap Bundle v4.1.0) ====================

    static boolean hasExplicitBootstrapBundle(JSONObject obj) {
        return ExoPairingDiscoveryClient.hasExplicitBootstrapBundle(obj);
    }

    public static BootstrapBundleResult applyBootstrapBundle(Context ctx, JSONObject bundle) {
        return ExoPairingDiscoveryClient.applyBootstrapBundle(ctx, bundle);
    }

    public static BootstrapBundleResult fetchAndApplyBootstrapBundle(Context ctx, String hubBaseUrl, String token) {
        return ExoPairingDiscoveryClient.fetchAndApplyBootstrapBundle(ctx, hubBaseUrl, token);
    }

    public static void fetchAndApplyBootstrapBundleAsync(Context ctx, String hubBaseUrl, String token) {
        ExoPairingDiscoveryClient.fetchAndApplyBootstrapBundleAsync(ctx, hubBaseUrl, token, null);
    }

    public static void fetchAndApplyBootstrapBundleAsync(
            Context ctx, String hubBaseUrl, String token,
            java.util.function.Consumer<BootstrapBundleResult> callback) {
        ExoPairingDiscoveryClient.fetchAndApplyBootstrapBundleAsync(ctx, hubBaseUrl, token, callback);
    }

    static void maybeSyncBootstrapBundleSilentlyAsync(Context ctx, String hubBaseUrl, String token) {
        ExoPairingDiscoveryClient.maybeSyncBootstrapBundleSilentlyAsync(ctx, hubBaseUrl, token);
    }

    // ==================== v4.2.0 外骨骼引擎原生多宿主 API、E2EE 透明传输、USB 独立探活与 UDP 8956 自动发现 ====================

    public static final int DEFAULT_ENGINE_PORT = 18956;
    public static final int EXO_UDP_DISCOVERY_PORT = 8956;
    private static final long USB_DETECT_TTL_MS = 45_000L;

    private static volatile String lastDetectedUsbOrigin = "";
    private static volatile String lastDetectedUsbHostId = "";
    private static volatile long lastUsbDetectedAtMs = 0L;
    private static volatile Boolean testUsbDirectOverride = null;
    static volatile int testEngineReadTimeoutMsOverride = 0;
    static volatile List<DiscoveredEngineHost> lastDiscoveredEngineHosts = Collections.emptyList();
    static final Pattern INTERNAL_URL_PATTERN = Pattern.compile("(?i)https?://[^\\s\\)\\]\"',}]+");
    static final Pattern LOOPBACK_HOST_PATTERN = Pattern.compile("(?i)\\b(?:127\\.0\\.0\\.1|localhost)(?::\\d+)?(?:/[^\\s\"',}]*)?");

    public static final class MemoryRef {
        public final String id;
        public final String path;
        public final String title;
        public final String summary;
        public final String category;
        public final boolean stale;
        public final String sourceRoomId;
        public final String sourceThreadId;
        public final String sourceMessageId;

        public MemoryRef(String id, String path, String title, String summary, String category, boolean stale) {
            this(id, path, title, summary, category, stale, "", "", "");
        }

        public MemoryRef(
                String id,
                String path,
                String title,
                String summary,
                String category,
                boolean stale,
                String sourceRoomId,
                String sourceThreadId,
                String sourceMessageId
        ) {
            this.id = id != null ? id.trim() : "";
            this.path = path != null ? path.trim() : "";
            this.title = title != null ? MonoIcons.stripColorEmoji(title).trim() : "";
            this.summary = summary != null ? MonoIcons.stripColorEmoji(summary).trim() : "";
            this.category = category != null ? MonoIcons.stripColorEmoji(category).trim() : "";
            this.stale = stale;
            this.sourceRoomId = sourceRoomId != null ? sourceRoomId.trim() : "";
            this.sourceThreadId = sourceThreadId != null ? sourceThreadId.trim() : "";
            this.sourceMessageId = sourceMessageId != null ? sourceMessageId.trim() : "";
        }

        public boolean hasDiscussionSource() {
            return !sourceRoomId.isEmpty() || !sourceThreadId.isEmpty() || !sourceMessageId.isEmpty();
        }

        public String sourceDisplayLabel() {
            if (hasDiscussionSource()) return "来自讨论帖";
            return "电脑同步";
        }

        public String displayTitle() {
            if (!title.isEmpty()) return title;
            if (!category.isEmpty()) return category;
            if (!path.isEmpty()) {
                int slash = path.lastIndexOf('/');
                return slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : path;
            }
            return !id.isEmpty() ? id : "桌面记忆";
        }

        public String displayExcerpt() {
            return !summary.isEmpty() ? summary : displayTitle();
        }

        public DualMemoryVault.MemoryCard toMemoryCard() {
            String cardId = !path.isEmpty() ? path : (!id.isEmpty() ? id : displayTitle());
            String text = !title.isEmpty() && !summary.isEmpty() && !summary.equals(title)
                    ? (title + "\n" + summary)
                    : displayExcerpt();
            return new DualMemoryVault.MemoryCard(
                    cardId,
                    text,
                    !category.isEmpty() ? category : "电脑记忆",
                    "desktop",
                    stale,
                    System.currentTimeMillis(),
                    path,
                    sourceRoomId,
                    sourceThreadId,
                    sourceMessageId
            );
        }
    }

    public static final class AgentHostInfo {
        public final String hostId;
        public final String hostName;
        public final boolean callable;
        public final List<String> provides;
        public final String mode;
        public final String status;

        public AgentHostInfo(
                String hostId,
                String hostName,
                boolean callable,
                List<String> provides,
                String mode,
                String status
        ) {
            this.hostId = hostId != null ? hostId.trim() : "";
            String cleanName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.hostName = !cleanName.isEmpty() ? cleanName : ExoHostProfileStore.resolveDefaultAgentLabel(this.hostId);
            this.callable = callable;
            List<String> safeProvides = new ArrayList<>();
            if (provides != null) {
                for (String p : provides) {
                    String cleanP = sanitizeProvideLabel(p);
                    if (!cleanP.isEmpty() && !safeProvides.contains(cleanP)) {
                        safeProvides.add(cleanP);
                    }
                }
            }
            this.provides = Collections.unmodifiableList(safeProvides);
            this.mode = cleanHumanHostMeta(mode);
            this.status = status != null ? MonoIcons.stripColorEmoji(status).trim() : "";
        }
    }

    public static final class EngineQuestion {
        public final String questionId;
        public final String title;
        public final String detail;
        public final String hostName;
        public final List<String> options;
        public final String artifactVersion;
        public final String sourceHostId;
        public final String workspaceDir;
        public final String topic;
        public final String projectName;
        public final String goal;
        public final String changeSummary;
        public final String waitingImpact;

        public EngineQuestion(String questionId, String title, String detail, String hostName, List<String> options) {
            this(questionId, title, detail, hostName, options, "", "");
        }

        public EngineQuestion(
                String questionId,
                String title,
                String detail,
                String hostName,
                List<String> options,
                String artifactVersion
        ) {
            this(questionId, title, detail, hostName, options, artifactVersion, "");
        }

        public EngineQuestion(
                String questionId,
                String title,
                String detail,
                String hostName,
                List<String> options,
                String artifactVersion,
                String sourceHostId
        ) {
            this(questionId, title, detail, hostName, options, artifactVersion, sourceHostId, "");
        }

        public EngineQuestion(String questionId, String title, String detail, String hostName, List<String> options,
                              String artifactVersion, String sourceHostId, String workspaceDir) {
            this(questionId, title, detail, hostName, options, artifactVersion, sourceHostId, workspaceDir,
                    "", "", "", "", "");
        }

        public EngineQuestion(
                String questionId,
                String title,
                String detail,
                String hostName,
                List<String> options,
                String artifactVersion,
                String sourceHostId,
                String workspaceDir,
                String topic,
                String projectName,
                String goal,
                String changeSummary,
                String waitingImpact
        ) {
            this.workspaceDir = workspaceDir == null ? "" : workspaceDir.trim();
            this.questionId = questionId != null ? questionId.trim() : "";
            this.title = title != null ? MonoIcons.stripColorEmoji(title).trim() : "";
            this.detail = detail != null ? MonoIcons.stripColorEmoji(detail).trim() : "";
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.options = options != null
                    ? Collections.unmodifiableList(new ArrayList<>(options))
                    : Collections.emptyList();
            this.artifactVersion = artifactVersion != null ? artifactVersion.trim() : "";
            this.sourceHostId = sourceHostId != null ? sourceHostId.trim() : "";
            this.topic = topic != null ? MonoIcons.stripColorEmoji(topic).trim() : "";
            this.projectName = projectName != null ? MonoIcons.stripColorEmoji(projectName).trim() : "";
            this.goal = goal != null ? MonoIcons.stripColorEmoji(goal).trim() : "";
            this.changeSummary = changeSummary != null ? MonoIcons.stripColorEmoji(changeSummary).trim() : "";
            this.waitingImpact = waitingImpact != null ? MonoIcons.stripColorEmoji(waitingImpact).trim() : "";
        }

        public EngineQuestion withSourceHost(String hostId, String fallbackHostName) {
            String nextId = (hostId != null && !hostId.trim().isEmpty()) ? hostId.trim() : this.sourceHostId;
            String nextName = !this.hostName.isEmpty()
                    ? this.hostName
                    : (fallbackHostName != null ? MonoIcons.stripColorEmoji(fallbackHostName).trim() : "");
            return new EngineQuestion(questionId, title, detail, nextName, options, artifactVersion, nextId, workspaceDir,
                    topic, projectName, goal, changeSummary, waitingImpact);
        }
    }

    public static final class TaskGlassInfo {
        public final boolean active;
        public final String hostName;
        public final String summary;
        public final String detail;
        public final long elapsedMs;
        public final int progressCurrent;
        public final int progressMax;

        public TaskGlassInfo(boolean active, String hostName, String summary, String detail, long elapsedMs) {
            this(active, hostName, summary, detail, elapsedMs, 0, 0);
        }

        public TaskGlassInfo(
                boolean active,
                String hostName,
                String summary,
                String detail,
                long elapsedMs,
                int progressCurrent,
                int progressMax
        ) {
            this.active = active;
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.summary = summary != null ? MonoIcons.stripColorEmoji(summary).trim() : "";
            this.detail = detail != null ? MonoIcons.stripColorEmoji(detail).trim() : "";
            this.elapsedMs = Math.max(0L, elapsedMs);
            this.progressMax = Math.max(0, progressMax);
            this.progressCurrent = this.progressMax > 0
                    ? Math.max(0, Math.min(this.progressMax, progressCurrent))
                    : 0;
        }
    }

    public static final class EngineJsonResponse {
        public final boolean ok;
        public final int status;
        public final JSONObject data;
        public final String channelUsed; // "USB" | "LAN" | "REMOTE" | "NONE"
        public final String endpointUsed;
        public final boolean encrypted;
        public final String error;
        public final boolean outcomeUnknown;

        public EngineJsonResponse(
                boolean ok,
                int status,
                JSONObject data,
                String channelUsed,
                String endpointUsed,
                boolean encrypted,
                String error
        ) {
            this(ok, status, data, channelUsed, endpointUsed, encrypted, error, false);
        }

        public EngineJsonResponse(
                boolean ok,
                int status,
                JSONObject data,
                String channelUsed,
                String endpointUsed,
                boolean encrypted,
                String error,
                boolean outcomeUnknown
        ) {
            this.ok = ok;
            this.status = status;
            this.data = data != null ? data : new JSONObject();
            this.channelUsed = channelUsed != null ? channelUsed : "NONE";
            this.endpointUsed = endpointUsed != null ? endpointUsed : "";
            this.encrypted = encrypted;
            this.error = error != null ? error : "";
            this.outcomeUnknown = outcomeUnknown;
        }
    }

    public static final class EngineStatusResult {
        public final boolean ok;
        public final int status;
        public final String hostId;
        public final String hostName;
        public final String channelUsed;
        public final boolean encrypted;
        public final List<AgentHostInfo> hosts;
        public final TaskGlassInfo taskGlass;
        public final List<EngineQuestion> questions;
        public final List<String> recentlyResolvedApprovals;
        public final String error;

        public EngineStatusResult(
                boolean ok,
                int status,
                String hostId,
                String hostName,
                String channelUsed,
                boolean encrypted,
                List<AgentHostInfo> hosts,
                TaskGlassInfo taskGlass,
                List<EngineQuestion> questions,
                String error
        ) {
            this(ok, status, hostId, hostName, channelUsed, encrypted,
                    hosts, taskGlass, questions, Collections.emptyList(), error);
        }

        public EngineStatusResult(
                boolean ok,
                int status,
                String hostId,
                String hostName,
                String channelUsed,
                boolean encrypted,
                List<AgentHostInfo> hosts,
                TaskGlassInfo taskGlass,
                List<EngineQuestion> questions,
                List<String> recentlyResolvedApprovals,
                String error
        ) {
            this.ok = ok;
            this.status = status;
            this.hostId = hostId != null ? hostId.trim() : "";
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.channelUsed = channelUsed != null ? channelUsed : "NONE";
            this.encrypted = encrypted;
            this.hosts = hosts != null ? Collections.unmodifiableList(hosts) : Collections.emptyList();
            this.taskGlass = taskGlass;
            this.questions = questions != null ? Collections.unmodifiableList(questions) : Collections.emptyList();
            this.recentlyResolvedApprovals = recentlyResolvedApprovals != null
                    ? Collections.unmodifiableList(new ArrayList<>(recentlyResolvedApprovals))
                    : Collections.emptyList();
            this.error = error != null ? error : "";
        }
    }

    public static final class EngineHostsResult {
        public final boolean ok;
        public final int status;
        public final String channelUsed;
        public final boolean encrypted;
        public final List<AgentHostInfo> hosts;
        public final String error;

        public EngineHostsResult(
                boolean ok,
                int status,
                String channelUsed,
                boolean encrypted,
                List<AgentHostInfo> hosts,
                String error
        ) {
            this.ok = ok;
            this.status = status;
            this.channelUsed = channelUsed != null ? channelUsed : "NONE";
            this.encrypted = encrypted;
            this.hosts = hosts != null ? Collections.unmodifiableList(hosts) : Collections.emptyList();
            this.error = error != null ? error : "";
        }
    }

    public static final class EngineChatResult {
        public final boolean ok;
        public final int status;
        public final String hostId;
        public final String hostName;
        public final String reply;
        public final boolean queued;
        public final String taskId;
        public final MobileDeliveryReceipt receipt;
        public final String channelUsed;
        public final boolean encrypted;
        public final List<EngineQuestion> questions;
        public final List<MemoryRef> memoryRefs;
        public final boolean outcomeUnknown;
        public final String error;

        public EngineChatResult(
                boolean ok,
                int status,
                String hostId,
                String hostName,
                String reply,
                boolean queued,
                String taskId,
                String channelUsed,
                boolean encrypted,
                List<EngineQuestion> questions,
                String error
        ) {
            this(ok, status, hostId, hostName, reply, queued, taskId,
                    channelUsed, encrypted, questions, Collections.emptyList(), false, error);
        }

        public EngineChatResult(
                boolean ok,
                int status,
                String hostId,
                String hostName,
                String reply,
                boolean queued,
                String taskId,
                String channelUsed,
                boolean encrypted,
                List<EngineQuestion> questions,
                List<MemoryRef> memoryRefs,
                boolean outcomeUnknown,
                String error
        ) {
            this(ok, status, hostId, hostName, reply, queued, taskId, channelUsed, encrypted,
                    questions, memoryRefs, outcomeUnknown, error, null);
        }

        EngineChatResult(boolean ok, int status, String hostId, String hostName, String reply,
                boolean queued, String taskId, String channelUsed, boolean encrypted, List<EngineQuestion> questions,
                List<MemoryRef> memoryRefs, boolean outcomeUnknown, String error, MobileDeliveryReceipt receipt) {
            this.receipt = receipt;
            this.ok = ok;
            this.status = status;
            this.hostId = hostId != null ? hostId.trim() : "";
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.reply = reply != null ? reply : "";
            this.queued = queued;
            this.taskId = taskId != null ? taskId.trim() : "";
            this.channelUsed = channelUsed != null ? channelUsed : "NONE";
            this.encrypted = encrypted;
            this.questions = questions != null ? Collections.unmodifiableList(questions) : Collections.emptyList();
            this.memoryRefs = memoryRefs != null
                    ? Collections.unmodifiableList(new ArrayList<>(memoryRefs))
                    : Collections.emptyList();
            this.outcomeUnknown = outcomeUnknown;
            this.error = error != null ? error : "";
        }
    }

    public static final class EngineApprovalResult {
        public final boolean ok;
        public final int status;
        public final String message;
        public final String error;
        public final boolean matched;
        public final boolean resolved;
        public final String resolutionStatus; // "applied" | "already_resolved" | "conflict" | "not_found" | "error"

        public EngineApprovalResult(boolean ok, int status, String message, String error) {
            this(ok, status, message, error, ok, ok, ok ? "applied" : "error");
        }

        public EngineApprovalResult(
                boolean ok,
                int status,
                String message,
                String error,
                boolean matched,
                boolean resolved,
                String resolutionStatus
        ) {
            this.ok = ok;
            this.status = status;
            this.message = message != null ? MonoIcons.stripColorEmoji(message).trim() : "";
            this.error = error != null ? error : "";
            this.matched = matched;
            this.resolved = resolved;
            String normRes = resolutionStatus != null
                    ? resolutionStatus.trim().toLowerCase(java.util.Locale.ROOT)
                    : "";
            this.resolutionStatus = !normRes.isEmpty() ? normRes : (ok && resolved ? "applied" : "error");
        }

        /**
         * 仅当服务端权威确认已生效或已幂等完成时才允许客户端移出本地待办卡。
         */
        public boolean isAuthoritativelyResolved() {
            return ok && (resolved
                    || "applied".equals(resolutionStatus)
                    || "already_resolved".equals(resolutionStatus));
        }
    }

    public static final class DiscoveredEngineHost {
        public final String hostId;
        public final String hostName;
        public final String keyId;
        public final List<String> lanUrls;
        public final String usbUrl;
        public final List<String> remoteUrls;
        public final String senderIp;

        public DiscoveredEngineHost(
                String hostId,
                String hostName,
                String keyId,
                List<String> lanUrls,
                String usbUrl,
                List<String> remoteUrls,
                String senderIp
        ) {
            this.hostId = hostId != null ? hostId.trim() : "";
            String cleanName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.hostName = !cleanName.isEmpty() ? cleanName : (senderIp != null ? senderIp : "电脑主机");
            this.keyId = keyId != null ? keyId.trim().toLowerCase(java.util.Locale.ROOT) : "";
            this.lanUrls = lanUrls != null ? Collections.unmodifiableList(new ArrayList<>(lanUrls)) : Collections.emptyList();
            this.usbUrl = usbUrl != null ? usbUrl.trim() : "";
            this.remoteUrls = remoteUrls != null ? Collections.unmodifiableList(new ArrayList<>(remoteUrls)) : Collections.emptyList();
            this.senderIp = senderIp != null ? senderIp.trim() : "";
        }

        public String primaryLanUrl() {
            return lanUrls.isEmpty() ? "" : lanUrls.get(0);
        }
    }

    public static final class AutoReconnectResult {
        public final boolean autoReconnected;
        public final ExoHostProfileStore.HostProfile matchedHost;
        public final EngineStatusResult statusResult;
        public final List<DiscoveredEngineHost> discoveredHosts;

        public AutoReconnectResult(
                boolean autoReconnected,
                ExoHostProfileStore.HostProfile matchedHost,
                EngineStatusResult statusResult,
                List<DiscoveredEngineHost> discoveredHosts
        ) {
            this.autoReconnected = autoReconnected;
            this.matchedHost = matchedHost;
            this.statusResult = statusResult;
            this.discoveredHosts = discoveredHosts != null
                    ? Collections.unmodifiableList(new ArrayList<>(discoveredHosts))
                    : Collections.emptyList();
        }
    }

    private static volatile String lastActiveEngineChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
    private static volatile String lastActiveEngineEndpoint = "";
    private static volatile String lastActiveEngineHostId = "";
    private static volatile long lastVerifiedEngineOnlineAtMs = 0L;

    public static String getLastActiveEngineChannel() {
        return lastActiveEngineChannel != null ? lastActiveEngineChannel : ExoHostProfileStore.CHANNEL_OFFLINE;
    }

    public static String getLastActiveEngineEndpoint() {
        return lastActiveEngineEndpoint != null ? lastActiveEngineEndpoint : "";
    }

    public static String getLastActiveEngineHostId() {
        return lastActiveEngineHostId != null ? lastActiveEngineHostId : "";
    }

    public static long getLastVerifiedEngineOnlineAtMs() {
        return lastVerifiedEngineOnlineAtMs;
    }

    /** 仅标记当前连接暂未确认在线，但保留仍属于当前电脑的 lastActiveEngineEndpoint（防回前台被重置回死链 LAN）。 */
    public static void markEngineTemporarilyOfflineKeepEndpoint() {
        lastActiveEngineChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
        markDesktopOffline();
    }

    public static void clearActiveEngineChannelCache() {
        lastActiveEngineChannel = ExoHostProfileStore.CHANNEL_OFFLINE;
        lastActiveEngineEndpoint = "";
        lastActiveEngineHostId = "";
        lastVerifiedEngineOnlineAtMs = 0L;
    }

    public static final class FrpProbeResult {
        public final boolean ok;
        public final int status;
        public final long latencyMs;
        public final String normalizedUrl;
        public final String hostName;
        public final boolean encrypted;
        public final String error;

        public FrpProbeResult(
                boolean ok,
                int status,
                long latencyMs,
                String normalizedUrl,
                String hostName,
                boolean encrypted,
                String error
        ) {
            this.ok = ok;
            this.status = status;
            this.latencyMs = Math.max(0L, latencyMs);
            this.normalizedUrl = normalizedUrl != null ? normalizedUrl : "";
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.encrypted = encrypted;
            this.error = error != null ? error.trim() : "";
        }
    }

    static void setUsbDirectOverrideForTest(Boolean override) {
        testUsbDirectOverride = override;
    }

    static void recordDetectedUsbOrigin(String hostId, String origin) {
        String normOrigin = ExoE2eeCrypto.normalizeEngineOriginOrBase(origin);
        if (normOrigin.isEmpty() || !ConfigManager.isUsbLoopbackUrl(normOrigin)) return;
        lastDetectedUsbOrigin = normOrigin;
        lastDetectedUsbHostId = hostId != null ? hostId.trim() : "";
        lastUsbDetectedAtMs = System.currentTimeMillis();
    }

    public static void clearUsbDirectCache() {
        lastDetectedUsbOrigin = "";
        lastDetectedUsbHostId = "";
        lastUsbDetectedAtMs = 0L;
        ConfigManager.clearEphemeralUsbHubUrl();
        if (ConfigManager.isUsbLoopbackUrl(lastDiscoveredHubUrl)) {
            lastDiscoveredHubUrl = "";
        }
    }

    public static boolean isUsbDirectDetected() {
        Boolean ov = testUsbDirectOverride;
        if (ov != null) return ov;
        if (!ConfigManager.getEphemeralUsbHubUrl().isEmpty()) return true;
        return !lastDetectedUsbOrigin.isEmpty()
                && (System.currentTimeMillis() - lastUsbDetectedAtMs) <= USB_DETECT_TTL_MS;
    }

    /**
     * 按 hostId 校验 USB 缓存是否归属于当前目标电脑，彻底杜绝 A 电脑 USB 缓存污染 B 电脑。
     */
    public static boolean isUsbDirectDetectedForHost(String hostId) {
        Boolean ov = testUsbDirectOverride;
        if (ov != null) return ov;
        String cleanTarget = hostId != null ? hostId.trim() : "";
        String boundHostId = lastDetectedUsbHostId != null ? lastDetectedUsbHostId.trim() : "";
        if (!boundHostId.isEmpty() && !cleanTarget.isEmpty() && !boundHostId.equals(cleanTarget)) {
            return false;
        }
        return !getLastDetectedUsbOriginForHost(cleanTarget).isEmpty();
    }

    public static String getLastDetectedUsbHostId() {
        return lastDetectedUsbHostId != null ? lastDetectedUsbHostId : "";
    }

    public static String getLastDetectedUsbOrigin() {
        return getLastDetectedUsbOriginForHost("");
    }

    /**
     * 获取绑定到指定 hostId 的已检测 USB 源地址：
     * 若全局缓存已绑定到另一台电脑，返回空字符串绝不串台！
     */
    public static String getLastDetectedUsbOriginForHost(String hostId) {
        String cleanTarget = hostId != null ? hostId.trim() : "";
        String boundHostId = lastDetectedUsbHostId != null ? lastDetectedUsbHostId.trim() : "";
        if (!boundHostId.isEmpty() && !cleanTarget.isEmpty() && !boundHostId.equals(cleanTarget)) {
            return "";
        }
        if (!lastDetectedUsbOrigin.isEmpty()
                && (System.currentTimeMillis() - lastUsbDetectedAtMs) <= USB_DETECT_TTL_MS) {
            return lastDetectedUsbOrigin;
        }
        String eph = ConfigManager.getEphemeralUsbHubUrl();
        return !eph.isEmpty() ? ExoE2eeCrypto.normalizeEngineOriginOrBase(eph) : "";
    }

    public static List<DiscoveredEngineHost> getLastDiscoveredEngineHosts() {
        return lastDiscoveredEngineHosts;
    }

    /**
     * 独立短超时探测 USB 有线回环端点（优先 127.0.0.1:18956，兼容旧 8955/8952 或主机 usbUrl），
     * 绝不检查或依赖 Wi-Fi 状态，插 USB 线即自动亮起并严格绑定 hostId。
     */
    public static String probeUsbDirectEndpoint(Context ctx, ExoHostProfileStore.HostProfile host) {
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return "";
        }
        Set<String> usbCandidates = new LinkedHashSet<>();
        if (host != null && !host.usbUrl.isEmpty()) {
            usbCandidates.add(ExoE2eeCrypto.normalizeEngineOriginOrBase(host.usbUrl));
        }
        String boundHostId = host != null ? host.hostId : "";
        String eph = getLastDetectedUsbOriginForHost(boundHostId);
        if (!eph.isEmpty()) {
            usbCandidates.add(ExoE2eeCrypto.normalizeEngineOriginOrBase(eph));
        }
        if (!testDisableLocalhostDefaultPortsDiscovery) {
            usbCandidates.add("http://127.0.0.1:" + DEFAULT_ENGINE_PORT);
            usbCandidates.add("http://127.0.0.1:8955");
            usbCandidates.add("http://127.0.0.1:8952");
        }

        String token = host != null && !host.token.isEmpty()
                ? host.token
                : (ctx != null ? ConfigManager.getHubToken(ctx) : "");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (!token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }

        for (String origin : usbCandidates) {
            if (origin == null || origin.isEmpty()) continue;
            // For a paired computer only a matching identity can mark it ready.
            boolean paired = host != null && !host.hostId.isEmpty() && !token.isEmpty();
            String[] probePaths = paired ? new String[]{"/api/exoskeleton/mobile/status"}
                    : new String[]{"/health", "/api/exoskeleton/mobile/status", "/api/exoskeleton/health", "/api/workbench-v2/state"};
            for (String p : probePaths) {
                try {
                    HttpWireResponse r = executeHttpRequest(ctx, origin + p, "GET", headers, null, 350, 700);
                    if (r.code == 200) {
                        if (paired) {
                            JSONObject status = parseJsonSafe(r.body);
                            if (status == null || !status.optBoolean("ok", false)
                                    || !host.hostId.equals(status.optString("hostId", ""))) break;
                        } else if ("/health".equals(p)) {
                            JSONObject health = parseJsonSafe(r.body);
                            if (health == null || !health.optBoolean("ok", false)) continue;
                        }
                        recordDetectedUsbOrigin(boundHostId, origin);
                        ConfigManager.setEphemeralUsbHubUrl(normalizeExoBaseUrl(origin));
                        return origin;
                    }
                    if (r.code == 404) {
                        continue;
                    }
                    break;
                } catch (Throwable ignored) {
                    break;
                }
            }
        }
        clearUsbDirectCache();
        return "";
    }

    /**
     * 透明多通道外骨骼引擎请求封装（含高可靠防重放守卫）：
     * 1. 按 USB -> LAN -> REMOTE(E2EE) 严格优先级自动路由；
     * 2. USB 与 REMOTE 通道均不受「当前未连 Wi-Fi」影响，4G/5G 畅通无阻；
     * 3. 命中 REMOTE 通道且主机已配置 e2eeKey/keyId 时，自动使用 ExoE2eeCrypto 封装 POST /api/exoskeleton/v1/e2ee 并校验解包响应；
     * 4. 高可靠防重放：GET/HEAD/OPTIONS 只读请求允许故障转移切路重试；POST/PUT/PATCH/DELETE 一旦已发出后读超时/状态未知，绝不自动换路重放！
     * 5. 通道缓存同步：从 USB 故障转移到 LAN/REMOTE 成功后立即清空旧 USB 缓存，杜绝顶栏滞留「USB 直连」。
     */
    public static EngineJsonResponse requestEngineJson(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String method,
            String path,
            JSONObject bodyJson
    ) {
        return requestEngineJsonInternal(ctx, hostProfile, method, path, bodyJson, 0, false);
    }

    /**
     * 供反向指令长轮询与回执使用：按 USB -> LAN -> REMOTE(强制 E2EE) 自动选路，并透传长轮询读超时（如 33000ms）。
     */
    public static EngineJsonResponse requestEngineJsonForRelay(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String method,
            String path,
            JSONObject bodyJson,
            int customReadTimeoutMs
    ) {
        return requestEngineJsonInternal(ctx, hostProfile, method, path, bodyJson, customReadTimeoutMs, false);
    }

    /**
     * 强制只走远程公网 E2EE 加密通道（跳过 USB 与 LAN），用于公网 frp 通道定向实测与加密拉取。
     */
    public static EngineJsonResponse requestEngineJsonOverRemoteE2eeOnly(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String method,
            String path,
            JSONObject bodyJson,
            int customReadTimeoutMs
    ) {
        return requestEngineJsonInternal(ctx, hostProfile, method, path, bodyJson, customReadTimeoutMs, true);
    }

    /**
     * 已配对电脑全通道端到端加密请求（与统一选路策略保持唯一一致，绝不发明文，绝不降安全）：
     * 1. 强制校验 host 具备有效 32B E2EE 密钥/keyId，全程只发 exo-e2ee-v1 AES-256-GCM 密文；
     * 2. 先复用当前网络下已验通的同配对获胜通道作为首跳（不再每次群聊先撞公网 32 秒超时）；
     * 3. 无有效首跳缓存时，统一按 USB -> LAN（仅非纯蜂窝且当前 Wi-Fi 未熔断）-> REMOTE(E2EE) 顺序；
     * 4. 业务请求撞死链 LAN 失败反哺 LanCircuitBreaker 并淘汰僵尸 IP；USB 401 不阻断后续 LAN/REMOTE 通道。
     */
    public static EngineJsonResponse requestEngineJsonOverPairedE2ee(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String method,
            String path,
            JSONObject bodyJson,
            int customReadTimeoutMs,
            boolean idempotentRetryable
    ) {
        captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "stealth_active");
        }
        ExoHostProfileStore.HostProfile host = hostProfile != null
                ? hostProfile
                : (ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null);
        if (host == null) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "no_host_profile");
        }
        if (!host.hasE2ee()) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "e2ee_required");
        }
        String normMethod = (method != null && !method.trim().isEmpty())
                ? method.trim().toUpperCase(java.util.Locale.ROOT) : "GET";
        String normPath = (path != null && path.startsWith("/")) ? path : ("/" + (path != null ? path : ""));
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        String curNetKey = ExoConnectionResilienceEngine.resolveCurrentNetworkKey(ctx);
        boolean usbDetectedForHost = isUsbDirectDetectedForHost(host.hostId);
        String usbOriginForHost = getLastDetectedUsbOriginForHost(host.hostId);

        List<ExoConnectionResilienceEngine.CandidateEndpoint> unifiedPlan =
                ExoConnectionResilienceEngine.global().buildUnifiedChannelPlan(
                        host, cellularOnly, usbDetectedForHost, usbOriginForHost, curNetKey, false);

        List<PairedE2eeCandidate> ordered = new ArrayList<>(unifiedPlan.size());
        for (ExoConnectionResilienceEngine.CandidateEndpoint cand : unifiedPlan) {
            int connMs = ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)
                    ? 600
                    : (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel) ? 1200 : 3000);
            ordered.add(new PairedE2eeCandidate(cand.url, cand.channel, connMs));
        }
        return requestEngineJsonOverPairedE2eeCandidates(
                ctx, host, ordered, curNetKey, normMethod, normPath, bodyJson, customReadTimeoutMs, idempotentRetryable);
    }

    static final class PairedE2eeCandidate {
        final String baseUrl;
        final String channel;
        final int connectTimeoutMs;

        PairedE2eeCandidate(String baseUrl, String channel, int connectTimeoutMs) {
            this.baseUrl = baseUrl != null ? baseUrl.trim() : "";
            this.channel = channel != null ? channel : ExoHostProfileStore.CHANNEL_REMOTE;
            this.connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : 2500;
        }
    }

    private static boolean hasNonUsbCandidateAfter(List<PairedE2eeCandidate> candidates, int index) {
        if (candidates == null) return false;
        for (int i = index + 1; i < candidates.size(); i++) {
            PairedE2eeCandidate next = candidates.get(i);
            if (next != null && !next.baseUrl.isEmpty() && !ExoHostProfileStore.CHANNEL_USB.equals(next.channel)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLanConnectivityFailure(EngineJsonResponse r) {
        if (r == null || r.ok) return false;
        if (r.status == 0) return true;
        String err = r.error != null ? r.error.toLowerCase(java.util.Locale.ROOT) : "";
        return err.contains("captive_portal") || err.contains("non_json");
    }

    static EngineJsonResponse requestEngineJsonOverPairedE2eeCandidates(
            Context ctx,
            ExoHostProfileStore.HostProfile host,
            List<PairedE2eeCandidate> candidates,
            String curNetKey,
            String normMethod,
            String normPath,
            JSONObject bodyJson,
            int customReadTimeoutMs,
            boolean idempotentRetryable
    ) {
        if (host == null || !host.hasE2ee()) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "e2ee_required");
        }
        boolean safeFallback = idempotentRetryable || isIdempotentReadMethod(normMethod);
        String token = !host.token.isEmpty() ? host.token : (ctx != null ? ConfigManager.getHubToken(ctx) : "");
        int overrideReadMs = testEngineReadTimeoutMsOverride > 0 ? testEngineReadTimeoutMsOverride : customReadTimeoutMs;
        int remReadMs = overrideReadMs > 0 ? overrideReadMs : DEFAULT_SEND_REMOTE_READ_TIMEOUT_MS;
        int localReadMs = overrideReadMs > 0 ? overrideReadMs : DEFAULT_SEND_USB_LAN_READ_TIMEOUT_MS;

        String lastErr = "unreachable";
        int lastStatus = 0;

        if (candidates != null) {
            for (int i = 0; i < candidates.size(); i++) {
                PairedE2eeCandidate cand = candidates.get(i);
                if (cand == null || cand.baseUrl.isEmpty()) continue;
                int readMs = ExoHostProfileStore.CHANNEL_REMOTE.equals(cand.channel) ? remReadMs : localReadMs;
                EngineJsonResponse r = executeE2eeEngineRequestOnChannel(
                        ctx, cand.baseUrl, host.e2eeKey, host.keyId, token,
                        normMethod, normPath, bodyJson, cand.channel, cand.connectTimeoutMs, readMs);
                boolean usbAuthMismatchWithFallback = ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)
                        && (r.status == 401 || r.status == 403)
                        && hasNonUsbCandidateAfter(candidates, i);
                if (usbAuthMismatchWithFallback) {
                    // 数据线可能插在另一台电脑（A 电脑 USB 401），绝不阻断当前 B 电脑的 LAN/REMOTE 通道！
                    if (host.hostId.equals(lastDetectedUsbHostId)) {
                        clearUsbDirectCache();
                    }
                    lastStatus = r.status;
                    if (!r.error.isEmpty()) lastErr = r.error;
                    continue;
                }
                if (r.ok || r.status == 401 || r.status == 403 || r.status == 404 || r.status == 409) {
                    if (r.ok) {
                        if (ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)) {
                            recordDetectedUsbOrigin(host.hostId, cand.baseUrl);
                        } else if (host.hostId.equals(lastDetectedUsbHostId) || lastDetectedUsbHostId.isEmpty()) {
                            clearUsbDirectCache();
                        }
                        if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                            ExoConnectionResilienceEngine.global().getLanBreaker().recordLanSuccess(curNetKey);
                            ExoHostProfileStore.promoteLanUrl(ctx, host.hostId, cand.baseUrl);
                        }
                        markEngineHostOnline(ctx, host.hostId, cand.channel, cand.baseUrl, curNetKey);
                    }
                    return r;
                }
                if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel) && isLanConnectivityFailure(r)) {
                    // 业务请求撞死链 LAN 失败必须反哺熔断器并触发僵尸 LAN IP 淘汰
                    ExoConnectionResilienceEngine.global().getLanBreaker().recordLanFailure(
                            curNetKey, System.currentTimeMillis(), "paired_e2ee_lan_failed:" + r.error);
                    if (r.status == 0 && !r.outcomeUnknown) {
                        ExoHostProfileStore.recordLanUrlFailureAndPrune(ctx, host.hostId, cand.baseUrl);
                    }
                }
                if (!safeFallback && (r.outcomeUnknown || isDefiniteClientRejectionStatus(r.status))) {
                    return r;
                }
                if (r.status > 0) lastStatus = r.status;
                if (!r.error.isEmpty()) lastErr = r.error;
            }
        }

        return new EngineJsonResponse(false, lastStatus, new JSONObject(), "NONE", "", true, lastErr);
    }

    /**
     * 服务端明确拒绝（400/401/403/404/409/413/422/426）：不应切路盲目重复 POST。
     */
    static boolean isDefiniteClientRejectionStatus(int httpStatus) {
        return httpStatus == 400
                || httpStatus == 401
                || httpStatus == 403
                || httpStatus == 404
                || httpStatus == 409
                || httpStatus == 413
                || httpStatus == 422
                || httpStatus == 426;
    }

    /**
     * 非幂等写请求（如群聊 POST）已出站后收到不确定的外层网关错误或不可确认回包，必须标为 outcomeUnknown=true，
     * 严禁切到下一条候选路重复 POST 造成重复落单！
     */
    static boolean isAmbiguousPostOutcomeHttpStatus(int httpStatus) {
        return httpStatus == 500
                || httpStatus == 502
                || httpStatus == 503
                || httpStatus == 504
                || httpStatus == 408;
    }

    /**
     * 受控 Happy Eyeballs 配对验签级多路径并发只读状态探活：
     * 1. LAN 未熔断时给 LAN 极短领先窗口（300ms），未通立即并发远程/公网中转；
     * 2. 当前 Wi-Fi 已熔断 LAN 时 0ms 直接走已验证远程/公网中转；
     * 3. 配置了 E2EE 的主机全程走 E2EE 加密探活 + hostId/keyId 严格验签，彻底拒绝 Captive Portal 200 HTML / 通用 200 JSON / 同 IP 错电脑；
     * 4. 过期代次迟到回包由 Coordinator 自动丢弃，绝不覆写新连接状态。
     */
    public static ExoConnectionResilienceEngine.RaceResult probePairedHostWithHappyEyeballs(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile
    ) {
        captureAppContext(ctx);
        ExoHostProfileStore.HostProfile host = hostProfile != null
                ? hostProfile
                : (ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null);
        boolean netAvailable = ctx == null || RemoteRelayCommandPoller.isAnyNetworkAvailable(ctx);
        boolean wifiOrHotspot = ctx == null
                || WirelessAdbPairer.isWifiConnected(ctx)
                || isMobileHotspotActive(ctx);
        boolean usbDetected = host != null
                ? isUsbDirectDetectedForHost(host.hostId)
                : (isUsbDirectDetected() || !ConfigManager.getEphemeralUsbHubUrl().isEmpty());
        String usbOrigin = host != null
                ? getLastDetectedUsbOriginForHost(host.hostId)
                : getLastDetectedUsbOrigin();
        String netKey = ExoConnectionResilienceEngine.resolveCurrentNetworkKey(ctx);
        String token = host != null && !host.token.isEmpty()
                ? host.token
                : (ctx != null ? ConfigManager.getHubToken(ctx) : "");

        ExoConnectionResilienceEngine.RaceResult race = ExoConnectionResilienceEngine.global().raceConnect(
                host,
                netAvailable,
                wifiOrHotspot,
                usbDetected,
                usbOrigin,
                netKey,
                (h, cand, cancelled) -> executeVerifiedStatusProbeOnce(ctx, h, cand, token, cancelled));

        if (host != null && race.connected && race.winner != null) {
            String ch = race.winner.candidate.channel;
            String ep = race.winner.candidate.url;
            if (ExoHostProfileStore.CHANNEL_USB.equals(ch)) {
                recordDetectedUsbOrigin(host.hostId, ep);
            } else if (host.hostId.equals(lastDetectedUsbHostId) || lastDetectedUsbHostId.isEmpty()) {
                clearUsbDirectCache();
            }
            if (ExoHostProfileStore.CHANNEL_LAN.equals(ch)) {
                ExoHostProfileStore.promoteLanUrl(ctx, host.hostId, ep);
            } else if (ExoHostProfileStore.CHANNEL_REMOTE.equals(ch)) {
                for (ExoConnectionResilienceEngine.ProbeOutcome att : race.attempts) {
                    if (att != null && att.candidate != null
                            && ExoHostProfileStore.CHANNEL_LAN.equals(att.candidate.channel)
                            && !att.verifiedOnline
                            && att.failureKind == ExoConnectionResilienceEngine.ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED) {
                        ExoHostProfileStore.recordLanUrlFailureAndPrune(ctx, host.hostId, att.candidate.url);
                    }
                }
            }
            markEngineHostOnline(ctx, host.hostId, ch, ep, netKey);
        } else if (host != null) {
            boolean authMismatch = race.diagnostic != null
                    && race.diagnostic.hop == ExoConnectionResilienceEngine.DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW;
            clearUsbDirectCache();
            if (authMismatch) {
                clearActiveEngineChannelCache();
            } else {
                markEngineTemporarilyOfflineKeepEndpoint();
            }
            if (ctx != null) {
                ExoHostProfileStore.updateLastChannelStatus(
                        ctx, host.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
            }
        }
        return race;
    }

    static ExoConnectionResilienceEngine.ProbeOutcome executeVerifiedStatusProbeOnce(
            Context ctx,
            ExoHostProfileStore.HostProfile host,
            ExoConnectionResilienceEngine.CandidateEndpoint cand,
            String token,
            AtomicBoolean cancelled
    ) {
        if (cancelled != null && cancelled.get()) {
            return ExoConnectionResilienceEngine.ProbeOutcome.failed(
                    cand, 0, host != null && host.hasE2ee(),
                    ExoConnectionResilienceEngine.ProbeFailureKind.CANCELLED, "cancelled", 0L);
        }
        long startNs = System.nanoTime();
        int connMs = ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)
                ? 450
                : (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel) ? 900 : 2500);
        int readMs = ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)
                ? 1200
                : (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel) ? 1800 : 4500);

        String rawBody = "";
        String rawContentType = "";
        EngineJsonResponse resp;
        if (host != null && host.hasE2ee()) {
            ProbeWireCapture capture = new ProbeWireCapture();
            resp = executeE2eeEngineRequestOnChannel(
                    ctx, cand.url, host.e2eeKey, host.keyId, token,
                    "GET", "/api/exoskeleton/mobile/status", null,
                    cand.channel, connMs, readMs, capture);
            rawBody = capture.body;
            rawContentType = capture.contentType;
        } else {
            ProbeWireCapture capture = new ProbeWireCapture();
            resp = executePlainEngineRequest(
                    ctx, cand.url, "GET", "/api/exoskeleton/mobile/status", null, token,
                    cand.channel, connMs, readMs, capture);
            rawBody = capture.body;
            rawContentType = capture.contentType;
        }
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        return ExoConnectionResilienceEngine.verifyStatusResponse(
                host, cand, resp, rawBody, rawContentType, elapsedMs);
    }

    static final class ProbeWireCapture {
        String body = "";
        String contentType = "";
    }

    /**
     * 实测单个自建公网中转地址（如阿里云 frp：http://<ip>:<port> 或 https://<domain>）：
     * 强制校验并复用已配对主机的 AES-256-GCM 端到端加密密钥，绝不发公网明文！
     */
    public static FrpProbeResult testFrpRemoteEndpoint(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String rawFrpUrl
    ) {
        captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new FrpProbeResult(false, 0, 0L, "", "", true, "当前处于隐身保护模式，已暂停连网检测");
        }
        String safeBase = ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(rawFrpUrl);
        if (safeBase.isEmpty() || ConfigManager.isUsbLoopbackUrl(safeBase)) {
            return new FrpProbeResult(false, 0, 0L, "", "", true,
                    "地址格式有误，请输入 http://公网IP:端口 或 https://域名");
        }
        ExoHostProfileStore.HostProfile host = hostProfile != null
                ? hostProfile
                : (ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null);
        if (host == null || !host.hasE2ee()) {
            return new FrpProbeResult(false, 0, 0L, safeBase, "", true,
                    "缺少已配对的端到端加密密钥，请先通过配对链接配对一次电脑");
        }
        String token = !host.token.isEmpty() ? host.token : (ctx != null ? ConfigManager.getHubToken(ctx) : "");
        long startNs = System.nanoTime();
        EngineJsonResponse r = executeE2eeEngineRequest(
                ctx, safeBase, host.e2eeKey, host.keyId, token,
                "GET", "/api/exoskeleton/mobile/status", null, 8_000);
        if (!r.ok && r.status == 404) {
            r = executeE2eeEngineRequest(
                    ctx, safeBase, host.e2eeKey, host.keyId, token,
                    "GET", "/api/workbench-v2/state", null, 8_000);
        }
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        if (r.ok) {
            String hostName = r.data.optString("hostName",
                    r.data.optString("desktopName", host.hostName));
            return new FrpProbeResult(true, r.status, elapsedMs, safeBase, hostName, true, "");
        }
        String friendlyErr;
        if (r.status == 401 || r.status == 403) {
            friendlyErr = "加密密钥或令牌校验未通过，请重新复制电脑端配对链接";
        } else if (r.status == 426) {
            friendlyErr = "公网入口要求使用端到端加密通道（请确认手机端与电脑端版本已同步）";
        } else if (r.error != null && r.error.contains("e2ee")) {
            friendlyErr = "端到端密文校验失败，请确认手机与电脑使用同一配对密钥";
        } else {
            friendlyErr = "暂未连上该公网中转地址，请检查服务器端口与电脑端 frp 客户端是否运行";
        }
        return new FrpProbeResult(false, r.status, elapsedMs, safeBase, host.hostName, true, friendlyErr);
    }

    private static boolean hasNonUsbEngineCandidateAfter(
            List<ExoConnectionResilienceEngine.CandidateEndpoint> plan, int index) {
        if (plan == null) return false;
        for (int i = index + 1; i < plan.size(); i++) {
            ExoConnectionResilienceEngine.CandidateEndpoint next = plan.get(i);
            if (next != null && !next.url.isEmpty() && !ExoHostProfileStore.CHANNEL_USB.equals(next.channel)) {
                return true;
            }
        }
        return false;
    }

    public static final int DEFAULT_SEND_USB_LAN_READ_TIMEOUT_MS = 26_000;
    public static final int DEFAULT_SEND_REMOTE_READ_TIMEOUT_MS = 32_000;
    static final int DEFAULT_USB_READ_TIMEOUT_MS = 12_000;
    static final int DEFAULT_LAN_READ_TIMEOUT_MS = 15_000;
    static final int DEFAULT_REMOTE_READ_TIMEOUT_MS = 22_000;

    static boolean isCriticalSendPost(String method, String path) {
        if (!"POST".equalsIgnoreCase(method != null ? method.trim() : "")) return false;
        String p = path != null ? path.trim() : "";
        return p.startsWith("/api/exoskeleton/mobile/chat")
                || p.startsWith("/api/exoskeleton/mobile/room")
                || p.startsWith("/api/exoskeleton/thought")
                || p.startsWith("/api/exoskeleton/project-room")
                || p.startsWith("/api/exoskeleton/mobile/materials");
    }

    static int resolveEngineReadTimeoutMs(String channel, String method, String path, int customReadTimeoutMs) {
        if (testEngineReadTimeoutMsOverride > 0) return testEngineReadTimeoutMsOverride;
        if (customReadTimeoutMs > 0) return customReadTimeoutMs;
        boolean criticalSend = isCriticalSendPost(method, path);
        if (ExoHostProfileStore.CHANNEL_USB.equals(channel)) {
            return criticalSend ? DEFAULT_SEND_USB_LAN_READ_TIMEOUT_MS : DEFAULT_USB_READ_TIMEOUT_MS;
        }
        if (ExoHostProfileStore.CHANNEL_LAN.equals(channel)) {
            return criticalSend ? DEFAULT_SEND_USB_LAN_READ_TIMEOUT_MS : DEFAULT_LAN_READ_TIMEOUT_MS;
        }
        return criticalSend ? DEFAULT_SEND_REMOTE_READ_TIMEOUT_MS : DEFAULT_REMOTE_READ_TIMEOUT_MS;
    }

    private static EngineJsonResponse requestEngineJsonInternal(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String method,
            String path,
            JSONObject bodyJson,
            int customReadTimeoutMs,
            boolean remoteE2eeOnly
    ) {
        captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "stealth_active");
        }
        ExoHostProfileStore.HostProfile host = hostProfile != null
                ? hostProfile
                : (ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null);
        if (host == null) {
            return new EngineJsonResponse(false, 0, new JSONObject(), "NONE", "", false, "no_host_profile");
        }
        String normMethod = (method != null && !method.trim().isEmpty())
                ? method.trim().toUpperCase(java.util.Locale.ROOT) : "GET";
        boolean idempotentRead = isIdempotentReadMethod(normMethod);
        // Any definite response to a targeted POST belongs to the selected computer.
        // Only a confirmed pre-write transport failure may try the next endpoint.
        boolean pinnedPost = !idempotentRead && bodyJson != null
                && (!bodyJson.optString("sessionId", "").isEmpty() || !bodyJson.optString("questionId", "").isEmpty()
                || (ProjectRoomClient.PATH.equals(path) && !bodyJson.optString("requestId", "").isEmpty()));
        String normPath = (path != null && path.startsWith("/")) ? path : ("/" + (path != null ? path : ""));
        String token = !host.token.isEmpty() ? host.token : (ctx != null ? ConfigManager.getHubToken(ctx) : "");
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        String curNetKey = ExoConnectionResilienceEngine.resolveCurrentNetworkKey(ctx);
        boolean usbDetectedForHost = isUsbDirectDetectedForHost(host.hostId);
        String usbOriginForHost = pinnedPost ? "" : getLastDetectedUsbOriginForHost(host.hostId);

        // 统一选路规划：同网络获胜首跳优先 -> USB -> LAN（非纯蜂窝且未熔断）-> REMOTE(E2EE)
        List<ExoConnectionResilienceEngine.CandidateEndpoint> plan =
                ExoConnectionResilienceEngine.global().buildUnifiedChannelPlan(
                        host, cellularOnly, usbDetectedForHost, usbOriginForHost, curNetKey, remoteE2eeOnly);

        String lastErr = "unreachable";
        int lastStatus = 0;
        boolean usbAttemptedAndFailed = false;

        for (int i = 0; i < plan.size(); i++) {
            ExoConnectionResilienceEngine.CandidateEndpoint cand = plan.get(i);
            if (cand == null || cand.url.isEmpty()) continue;

            EngineJsonResponse r;
            if (ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)) {
                int usbReadMs = resolveEngineReadTimeoutMs(
                        ExoHostProfileStore.CHANNEL_USB, normMethod, normPath, customReadTimeoutMs);
                if (host.hasE2ee()) {
                    r = executeE2eeEngineRequestOnChannel(
                            ctx, cand.url, host.e2eeKey, host.keyId, token,
                            normMethod, normPath, bodyJson, ExoHostProfileStore.CHANNEL_USB, 450, usbReadMs);
                    // 兼容旧版仅开放 USB 明文路由且尚未启用 USB E2EE 网关的中枢（仅 404/405 未执行回退）
                    if (!r.ok && (r.status == 404 || r.status == 405) && !r.outcomeUnknown) {
                        r = executePlainEngineRequest(
                                ctx, cand.url, normMethod, normPath, bodyJson, token,
                                ExoHostProfileStore.CHANNEL_USB, 450, usbReadMs);
                    }
                } else {
                    r = executePlainEngineRequest(
                            ctx, cand.url, normMethod, normPath, bodyJson, token,
                            ExoHostProfileStore.CHANNEL_USB, 450, usbReadMs);
                }
            } else if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                int lanReadMs = resolveEngineReadTimeoutMs(
                        ExoHostProfileStore.CHANNEL_LAN, normMethod, normPath, customReadTimeoutMs);
                r = host.hasE2ee()
                        ? executeE2eeEngineRequestOnChannel(
                                ctx, cand.url, host.e2eeKey, host.keyId, token,
                                normMethod, normPath, bodyJson, ExoHostProfileStore.CHANNEL_LAN, 700, lanReadMs)
                        : executePlainEngineRequest(
                                ctx, cand.url, normMethod, normPath, bodyJson, token,
                                ExoHostProfileStore.CHANNEL_LAN, 700, lanReadMs);
            } else {
                int remReadMs = resolveEngineReadTimeoutMs(
                        ExoHostProfileStore.CHANNEL_REMOTE, normMethod, normPath, customReadTimeoutMs);
                boolean isPublicPlainHttp = ExoE2eeCrypto.isPublicPlainHttpUrl(cand.url);
                if (!host.hasE2ee() && (isPublicPlainHttp || remoteE2eeOnly)) {
                    lastErr = "e2ee_required_for_public_frp";
                    continue;
                }
                r = host.hasE2ee()
                        ? executeE2eeEngineRequest(ctx, cand.url, host.e2eeKey, host.keyId, token,
                                normMethod, normPath, bodyJson, remReadMs)
                        : executePlainEngineRequest(ctx, cand.url, normMethod, normPath, bodyJson, token,
                                ExoHostProfileStore.CHANNEL_REMOTE, 2500, remReadMs);
            }

            boolean usbAuthMismatchWithFallback = ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)
                    && (r.status == 401 || r.status == 403)
                    && hasNonUsbEngineCandidateAfter(plan, i);
            if (usbAuthMismatchWithFallback) {
                // 数据线连接着另一台电脑（A 电脑 USB 401）时，绝不阻断当前电脑的 LAN/REMOTE 通道
                usbAttemptedAndFailed = true;
                lastStatus = r.status;
                if (!r.error.isEmpty()) lastErr = r.error;
                continue;
            }

            if (r.ok || r.status == 401 || r.status == 403) {
                if (r.ok) {
                    if (ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)) {
                        recordDetectedUsbOrigin(host.hostId, cand.url);
                    } else if (host.hostId.equals(lastDetectedUsbHostId) || lastDetectedUsbHostId.isEmpty()) {
                        clearUsbDirectCache();
                    }
                    if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                        ExoConnectionResilienceEngine.global().getLanBreaker().recordLanSuccess(curNetKey);
                        ExoHostProfileStore.promoteLanUrl(ctx, host.hostId, cand.url);
                    }
                    markEngineHostOnline(ctx, host.hostId, cand.channel, cand.url, curNetKey);
                }
                return r;
            }

            if (ExoHostProfileStore.CHANNEL_USB.equals(cand.channel)) {
                usbAttemptedAndFailed = true;
            } else if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel) && isLanConnectivityFailure(r)) {
                // 业务请求撞死链 LAN 失败必须反哺 LanCircuitBreaker 并触发僵尸 LAN IP 淘汰
                ExoConnectionResilienceEngine.global().getLanBreaker().recordLanFailure(
                        curNetKey, System.currentTimeMillis(), "engine_lan_failed:" + r.error);
                if (r.status == 0 && !r.outcomeUnknown) {
                    ExoHostProfileStore.recordLanUrlFailureAndPrune(ctx, host.hostId, cand.url);
                }
            }

            if ((!idempotentRead && (r.outcomeUnknown || isDefiniteClientRejectionStatus(r.status)))
                    || (pinnedPost && r.status > 0)) {
                return r;
            }
            if (r.status > 0) lastStatus = r.status;
            if (!r.error.isEmpty()) lastErr = r.error;
        }

        if (usbAttemptedAndFailed && (host.hostId.equals(lastDetectedUsbHostId) || lastDetectedUsbHostId.isEmpty())) {
            clearUsbDirectCache();
        }

        if (lastStatus != 401 && lastStatus != 403) {
            if (host.hostId.equals(lastDetectedUsbHostId) || lastDetectedUsbHostId.isEmpty()) {
                clearUsbDirectCache();
            }
            markEngineTemporarilyOfflineKeepEndpoint();
            if (ctx != null) {
                ExoHostProfileStore.updateLastChannelStatus(
                        ctx, host.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
            }
        }
        return new EngineJsonResponse(false, lastStatus, new JSONObject(), "NONE", "", false, lastErr);
    }

    static EngineJsonResponse executePlainEngineRequest(
            Context ctx,
            String baseOrigin,
            String method,
            String path,
            JSONObject bodyJson,
            String token,
            String channelTag,
            int connectMs,
            int readMs
    ) {
        return executePlainEngineRequest(ctx, baseOrigin, method, path, bodyJson, token, channelTag, connectMs, readMs, null);
    }

    static EngineJsonResponse executePlainEngineRequest(
            Context ctx,
            String baseOrigin,
            String method,
            String path,
            JSONObject bodyJson,
            String token,
            String channelTag,
            int connectMs,
            int readMs,
            ProbeWireCapture wireCapture
    ) {
        String safeBase = ExoE2eeCrypto.normalizeEngineOriginOrBase(baseOrigin);
        if (safeBase.isEmpty()) {
            return new EngineJsonResponse(false, 0, new JSONObject(), channelTag, "", false, "invalid_endpoint");
        }
        String endpoint = safeBase + path;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        byte[] payload = null;
        if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
            headers.put("Content-Type", "application/json; charset=utf-8");
            payload = (bodyJson != null ? bodyJson.toString() : "{}").getBytes(StandardCharsets.UTF_8);
        }
        boolean isWrite = !isIdempotentReadMethod(method);
        try {
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, method, headers, payload, connectMs, readMs);
            if (wireCapture != null) {
                wireCapture.body = resp.body;
                wireCapture.contentType = resp.contentType;
            }
            if (ExoConnectionResilienceEngine.looksLikeCaptivePortal(resp.code, resp.contentType, resp.body)) {
                return new EngineJsonResponse(false, resp.code, new JSONObject(), channelTag, safeBase,
                        false, "captive_portal_detected", isWrite);
            }
            JSONObject parsed = parseJsonSafe(resp.body);
            boolean nonJsonBody = false;
            if (parsed == null) {
                parsed = new JSONObject();
                if (resp.body != null && resp.body.trim().startsWith("[")) {
                    try {
                        parsed.put("value", new JSONArray(resp.body.trim()));
                    } catch (Throwable err) {
                        logWarn("CoreNet", "parsePlainJsonArrayBody", err);
                        nonJsonBody = true;
                    }
                } else if (resp.body != null && !resp.body.trim().isEmpty()) {
                    nonJsonBody = true;
                }
            }
            if (resp.code >= 200 && resp.code < 300 && nonJsonBody) {
                return new EngineJsonResponse(false, resp.code, parsed, channelTag, safeBase,
                        false, "non_json_200_response", isWrite);
            }
            boolean ok = resp.code >= 200 && resp.code < 300;
            boolean ambiguousWrite = isWrite && !ok && isAmbiguousPostOutcomeHttpStatus(resp.code);
            String err = ok ? "" : parsed.optString("error", "http_" + resp.code);
            return new EngineJsonResponse(ok, resp.code, parsed, channelTag, safeBase, false, err, ambiguousWrite);
        } catch (HttpDispatchException hde) {
            boolean unknown = hde.requestSent && isWrite;
            String msg = hde.getMessage() != null ? hde.getMessage() : "io_error";
            String err = unknown ? ("post_outcome_unknown: " + msg) : msg;
            return new EngineJsonResponse(false, 0, new JSONObject(), channelTag, safeBase, false, err, unknown);
        } catch (Throwable t) {
            return new EngineJsonResponse(false, 0, new JSONObject(), channelTag, safeBase, false,
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName(), false);
        }
    }

    private static EngineJsonResponse executeE2eeEngineRequest(
            Context ctx,
            String remoteBase,
            String e2eeKeyB64,
            String keyId,
            String token,
            String method,
            String path,
            JSONObject bodyJson
    ) {
        int defaultReadMs = testEngineReadTimeoutMsOverride > 0 ? testEngineReadTimeoutMsOverride : 22_000;
        return executeE2eeEngineRequest(
                ctx, remoteBase, e2eeKeyB64, keyId, token, method, path, bodyJson, defaultReadMs);
    }

    static EngineJsonResponse executeE2eeEngineRequest(
            Context ctx,
            String remoteBase,
            String e2eeKeyB64,
            String keyId,
            String token,
            String method,
            String path,
            JSONObject bodyJson,
            int readTimeoutMs
    ) {
        return executeE2eeEngineRequestOnChannel(
                ctx, remoteBase, e2eeKeyB64, keyId, token, method, path, bodyJson,
                ExoHostProfileStore.CHANNEL_REMOTE, 2500, readTimeoutMs, null);
    }

    static EngineJsonResponse executeE2eeEngineRequestOnChannel(
            Context ctx,
            String originBase,
            String e2eeKeyB64,
            String keyId,
            String token,
            String method,
            String path,
            JSONObject bodyJson,
            String channelTag,
            int connectTimeoutMs,
            int readTimeoutMs
    ) {
        return executeE2eeEngineRequestOnChannel(
                ctx, originBase, e2eeKeyB64, keyId, token, method, path, bodyJson,
                channelTag, connectTimeoutMs, readTimeoutMs, null);
    }

    static EngineJsonResponse executeE2eeEngineRequestOnChannel(
            Context ctx,
            String originBase,
            String e2eeKeyB64,
            String keyId,
            String token,
            String method,
            String path,
            JSONObject bodyJson,
            String channelTag,
            int connectTimeoutMs,
            int readTimeoutMs,
            ProbeWireCapture wireCapture
    ) {
        String safeChannel = (channelTag != null && !channelTag.isEmpty())
                ? channelTag : ExoHostProfileStore.CHANNEL_REMOTE;
        String safeBase = ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(originBase);
        if (safeBase.isEmpty()) {
            return new EngineJsonResponse(false, 0, new JSONObject(), safeChannel, "", true, "invalid_remote_url");
        }
        boolean isWrite = !isIdempotentReadMethod(method);
        boolean wireSent = false;
        try {
            ExoE2eeCrypto.EncryptedEnvelope env = ExoE2eeCrypto.encryptRequestEnvelope(
                    e2eeKeyB64, keyId, token, method, path, bodyJson);
            String endpoint = safeBase + ExoE2eeCrypto.E2EE_ENDPOINT_PATH;
            byte[] wireBytes = env.bodyJson.toString().getBytes(StandardCharsets.UTF_8);
            int effectiveReadMs = readTimeoutMs > 0
                    ? readTimeoutMs
                    : (testEngineReadTimeoutMsOverride > 0 ? testEngineReadTimeoutMsOverride : 22_000);
            int effectiveConnectMs = connectTimeoutMs > 0 ? connectTimeoutMs : 2500;
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, "POST", env.headers, wireBytes, effectiveConnectMs, effectiveReadMs);
            wireSent = true;
            if (wireCapture != null) {
                wireCapture.body = resp.body;
                wireCapture.contentType = resp.contentType;
            }
            if (ExoConnectionResilienceEngine.looksLikeCaptivePortal(resp.code, resp.contentType, resp.body)) {
                return new EngineJsonResponse(false, resp.code, new JSONObject(),
                        safeChannel, safeBase, true, "captive_portal_detected", isWrite);
            }
            JSONObject wireJson = parseJsonSafe(resp.body);
            if (resp.code == 401 || resp.code == 403) {
                return new EngineJsonResponse(false, resp.code, wireJson != null ? wireJson : new JSONObject(),
                        safeChannel, safeBase, true,
                        wireJson != null ? wireJson.optString("error", "unauthorized") : "unauthorized", false);
            }
            if (resp.code == 400) {
                String err400 = wireJson != null ? wireJson.optString("error", "http_400") : "http_400";
                return new EngineJsonResponse(false, resp.code, wireJson != null ? wireJson : new JSONObject(),
                        safeChannel, safeBase, true, err400, false);
            }
            if (resp.code < 200 || resp.code >= 300 || wireJson == null) {
                // 外层 502/503/504/500 或 200 非 JSON（回包丢失/截断/网关页）：
                // 对于已出站的非幂等写操作必须强制 outcomeUnknown=true，严禁在下一条候选路盲目再 POST！
                boolean ambiguousWrite = isWrite
                        && (wireJson == null || isAmbiguousPostOutcomeHttpStatus(resp.code));
                String errMsg = wireJson == null && resp.code >= 200 && resp.code < 300
                        ? "non_json_e2ee_response"
                        : (wireJson != null && !wireJson.optString("error", "").isEmpty()
                                ? wireJson.optString("error", "http_" + resp.code)
                                : ("http_" + resp.code));
                return new EngineJsonResponse(false, resp.code, wireJson != null ? wireJson : new JSONObject(),
                        safeChannel, safeBase, true, errMsg, ambiguousWrite);
            }
            ExoE2eeCrypto.DecryptedResponse dec = ExoE2eeCrypto.decryptResponseEnvelope(
                    e2eeKeyB64, keyId, env.nonce, wireJson);
            boolean ok = dec.status >= 200 && dec.status < 300;
            boolean ambiguousInnerWrite = isWrite && !ok && isAmbiguousPostOutcomeHttpStatus(dec.status);
            String err = ok ? "" : dec.data.optString("error", "engine_status_" + dec.status);
            return new EngineJsonResponse(ok, dec.status, dec.data,
                    safeChannel, safeBase, true, err, ambiguousInnerWrite);
        } catch (SecurityException se) {
            String msg = se.getMessage() != null ? se.getMessage() : "e2ee_security_error";
            boolean definiteSecurityReject = msg.contains("timestamp_out_of_window")
                    || msg.contains("invalid_key");
            boolean unknown = isWrite && wireSent && !definiteSecurityReject;
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    safeChannel, safeBase, true, msg, unknown);
        } catch (HttpDispatchException hde) {
            boolean unknown = hde.requestSent && isWrite;
            String msg = hde.getMessage() != null ? hde.getMessage() : "io_error";
            String err = unknown ? ("post_outcome_unknown: " + msg) : msg;
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    safeChannel, safeBase, true, err, unknown);
        } catch (Throwable t) {
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    safeChannel, safeBase, true,
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName(),
                    isWrite && wireSent);
        }
    }

    private static void markEngineHostOnline(Context ctx, String hostId, String channel, String endpointUsed) {
        markEngineHostOnline(ctx, hostId, channel, endpointUsed,
                ExoConnectionResilienceEngine.resolveCurrentNetworkKey(ctx));
    }

    private static void markEngineHostOnline(
            Context ctx, String hostId, String channel, String endpointUsed, String networkKey) {
        markDesktopOnline();
        lastActiveEngineChannel = channel != null ? channel : ExoHostProfileStore.CHANNEL_OFFLINE;
        lastActiveEngineEndpoint = endpointUsed != null ? endpointUsed.trim() : "";
        lastActiveEngineHostId = hostId != null ? hostId.trim() : "";
        long now = System.currentTimeMillis();
        lastVerifiedEngineOnlineAtMs = now;
        ExoConnectionResilienceEngine.global().recordVerifiedWinningChannel(
                lastActiveEngineHostId, lastActiveEngineChannel, lastActiveEngineEndpoint, networkKey);
        if (ctx != null) {
            ConfigManager.setHubLastOnlineAt(ctx, now);
            ExoHostProfileStore.updateLastChannelStatus(ctx, hostId, channel, now);
        }
    }

    // ---- 4 个引擎级原生多宿主 API ----

    /** One read-only USB check. Never retry over Wi-Fi, remote tunnels, or an unrelated saved phone profile. */
    /** One read-only USB check. Never retry over Wi-Fi, remote tunnels, or an unrelated saved phone profile. */
    static String checkPairedUsb(Context ctx, ExoHostProfileStore.HostProfile host) {
        return ExoApprovalAndStatusClient.checkPairedUsb(ctx, host);
    }

    public static EngineStatusResult fetchEngineStatus(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        return ExoApprovalAndStatusClient.fetchEngineStatus(ctx, hostProfile);
    }

    public static EngineHostsResult fetchEngineHosts(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        return ExoApprovalAndStatusClient.fetchEngineHosts(ctx, hostProfile);
    }

    public static EngineChatResult sendEngineChat(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile, String targetHostId, String text) {
        return sendEngineChat(ctx, hostProfile, targetHostId, "", text);
    }

    public static EngineChatResult sendEngineChat(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile, String targetHostId, String sessionId, String text) {
        return sendEngineChat(ctx, hostProfile, targetHostId, sessionId, "", text, UUID.randomUUID().toString());
    }

    static JSONObject engineChatBody(String host, String sid, String workspace, String text, String requestId) {
        return ExoApprovalAndStatusClient.engineChatBody(host, sid, workspace, text, requestId);
    }

    static JSONObject engineChatBody(
            String host,
            String sid,
            String workspace,
            String text,
            String requestId,
            JSONArray attachments
    ) {
        JSONObject body = ExoApprovalAndStatusClient.engineChatBody(host, sid, workspace, text, requestId);
        if (attachments != null && attachments.length() > 0) {
            try {
                body.put("attachments", attachments);
                JSONObject first = attachments.optJSONObject(0);
                if (first != null && "image".equalsIgnoreCase(first.optString("type", ""))) {
                    String b64 = first.optString("dataB64", "").trim();
                    if (!b64.isEmpty()) {
                        body.put("imageJpegB64", b64);
                    }
                }
            } catch (Throwable err) {
                logWarn("CoreNet", "attachChatMediaBody", err);
            }
        }
        return body;
    }

    public static EngineChatResult sendEngineChat(Context ctx, ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId, String sessionId, String workspaceDir, String text, String requestId) {
        return ExoApprovalAndStatusClient.sendEngineChat(ctx, hostProfile, targetHostId, sessionId, workspaceDir, text, requestId);
    }

    /**
     * 带可选图片 Base64 的引擎原生对话重载（供 WS 降级 HTTP 时完整保留原图不丢失）。
     */
    public static EngineChatResult sendEngineChat(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId,
            String sessionId,
            String workspaceDir,
            String text,
            String requestId,
            String imageJpegB64
    ) {
        JSONArray attachments = ExoStreamHub.buildImageAttachmentsJson(imageJpegB64);
        return sendEngineChat(ctx, hostProfile, targetHostId, sessionId, workspaceDir, text, requestId, attachments);
    }

    /**
     * 带可选结构化附件数组的引擎原生对话重载（供 WS 降级 HTTP 时透传附件数组不丢原图）。
     */
    public static EngineChatResult sendEngineChat(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId,
            String sessionId,
            String workspaceDir,
            String text,
            String requestId,
            JSONArray attachments
    ) {
        if (attachments == null || attachments.length() == 0) {
            return ExoApprovalAndStatusClient.sendEngineChat(
                    ctx, hostProfile, targetHostId, sessionId, workspaceDir, text, requestId);
        }
        String cleanTarget = (targetHostId != null && !targetHostId.trim().isEmpty())
                ? targetHostId.trim() : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
        String cleanSid = sessionId != null ? sessionId.trim() : "";
        String cleanReqId = (requestId != null && !requestId.trim().isEmpty())
                ? requestId.trim() : UUID.randomUUID().toString();
        JSONObject body = engineChatBody(cleanTarget, cleanSid, workspaceDir, text, cleanReqId, attachments);
        EngineJsonResponse r = requestEngineJson(
                ctx, hostProfile, "POST", "/api/exoskeleton/mobile/chat", body);
        if (!r.ok) {
            return new EngineChatResult(false, r.status, "", "", "", false, "",
                    r.channelUsed, r.encrypted, Collections.emptyList(), Collections.emptyList(),
                    r.outcomeUnknown, r.error);
        }
        if (ctx != null && ExoHostProfileStore.CHANNEL_REMOTE.equals(r.channelUsed)) {
            try {
                ExoStreamHub.ensureSyncedWithHostState(ctx);
            } catch (Throwable syncErr) {
                logWarn("CoreNet", "ensureStreamSyncedAfterMediaChat", syncErr);
            }
        }
        JSONObject d = r.data;
        MobileDeliveryReceipt receipt = new MobileDeliveryReceipt(d, cleanTarget, cleanSid);
        boolean ok = d.optBoolean("ok", cleanSid.isEmpty()) && receipt.validationError.isEmpty();
        String respHostId = d.optString("hostId", cleanTarget);
        String respHostName = resolveFriendlyAgentHostName(d, respHostId);
        if (respHostName.isEmpty()) {
            respHostName = ExoHostProfileStore.resolveDefaultAgentLabel(respHostId);
        }
        String reply = receipt.displayText(d.optString("reply", d.optString("message", "")));
        boolean queued = receipt.queued;
        String taskId = d.optString("taskId", d.optString("requestId", ""));
        List<EngineQuestion> questions = ExoStreamHub.parseDecisionSyncQuestions(d);
        JSONArray memRefArr = d.optJSONArray("memoryRefs");
        if (memRefArr == null) memRefArr = d.optJSONArray("memory_refs");
        List<MemoryRef> memoryRefs = parseMemoryRefs(memRefArr);
        String err = ok ? "" : (!receipt.validationError.isEmpty() ? receipt.validationError : d.optString("error", "chat_rejected"));
        return new EngineChatResult(ok, r.status, respHostId, respHostName, reply, queued,
                receipt.deliveryId.isEmpty() ? taskId : receipt.deliveryId,
                r.channelUsed, r.encrypted, questions, memoryRefs, false, err, receipt);
    }

    public static EngineApprovalResult submitEngineApproval(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile, String questionId, String choice, String note) {
        return submitEngineApproval(ctx, hostProfile, questionId, choice, note, "");
    }

    public static EngineApprovalResult submitEngineApproval(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile,
            String questionId, String choice, String note, String seenArtifactVersion) {
        return submitEngineApproval(ctx, hostProfile, questionId, choice, note, seenArtifactVersion, "");
    }

    public static EngineApprovalResult submitEngineApproval(Context ctx, ExoHostProfileStore.HostProfile hostProfile,
            String questionId, String choice, String note, String seenArtifactVersion, String workspaceDir) {
        return ExoApprovalAndStatusClient.submitEngineApproval(
                ctx, hostProfile, questionId, choice, note, seenArtifactVersion, workspaceDir);
    }

    static EngineApprovalResult parseEngineApprovalResponse(EngineJsonResponse r) {
        return ExoApprovalAndStatusClient.parseEngineApprovalResponse(r);
    }

    public static final class UsbIgniteResult {
        public final boolean ok;
        public final int httpStatus;
        public final String status;
        public final String serial;
        public final boolean hubAlive;
        public final int hubPid;
        public final boolean tcpip5555Enabled;
        public final String message;
        public final String error;

        public UsbIgniteResult(
                boolean ok,
                int httpStatus,
                String status,
                String serial,
                boolean hubAlive,
                int hubPid,
                boolean tcpip5555Enabled,
                String message,
                String error
        ) {
            this.ok = ok;
            this.httpStatus = httpStatus;
            this.status = status != null ? status : "";
            this.serial = serial != null ? serial : "";
            this.hubAlive = hubAlive;
            this.hubPid = Math.max(0, hubPid);
            this.tcpip5555Enabled = tcpip5555Enabled;
            this.message = message != null ? message : "";
            this.error = error != null ? error : "";
        }
    }

    /**
     * 请求已连接的电脑外骨骼中枢通过本机 USB ADB 免 Wi-Fi 点亮手机端后台副屏（sm_shz_hub + 可选 tcpip 5555）。
     * 自动复用 USB/LAN/公网 frp 端到端加密通道，纯 4G/5G 无 Wi-Fi 场景也能一次激活。
     */
    public static UsbIgniteResult requestDesktopUsbIgniteBgDisplay(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        return ExoMobileFilesClient.requestDesktopUsbIgniteBgDisplay(ctx, hostProfile);
    }

    public static UsbIgniteResult parseUsbIgniteResponse(EngineJsonResponse r) {
        return ExoMobileFilesClient.parseUsbIgniteResponse(r);
    }

    public static UsbIgniteResult parseUsbIgniteJson(
            JSONObject data, int httpStatus, boolean transportOk, String fallbackErr) {
        return ExoMobileFilesClient.parseUsbIgniteJson(data, httpStatus, transportOk, fallbackErr);
    }

    public static final class DesktopFileEntry {
        public final String fileId;
        public final String name;
        public final String ext;
        public final String mime;
        public final long size;
        public final String modifiedAt;
        public final String folderLabel;
        public final boolean isImage;
        public final boolean isPdf;

        public DesktopFileEntry(
                String fileId, String name, String ext, String mime, long size,
                String modifiedAt, String folderLabel, boolean isImage, boolean isPdf
        ) {
            this.fileId = fileId != null ? fileId : "";
            this.name = name != null ? name : "";
            this.ext = ext != null ? ext : "";
            this.mime = mime != null ? mime : "application/octet-stream";
            this.size = Math.max(0L, size);
            this.modifiedAt = modifiedAt != null ? modifiedAt : "";
            this.folderLabel = folderLabel != null ? folderLabel : "";
            this.isImage = isImage;
            this.isPdf = isPdf;
        }
    }

    public static final class DesktopFileListResult {
        public final boolean ok;
        public final List<DesktopFileEntry> files;
        public final String error;
        public final String channelUsed;
        public final boolean encrypted;

        public DesktopFileListResult(boolean ok, List<DesktopFileEntry> files, String error) {
            this(ok, files, error, "", false);
        }

        public DesktopFileListResult(boolean ok, List<DesktopFileEntry> files, String error, String channelUsed, boolean encrypted) {
            this.ok = ok;
            this.files = files != null ? Collections.unmodifiableList(files) : Collections.emptyList();
            this.error = error != null ? error : "";
            this.channelUsed = channelUsed != null ? channelUsed : "";
            this.encrypted = encrypted;
        }
    }

    public static final class DesktopFileDownloadResult {
        public final boolean ok;
        public final String fileId;
        public final String name;
        public final String mime;
        public final byte[] bytes;
        public final boolean isImage;
        public final boolean isPdf;
        public final boolean isHtml;
        public final String error;

        public DesktopFileDownloadResult(
                boolean ok, String fileId, String name, String mime, byte[] bytes,
                boolean isImage, boolean isPdf, String error
        ) {
            this(ok, fileId, name, mime, bytes, isImage, isPdf,
                    ExoMobileFilesClient.isHtmlHint(name, mime), error);
        }

        public DesktopFileDownloadResult(
                boolean ok, String fileId, String name, String mime, byte[] bytes,
                boolean isImage, boolean isPdf, boolean isHtml, String error
        ) {
            this.ok = ok;
            this.fileId = fileId != null ? fileId : "";
            this.name = name != null ? name : "";
            this.mime = mime != null ? mime : "application/octet-stream";
            this.bytes = bytes != null ? bytes : new byte[0];
            this.isImage = isImage;
            this.isPdf = isPdf;
            this.isHtml = isHtml;
            this.error = error != null ? error : "";
        }
    }

    public static DesktopFileListResult listDesktopRecentFiles(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile, String query, String kind) {
        return ExoMobileFilesClient.listDesktopRecentFiles(ctx, hostProfile, query, kind);
    }

    public static DesktopFileDownloadResult downloadDesktopFile(
            Context ctx, ExoHostProfileStore.HostProfile hostProfile, String fileId) {
        return ExoMobileFilesClient.downloadDesktopFile(ctx, hostProfile, fileId);
    }

    static String cleanHumanHostMeta(String raw) {
        return ExoApprovalAndStatusClient.cleanHumanHostMeta(raw);
    }

    static String sanitizeProvideLabel(Object rawElement) {
        return ExoApprovalAndStatusClient.sanitizeProvideLabel(rawElement);
    }

    public static String formatHostSubtitle(AgentHostInfo item) {
        return ExoApprovalAndStatusClient.formatHostSubtitle(item);
    }

    static String resolveFriendlyAgentHostName(JSONObject item, String hostId) {
        return ExoApprovalAndStatusClient.resolveFriendlyAgentHostName(item, hostId);
    }

    static List<AgentHostInfo> parseAgentHostsArray(JSONArray arr) {
        return ExoApprovalAndStatusClient.parseAgentHostsArray(arr);
    }

    static List<MemoryRef> parseMemoryRefs(JSONArray arr) {
        List<MemoryRef> out = new ArrayList<>();
        if (arr == null) return out;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            if (raw == null || JSONObject.NULL.equals(raw)) continue;
            if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                String id = o.optString("id", o.optString("cardId", "")).trim();
                String path = o.optString("path", o.optString("remotePath", "")).trim();
                String title = o.optString("title", o.optString("label", "")).trim();
                String summary = o.optString("summary",
                        o.optString("excerpt", o.optString("text", o.optString("content", "")))).trim();
                String category = o.optString("category", o.optString("domain", "")).trim();
                boolean stale = o.optBoolean("stale", false);
                String srcRoomId = DualMemoryVault.extractProvenanceField(o, "sourceRoomId", "roomId");
                String srcThreadId = DualMemoryVault.extractProvenanceField(o, "sourceThreadId", "threadId");
                String srcMessageId = DualMemoryVault.extractProvenanceField(o, "sourceMessageId", "messageId");
                if (id.isEmpty() && path.isEmpty() && title.isEmpty() && summary.isEmpty()) continue;
                String key = !path.isEmpty() ? path : (!id.isEmpty() ? id : (title + "|" + summary));
                if (!seen.add(key)) continue;
                out.add(new MemoryRef(id, path, title, summary, category, stale,
                        srcRoomId, srcThreadId, srcMessageId));
            } else {
                String s = MonoIcons.stripColorEmoji(String.valueOf(raw)).trim();
                if (s.isEmpty() || !seen.add(s)) continue;
                String path = s.startsWith("cortex/") ? s : "";
                out.add(new MemoryRef(s, path, s, s, "电脑记忆", false));
            }
        }
        return out;
    }

    static List<String> parseResolvedApprovalIds(JSONArray arr) {
        return ExoApprovalAndStatusClient.parseResolvedApprovalIds(arr);
    }

    // ---- UDP 8956 热点/Wi-Fi 零延迟发现与已配对自动重连（已委托 ExoPairingDiscoveryClient） ----

    public static String buildExoDiscoverPacket(String nonce) {
        return ExoPairingDiscoveryClient.buildExoDiscoverPacket(nonce);
    }

    public static DiscoveredEngineHost parseExoDiscoverAck(String jsonBody, String senderIp, String expectedNonce) {
        return ExoPairingDiscoveryClient.parseExoDiscoverAck(jsonBody, senderIp, expectedNonce);
    }

    public static List<DiscoveredEngineHost> discoverEnginesViaUdp8956(Context ctx, int timeoutMs) {
        return ExoPairingDiscoveryClient.discoverEnginesViaUdp8956(ctx, timeoutMs);
    }

    public static ExoHostProfileStore.HostProfile matchAndMergeDiscoveredHost(
            Context ctx, DiscoveredEngineHost discovered) {
        return ExoPairingDiscoveryClient.matchAndMergeDiscoveredHost(ctx, discovered);
    }

    public static AutoReconnectResult discoverAndAutoReconnectEngines(Context ctx) {
        return ExoPairingDiscoveryClient.discoverAndAutoReconnectEngines(ctx);
    }
}
