package io.github.shellmind;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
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
import java.net.DatagramPacket;
import java.net.DatagramSocket;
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
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

    private static final int DEFAULT_PORT = 8952;
    static final int[] FALLBACK_EXO_PORTS = {
            8952, 8955, 8956, 8957, 8958, 8959, 8960, 8961, 8962
    };
    private static final int HUB_UDP_DISCOVERY_PORT = 8954;
    static final String HUB_NSD_SERVICE_TYPE = "_dsh-exoskeleton._tcp.";
    static final String UDP_PROBE_FIND_HUB = "DSH_EXOSKELETON_FIND_HUB";
    static final String UDP_PROBE_DISCOVER = "DSH_EXOSKELETON_DISCOVER";
    private static final int POLL_OK_HANDLED = 1;
    private static final int POLL_OK_IDLE = 0;
    private static final int POLL_AUTH_FAIL = -1;
    private static final int POLL_HTTP_404 = -2;
    private static final int POLL_HTTP_ERR = -3;
    private static volatile long lastSeq = 0;
    private static volatile Context sAppContext;
    private static volatile boolean lastDiscoveryNeedsAuth = false;
    private static volatile String lastDiscoveredHubUrl = "";
    private static volatile boolean lastKnownDesktopOffline = false;
    private static final AtomicBoolean workerLoopStarted = new AtomicBoolean(false);
    private static volatile Thread mobileWorkerThread;
    private static volatile ConnectivityManager.NetworkCallback activeNetworkCallback;
    private static volatile ConnectivityManager activeNetworkCm;
    private static volatile Runnable pendingNetworkChangeRunnable;
    private static volatile Handler networkDebounceHandler;
    private static final SecureRandom PAIR_RNG = new SecureRandom();
    private static final Set<String> ACTIVE_REPLY_WATCHERS = ConcurrentHashMap.newKeySet();
    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b((?:\\d{1,3}\\.){3}\\d{1,3})\\b");
    private static final long BOOTSTRAP_SILENT_SYNC_COOLDOWN_MS = 60_000L;
    private static final Map<String, Long> LAST_BOOTSTRAP_SYNC_MS = new ConcurrentHashMap<>();
    private static final ExecutorService BOOTSTRAP_SYNC_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sm-bootstrap-sync");
        t.setDaemon(true);
        return t;
    });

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

    private static void markDesktopOnline() {
        lastKnownDesktopOffline = false;
    }

    private static void markDesktopOffline() {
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

    private static void captureAppContext(Context ctx) {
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
            } catch (NumberFormatException ignored) {}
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

    private static boolean isSkippedVirtualOrCellularIface(String name) {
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
        } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {}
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

    private static final class HttpWireResponse {
        final int code;
        final String body;
        HttpWireResponse(int code, String body) {
            this.code = code;
            this.body = body != null ? body : "";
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

            OutputStream os = sock.getOutputStream();
            os.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (body != null && body.length > 0) {
                os.write(body);
            }
            os.flush();
            requestSent = true;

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
                } catch (NumberFormatException ignored) {}
            }
            if (code <= 0) {
                throw new IOException("Invalid HTTP status line: " + statusLine);
            }

            int contentLength = -1;
            boolean chunked = false;
            String headerLine;
            while ((headerLine = readHttpLine(bis)) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon <= 0) continue;
                String name = headerLine.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT);
                String val = headerLine.substring(colon + 1).trim();
                if ("content-length".equals(name)) {
                    try {
                        contentLength = Integer.parseInt(val);
                    } catch (NumberFormatException ignored) {}
                } else if ("transfer-encoding".equals(name) && val.toLowerCase(java.util.Locale.ROOT).contains("chunked")) {
                    chunked = true;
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
            return new HttpWireResponse(code, new String(respBytes, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            if (t instanceof HttpDispatchException) throw (HttpDispatchException) t;
            throw new HttpDispatchException(requestSent, t);
        }
    }

    private static HttpWireResponse executeHttpRequest(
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
                conn.connect();
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                    os.flush();
                }
                requestSent = true;
            } else {
                conn.connect();
                if (!isIdempotentReadMethod(method)) {
                    requestSent = true;
                }
            }
            int code = conn.getResponseCode();
            String respBody = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            return new HttpWireResponse(code, respBody);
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

    private static HttpURLConnection openLanAwareConnection(URL url) throws Exception {
        String host = url != null ? url.getHost() : null;
        Context app = sAppContext;
        if (app != null && host != null && !host.startsWith("127.") && parseIpv4Int(host) != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network[] networks = cm.getAllNetworks();
                    if (networks != null) {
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

                            LinkProperties lp = cm.getLinkProperties(net);
                            if (lp == null) continue;
                            List<LinkAddress> linkAddrs = lp.getLinkAddresses();
                            if (linkAddrs == null) continue;
                            for (LinkAddress la : linkAddrs) {
                                if (la == null || !(la.getAddress() instanceof Inet4Address)) continue;
                                String ifaceIp = la.getAddress().getHostAddress();
                                if (ipv4InCidr(host, ifaceIp, la.getPrefixLength())) {
                                    return (HttpURLConnection) net.openConnection(url, Proxy.NO_PROXY);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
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
            } catch (Throwable ignored) {}
            payload.put("idempotencyKey", (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                    ? idempotencyKey.trim() : ("cmd:" + UUID.randomUUID().toString()));
        } catch (Throwable ignored) {}
        return payload;
    }

    static List<String> parseHubDiscoveryReply(String jsonBody, String senderIp) {
        return parseHubDiscoveryReply(jsonBody, senderIp, null);
    }

    static List<String> parseHubDiscoveryReply(String jsonBody, String senderIp, String localDeviceId) {
        Set<String> out = new LinkedHashSet<>();
        if (jsonBody == null || jsonBody.trim().isEmpty()) return new ArrayList<>();
        try {
            JSONObject obj = new JSONObject(jsonBody.trim());
            String role = obj.optString("role", "").trim().toLowerCase(java.util.Locale.ROOT);
            // 严格过滤非 desktop-hub 角色（如 mobile-companion），彻底杜绝手机自回声冒充电脑
            if (!role.isEmpty() && !"desktop-hub".equals(role)) {
                return new ArrayList<>();
            }
            String replyDeviceId = obj.optString("deviceId", "").trim();
            if (localDeviceId != null && !localDeviceId.trim().isEmpty()
                    && !replyDeviceId.isEmpty()
                    && localDeviceId.trim().equalsIgnoreCase(replyDeviceId)) {
                return new ArrayList<>();
            }
            if (role.isEmpty()) {
                String svc = obj.optString("service", "").trim().toLowerCase(java.util.Locale.ROOT);
                if ("shellmind-mobile".equals(svc)) {
                    return new ArrayList<>();
                }
                boolean hasDesktopHint = obj.has("hubPort") || obj.has("apiBase")
                        || obj.has("lanPort") || obj.has("hubUrl") || obj.has("hubUrls");
                // 兼容无 role 字段但显式含 hubPort/apiBase/lanPort/hubUrl(s) 的旧工作台；拒绝无桌面标记的伴侣回包
                if (!hasDesktopHint) {
                    return new ArrayList<>();
                }
            }

            int lanPort = obj.optInt("hubPort", obj.optInt("lanPort", obj.optInt("port", -1)));
            JSONArray urlsArr = obj.optJSONArray("hubUrls");
            if (urlsArr == null) urlsArr = obj.optJSONArray("urls");
            if (urlsArr != null) {
                for (int i = 0; i < urlsArr.length(); i++) {
                    String raw = urlsArr.optString(i, "").trim();
                    if (!raw.isEmpty()) {
                        String norm = normalizeExoBaseUrl(raw);
                        if (norm.startsWith("http://") || norm.startsWith("https://")) {
                            out.add(norm);
                        }
                    }
                }
            }
            String singleUrl = obj.optString("apiBase",
                    obj.optString("hubUrl", obj.optString("url", ""))).trim();
            if (!singleUrl.isEmpty()) {
                String norm = normalizeExoBaseUrl(singleUrl);
                if (norm.startsWith("http://") || norm.startsWith("https://")) {
                    out.add(norm);
                }
            }
            if (lanPort > 0 && lanPort <= 65535 && senderIp != null && isLocalOrVirtualLanHost(senderIp)) {
                out.add("http://" + senderIp.trim() + ":" + lanPort + "/api/workbench-v2");
            }
        } catch (Throwable ignored) {}
        return new ArrayList<>(out);
    }

    static void mergeAndSaveCandidateUrls(Context ctx, List<String> newUrls) {
        if (ctx == null || newUrls == null || newUrls.isEmpty()) return;
        List<String> normalized = new ArrayList<>();
        for (String u : newUrls) {
            if (u != null && !u.trim().isEmpty()) {
                String norm = normalizeExoBaseUrl(u);
                if (!norm.isEmpty() && !normalized.contains(norm)) {
                    normalized.add(norm);
                }
            }
        }
        if (!normalized.isEmpty()) {
            ConfigManager.mergeHubCandidatesSeparated(ctx, normalized);
        }
    }

    static String resolveLocalDeviceId(Context ctx) {
        String name = resolveLocalDeviceName();
        if (ctx == null) return "shellmind-android";
        String id = "";
        try {
            id = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {}
        return "Android-Phone";
    }

    static boolean isHotspotInterfaceName(String ifName) {
        if (ifName == null) return false;
        String n = ifName.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.isEmpty() || "lo".equals(n) || "wlan0".equals(n)) return false;
        if (n.startsWith("eth")
                || n.startsWith("rmnet")
                || n.startsWith("v4-rmnet")
                || n.startsWith("ccmni")
                || n.startsWith("pdp")
                || n.startsWith("tun")
                || n.startsWith("ppp")
                || n.startsWith("dummy")) {
            return false;
        }
        return n.startsWith("ap")
                || n.startsWith("wlan1")
                || n.startsWith("wlan2")
                || n.startsWith("wlan3")
                || n.startsWith("sap")
                || n.startsWith("swlan")
                || n.startsWith("softap")
                || n.startsWith("tether")
                || n.startsWith("rndis")
                || n.startsWith("ncm")
                || n.startsWith("bridge")
                || n.startsWith("bt-pan");
    }

    static boolean isWlanOrHotspotInterfaceName(String ifName) {
        if (ifName == null) return false;
        String n = ifName.trim().toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("wlan") || isHotspotInterfaceName(n);
    }

    public static boolean isMobileHotspotActive(Context ctx) {
        if (ctx != null) {
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    java.lang.reflect.Method m = wm.getClass().getDeclaredMethod("isWifiApEnabled");
                    m.setAccessible(true);
                    Object res = m.invoke(wm);
                    if (res instanceof Boolean && ((Boolean) res)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        boolean wifiConnected = ctx != null && WirelessAdbPairer.isWifiConnected(ctx);
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName();
                boolean explicitHotspot = isHotspotInterfaceName(name);
                // 真机高通/Android 14+ 开个人热点时可能复用 wlan0，此时 wifiConnected==false 且 wlan0 持有私网 IPv4
                boolean softApReusedWlan = !wifiConnected && isWlanOrHotspotInterfaceName(name);
                if (!explicitHotspot && !softApReusedWlan) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address
                            && !addr.isLoopbackAddress()
                            && addr.isSiteLocalAddress()) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static String buildScanNotFoundGuidance(boolean isHotspotActive) {
        if (isHotspotActive) {
            return "手机开热点时，Windows 防火墙常会拦住连接。建议在电脑工作台点「查找手机」反向连上，或把热点网络设为「专用网络」后再搜，不会弄直接问 AI 就行。";
        }
        return "还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。";
    }

    static List<Integer> collectFallbackProbePorts(String savedUrl, String savedCandidatesCsv) {
        Set<Integer> ports = new LinkedHashSet<>();
        List<String> rawUrls = new ArrayList<>();
        if (savedUrl != null && !savedUrl.trim().isEmpty()) {
            rawUrls.add(savedUrl.trim());
        }
        if (savedCandidatesCsv != null && !savedCandidatesCsv.trim().isEmpty()) {
            for (String u : savedCandidatesCsv.split(",")) {
                if (u != null && !u.trim().isEmpty()) {
                    rawUrls.add(u.trim());
                }
            }
        }
        for (String raw : rawUrls) {
            try {
                String norm = normalizeExoBaseUrl(raw);
                if (!norm.isEmpty()) {
                    int p = new URL(norm).getPort();
                    if (p > 0 && p <= 65535) {
                        ports.add(p);
                    }
                }
            } catch (Throwable ignored) {}
        }
        for (int p : FALLBACK_EXO_PORTS) {
            ports.add(p);
        }
        return new ArrayList<>(ports);
    }

    private static void bindDatagramSocketToPhysicalLan(Context ctx, DatagramSocket ds) {
        if (ctx == null || ds == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return;
            for (Network net : networks) {
                if (net == null) continue;
                NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                    net.bindSocket(ds);
                    return;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static List<InetAddress> collectBroadcastAddresses() {
        Set<InetAddress> addrs = new LinkedHashSet<>();
        try {
            addrs.add(InetAddress.getByName("255.255.255.255"));
        } catch (Throwable ignored) {}
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia != null && ia.getBroadcast() != null) {
                        addrs.add(ia.getBroadcast());
                    }
                }
            }
        } catch (Throwable ignored) {}
        return new ArrayList<>(addrs);
    }

    private static List<String> filterOutSelfCompanionUrls(List<String> urls, Set<String> selfIps) {
        if (urls == null || urls.isEmpty()) return Collections.emptyList();
        int selfCompanionPort = MobileCompanionServer.getActivePort();
        List<String> filtered = new ArrayList<>(urls.size());
        for (String raw : urls) {
            if (raw == null || raw.trim().isEmpty()) continue;
            try {
                URL u = new URL(raw);
                int p = u.getPort();
                String h = u.getHost();
                if (selfCompanionPort > 0 && p == selfCompanionPort
                        && h != null && (selfIps.contains(h) || "127.0.0.1".equals(h))) {
                    continue;
                }
            } catch (Throwable ignored) {}
            filtered.add(raw);
        }
        return filtered;
    }

    private static List<String> discoverHubViaUdpBroadcast(Context ctx) {
        final Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        final String localDeviceId = resolveLocalDeviceId(ctx);
        List<LocalLanInterface> ifaces = listActiveLocalLanInterfaces();
        final Set<String> selfIps = new LinkedHashSet<>();
        for (LocalLanInterface iface : ifaces) {
            if (iface.inet4 != null && iface.inet4.getHostAddress() != null) {
                selfIps.add(iface.inet4.getHostAddress());
            }
        }
        // 仅广播找电脑的 FIND_HUB 报文，绝不发找手机的 DISCOVER，避免触发任何手机伴侣自回声
        final byte[][] probes = new byte[][]{
                UDP_PROBE_FIND_HUB.getBytes(StandardCharsets.UTF_8)
        };
        if (ifaces.isEmpty()) {
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket();
                ds.setBroadcast(true);
                ds.setSoTimeout(350);
                bindDatagramSocketToPhysicalLan(ctx, ds);
                List<InetAddress> bcasts = collectBroadcastAddresses();
                for (InetAddress bcast : bcasts) {
                    for (byte[] probe : probes) {
                        try {
                            ds.send(new DatagramPacket(probe, probe.length, bcast, HUB_UDP_DISCOVERY_PORT));
                        } catch (Throwable ignored) {}
                    }
                }
                long deadline = System.currentTimeMillis() + 900L;
                byte[] buf = new byte[4096];
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        ds.receive(pkt);
                        String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                        String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                        found.addAll(filterOutSelfCompanionUrls(
                                parseHubDiscoveryReply(body, senderIp, localDeviceId), selfIps));
                    } catch (Throwable timeoutOrErr) {
                        if (System.currentTimeMillis() >= deadline) break;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (ds != null) {
                    try { ds.close(); } catch (Throwable ignored) {}
                }
            }
            return new ArrayList<>(found);
        }

        final InetAddress globalBcast;
        InetAddress gb = null;
        try {
            gb = InetAddress.getByName("255.255.255.255");
        } catch (Throwable ignored) {}
        globalBcast = gb;

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(6, ifaces.size())));
        final CountDownLatch latch = new CountDownLatch(ifaces.size());
        for (final LocalLanInterface iface : ifaces) {
            pool.execute(() -> {
                DatagramSocket ds = null;
                try {
                    ds = new DatagramSocket(new InetSocketAddress(iface.inet4, 0));
                    ds.setBroadcast(true);
                    ds.setSoTimeout(300);

                    List<InetAddress> targets = new ArrayList<>();
                    if (iface.broadcast != null) targets.add(iface.broadcast);
                    if (globalBcast != null && !targets.contains(globalBcast)) targets.add(globalBcast);
                    for (InetAddress bcast : targets) {
                        for (byte[] probe : probes) {
                            try {
                                ds.send(new DatagramPacket(probe, probe.length, bcast, HUB_UDP_DISCOVERY_PORT));
                            } catch (Throwable ignored) {}
                        }
                    }

                    long deadline = System.currentTimeMillis() + 750L;
                    byte[] buf = new byte[4096];
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                            ds.receive(pkt);
                            String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                            String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                            found.addAll(filterOutSelfCompanionUrls(
                                    parseHubDiscoveryReply(body, senderIp, localDeviceId), selfIps));
                        } catch (Throwable timeoutOrErr) {
                            if (System.currentTimeMillis() >= deadline) break;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (ds != null) {
                        try { ds.close(); } catch (Throwable ignored) {}
                    }
                    latch.countDown();
                }
            });
        }
        try {
            latch.await(1050L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return new ArrayList<>(found);
    }

    private static List<String> discoverHubViaNsd(Context ctx) {
        final Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        if (ctx == null) return new ArrayList<>();
        NsdManager nsd = null;
        NsdManager.DiscoveryListener listener = null;
        try {
            nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return new ArrayList<>();
            final NsdManager finalNsd = nsd;
            final CountDownLatch latch = new CountDownLatch(1);
            listener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { latch.countDown(); }
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
                @Override
                public void onServiceFound(NsdServiceInfo serviceInfo) {
                    if (serviceInfo == null) return;
                    try {
                        finalNsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo si, int errorCode) {}
                            @Override
                            public void onServiceResolved(NsdServiceInfo resolved) {
                                if (resolved != null && resolved.getHost() != null && resolved.getPort() > 0) {
                                    String ip = resolved.getHost().getHostAddress();
                                    if (ip != null && !ip.trim().isEmpty()) {
                                        found.add("http://" + ip.trim() + ":" + resolved.getPort() + "/api/workbench-v2");
                                        latch.countDown();
                                    }
                                }
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            };
            nsd.discoverServices(HUB_NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(1200L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            if (nsd != null && listener != null) {
                try { nsd.stopServiceDiscovery(listener); } catch (Throwable ignored) {}
            }
        }
        return new ArrayList<>(found);
    }

    private static final class ProbeHit {
        final String base;
        final int httpCode;
        ProbeHit(String base, int httpCode) {
            this.base = base;
            this.httpCode = httpCode;
        }
        boolean isAuthorized() {
            return httpCode >= 200 && httpCode < 300;
        }
        boolean isAuthRequired() {
            return httpCode == 401 || httpCode == 403;
        }
    }

    public static String discoverDesktopExoUrl(Context ctx) {
        if (ctx == null) return "未找到有效上下文";
        captureAppContext(ctx);
        if (ConfigManager.isCleanShieldStealthActive(ctx)) {
            return "防检测隐身模式已开启，已暂停网络探测";
        }
        lastDiscoveryNeedsAuth = false;
        lastDiscoveredHubUrl = "";
        String token = ConfigManager.getHubToken(ctx);
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        Set<String> fastCandidates = new LinkedHashSet<>();
        Set<String> explicitSavedBases = new LinkedHashSet<>();

        // 0. 优先动态探测：按所有物理 LAN / SoftAP 网卡绑定的 UDP 广播 + mDNS (_dsh-exoskeleton._tcp.) 自动发现动态端口
        // 纯 4G/蜂窝网络（无 Wi-Fi 且未开热点）下跳过耗时的局域网广播与 mDNS，仅快探 127.0.0.1 USB 隧道与 Tailscale/公网候选
        if (!cellularOnly) {
            List<String> dynamicDiscovered = new ArrayList<>();
            dynamicDiscovered.addAll(discoverHubViaUdpBroadcast(ctx));
            dynamicDiscovered.addAll(discoverHubViaNsd(ctx));
            if (!dynamicDiscovered.isEmpty()) {
                for (String u : dynamicDiscovered) {
                    String clean = trimSlash(u);
                    if (!clean.isEmpty()) {
                        fastCandidates.add(clean);
                        explicitSavedBases.add(clean);
                    }
                }
            }
        }

        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        if (!ephemeralUsb.isEmpty()) {
            fastCandidates.add(ephemeralUsb);
            explicitSavedBases.add(ephemeralUsb);
        }

        String rawSaved = ConfigManager.getHubUrl(ctx);
        String saved = trimSlash(rawSaved);
        if (!saved.isEmpty() && !shouldFastSkipLanProbe(cellularOnly, saved)) {
            fastCandidates.add(saved);
            explicitSavedBases.add(saved);
        }

        String savedCandidates = ConfigManager.getHubCandidates(ctx);
        if (!savedCandidates.isEmpty()) {
            for (String u : savedCandidates.split(",")) {
                String clean = trimSlash(u.trim());
                if (!clean.isEmpty() && !shouldFastSkipLanProbe(cellularOnly, clean)) {
                    fastCandidates.add(clean);
                    explicitSavedBases.add(clean);
                }
            }
        }

        List<Integer> fallbackPorts = collectFallbackProbePorts(rawSaved, savedCandidates);

        // 1. USB adb reverse 回环地址全端口组快速探测（覆盖动态滚动端口 8952 + 8955..8962 + 已学端口）
        if (!testDisableLocalhostDefaultPortsDiscovery) {
            for (int port : fallbackPorts) {
                fastCandidates.add("http://127.0.0.1:" + port + "/api/workbench-v2");
            }
        }

        List<String> neighborIps = Collections.emptyList();
        if (!cellularOnly) {
            // 2. 手机热点/Wi-Fi 邻居 ARP 秒级扫描（Android 10+ 跳过受 SELinux 限制的 /proc/net/arp，彻底清零 avc denied 告警）
            String arpProc = shouldReadProcNetArp(Build.VERSION.SDK_INT)
                    ? readFileTextQuietly("/proc/net/arp")
                    : "";
            PrivilegeExecutor.Mode m = PrivilegeExecutor.detectBestMode();
            String ipNeighOut = (m == PrivilegeExecutor.Mode.SHIZUKU || m == PrivilegeExecutor.Mode.ROOT)
                    ? PrivilegeExecutor.execute(m, "ip neigh 2>/dev/null")
                    : ShellUserService.runLocalProcess(new String[]{"/system/bin/sh", "-c", "ip neigh 2>/dev/null"}, 2);
            neighborIps = parseNeighborIpsFromArpAndIpNeigh(arpProc, ipNeighOut);
            for (String ip : neighborIps) {
                for (int port : fallbackPorts) {
                    fastCandidates.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
            }
        }

        ProbeHit hit = probeFirstReachableHit(
                ctx, new ArrayList<>(fastCandidates), token, explicitSavedBases, cellularOnly ? 900L : 1800L);

        // 3. 优先对所有活跃 LAN / SoftAP /24 子网扫描主端口 8952（纯 4G 蜂窝态直接跳过，避免无意义扫网段）
        if (hit == null && !cellularOnly) {
            List<String> allSubnetIps = enumerateLocalSubnetCandidates(600);
            List<String> primaryPortBases = new ArrayList<>(allSubnetIps.size());
            for (String ip : allSubnetIps) {
                primaryPortBases.add("http://" + ip + ":" + DEFAULT_PORT + "/api/workbench-v2");
            }
            hit = probeFirstReachableHit(ctx, primaryPortBases, token, explicitSavedBases, 3800L);
        }

        // 4. 若主端口 8952 全部 /24 子网均未命中，再扫描备用端口 8955..8962（网关与优先地址）
        if (hit == null && !cellularOnly) {
            Set<String> fallbackBases = new LinkedHashSet<>();
            List<String> priorityIps = enumerateLocalSubnetCandidates(180);
            for (int port : fallbackPorts) {
                if (port == DEFAULT_PORT) continue;
                for (String ip : neighborIps) {
                    fallbackBases.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
                for (String ip : priorityIps) {
                    fallbackBases.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
            }
            hit = probeFirstReachableHit(ctx, new ArrayList<>(fallbackBases), token, explicitSavedBases, 2500L);
        }

        if (hit != null && hit.base != null && !hit.base.isEmpty()) {
            lastDiscoveredHubUrl = hit.base;
            if (hit.isAuthRequired() || (token.isEmpty() && !hit.isAuthorized())) {
                lastDiscoveryNeedsAuth = true;
                return "已发现电脑端（" + hit.base + "，需确认配对完成授权）";
            }
            lastDiscoveryNeedsAuth = false;
            markDesktopOnline();
            mergeAndSaveCandidateUrls(ctx, Collections.singletonList(hit.base));
            ConfigManager.saveExoPairing(ctx, hit.base, null, null);
            if (ConfigManager.isUsbLoopbackUrl(hit.base)) {
                maybeSyncBootstrapBundleSilentlyAsync(ctx, hit.base, token);
            }
            if (!ConfigManager.isCleanShieldStealthActive(ctx)) {
                startOrEnsureMobileWorkerLoop(ctx);
            }
            return "已自动找到电脑工作台并切换到: " + hit.base;
        }
        return "暂未扫到在线的电脑工作台。请确认电脑已打开配套工作台，且手机和电脑连着同一 Wi-Fi、手机热点或 USB 数据线。";
    }

    private static boolean isDiscoverySuccessText(String disc) {
        return disc != null && (disc.startsWith("✅") || disc.startsWith("已自动找到"));
    }

    private static ProbeHit probeFirstReachableHit(
            Context ctx, List<String> bases, String token, Set<String> explicitSavedBases, long budgetMs) {
        if (bases == null || bases.isEmpty()) return null;
        int poolSize = Math.max(1, Math.min(48, bases.size()));
        ExecutorService pool = Executors.newFixedThreadPool(poolSize);
        CompletionService<ProbeHit> ecs = new ExecutorCompletionService<>(pool);
        ProbeHit authRequiredFallback = null;
        try {
            for (final String base : bases) {
                final boolean allowAny = explicitSavedBases != null && explicitSavedBases.contains(base);
                ecs.submit(() -> probeBaseStatus(ctx, base, token, allowAny));
            }
            long deadline = System.currentTimeMillis() + Math.max(500L, budgetMs);
            int remaining = bases.size();
            while (remaining > 0) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                Future<ProbeHit> f = ecs.poll(remain, TimeUnit.MILLISECONDS);
                if (f == null) break;
                remaining--;
                try {
                    ProbeHit hit = f.get();
                    if (hit != null) {
                        if (hit.isAuthorized()) {
                            return hit;
                        }
                        if (hit.isAuthRequired() && authRequiredFallback == null) {
                            authRequiredFallback = hit;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return authRequiredFallback;
    }

    private static ProbeHit probeBaseStatus(Context ctx, String base, String token, boolean allowAnyExplicitUrl) {
        int pingCode = probeSingleEndpoint(ctx, base + "/remote/ping", token, allowAnyExplicitUrl);
        if (pingCode == 200) {
            int stateCode = probeSingleEndpoint(ctx, base + "/remote/state?sinceSeq=0", token, allowAnyExplicitUrl);
            if (stateCode == 200) {
                return new ProbeHit(base, 200);
            }
            if (stateCode == 401 || stateCode == 403) {
                return new ProbeHit(base, stateCode);
            }
            return new ProbeHit(base, 401);
        }
        if (pingCode == 401 || pingCode == 403) {
            return new ProbeHit(base, pingCode);
        }
        if (pingCode == 404) {
            int stateCode = probeSingleEndpoint(ctx, base + "/remote/state?sinceSeq=0", token, allowAnyExplicitUrl);
            if (stateCode == 200 || stateCode == 401 || stateCode == 403) {
                return new ProbeHit(base, stateCode);
            }
        }
        return null;
    }

    static boolean isValidPingBody(String body) {
        if (body == null || body.isEmpty()) return false;
        return body.contains("dsh-exoskeleton") || body.contains("seq") || body.contains("contractVersion");
    }

    private static int probeSingleEndpoint(Context ctx, String urlStr, String token, boolean allowAnyExplicitUrl) {
        try {
            URL u = new URL(urlStr);
            String proto = u.getProtocol();
            if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) {
                return -1;
            }
            String host = u.getHost();
            if (!allowAnyExplicitUrl && !isLocalOrVirtualLanHost(host)) {
                return -1;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            if (token != null && !token.isEmpty()) {
                headers.put("Authorization", "Bearer " + token);
            }
            HttpWireResponse resp = executeHttpRequest(ctx, urlStr, "GET", headers, null, 450, 500);
            if (resp.code == 200) {
                if (urlStr.contains("/remote/ping")) {
                    return isValidPingBody(resp.body) ? 200 : -1;
                }
                return 200;
            }
            return resp.code;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static List<String> enumerateLocalSubnetCandidates(int cap) {
        Set<String> out = new LinkedHashSet<>();
        List<String[]> subnets = new ArrayList<>();
        for (LocalLanInterface iface : listActiveLocalLanInterfaces()) {
            if (iface.inet4 == null) continue;
            String ip = iface.inet4.getHostAddress();
            int lastDot = ip.lastIndexOf('.');
            if (lastDot <= 0) continue;
            subnets.add(new String[]{ip.substring(0, lastDot + 1), ip.substring(lastDot + 1)});
        }
        if (subnets.isEmpty()) {
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface nif = ifaces.nextElement();
                    if (!nif.isUp() || nif.isLoopback() || isSkippedVirtualOrCellularIface(nif.getName())) continue;
                    Enumeration<InetAddress> addrs = nif.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress addr = addrs.nextElement();
                        if (!(addr instanceof Inet4Address)) continue;
                        String ip = addr.getHostAddress();
                        if (!isRfc1918PrivateLanHost(ip)) continue;
                        int lastDot = ip.lastIndexOf('.');
                        if (lastDot <= 0) continue;
                        subnets.add(new String[]{ip.substring(0, lastDot + 1), ip.substring(lastDot + 1)});
                    }
                }
            } catch (Throwable ignored) {}
        }

        // Pass 1: priority hosts (1..30, 100..145) across active interfaces
        for (String[] sn : subnets) {
            if (out.size() >= cap) break;
            emitRange(out, sn[0], sn[1], 1, 30, cap);
            emitRange(out, sn[0], sn[1], 100, 145, cap);
        }
        // Pass 2: remaining hosts (31..99, 146..254) so 100% of .1..254 DHCP leases are covered
        for (String[] sn : subnets) {
            if (out.size() >= cap) break;
            emitRange(out, sn[0], sn[1], 31, 99, cap);
            emitRange(out, sn[0], sn[1], 146, 254, cap);
        }
        return new ArrayList<>(out);
    }

    private static void emitRange(Set<String> out, String prefix, String selfLast, int start, int end, int cap) {
        for (int h = start; h <= end && out.size() < cap; h++) {
            if (!String.valueOf(h).equals(selfLast)) {
                out.add(prefix + h);
            }
        }
    }

    public static String generateVerifyCode4() {
        return String.valueOf(1000 + PAIR_RNG.nextInt(9000));
    }

    public static DesktopPairResult requestDesktopPairApproval(Context ctx, String baseUrl, String verifyCode) {
        return requestDesktopPairApproval(ctx, baseUrl, verifyCode, null, null, 1500L, 60_000L);
    }

    public static DesktopPairResult requestDesktopPairApproval(
            Context ctx,
            String baseUrl,
            String verifyCode,
            AtomicBoolean cancelFlag,
            java.util.function.Consumer<String> onPendingCodeCallback
    ) {
        return requestDesktopPairApproval(ctx, baseUrl, verifyCode, cancelFlag, onPendingCodeCallback, 1500L, 60_000L);
    }

    static DesktopPairResult requestDesktopPairApproval(
            Context ctx,
            String baseUrl,
            String verifyCode,
            AtomicBoolean cancelFlag,
            java.util.function.Consumer<String> onPendingCodeCallback,
            long pollIntervalMs,
            long maxWaitMs
    ) {
        captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "防检测隐身模式已开启，请先退出隐身后再配对");
        }
        String base = normalizeExoBaseUrl(baseUrl);
        if (base.isEmpty()) {
            return new DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "未找到电脑端地址，请先点击自动搜寻电脑");
        }
        String resolvedVerifyCode = (verifyCode != null && verifyCode.trim().matches("^\\d{4}$"))
                ? verifyCode.trim()
                : generateVerifyCode4();
        String requestId = UUID.randomUUID().toString();
        String deviceId = resolveLocalDeviceId(ctx);
        String deviceName = resolveLocalDeviceName();
        int activePort = MobileCompanionServer.getActivePort();
        int companionPort = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray companionUrls = MobileCompanionServer.collectCompanionUrls(companionPort);

        JSONObject reqBody = new JSONObject();
        try {
            reqBody.put("requestId", requestId);
            reqBody.put("deviceId", deviceId);
            reqBody.put("deviceName", deviceName);
            reqBody.put("verifyCode", resolvedVerifyCode);
            reqBody.put("companionPort", companionPort);
            reqBody.put("companionUrls", companionUrls);
        } catch (Throwable ignored) {}

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");

        String effectiveReqId = requestId;
        String effectiveCode = resolvedVerifyCode;
        try {
            HttpWireResponse initResp = executeHttpRequest(
                    ctx, base + "/remote/mobile/pair/request", "POST", headers,
                    reqBody.toString().getBytes(StandardCharsets.UTF_8), 2500, 5000);
            JSONObject initJson = parseJsonSafe(initResp.body);
            if (initResp.code < 200 || initResp.code >= 300
                    || (initJson != null && initJson.has("ok") && !initJson.optBoolean("ok", true))) {
                String err = initJson != null
                        ? firstNonEmpty(initJson.optString("error", ""), initJson.optString("message", ""), "HTTP " + initResp.code)
                        : ("HTTP " + initResp.code);
                return new DesktopPairResult(false, "error", effectiveReqId, effectiveCode, base, "", "", null, initResp.code, err);
            }
            if (initJson != null) {
                String serverReqId = initJson.optString("requestId", "").trim();
                if (!serverReqId.isEmpty()) effectiveReqId = serverReqId;
                String serverCode = initJson.optString("verifyCode", "").trim();
                if (!serverCode.isEmpty()) effectiveCode = serverCode;
                String initStatus = initJson.optString("status", "").trim().toLowerCase(java.util.Locale.ROOT);
                if ("approved".equals(initStatus)) {
                    return finalizeDesktopPairResponse(ctx, base, effectiveReqId, effectiveCode, initResp.code, initJson, null);
                }
            }
        } catch (Throwable err) {
            return new DesktopPairResult(false, "error", effectiveReqId, effectiveCode, base, "", "", null, -1,
                    err.getMessage() != null ? err.getMessage() : "无法连接电脑发起配对请求");
        }

        if (onPendingCodeCallback != null) {
            try {
                onPendingCodeCallback.accept(effectiveCode);
            } catch (Throwable ignored) {}
        }

        long safePollMs = Math.max(20L, pollIntervalMs);
        long safeMaxMs = Math.max(safePollMs, maxWaitMs);
        long deadline = System.currentTimeMillis() + safeMaxMs;
        String statusUrl = base + "/remote/mobile/pair/status?requestId=" + encodeQueryParam(effectiveReqId);

        while (System.currentTimeMillis() < deadline) {
            if (cancelFlag != null && cancelFlag.get()) {
                return new DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
            }
            long sleepUntil = Math.min(deadline, System.currentTimeMillis() + safePollMs);
            while (System.currentTimeMillis() < sleepUntil) {
                if (cancelFlag != null && cancelFlag.get()) {
                    return new DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
                }
                long slice = Math.min(150L, sleepUntil - System.currentTimeMillis());
                if (slice <= 0) break;
                try {
                    Thread.sleep(slice);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return new DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
                }
            }
            if (cancelFlag != null && cancelFlag.get()) {
                return new DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
            }
            try {
                HttpWireResponse pollResp = executeHttpRequest(ctx, statusUrl, "GET", null, null, 1800, 3000);
                JSONObject pollJson = parseJsonSafe(pollResp.body);
                if (pollJson == null) {
                    if (pollResp.code == 404 || pollResp.code == 410) {
                        return new DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "配对请求已超时失效");
                    }
                    continue;
                }
                String st = pollJson.optString("status", "").trim().toLowerCase(java.util.Locale.ROOT);
                if ("approved".equals(st)) {
                    return finalizeDesktopPairResponse(ctx, base, effectiveReqId, effectiveCode, pollResp.code, pollJson, null);
                }
                if ("rejected".equals(st)) {
                    return new DesktopPairResult(false, "rejected", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "电脑端已拒绝本次连接");
                }
                if ("expired".equals(st)) {
                    return new DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "等待确认已超时");
                }
            } catch (Throwable ignored) {}
        }
        return new DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, 0, "等待电脑确认已超时（60 秒）");
    }

    public static DesktopPairResult pairWithDesktopCode(Context ctx, String baseUrl, String sixDigitCode) {
        captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "防检测隐身模式已开启，请先退出隐身后再配对");
        }
        String cleanCode = sixDigitCode != null ? sixDigitCode.replaceAll("\\s+", "") : "";
        if (!cleanCode.matches("^\\d{6}$")) {
            return new DesktopPairResult(false, "error", "", "", "", "", "", null, 400,
                    "请输入电脑屏幕上显示的 6 位数字配对码");
        }
        String base = normalizeExoBaseUrl(baseUrl);
        if (base.isEmpty()) {
            return new DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "未找到电脑端地址，请先点击自动搜寻电脑");
        }

        String deviceId = resolveLocalDeviceId(ctx);
        String deviceName = resolveLocalDeviceName();
        int activePort = MobileCompanionServer.getActivePort();
        int companionPort = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray companionUrls = MobileCompanionServer.collectCompanionUrls(companionPort);

        JSONObject reqBody = new JSONObject();
        try {
            reqBody.put("pairingCode", cleanCode);
            reqBody.put("deviceId", deviceId);
            reqBody.put("deviceName", deviceName);
            reqBody.put("companionPort", companionPort);
            reqBody.put("companionUrls", companionUrls);
        } catch (Throwable ignored) {}

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");

        try {
            HttpWireResponse resp = executeHttpRequest(
                    ctx, base + "/remote/mobile/pair/code", "POST", headers,
                    reqBody.toString().getBytes(StandardCharsets.UTF_8), 2500, 6000);
            JSONObject json = parseJsonSafe(resp.body);
            if (resp.code < 200 || resp.code >= 300
                    || json == null
                    || (json.has("ok") && !json.optBoolean("ok", false))) {
                String err = json != null
                        ? firstNonEmpty(json.optString("error", ""), json.optString("message", ""), "HTTP " + resp.code)
                        : ("HTTP " + resp.code);
                return new DesktopPairResult(false, "error", "", "", base, "", "", null, resp.code, err);
            }
            return finalizeDesktopPairResponse(ctx, base, "", "", resp.code, json, cleanCode);
        } catch (Throwable err) {
            return new DesktopPairResult(false, "error", "", "", base, "", "", null, -1,
                    err.getMessage() != null ? err.getMessage() : "连接电脑校验配对码失败");
        }
    }

    private static DesktopPairResult finalizeDesktopPairResponse(
            Context ctx,
            String fallbackBase,
            String requestId,
            String verifyCode,
            int httpCode,
            JSONObject json,
            String forbiddenRawCode
    ) {
        JSONObject dataObj = json != null ? json.optJSONObject("data") : null;
        String hubToken = firstNonEmpty(
                json != null ? json.optString("hubToken", "") : "",
                json != null ? json.optString("token", "") : "",
                json != null ? json.optString("bearerToken", "") : "",
                dataObj != null ? dataObj.optString("hubToken", "") : "",
                dataObj != null ? dataObj.optString("token", "") : "");
        if (hubToken.isEmpty()
                || (forbiddenRawCode != null && !forbiddenRawCode.isEmpty() && forbiddenRawCode.equals(hubToken))
                || hubToken.matches("^\\d{6}$")) {
            return new DesktopPairResult(false, "error", requestId, verifyCode, fallbackBase, "", "", null, httpCode,
                    "电脑端未返回有效的配对访问密钥");
        }

        String rawPrimary = firstNonEmpty(
                json != null ? json.optString("hubUrl", "") : "",
                json != null ? json.optString("apiBase", "") : "",
                json != null ? json.optString("url", "") : "",
                dataObj != null ? dataObj.optString("hubUrl", "") : "",
                dataObj != null ? dataObj.optString("apiBase", "") : "");
        String primaryUrl = !rawPrimary.isEmpty() ? normalizeExoBaseUrl(rawPrimary) : "";

        Set<String> allUrls = new LinkedHashSet<>();
        if (!fallbackBase.isEmpty()) allUrls.add(fallbackBase);
        if (!primaryUrl.isEmpty()) allUrls.add(primaryUrl);
        for (String key : new String[]{"hubUrls", "candidateUrls", "urls"}) {
            JSONArray arr = json != null ? json.optJSONArray(key) : null;
            if (arr == null && dataObj != null) arr = dataObj.optJSONArray(key);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String norm = normalizeExoBaseUrl(arr.optString(i, ""));
                    if (!norm.isEmpty()) allUrls.add(norm);
                }
            }
        }
        String effectiveBase = !fallbackBase.isEmpty()
                ? fallbackBase
                : (!primaryUrl.isEmpty() ? primaryUrl : (allUrls.isEmpty() ? "" : allUrls.iterator().next()));
        String desktopName = firstNonEmpty(
                json != null ? json.optString("desktopName", "") : "",
                json != null ? json.optString("hostName", "") : "",
                json != null ? json.optString("name", "") : "",
                dataObj != null ? dataObj.optString("desktopName", "") : "");
        String workspaceDir = firstNonEmpty(
                json != null ? json.optString("workspaceDir", "") : "",
                json != null ? json.optString("workspace", "") : "",
                dataObj != null ? dataObj.optString("workspaceDir", "") : "");

        List<String> urlList = new ArrayList<>(allUrls);
        if (ctx != null) {
            if (!urlList.isEmpty()) {
                mergeAndSaveCandidateUrls(ctx, urlList);
            }
            ConfigManager.saveHubConfig(ctx, effectiveBase, hubToken, workspaceDir.isEmpty() ? null : workspaceDir,
                    desktopName.isEmpty() ? null : desktopName);
            ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
            BootstrapBundleResult inlineBundle = hasExplicitBootstrapBundle(json)
                    ? applyBootstrapBundle(ctx, json)
                    : null;
            if ((inlineBundle == null || !inlineBundle.applied)
                    && (ConfigManager.getHubUrl(ctx).isEmpty()
                    || !RemoteWebChannelManager.loadConfig(ctx).hasValidUrl())) {
                maybeSyncBootstrapBundleSilentlyAsync(ctx, effectiveBase, hubToken);
            }
            lastDiscoveryNeedsAuth = false;
            lastDiscoveredHubUrl = effectiveBase;
            if (!ConfigManager.isCleanShieldStealthActive(ctx)) {
                startOrEnsureMobileWorkerLoop(ctx);
            }
            CommandCoordinator.notifyConfigUpdated();
        }
        return new DesktopPairResult(true, "approved", requestId, verifyCode, effectiveBase, hubToken,
                desktopName, urlList, httpCode, "");
    }

    private static JSONObject parseJsonSafe(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw.trim());
        } catch (Throwable ignored) {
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
                    } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {}
    }

    public static synchronized void unregisterNetworkChangeListener(Context ctx) {
        try {
            if (networkDebounceHandler != null && pendingNetworkChangeRunnable != null) {
                networkDebounceHandler.removeCallbacks(pendingNetworkChangeRunnable);
            }
            pendingNetworkChangeRunnable = null;
        } catch (Throwable ignored) {}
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
            } catch (Throwable ignored) {}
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
            } catch (Throwable ignored) {}
        }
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
                    "防检测隐身模式已开启（已暂停所有网络探测，0 流量）");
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
        } catch (Throwable ignored) {}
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
                    "尚未配对桌面端（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）", null);
        }
        if (!ConfigManager.isPartEnabled(ctx, "exo-remote")) {
            return new ProbeStatus(false, false, 0, "电脑无线联动开关已关闭", null);
        }
        if (ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ProbeStatus(false, false, 0, "防检测隐身模式已开启，已暂停网络探测", null);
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
                    "尚未配对桌面端（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）", null);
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

    private static String encodeQueryParam(String val) {
        if (val == null) return "";
        try {
            String androidEncoded = Uri.encode(val);
            if (androidEncoded != null) return androidEncoded;
        } catch (Throwable ignored) {}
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
                    try { payload.put("workspaceDir", curWs); } catch (Throwable ignored) {}
                }
                DelegateResult rev = tryReverseRelay(payload, command, tier, escalateToMainBrain);
                if (rev != null) {
                    return rev;
                }
            }
            return new DelegateResult(false, "尚未配对电脑（请点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）", tier);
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
                    try { payload.put("workspaceDir", freshWs); } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {}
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
                } catch (Throwable ignored) {}
                return formatCommandSuccess(command, tier, escalateToMainBrain, obj, body);
            }
            JSONObject errObj = null;
            try {
                errObj = new JSONObject(body);
            } catch (Throwable ignored) {}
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
                            } catch (Throwable ignored) {}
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
                        } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {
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
        } catch (Throwable ignored) {}
    }

    public static String decideQuestion(Context ctx, String questionId, int oneBasedOptionIndex) {
        String cmd = "/decide " + questionId + " " + oneBasedOptionIndex;
        String idem = "q:" + questionId + ":" + oneBasedOptionIndex;
        return sendRemoteCommand(ctx, cmd, idem);
    }

    private static String stripDataUriPrefix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("data:")) {
            int comma = s.indexOf(',');
            if (comma >= 0 && comma + 1 < s.length()) {
                return s.substring(comma + 1).trim();
            }
        }
        return s;
    }

    public static JSONObject uploadMobileArtifact(
            Context ctx,
            String mediaBase64,
            String mimeType,
            String filename,
            String note
    ) {
        captureAppContext(ctx);
        String rawB64 = stripDataUriPrefix(mediaBase64);
        if (rawB64.isEmpty()) {
            return buildDialogueErrorJson("empty_artifact_payload");
        }
        if (ctx == null) {
            return buildDialogueErrorJson("missing_context");
        }
        String cleanMime = (mimeType != null && !mimeType.trim().isEmpty())
                ? mimeType.trim() : "application/octet-stream";
        String cleanName = filename != null ? filename.trim() : "";
        String cleanNote = note != null ? note.trim() : "";

        JSONObject body = new JSONObject();
        try {
            body.put("mimeType", cleanMime);
            body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            String ws = ConfigManager.getHubWorkspace(ctx);
            if (!ws.isEmpty()) body.put("workspaceDir", ws);
            if (!cleanName.isEmpty()) {
                body.put("filename", cleanName);
                body.put("label", cleanName);
            } else if (!cleanNote.isEmpty()) {
                body.put("label", cleanNote);
            }
            if (!cleanNote.isEmpty()) body.put("note", cleanNote);
            body.put("mediaBase64", rawB64);
            if (cleanMime.startsWith("image/")) {
                body.put("imageJpegB64", rawB64);
            } else if (cleanMime.startsWith("audio/")) {
                body.put("audioWavB64", rawB64);
            }
        } catch (Throwable ignored) {}

        return postArtifactBody(ctx, body);
    }

    public static JSONObject uploadMobileArtifact(
            Context ctx,
            String imageJpegB64,
            String label,
            String ticketId,
            String note,
            String html
    ) {
        return uploadMobileArtifactInternal(ctx, imageJpegB64, label, ticketId, note, html, false, "");
    }

    public static JSONObject uploadMobileArtifactAndWake(
            Context ctx,
            String imageJpegB64,
            String label,
            String ticketId,
            String note,
            boolean wakeCoordinator,
            String wakeText
    ) {
        return uploadMobileArtifactInternal(ctx, imageJpegB64, label, ticketId, note, null, wakeCoordinator, wakeText);
    }

    private static JSONObject uploadMobileArtifactInternal(
            Context ctx,
            String imageJpegB64,
            String label,
            String ticketId,
            String note,
            String html,
            boolean wakeCoordinator,
            String wakeText
    ) {
        captureAppContext(ctx);
        String img = stripDataUriPrefix(imageJpegB64);
        String htmlStr = html != null ? html.trim() : "";
        if (img.isEmpty() && htmlStr.isEmpty()) {
            return buildDialogueErrorJson("empty_artifact_payload");
        }
        if (ctx == null) {
            return buildDialogueErrorJson("missing_context");
        }

        JSONObject body = new JSONObject();
        try {
            body.put("imageJpegB64", img);
            body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            if (!img.isEmpty()) {
                body.put("mimeType", "image/jpeg");
            }
            String ws = ConfigManager.getHubWorkspace(ctx);
            if (!ws.isEmpty()) body.put("workspaceDir", ws);
            if (label != null && !label.trim().isEmpty()) body.put("label", label.trim());
            if (ticketId != null && !ticketId.trim().isEmpty()) body.put("ticketId", ticketId.trim());
            if (note != null && !note.trim().isEmpty()) body.put("note", note.trim());
            if (!htmlStr.isEmpty()) body.put("html", htmlStr);
            if (wakeCoordinator) {
                String cleanWake = (wakeText != null && !wakeText.trim().isEmpty())
                        ? wakeText.trim()
                        : ((note != null && !note.trim().isEmpty())
                                ? note.trim()
                                : "我刚用手机传了一张照片进预览窗口，请查看并处理");
                body.put("wakeCoordinator", true);
                body.put("wakeText", cleanWake);
                body.put("wakeTarget", "@coordinator");
            }
        } catch (Throwable ignored) {}

        return postArtifactBody(ctx, body);
    }

    static PhotoUploadWakeResult evaluatePhotoUploadWake(
            JSONObject artResp,
            String wakePrompt,
            java.util.function.Supplier<JSONObject> legacyDialogueFallback
    ) {
        boolean uploadOk = artResp != null && artResp.optBoolean("ok", false);
        if (!uploadOk) {
            String err = artResp != null
                    ? firstNonEmpty(artResp.optString("error", ""), "HTTP " + artResp.optInt("httpCode", -1))
                    : "请检查电脑连接";
            return new PhotoUploadWakeResult(
                    false, false, artResp, null, wakePrompt, err, "传图失败: " + err);
        }

        if (artResp.has("coordinatorWoken")) {
            boolean woken = artResp.optBoolean("coordinatorWoken", false);
            if (woken) {
                return new PhotoUploadWakeResult(
                        true, true, artResp, null, wakePrompt, "",
                        "照片已传到电脑预览窗口并通知电脑助手");
            }
            String wakeErr = firstNonEmpty(
                    artResp.optString("wakeError", ""),
                    artResp.optString("error", ""),
                    "电脑端暂未通知电脑助手");
            return new PhotoUploadWakeResult(
                    true, false, artResp, null, wakePrompt, wakeErr,
                    "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）");
        }

        // 兼容不支持原子唤醒的旧版工作台：再调 /remote/dialogue 并严格校验 ok === true
        JSONObject wakeResp = legacyDialogueFallback != null ? legacyDialogueFallback.get() : null;
        boolean wakeOk = wakeResp != null && wakeResp.optBoolean("ok", false);
        if (wakeOk) {
            return new PhotoUploadWakeResult(
                    true, true, artResp, wakeResp, wakePrompt, "",
                    "照片已传到电脑预览窗口并通知电脑助手");
        }
        String wakeErr = wakeResp != null
                ? firstNonEmpty(wakeResp.optString("error", ""),
                        wakeResp.optString("reply", ""),
                        "HTTP " + wakeResp.optInt("httpCode", -1))
                : "未收到唤醒确认";
        return new PhotoUploadWakeResult(
                true, false, artResp, wakeResp, wakePrompt, wakeErr,
                "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）");
    }

    public static PhotoUploadWakeResult uploadPhotoAndWakeCoordinator(
            Context ctx,
            String imageJpegB64,
            String label,
            String note
    ) {
        String cleanNote = note != null ? note.trim() : "";
        String baseWakeText = cleanNote.isEmpty()
                ? "我刚用手机传了一张照片进预览窗口，请查看并处理"
                : cleanNote;
        JSONObject art = uploadMobileArtifactAndWake(
                ctx,
                imageJpegB64,
                label,
                "",
                cleanNote.isEmpty() ? label : cleanNote,
                true,
                baseWakeText);
        String wakePrompt = CommandCoordinator.appendArtifactReference(
                baseWakeText,
                art,
                "手机现场传图附件");
        return evaluatePhotoUploadWake(art, wakePrompt, () ->
                sendRoleDialogue(ctx, "@coordinator", wakePrompt, "", false));
    }

    private static JSONObject postArtifactBody(Context ctx, JSONObject body) {
        if (body != null && !body.has("idempotencyKey")) {
            try {
                body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            } catch (Throwable ignored) {}
        }
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedLan = trimSlash(ConfigManager.getHubUrl(ctx));
        String base = !ephemeralUsb.isEmpty() ? ephemeralUsb : savedLan;
        boolean tryingEphemeralUsb = !ephemeralUsb.isEmpty();
        if (base.isEmpty()) {
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                base = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                tryingEphemeralUsb = !base.isEmpty() && ConfigManager.isUsbLoopbackUrl(base);
            }
        }
        if (base.isEmpty()) {
            JSONObject rev = tryReverseArtifactRelay(body);
            if (rev != null) {
                return rev;
            }
            return buildDialogueErrorJson("not_paired_with_desktop");
        }
        String token = ConfigManager.getHubToken(ctx);
        String ws = ConfigManager.getHubWorkspace(ctx);
        JSONObject directResp = null;
        try {
            directResp = postArtifactOnceWithWorkspaceHeal(ctx, base, token, ws, body);
            int code = directResp.optInt("httpCode", 200);
            if (code >= 200 && code < 300) {
                markDesktopOnline();
                return directResp;
            }
            if (code != 404 && code < 500) {
                return directResp;
            }
            // HTTP 404 / 5xx 允许平滑降级走反向中继
            JSONObject revOnHttpErr = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
            if (revOnHttpErr != null) {
                return revOnHttpErr;
            }
            return directResp;
        } catch (IOException firstIoErr) {
            if (tryingEphemeralUsb) {
                ConfigManager.clearEphemeralUsbHubUrl();
                if (!savedLan.isEmpty() && !savedLan.equals(base)) {
                    try {
                        JSONObject lanRes = postArtifactOnceWithWorkspaceHeal(
                                ctx, savedLan, token, ConfigManager.getHubWorkspace(ctx), body);
                        int lanCode = lanRes.optInt("httpCode", 200);
                        if (lanCode >= 200 && lanCode < 300) {
                            markDesktopOnline();
                            return lanRes;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                String newBase = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                String freshWs = ConfigManager.getHubWorkspace(ctx);
                try {
                    JSONObject retryRes = postArtifactOnceWithWorkspaceHeal(ctx, newBase, token, freshWs, body);
                    int retryCode = retryRes.optInt("httpCode", 200);
                    if (retryCode >= 200 && retryCode < 300) {
                        return retryRes;
                    }
                    if (retryCode != 404 && retryCode < 500) {
                        return retryRes;
                    }
                    JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
                    if (rev != null) return rev;
                    return retryRes;
                } catch (IOException retryIoErr) {
                    JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
                    if (rev != null) {
                        return rev;
                    }
                    String errMsg = retryIoErr.getMessage() != null ? retryIoErr.getMessage() : retryIoErr.getClass().getSimpleName();
                    return buildDialogueErrorJson(errMsg);
                } catch (Throwable retryErr) {
                    String errMsg = retryErr.getMessage() != null ? retryErr.getMessage() : retryErr.getClass().getSimpleName();
                    return buildDialogueErrorJson(errMsg);
                }
            }
            JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
            if (rev != null) {
                return rev;
            }
            String errMsg = firstIoErr.getMessage() != null ? firstIoErr.getMessage() : firstIoErr.getClass().getSimpleName();
            return buildDialogueErrorJson(errMsg);
        } catch (Throwable err) {
            String errMsg = err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName();
            return buildDialogueErrorJson(errMsg);
        }
    }

    private static JSONObject postArtifactOnceWithWorkspaceHeal(
            Context ctx, String base, String token, String ws, JSONObject body) throws Exception {
        String urlStr = base + "/remote/mobile/artifact"
                + (ws != null && !ws.isEmpty() ? ("?workspaceDir=" + encodeQueryParam(ws)) : "");
        JSONObject res = postJsonWithHeaders(urlStr, token, body, 2500, 12000);
        if (ws != null && !ws.isEmpty() && res.optInt("httpCode", 0) == 404) {
            if (ctx != null) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
            }
            return postJsonWithHeaders(base + "/remote/mobile/artifact", token, body, 2500, 12000);
        }
        return res;
    }

    static JSONObject buildArtifactReverseRelayPayload(JSONObject body, String workspaceDir) {
        String effectiveWs = (workspaceDir != null && !workspaceDir.trim().isEmpty())
                ? workspaceDir.trim()
                : (body != null ? body.optString("workspaceDir", "").trim() : "");
        String relPath = appendWorkspaceQuery("/remote/mobile/artifact", effectiveWs);
        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "POST");
            relayPayload.put("body", body);
            if (!effectiveWs.isEmpty()) {
                relayPayload.put("workspaceDir", effectiveWs);
            }
            if (body != null) {
                for (String k : new String[]{
                        "idempotencyKey", "mimeType", "filename", "label", "note", "ticketId",
                        "wakeCoordinator", "wakeText", "wakeTarget"
                }) {
                    if (body.has(k)) {
                        relayPayload.put(k, body.opt(k));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return relayPayload;
    }

    private static JSONObject tryReverseArtifactRelay(JSONObject body) {
        return tryReverseArtifactRelay(body, body != null ? body.optString("workspaceDir", "") : "");
    }

    private static JSONObject tryReverseArtifactRelay(JSONObject body, String ws) {
        if (!MobileCompanionServer.isRunning() || body == null) return null;
        JSONObject relayPayload = buildArtifactReverseRelayPayload(body, ws);
        JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 16000L);
        return normalizeReverseDialogueResponse(revResp);
    }

    private static JSONObject postJsonWithHeaders(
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
        return parseDialogueResponse(resp);
    }

    static String appendWorkspaceQuery(String relPath, String workspaceDir) {
        if (relPath == null || relPath.isEmpty()) return "";
        String cleanWs = workspaceDir != null ? workspaceDir.trim() : "";
        if (cleanWs.isEmpty() || relPath.contains("workspaceDir=")) return relPath;
        return relPath + (relPath.contains("?") ? "&" : "?") + "workspaceDir=" + encodeQueryParam(cleanWs);
    }

    static String stripWorkspaceQuery(String relPath) {
        if (relPath == null || !relPath.contains("workspaceDir=")) return relPath;
        String cleaned = relPath.replaceAll("([?&])workspaceDir=[^&]*&?", "$1");
        if (cleaned.endsWith("?") || cleaned.endsWith("&")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned;
    }

    static String buildRoleDialogueGetPath(String target, String ticketId, int limit, String workspaceDir) {
        int clampLimit = Math.max(1, Math.min(200, limit <= 0 ? 50 : limit));
        StringBuilder pathSb = new StringBuilder("/remote/dialogue?limit=").append(clampLimit);
        if (target != null && !target.trim().isEmpty()) {
            pathSb.append("&target=").append(encodeQueryParam(target.trim()));
        }
        if (ticketId != null && !ticketId.trim().isEmpty()) {
            pathSb.append("&ticketId=").append(encodeQueryParam(ticketId.trim()));
        }
        return appendWorkspaceQuery(pathSb.toString(), workspaceDir);
    }

    public static JSONObject sendRoleDialogue(
            Context ctx,
            String target,
            String message,
            String ticketId,
            boolean urgent
    ) {
        captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String msg = message != null ? message.trim() : "";
        if (msg.isEmpty()) return buildDialogueErrorJson("empty_message");

        String cleanTarget = target != null ? target.trim() : "";
        String cleanTicket = ticketId != null ? ticketId.trim() : "";
        String ws = ConfigManager.getHubWorkspace(ctx);
        String idemKey = "dlg:" + UUID.randomUUID().toString();
        String relPath = appendWorkspaceQuery("/remote/dialogue", ws);

        JSONObject bodyPayload = new JSONObject();
        try {
            bodyPayload.put("target", cleanTarget);
            bodyPayload.put("message", msg);
            if (!cleanTicket.isEmpty()) bodyPayload.put("ticketId", cleanTicket);
            if (!ws.isEmpty()) bodyPayload.put("workspaceDir", ws);
            bodyPayload.put("urgent", urgent);
            bodyPayload.put("actor", "shellmind");
            bodyPayload.put("idempotencyKey", idemKey);
        } catch (Throwable ignored) {}

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "POST");
            relayPayload.put("body", bodyPayload);
            relayPayload.put("target", cleanTarget);
            relayPayload.put("message", msg);
            if (!cleanTicket.isEmpty()) relayPayload.put("ticketId", cleanTicket);
            if (!ws.isEmpty()) relayPayload.put("workspaceDir", ws);
            relayPayload.put("urgent", urgent);
            relayPayload.put("actor", "shellmind");
            relayPayload.put("idempotencyKey", idemKey);
        } catch (Throwable ignored) {}

        return executeDialogueWithFallback(ctx, "POST", relPath, bodyPayload, relayPayload);
    }

    public static JSONObject fetchRoleDialogue(
            Context ctx,
            String target,
            String ticketId,
            int limit
    ) {
        captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");

        String ws = ConfigManager.getHubWorkspace(ctx);
        String relPath = buildRoleDialogueGetPath(target, ticketId, limit, ws);

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "GET");
            if (!ws.isEmpty()) relayPayload.put("workspaceDir", ws);
        } catch (Throwable ignored) {}

        return executeDialogueWithFallback(ctx, "GET", relPath, null, relayPayload);
    }

    static JSONObject buildApprovePayload(String approvalId, boolean approved, String idempotencyKey) {
        String cleanId = approvalId != null ? approvalId.trim() : "";
        String decision = approved ? "approve" : "reject";
        String idem = (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                ? idempotencyKey.trim()
                : ("apr:" + UUID.randomUUID().toString());
        JSONObject bodyPayload = new JSONObject();
        try {
            bodyPayload.put("approvalId", cleanId);
            bodyPayload.put("decision", decision);
            bodyPayload.put("approved", approved);
            bodyPayload.put("idempotencyKey", idem);
        } catch (Throwable ignored) {}
        return bodyPayload;
    }

    public static boolean isApprovalExpiredOrMissing(JSONObject resp) {
        if (resp == null) return false;
        if (resp.optBoolean("expired", false)) return true;
        if (resp.has("found") && !resp.optBoolean("found", true)) return true;
        JSONObject dataObj = resp.optJSONObject("data");
        if (dataObj != null) {
            if (dataObj.optBoolean("expired", false)) return true;
            if (dataObj.has("found") && !dataObj.optBoolean("found", true)) return true;
        }
        int code = resp.optInt("httpCode", 200);
        if (code == 404 || code == 410) return true;
        String combined = (resp.optString("status", "") + " "
                + resp.optString("error", "") + " "
                + resp.optString("code", "") + " "
                + resp.optString("message", "") + " "
                + (dataObj != null ? (dataObj.optString("status", "") + " " + dataObj.optString("error", "")) : ""))
                .toLowerCase(java.util.Locale.ROOT);
        return combined.contains("expired")
                || combined.contains("not_found")
                || combined.contains("not found")
                || combined.contains("已过期")
                || combined.contains("超时")
                || combined.contains("不存在");
    }

    public static JSONObject approveRemoteAction(Context ctx, String approvalId, boolean approved) {
        captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String cleanId = approvalId != null ? approvalId.trim() : "";
        if (cleanId.isEmpty()) return buildDialogueErrorJson("missing_approval_id");
        String decision = approved ? "approve" : "reject";
        String idemKey = "apr:" + UUID.randomUUID().toString();

        JSONObject bodyPayload = buildApprovePayload(cleanId, approved, idemKey);

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", "/remote/approve");
            relayPayload.put("method", "POST");
            relayPayload.put("body", bodyPayload);
            relayPayload.put("approvalId", cleanId);
            relayPayload.put("decision", decision);
            relayPayload.put("approved", approved);
            relayPayload.put("idempotencyKey", idemKey);
        } catch (Throwable ignored) {}

        return executeDialogueWithFallback(ctx, "POST", "/remote/approve", bodyPayload, relayPayload);
    }

    public static void approveRemoteActionAsync(Context ctx, String approvalId, boolean approved) {
        approveRemoteActionAsync(ctx, approvalId, approved, null);
    }

    public static void approveRemoteActionAsync(
            Context ctx, String approvalId, boolean approved, ApprovalActionCallback callback) {
        if (ctx == null || approvalId == null || approvalId.trim().isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext();
        final String cleanId = approvalId.trim();
        Thread t = new Thread(() -> {
            JSONObject resp = approveRemoteAction(appCtx, cleanId, approved);
            boolean expired = isApprovalExpiredOrMissing(resp);
            boolean ok = resp != null && resp.optBoolean("ok", false) && !expired;
            if (ok) {
                CommandCoordinator.dismissApprovalAlert(appCtx, cleanId, approved);
                OverlayHudManager.updateStatus(appCtx,
                        approved ? "已批准电脑执行" : "已拒绝并拦截执行",
                        approved ? "电脑端将继续处理…" : "已拦截本次高危操作");
            } else if (expired) {
                CommandCoordinator.dismissApprovalAlert(appCtx, cleanId, approved);
                OverlayHudManager.updateStatus(appCtx, "审批已超时", "正在自动处理或清理过期审批…");
            } else {
                String err = resp != null ? resp.optString("error", "请求未成功") : "请求未成功";
                OverlayHudManager.updateStatus(appCtx, "审批发送异常", err);
            }
            if (callback != null) {
                try {
                    callback.onApprovalResult(resp, expired);
                } catch (Throwable ignored) {}
            }
        }, "sm_exo_approve_" + cleanId.substring(0, Math.min(8, cleanId.length())));
        t.setDaemon(true);
        t.start();
    }

    static JSONObject buildFetchRemoteReplyRelayPayload(String requestId) {
        String cleanReqId = requestId != null ? requestId.trim() : "";
        String relPath = "/remote/replies?requestId=" + encodeQueryParam(cleanReqId);
        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "GET");
            relayPayload.put("requestId", cleanReqId);
        } catch (Throwable ignored) {}
        return relayPayload;
    }

    public static JSONObject fetchRemoteReply(Context ctx, String requestId) {
        captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String cleanReqId = requestId != null ? requestId.trim() : "";
        if (cleanReqId.isEmpty()) return buildDialogueErrorJson("missing_request_id");

        String relPath = "/remote/replies?requestId=" + encodeQueryParam(cleanReqId);
        JSONObject relayPayload = buildFetchRemoteReplyRelayPayload(cleanReqId);

        return executeDialogueWithFallback(ctx, "GET", relPath, null, relayPayload);
    }

    public static void watchPendingReplyAsync(Context app, String requestId) {
        captureAppContext(app);
        if (app == null || requestId == null || requestId.trim().isEmpty()) return;
        final Context appCtx = app.getApplicationContext();
        final String cleanReqId = requestId.trim();
        if (CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) return;
        if (!ACTIVE_REPLY_WATCHERS.add(cleanReqId)) return;

        Thread t = new Thread(() -> {
            long startMs = System.currentTimeMillis();
            long deadlineMs = startMs + 5L * 60L * 1000L;
            String lastProgressStep = "";
            try {
                while (!CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) {
                    long now = System.currentTimeMillis();
                    if (now >= deadlineMs) break;
                    long sleepMs = (now - startMs < 30_000L) ? 2500L : 4000L;
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ie) {
                        break;
                    }
                    if (CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) break;

                    JSONObject resp = fetchRemoteReply(appCtx, cleanReqId);
                    if (resp == null || !resp.optBoolean("ok", false)) continue;

                    JSONObject item = resp.optJSONObject("item");
                    if (item == null) {
                        JSONArray items = resp.optJSONArray("items");
                        if (items != null && items.length() > 0) {
                            for (int i = 0; i < items.length(); i++) {
                                JSONObject cand = items.optJSONObject(i);
                                if (cand != null && (cleanReqId.equals(cand.optString("requestId", "")) || items.length() == 1)) {
                                    item = cand;
                                    break;
                                }
                            }
                        }
                    }
                    JSONObject src = item != null ? item : resp;
                    String status = firstNonEmpty(
                            src.optString("status", ""),
                            resp.optString("status", "")).toLowerCase(java.util.Locale.ROOT);
                    boolean isPendingStatus = "pending".equals(status)
                            || (status.isEmpty() && src.optBoolean("pending", resp.optBoolean("pending", false)));
                    if (isPendingStatus) {
                        String progressText = firstNonEmpty(
                                src.optString("progressText", ""),
                                src.optString("stepText", ""),
                                resp.optString("progressText", ""),
                                resp.optString("stepText", ""));
                        String pendingApprovalId = firstNonEmpty(
                                src.optString("approvalId", ""),
                                resp.optString("approvalId", ""));
                        String progressKey = progressText + "|" + pendingApprovalId;
                        if ((!progressText.isEmpty() || !pendingApprovalId.isEmpty())
                                && !progressKey.equals(lastProgressStep)) {
                            lastProgressStep = progressKey;
                            String mobileSessionId = firstNonEmpty(
                                    src.optString("mobileSessionId", ""),
                                    resp.optString("mobileSessionId", ""));
                            boolean backgroundAppActive = src.has("backgroundAppActive")
                                    ? src.optBoolean("backgroundAppActive", false)
                                    : resp.optBoolean("backgroundAppActive", false);
                            String appName = firstNonEmpty(
                                    src.optString("appName", ""),
                                    resp.optString("appName", ""));
                            String approvalSummary = firstNonEmpty(
                                    src.optString("approvalSummary", ""),
                                    resp.optString("approvalSummary", ""),
                                    progressText);
                            String humanReason = firstNonEmpty(
                                    src.optString("humanReason", ""),
                                    resp.optString("humanReason", ""),
                                    approvalSummary);
                            String riskLevel = firstNonEmpty(
                                    src.optString("riskLevel", ""),
                                    resp.optString("riskLevel", ""));
                            String stepReached = firstNonEmpty(
                                    src.optString("stepReached", ""),
                                    resp.optString("stepReached", ""),
                                    progressText);
                            CommandCoordinator.onDesktopProgress(
                                    appCtx, cleanReqId, mobileSessionId, progressText, backgroundAppActive, appName,
                                    pendingApprovalId, approvalSummary, humanReason, riskLevel, stepReached);
                        }
                    } else if ("done".equals(status) || "error".equals(status) || "input_required".equals(status)) {
                        boolean replyOk = "done".equals(status) && src.optBoolean("ok", true);
                        String mobileSessionId = firstNonEmpty(
                                src.optString("mobileSessionId", ""),
                                resp.optString("mobileSessionId", ""));
                        String reply = firstNonEmpty(
                                src.optString("reply", ""),
                                src.optString("answer", ""),
                                src.optString("summary", ""),
                                src.optString("message", ""),
                                resp.optString("reply", ""),
                                resp.optString("answer", ""));
                        String model = firstNonEmpty(
                                src.optString("model", ""),
                                resp.optString("model", ""));
                        String tier = firstNonEmpty(
                                src.optString("tier", ""),
                                src.optString("effectiveTier", ""),
                                resp.optString("tier", ""));
                        String sessionScope = firstNonEmpty(
                                src.optString("sessionScope", ""),
                                resp.optString("sessionScope", ""));
                        String error = firstNonEmpty(
                                src.optString("error", ""),
                                resp.optString("error", ""));
                        String failureKind = firstNonEmpty(
                                src.optString("failureKind", ""),
                                resp.optString("failureKind", ""));
                        String stepReached = firstNonEmpty(
                                src.optString("stepReached", ""),
                                resp.optString("stepReached", ""));
                        String humanReason = firstNonEmpty(
                                src.optString("humanReason", ""),
                                resp.optString("humanReason", ""));
                        String handoffPackage = extractHandoffPackage(appCtx, src, resp);
                        String approvalId = firstNonEmpty(
                                src.optString("approvalId", ""),
                                resp.optString("approvalId", ""));
                        if (!replyOk || "input_required".equals(status) || "error".equals(status)
                                || !failureKind.isEmpty() || !approvalId.isEmpty()) {
                            failureKind = CommandCoordinator.normalizeFailureKind(
                                    failureKind, approvalId, handoffPackage);
                            if ("input_required".equals(status) && reply.isEmpty() && humanReason.isEmpty()) {
                                reply = !error.isEmpty() ? error : "电脑端需要您进一步确认或接手，请选择下方通道处理。";
                            }
                        }
                        CommandCoordinator.onDesktopAsyncReply(
                                appCtx, cleanReqId, mobileSessionId, replyOk, reply, model, tier, sessionScope, error,
                                failureKind, stepReached, humanReason, handoffPackage, approvalId);
                        break;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                ACTIVE_REPLY_WATCHERS.remove(cleanReqId);
            }
        }, "sm_exo_reply_watcher_" + cleanReqId.substring(0, Math.min(8, cleanReqId.length())));
        t.setDaemon(true);
        t.start();
    }

    private static JSONObject executeDialogueWithFallback(
            Context ctx,
            String method,
            String relPath,
            JSONObject postBody,
            JSONObject relayPayload
    ) {
        String ephemeralUsb = trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedLan = trimSlash(ConfigManager.getHubUrl(ctx));
        String base = !ephemeralUsb.isEmpty() ? ephemeralUsb : savedLan;
        boolean tryingEphemeralUsb = !ephemeralUsb.isEmpty();
        if (base.isEmpty()) {
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                base = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                tryingEphemeralUsb = !base.isEmpty() && ConfigManager.isUsbLoopbackUrl(base);
            }
        }
        if (base.isEmpty()) {
            if (MobileCompanionServer.isRunning() && relayPayload != null) {
                JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 10000L);
                JSONObject normalized = normalizeReverseDialogueResponse(revResp);
                if (normalized != null) {
                    return normalized;
                }
            }
            return buildDialogueErrorJson("not_paired_with_desktop");
        }
        String token = ConfigManager.getHubToken(ctx);
        JSONObject directResp = null;
        Throwable firstErr = null;
        try {
            directResp = requestDialogueOnce(base + relPath, method, token, postBody);
            if (directResp.optInt("httpCode", 0) == 404 && relPath.contains("workspaceDir=")) {
                String strippedPath = stripWorkspaceQuery(relPath);
                if (ctx != null) {
                    ConfigManager.saveHubConfig(ctx, null, null, "", null);
                }
                JSONObject cleanedBody = postBody;
                if (postBody != null && postBody.has("workspaceDir")) {
                    try {
                        cleanedBody = new JSONObject(postBody.toString());
                        cleanedBody.remove("workspaceDir");
                    } catch (Throwable ignored) {}
                }
                directResp = requestDialogueOnce(base + strippedPath, method, token, cleanedBody);
                if (relayPayload != null) {
                    try {
                        relayPayload.put("path", strippedPath);
                        relayPayload.remove("workspaceDir");
                    } catch (Throwable ignored) {}
                }
            }
            int code = directResp.optInt("httpCode", 200);
            if (code >= 200 && code < 300) {
                markDesktopOnline();
                return directResp;
            }
            // Allow graceful reverse-relay fallback on HTTP 404 or 5xx (or client transport failure)
            if (code != 404 && code < 500) {
                return directResp;
            }
        } catch (Throwable err) {
            firstErr = err;
            if (tryingEphemeralUsb) {
                ConfigManager.clearEphemeralUsbHubUrl();
                if (!savedLan.isEmpty() && !savedLan.equals(base)) {
                    try {
                        JSONObject lanResp = requestDialogueOnce(savedLan + relPath, method, token, postBody);
                        int lanCode = lanResp.optInt("httpCode", 200);
                        if (lanCode >= 200 && lanCode < 300) {
                            markDesktopOnline();
                            return lanResp;
                        }
                        directResp = lanResp;
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (firstErr != null || (directResp != null && directResp.optInt("httpCode", 0) >= 500)) {
            String disc = discoverDesktopExoUrl(ctx);
            if (isDiscoverySuccessText(disc)) {
                String newBase = trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                if (!newBase.isEmpty() && !newBase.equals(base)) {
                    try {
                        JSONObject retryResp = requestDialogueOnce(newBase + relPath, method, token, postBody);
                        int retryCode = retryResp.optInt("httpCode", 200);
                        if (retryCode >= 200 && retryCode < 300) {
                            return retryResp;
                        }
                        directResp = retryResp;
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (MobileCompanionServer.isRunning() && relayPayload != null) {
            JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 10000L);
            JSONObject normalized = normalizeReverseDialogueResponse(revResp);
            if (normalized != null) {
                return normalized;
            }
        }
        if (directResp != null) {
            return directResp;
        }
        String errMsg = (firstErr != null && firstErr.getMessage() != null)
                ? firstErr.getMessage()
                : (firstErr != null ? firstErr.getClass().getSimpleName() : "request_failed");
        return buildDialogueErrorJson(errMsg);
    }

    private static JSONObject requestDialogueOnce(
            String urlStr,
            String method,
            String token,
            JSONObject postBody
    ) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        byte[] payloadBytes = null;
        if (!"GET".equals(method) && postBody != null) {
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("x-workbench-remote", "1");
            payloadBytes = postBody.toString().getBytes(StandardCharsets.UTF_8);
        }
        HttpWireResponse resp = executeHttpRequest(
                sAppContext, urlStr, method, headers, payloadBytes,
                2200, "GET".equals(method) ? 6000 : 8000);
        return parseDialogueResponse(resp);
    }

    static JSONObject normalizeReverseDialogueResponse(JSONObject revResp) {
        if (revResp == null) return null;
        JSONObject dataObj = revResp.optJSONObject("data");
        boolean outerOk = !revResp.has("ok") || revResp.optBoolean("ok", true);
        boolean dataOk = dataObj == null || !dataObj.has("ok") || dataObj.optBoolean("ok", true);
        Object rawStatus = revResp.opt("status");
        int status = (rawStatus instanceof Number)
                ? ((Number) rawStatus).intValue()
                : (outerOk && dataOk ? 200 : 500);
        boolean ok = outerOk && dataOk && status < 400;

        JSONObject out = new JSONObject();
        if (dataObj != null) {
            java.util.Iterator<String> it = dataObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    out.put(k, dataObj.get(k));
                } catch (Throwable ignored) {}
            }
        }
        // 全字段零丢失透传顶层业务字段（跳过中继信封内部字段 reqId/data 与数字态 HTTP status）
        java.util.Iterator<String> topKeys = revResp.keys();
        while (topKeys.hasNext()) {
            String k = topKeys.next();
            if ("data".equals(k) || "reqId".equals(k) || "ok".equals(k)) continue;
            if ("status".equals(k) && !(revResp.opt(k) instanceof String)) continue;
            if (!out.has(k)) {
                try {
                    out.put(k, revResp.get(k));
                } catch (Throwable ignored) {}
            }
        }
        try {
            out.put("ok", ok);
            out.put("httpCode", status);
            out.put("viaReverseRelay", true);
            if (!ok && !out.has("error")) {
                String errTxt = firstNonEmpty(
                        revResp.optString("error", ""),
                        dataObj != null ? dataObj.optString("error", "") : "",
                        revResp.optString("reply", ""),
                        dataObj != null ? dataObj.optString("reply", "") : "",
                        "HTTP " + status);
                out.put("error", errTxt);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static JSONObject buildDialogueErrorJson(String message) {
        JSONObject err = new JSONObject();
        try {
            err.put("ok", false)
                    .put("httpCode", -1)
                    .put("error", message != null ? message : "unknown");
        } catch (Throwable ignored) {}
        return err;
    }

    private static JSONObject parseDialogueResponse(HttpWireResponse resp) throws Exception {
        int code = resp.code;
        boolean isSuccess = code >= 200 && code < 300;
        String body = resp.body;
        JSONObject out = null;
        if (!body.isEmpty()) {
            try {
                out = new JSONObject(body);
            } catch (Throwable ignored) {}
        }
        if (out == null) {
            out = new JSONObject();
            if (!body.isEmpty()) {
                out.put(isSuccess ? "body" : "error", body);
            }
        }
        if (!out.has("ok")) {
            out.put("ok", isSuccess);
        } else if (!isSuccess) {
            out.put("ok", false);
        }
        out.put("httpCode", code);
        if (!isSuccess && !out.has("error")) {
            out.put("error", body.isEmpty() ? ("HTTP " + code) : body);
        }
        return out;
    }

    static long extractStateLatestSeq(JSONObject state, long fallbackSeq) {
        if (state == null) return fallbackSeq;
        if (state.has("latestSeq") && !state.isNull("latestSeq")) {
            return state.optLong("latestSeq", fallbackSeq);
        }
        JSONObject board = state.optJSONObject("board");
        if (board != null && board.has("latestSeq") && !board.isNull("latestSeq")) {
            return board.optLong("latestSeq", fallbackSeq);
        }
        if (state.has("seq") && !state.isNull("seq")) {
            return state.optLong("seq", fallbackSeq);
        }
        return fallbackSeq;
    }

    static String extractEventKind(JSONObject ev) {
        if (ev == null) return "";
        return firstNonEmpty(
                ev.optString("kind", ""),
                ev.optString("topic", ""),
                ev.optString("type", ""));
    }

    private static int readCountOrArrayLength(JSONObject obj, String key, int fallback) {
        if (obj == null || key == null || !obj.has(key) || obj.isNull(key)) return fallback;
        Object raw = obj.opt(key);
        if (raw instanceof Number) return Math.max(0, ((Number) raw).intValue());
        if (raw instanceof JSONArray) return ((JSONArray) raw).length();
        if (raw instanceof String) {
            try {
                return Math.max(0, Integer.parseInt(((String) raw).trim()));
            } catch (Throwable ignored) {}
        }
        return fallback;
    }

    public static List<JSONObject> extractPendingApprovals(JSONObject state) {
        List<JSONObject> out = new ArrayList<>();
        if (state == null) return out;
        Set<String> seenIds = new LinkedHashSet<>();
        JSONObject board = state.optJSONObject("board");
        JSONArray[] sources = new JSONArray[]{
                state.optJSONArray("pendingApprovals"),
                board != null ? board.optJSONArray("pendingApprovals") : null,
                state.optJSONArray("approvals")
        };
        for (JSONArray arr : sources) {
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String status = item.optString("status", "").trim().toLowerCase(java.util.Locale.ROOT);
                if ("approved".equals(status) || "rejected".equals(status)
                        || "expired".equals(status) || "resolved".equals(status)
                        || "closed".equals(status) || "decided".equals(status)) {
                    continue;
                }
                String aid = firstNonEmpty(item.optString("approvalId", ""), item.optString("id", ""));
                if (aid.isEmpty()) continue;
                if (seenIds.add(aid)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    public static RemoteStateSnapshot parseRemoteState(JSONObject state) {
        if (state == null) {
            return new RemoteStateSnapshot(0L, "", 0, 0, 0, 0, 0, false,
                    Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList());
        }
        long seq = extractStateLatestSeq(state, 0L);
        JSONObject board = state.optJSONObject("board");

        String workspaceName = firstNonEmpty(
                board != null ? board.optString("workspaceName", "") : "",
                state.optString("workspaceName", ""),
                state.optString("desktopName", ""),
                state.optString("hostName", ""));

        int backlog = readCountOrArrayLength(board, "backlog", readCountOrArrayLength(state, "backlog", -1));
        int inProgress = readCountOrArrayLength(board, "inProgress", readCountOrArrayLength(state, "inProgress", -1));
        int inReview = readCountOrArrayLength(board, "inReview", readCountOrArrayLength(state, "inReview", -1));
        int done = readCountOrArrayLength(board, "done", readCountOrArrayLength(state, "done", -1));

        int busyWorkers = readCountOrArrayLength(board, "busyWorkers", readCountOrArrayLength(state, "busyWorkers", -1));
        if (busyWorkers < 0) {
            JSONArray legacyWorkers = state.optJSONArray("workers");
            if (legacyWorkers == null) legacyWorkers = state.optJSONArray("members");
            if (legacyWorkers == null && state.optJSONObject("swarm") != null) {
                legacyWorkers = state.optJSONObject("swarm").optJSONArray("members");
            }
            busyWorkers = legacyWorkers != null ? legacyWorkers.length() : 0;
        }

        boolean hasBoardSummary = board != null
                || backlog >= 0 || inProgress >= 0 || inReview >= 0 || done >= 0;

        List<JSONObject> activeTickets = new ArrayList<>();
        JSONArray ticketArr = board != null ? board.optJSONArray("activeTickets") : null;
        if (ticketArr == null) ticketArr = state.optJSONArray("activeTickets");
        if (ticketArr == null) ticketArr = state.optJSONArray("tickets");
        if (ticketArr == null) ticketArr = state.optJSONArray("tasks");
        if (ticketArr != null) {
            for (int i = 0; i < ticketArr.length(); i++) {
                JSONObject t = ticketArr.optJSONObject(i);
                if (t != null) activeTickets.add(t);
            }
        }

        List<JSONObject> pendingQuestions = extractPendingQuestions(state);
        List<JSONObject> pendingApprovals = extractPendingApprovals(state);

        List<JSONObject> recentEvents = new ArrayList<>();
        JSONArray eventsArr = state.optJSONArray("events");
        if (eventsArr != null) {
            for (int i = 0; i < eventsArr.length(); i++) {
                JSONObject ev = eventsArr.optJSONObject(i);
                if (ev != null) recentEvents.add(ev);
            }
        }

        return new RemoteStateSnapshot(
                seq,
                workspaceName,
                Math.max(0, backlog),
                Math.max(0, inProgress),
                Math.max(0, inReview),
                Math.max(0, done),
                Math.max(0, busyWorkers),
                hasBoardSummary,
                activeTickets,
                pendingQuestions,
                pendingApprovals,
                recentEvents
        );
    }

    static List<JSONObject> extractPendingQuestions(JSONObject state) {
        List<JSONObject> out = new ArrayList<>();
        if (state == null) return out;
        Set<String> seenIds = new LinkedHashSet<>();
        JSONObject board = state.optJSONObject("board");

        JSONObject[] openCandidates = new JSONObject[]{
                state.optJSONObject("openQuestion"),
                board != null ? board.optJSONObject("openQuestion") : null
        };
        for (JSONObject q : openCandidates) {
            if (q == null) continue;
            String qid = firstNonEmpty(q.optString("questionId", ""), q.optString("id", ""));
            if (!qid.isEmpty() && !seenIds.add(qid)) continue;
            out.add(q);
        }

        JSONArray[] questionArrays = new JSONArray[]{
                board != null ? board.optJSONArray("questions") : null,
                state.optJSONArray("questions")
        };
        for (JSONArray questions : questionArrays) {
            if (questions == null) continue;
            for (int i = 0; i < questions.length(); i++) {
                JSONObject qi = questions.optJSONObject(i);
                if (qi == null) continue;
                String status = qi.optString("status", "").trim().toLowerCase(java.util.Locale.ROOT);
                if ("answered".equals(status) || "resolved".equals(status) || "closed".equals(status)) continue;
                String qid = firstNonEmpty(qi.optString("questionId", ""), qi.optString("id", ""));
                if (!qid.isEmpty() && !seenIds.add(qid)) continue;
                out.add(qi);
            }
        }
        if (out.isEmpty()) {
            JSONArray events = state.optJSONArray("events");
            if (events != null) {
                for (int i = events.length() - 1; i >= 0; i--) {
                    JSONObject ev = events.optJSONObject(i);
                    if (ev == null) continue;
                    String evKind = extractEventKind(ev);
                    if ("question.opened".equals(evKind) || "question_opened".equals(evKind)) {
                        out.add(ev.optJSONObject("payload") != null ? ev.optJSONObject("payload") : ev);
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static JSONObject extractOpenQuestion(JSONObject state) {
        List<JSONObject> list = extractPendingQuestions(state);
        return list.isEmpty() ? null : list.get(0);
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
            } catch (Throwable ignored) {}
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
                    try { targetObj = new JSONObject(ts); } catch (Throwable ignored) {}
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
                    } catch (Throwable ignored) {}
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
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return new PairingParseResult(false, "", "", "", "", "", "", null, "输入内容为空");
        }
        String trimmed = rawInput.trim();
        if (trimmed.matches("^\\d{6}$")) {
            return new PairingParseResult(true, "pairing_code", "", "", "", "", trimmed, null, "");
        }

        // 1. JSON payload from dsh-exoskeleton / companion pair
        if (trimmed.startsWith("{")) {
            try {
                JSONObject j = new JSONObject(trimmed);
                String rawUrl = firstNonEmpty(
                        j.optString("hubUrl", ""),
                        j.optString("apiBase", ""),
                        j.optString("url", ""),
                        j.optString("companionUrl", ""));
                String hubToken = firstNonEmpty(
                        j.optString("hubToken", ""),
                        j.optString("token", ""),
                        j.optString("bearerToken", ""));
                String workspace = firstNonEmpty(
                        j.optString("workspaceDir", ""),
                        j.optString("workspace", ""));
                String desktopName = j.optString("desktopName", "").trim();
                String pairingCode = firstNonEmpty(
                        j.optString("pairingCode", ""),
                        j.optString("code", ""));
                Set<String> cands = new LinkedHashSet<>();
                String normPrimary = normalizeExoBaseUrl(rawUrl);
                if (!normPrimary.isEmpty()) cands.add(normPrimary);
                for (String arrKey : new String[]{"hubUrls", "candidateUrls", "urls"}) {
                    JSONArray arr = j.optJSONArray(arrKey);
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String norm = normalizeExoBaseUrl(arr.optString(i, ""));
                            if (!norm.isEmpty()) cands.add(norm);
                        }
                    }
                }
                if (normPrimary.isEmpty() && !cands.isEmpty()) {
                    normPrimary = cands.iterator().next();
                }
                if (normPrimary.isEmpty() && hubToken.isEmpty() && cands.isEmpty() && pairingCode.isEmpty()) {
                    return new PairingParseResult(false, "json", "", "", "", "", "", null, "配对内容里未找到有效的电脑连接地址或密钥");
                }
                return new PairingParseResult(true, "json", normPrimary, hubToken, workspace, desktopName,
                        pairingCode, new ArrayList<>(cands), "");
            } catch (Throwable ignored) {}
        }

        // 2. Single URL or custom scheme URI (http(s)://.../remote/ui, .../skill.md?token=..., shellmind://, dsh-exoskeleton://)
        if (!trimmed.contains("\n") && (trimmed.startsWith("http://") || trimmed.startsWith("https://")
                || trimmed.startsWith("dsh-exoskeleton://") || trimmed.startsWith("shellmind://"))) {
            PairingParseResult uriRes = parseSinglePairingUri(trimmed);
            if (uriRes != null && uriRes.ok) {
                return uriRes;
            }
        }

        // 3. Multi-line AI Bootstrap Card markdown (37-companion-pair.js buildRemoteAiBootstrapCard)
        Set<String> cardUrls = new LinkedHashSet<>();
        String extractedToken = "";
        String extractedWs = "";
        String extractedCode = "";

        Matcher bearerMatcher = Pattern.compile("(?i)Authorization\\s*:\\s*Bearer\\s+([^\\s`\"'<>]+)").matcher(trimmed);
        if (bearerMatcher.find()) {
            String tok = bearerMatcher.group(1).trim();
            if (!tok.isEmpty() && !tok.startsWith("<")) {
                extractedToken = tok;
            }
        }
        Matcher urlMatcher = Pattern.compile("https?://[^\\s\\)\\]\"'<>]+").matcher(trimmed);
        while (urlMatcher.find()) {
            String foundUrl = urlMatcher.group();
            PairingParseResult sub = parseSinglePairingUri(foundUrl);
            if (sub != null && sub.ok) {
                if (!sub.hubUrl.isEmpty()) cardUrls.add(sub.hubUrl);
                cardUrls.addAll(sub.candidateUrls);
                if (extractedToken.isEmpty() && !sub.hubToken.isEmpty()) extractedToken = sub.hubToken;
                if (extractedWs.isEmpty() && !sub.workspaceDir.isEmpty()) extractedWs = sub.workspaceDir;
                if (extractedCode.isEmpty() && !sub.pairingCode.isEmpty()) extractedCode = sub.pairingCode;
            }
        }
        if (!cardUrls.isEmpty() || !extractedToken.isEmpty()) {
            String primary = cardUrls.isEmpty() ? "" : cardUrls.iterator().next();
            return new PairingParseResult(true, "bootstrap_card", primary, extractedToken, extractedWs,
                    "", extractedCode, new ArrayList<>(cardUrls), "");
        }

        return new PairingParseResult(false, "", "", "", "", "", "", null,
                "未识别到有效配对信息（请复制电脑端生成的配对口令、连接链接或连接话术）");
    }

    private static PairingParseResult parseSinglePairingUri(String rawUri) {
        try {
            String trimmed = rawUri.trim();
            String query = "";
            String fragment = "";
            int hashIdx = trimmed.indexOf('#');
            String noFrag = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
            if (hashIdx >= 0 && hashIdx + 1 < trimmed.length()) {
                fragment = trimmed.substring(hashIdx + 1);
            }
            int qIdx = noFrag.indexOf('?');
            String basePart = qIdx >= 0 ? noFrag.substring(0, qIdx) : noFrag;
            if (qIdx >= 0 && qIdx + 1 < noFrag.length()) {
                query = noFrag.substring(qIdx + 1);
            }

            java.util.Map<String, String> params = new java.util.LinkedHashMap<>();
            parseQueryIntoMap(query, params);
            parseQueryIntoMap(fragment, params);

            String token = firstNonEmpty(params.get("hubToken"), params.get("token"), params.get("auth"));
            String ws = firstNonEmpty(params.get("workspaceDir"), params.get("workspace"));
            String desktopName = firstNonEmpty(params.get("desktopName"), params.get("name"));
            String pairCode = firstNonEmpty(params.get("pairingCode"), params.get("code"));
            String explicitHub = firstNonEmpty(params.get("hubUrl"), params.get("apiBase"), params.get("url"));

            Set<String> cands = new LinkedHashSet<>();
            String normHub = normalizeExoBaseUrl(explicitHub);
            if (!normHub.isEmpty()) cands.add(normHub);
            if (basePart.startsWith("http://") || basePart.startsWith("https://")) {
                String normSelf = normalizeExoBaseUrl(basePart);
                if (!normSelf.isEmpty()) {
                    if (normHub.isEmpty()) normHub = normSelf;
                    cands.add(normSelf);
                }
            }
            if (normHub.isEmpty() && token.isEmpty() && pairCode.isEmpty()) {
                return null;
            }
            return new PairingParseResult(true, "uri", normHub, token, ws, desktopName, pairCode,
                    new ArrayList<>(cands), "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void parseQueryIntoMap(String rawQuery, java.util.Map<String, String> out) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return;
        for (String pair : rawQuery.split("&")) {
            if (pair == null || pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) {
                    String k = java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8").trim();
                    String v = java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                    if (!k.isEmpty() && !v.isEmpty()) out.put(k, v);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    static void applyPairingPayload(Context ctx, PairingParseResult parsed) {
        if (ctx == null || parsed == null || !parsed.ok) return;
        String urlToSave = !parsed.hubUrl.isEmpty() ? parsed.hubUrl : null;
        String tokenToSave = !parsed.hubToken.isEmpty() ? parsed.hubToken : null;
        String wsToSave = !parsed.workspaceDir.isEmpty() ? parsed.workspaceDir : null;
        ConfigManager.saveExoPairing(ctx, urlToSave, tokenToSave, wsToSave);
        if (!parsed.desktopName.isEmpty()) {
            ConfigManager.prefs(ctx).edit().putString("hub_desktop_name", parsed.desktopName).apply();
        }
        if (!parsed.candidateUrls.isEmpty()) {
            mergeAndSaveCandidateUrls(ctx, parsed.candidateUrls);
        }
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

    private static String trimSlash(String url) {
        return normalizeExoBaseUrl(url);
    }

    private static String readFileTextQuietly(String path) {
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
        if (hubUrl == null || hubUrl.trim().isEmpty()) return "";
        String norm = normalizeExoBaseUrl(hubUrl);
        if (norm.isEmpty()) return "";
        try {
            URL u = new URL(norm);
            StringBuilder sb = new StringBuilder();
            sb.append(u.getProtocol().toLowerCase(java.util.Locale.ROOT))
                    .append("://")
                    .append(u.getHost());
            if (u.getPort() > 0) {
                sb.append(':').append(u.getPort());
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static MemoryCardsSyncResult fetchExoskeletonMemoryCards(Context ctx) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)
                || !ConfigManager.isExoPaired(ctx)) {
            return new MemoryCardsSyncResult(false, true, 0, Collections.emptyList(), "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return fetchExoskeletonMemoryCardsFromUrl(ctx, hubUrl, token);
    }

    public static MemoryCardsSyncResult fetchExoskeletonMemoryCardsFromUrl(
            Context ctx, String hubUrl, String token
    ) {
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new MemoryCardsSyncResult(false, true, 0, Collections.emptyList(), "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/cards";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, "GET", headers, null, 1800, 3200);
            if (resp.code >= 200 && resp.code < 300) {
                List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.parseRemoteMemoryCardsJson(resp.body);
                return new MemoryCardsSyncResult(true, false, resp.code, cards, "synced");
            }
            // 旧中枢 404 或未开启接口时静默降级回本地 DualMemoryVault，绝不报错
            return new MemoryCardsSyncResult(false, true, resp.code, Collections.emptyList(),
                    resp.code == 404 ? "legacy_hub_404_fallback" : ("http_" + resp.code));
        } catch (Throwable t) {
            return new MemoryCardsSyncResult(false, true, 0, Collections.emptyList(),
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
    }

    public static JSONObject buildMemoryMarkStalePayload(
            String remotePath, String cardId, String cardText, boolean stale
    ) {
        return buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, false, "human");
    }

    public static JSONObject buildMemoryMarkStalePayload(
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed,
            String actor
    ) {
        String cleanPath = remotePath != null ? remotePath.trim() : "";
        String cleanId = cardId != null ? cardId.trim() : "";
        if (cleanPath.isEmpty()) cleanPath = cleanId;
        if (cleanId.isEmpty()) cleanId = cleanPath;
        String cleanActor = (actor != null && !actor.trim().isEmpty()) ? actor.trim() : "human";
        JSONObject payload = new JSONObject();
        try {
            payload.put("path", cleanPath);
            payload.put("id", cleanId);
            payload.put("cardId", cleanId);
            payload.put("text", cardText != null ? cardText.trim() : "");
            payload.put("stale", stale);
            payload.put("source", "shellmind-mobile");
            payload.put("actor", cleanActor);
            if (confirmed) {
                payload.put("confirmed", true);
            }
        } catch (Throwable ignored) {}
        return payload;
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx, String cardId, String cardText, boolean stale
    ) {
        return syncMemoryCardMarkStale(ctx, cardId, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx, String remotePath, String cardId, String cardText, boolean stale
    ) {
        return syncMemoryCardMarkStale(ctx, remotePath, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx,
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed
    ) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new MemoryMarkStaleResult(false, true, 0, "offline_or_unpaired");
        }
        // 优先走多通道外骨骼引擎（支持 USB / 局域网 / 4G 远程 E2EE），失败再回退旧单机 hubUrl
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(ctx);
        if (activeHost != null && activeHost.hasAnyEndpoint()) {
            JSONObject payload = buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, confirmed, "human");
            EngineJsonResponse er = requestEngineJson(
                    ctx, activeHost, "POST", "/api/exoskeleton/memory/mark-stale", payload);
            if (er.ok) {
                return new MemoryMarkStaleResult(true, false, er.status, "synced");
            }
            if (er.outcomeUnknown) {
                return new MemoryMarkStaleResult(false, true, er.status, "unknown_timeout");
            }
        }
        if (!ConfigManager.isExoPaired(ctx)) {
            return new MemoryMarkStaleResult(false, true, 0, "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, remotePath, cardId, cardText, stale, confirmed);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx, String hubUrl, String token, String cardId, String cardText, boolean stale
    ) {
        return syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, cardId, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx,
            String hubUrl,
            String token,
            String remotePath,
            String cardId,
            String cardText,
            boolean stale
    ) {
        return syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, remotePath, cardId, cardText, stale, false);
    }

    public static MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx,
            String hubUrl,
            String token,
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed
    ) {
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new MemoryMarkStaleResult(false, true, 0, "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/mark-stale";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            JSONObject payload = buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, confirmed, "human");
            HttpWireResponse resp = executeHttpRequest(
                    ctx, endpoint, "POST", headers,
                    payload.toString().getBytes(StandardCharsets.UTF_8), 1800, 3200);
            if (resp.code >= 200 && resp.code < 300) {
                return new MemoryMarkStaleResult(true, false, resp.code, "synced");
            }
            // 旧中枢 404 时静默退回本地，绝不报错
            return new MemoryMarkStaleResult(false, true, resp.code,
                    resp.code == 404 ? "legacy_hub_404_fallback" : ("http_" + resp.code));
        } catch (Throwable t) {
            return new MemoryMarkStaleResult(false, true, 0,
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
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
        String cleanDomain = (domain != null && !domain.trim().isEmpty()) ? domain.trim() : "mobile-preferences";
        String cleanTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "手机端偏好记录";
        String cleanContent = content != null ? content.trim() : "";
        JSONObject payload = new JSONObject();
        try {
            payload.put("domain", cleanDomain);
            payload.put("title", cleanTitle);
            payload.put("content", cleanContent);
            payload.put("summary", cleanContent);
            payload.put("source", "shellmind-mobile");
            payload.put("actor", "human");
        } catch (Throwable ignored) {}
        return payload;
    }

    public static MemoryProposeResult proposeMemoryCardToDesktopUrl(
            Context ctx,
            String hubUrl,
            String token,
            String domain,
            String title,
            String content
    ) {
        if (content == null || content.trim().isEmpty()) {
            return new MemoryProposeResult(false, true, 0, "empty_content");
        }
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new MemoryProposeResult(false, true, 0, "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/propose";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            JSONObject payload = buildMemoryProposePayload(domain, title, content);
            HttpWireResponse resp = executeHttpRequest(
                    ctx, endpoint, "POST", headers,
                    payload.toString().getBytes(StandardCharsets.UTF_8), 2000, 3500);
            if (resp.code >= 200 && resp.code < 300) {
                return new MemoryProposeResult(true, false, resp.code, "proposed");
            }
            return new MemoryProposeResult(false, true, resp.code,
                    resp.code == 404 ? "legacy_hub_404_fallback" : ("http_" + resp.code));
        } catch (Throwable t) {
            return new MemoryProposeResult(false, true, 0,
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
    }

    public static MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx,
            String domain,
            String title,
            String content
    ) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)
                || !ConfigManager.isExoPaired(ctx)) {
            return new MemoryProposeResult(false, true, 0, "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return proposeMemoryCardToDesktopUrl(ctx, hubUrl, token, domain, title, content);
    }

    public static void proposeMemoryCardToDesktopAsync(
            Context ctx,
            String domain,
            String title,
            String content
    ) {
        if (ctx == null || content == null || content.trim().isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(appCtx) || !ConfigManager.isExoPaired(appCtx)) {
            return;
        }
        BOOTSTRAP_SYNC_EXECUTOR.execute(() -> {
            try {
                proposeMemoryCardToDesktop(appCtx, domain, title, content);
            } catch (Throwable ignored) {}
        });
    }

    // ==================== 一次连接/USB 整包灌入 (Bootstrap Bundle v4.1.0) ====================

    private static boolean hasExplicitBootstrapBundle(JSONObject obj) {
        if (obj == null) return false;
        if (obj.optJSONObject("bootstrapBundle") != null) return true;
        JSONObject dataObj = obj.optJSONObject("data");
        if (dataObj != null && (dataObj.optJSONObject("bootstrapBundle") != null
                || hasDirectBootstrapKeys(dataObj))) {
            return true;
        }
        return hasDirectBootstrapKeys(obj);
    }

    private static boolean hasDirectBootstrapKeys(JSONObject obj) {
        if (obj == null) return false;
        return !obj.optString("lanUrl", "").trim().isEmpty()
                || !obj.optString("wirelessUrl", "").trim().isEmpty()
                || !obj.optString("apiToken", "").trim().isEmpty()
                || !obj.optString("remoteWebUrl", "").trim().isEmpty()
                || !obj.optString("remoteChannelUrl", "").trim().isEmpty();
    }

    private static String pickBootstrapString(
            JSONObject primary, JSONObject secondary, JSONObject root, String... keys) {
        if (keys == null) return "";
        JSONObject[] sources = new JSONObject[]{primary, secondary, root};
        for (JSONObject src : sources) {
            if (src == null) continue;
            for (String key : keys) {
                String val = src.optString(key, "").trim();
                if (!val.isEmpty()) return val;
            }
        }
        return "";
    }

    private static boolean pickBootstrapBoolean(
            JSONObject primary, JSONObject secondary, JSONObject root, String... keys) {
        if (keys == null) return false;
        JSONObject[] sources = new JSONObject[]{primary, secondary, root};
        for (JSONObject src : sources) {
            if (src == null) continue;
            for (String key : keys) {
                if (src.has(key) && src.optBoolean(key, false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectNormalizedBundleUrls(Set<String> out, JSONObject src) {
        if (src == null || out == null) return;
        for (String key : new String[]{
                "lanUrl", "wirelessUrl", "hubLanUrl", "lanBaseUrl", "hubUrl", "apiBase", "url"}) {
            String raw = src.optString(key, "").trim();
            if (!raw.isEmpty()) {
                String norm = normalizeExoBaseUrl(raw);
                if (!norm.isEmpty()) out.add(norm);
            }
        }
        for (String arrKey : new String[]{"lanUrls", "wirelessUrls", "hubUrls", "candidateUrls", "urls"}) {
            JSONArray arr = src.optJSONArray(arrKey);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                String raw = arr.optString(i, "").trim();
                if (!raw.isEmpty()) {
                    String norm = normalizeExoBaseUrl(raw);
                    if (!norm.isEmpty()) out.add(norm);
                }
            }
        }
    }

    /**
     * 一次性把桌面端下发的整包配置（无线局域网地址、长期通信凭据、电脑可读名、合法 https:// 远程通道地址）
     * 灌入本机配置中心，实现「插一次线或配对一次，回家 Wi-Fi 与出门 4G 全自动就绪」。
     */
    public static BootstrapBundleResult applyBootstrapBundle(Context ctx, JSONObject bundle) {
        if (ctx == null || bundle == null) {
            return new BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        JSONObject dataObj = bundle.optJSONObject("data");
        JSONObject inner = bundle.optJSONObject("bootstrapBundle");
        if (inner == null && dataObj != null) {
            inner = dataObj.optJSONObject("bootstrapBundle");
        }
        if (inner == null) {
            inner = bundle;
        }

        boolean applied = false;

        // 1. 无线局域网地址与候选地址池（严格排除 127.0.0.1 回环，防止有线回环覆盖持久无线主地址）
        Set<String> allUrls = new LinkedHashSet<>();
        collectNormalizedBundleUrls(allUrls, inner);
        if (dataObj != null && dataObj != inner) {
            collectNormalizedBundleUrls(allUrls, dataObj);
        }
        if (bundle != inner) {
            collectNormalizedBundleUrls(allUrls, bundle);
        }

        String explicitLan = normalizeExoBaseUrl(pickBootstrapString(
                inner, dataObj, bundle, "lanUrl", "wirelessUrl", "hubLanUrl", "lanBaseUrl"));
        String resolvedLanUrl = "";
        if (!explicitLan.isEmpty() && !ConfigManager.isUsbLoopbackUrl(explicitLan)) {
            resolvedLanUrl = explicitLan;
        } else {
            String fallbackHub = normalizeExoBaseUrl(pickBootstrapString(
                    inner, dataObj, bundle, "hubUrl", "apiBase"));
            if (!fallbackHub.isEmpty() && !ConfigManager.isUsbLoopbackUrl(fallbackHub)) {
                resolvedLanUrl = fallbackHub;
            } else {
                for (String u : allUrls) {
                    if (!ConfigManager.isUsbLoopbackUrl(u)) {
                        resolvedLanUrl = u;
                        break;
                    }
                }
            }
        }
        if (!allUrls.isEmpty()) {
            mergeAndSaveCandidateUrls(ctx, new ArrayList<>(allUrls));
        }
        if (!resolvedLanUrl.isEmpty()) {
            ConfigManager.setHubUrl(ctx, resolvedLanUrl);
            applied = true;
        }

        // 2. 长期通信凭据（严禁把 6 位临时配对码当成长期 Token 写入）
        String apiToken = pickBootstrapString(
                inner, dataObj, bundle, "apiToken", "hubToken", "token", "bearerToken");
        boolean tokenUpdated = false;
        if (!apiToken.isEmpty() && !apiToken.matches("^\\d{6}$")) {
            ConfigManager.saveHubConfig(ctx, null, apiToken, null, null);
            tokenUpdated = true;
            applied = true;
        }

        // 3. 电脑可读名称与工作区
        String resolvedHostName = pickBootstrapString(
                inner, dataObj, bundle, "hostName", "desktopName", "machineName", "computerName");
        if (!resolvedHostName.isEmpty()) {
            ConfigManager.saveDesktopName(ctx, resolvedHostName);
            applied = true;
        }
        String workspaceDir = pickBootstrapString(inner, dataObj, bundle, "workspaceDir", "workspace");
        if (!workspaceDir.isEmpty()) {
            ConfigManager.saveHubConfig(ctx, null, null, workspaceDir, null);
        }

        // 4. 合法 https:// 远程通道地址（严格拦截 javascript:/file:/http: 等非法地址；
        //    默认不覆盖用户已有自定义远程地址，除非当前为空或显式要求更新）
        String rawRemoteWebUrl = pickBootstrapString(
                inner, dataObj, bundle, "remoteWebUrl", "remoteChannelUrl", "remoteUrl", "webChannelUrl");
        String rawRemoteLabel = pickBootstrapString(
                inner, dataObj, bundle, "remoteWebLabel", "remoteChannelLabel", "remoteLabel");
        boolean forceRemoteUpdate = pickBootstrapBoolean(
                inner, dataObj, bundle, "forceRemoteWebUrlUpdate", "overrideRemoteWebUrl", "replaceRemoteWebUrl");

        String appliedRemoteUrl = "";
        boolean remoteRejected = false;
        if (!rawRemoteWebUrl.isEmpty()) {
            String sanitized = RemoteWebChannelManager.sanitizeAndValidateUrl(rawRemoteWebUrl);
            boolean isHttps = !sanitized.isEmpty()
                    && sanitized.toLowerCase(java.util.Locale.ROOT).startsWith("https://");
            if (!isHttps) {
                remoteRejected = true;
            } else {
                RemoteWebChannelManager.Config existing = RemoteWebChannelManager.loadConfig(ctx);
                boolean hasExisting = existing != null && existing.hasValidUrl();
                if (!hasExisting || forceRemoteUpdate) {
                    String effectiveLabel = !rawRemoteLabel.isEmpty()
                            ? rawRemoteLabel
                            : (hasExisting && !RemoteWebChannelManager.DEFAULT_LABEL.equals(existing.effectiveLabel())
                                    ? existing.effectiveLabel()
                                    : (!resolvedHostName.isEmpty()
                                            ? resolvedHostName
                                            : RemoteWebChannelManager.DEFAULT_LABEL));
                    boolean keepRelay = existing != null && existing.relayEnabled;
                    String keepBrowser = existing != null ? existing.preferredBrowserPackage : "";
                    RemoteWebChannelManager.saveConfig(ctx, sanitized, effectiveLabel, keepRelay, keepBrowser);
                    appliedRemoteUrl = sanitized;
                    applied = true;
                }
            }
        }

        // 4.5 若包含多主机/E2EE 字段或基础配对信息，同步写入 ExoHostProfileStore
        try {
            String hostId = pickBootstrapString(inner, dataObj, bundle, "hostId", "deviceId");
            String e2eeKey = pickBootstrapString(inner, dataObj, bundle, "e2eeKey");
            String keyId = pickBootstrapString(inner, dataObj, bundle, "keyId");
            String usbUrl = pickBootstrapString(inner, dataObj, bundle, "usbUrl");
            List<String> remoteEngineUrls = new ArrayList<>();
            JSONArray remArr = inner.optJSONArray("remoteUrls");
            if (remArr == null && dataObj != null) remArr = dataObj.optJSONArray("remoteUrls");
            if (remArr == null) remArr = bundle.optJSONArray("remoteUrls");
            if (remArr != null) {
                for (int i = 0; i < remArr.length(); i++) {
                    String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(remArr.optString(i, ""));
                    if (!u.isEmpty() && !remoteEngineUrls.contains(u)) remoteEngineUrls.add(u);
                }
            }
            String singleRem = ExoE2eeCrypto.normalizeEngineOriginOrBase(
                    pickBootstrapString(inner, dataObj, bundle, "remoteEngineUrl"));
            if (!singleRem.isEmpty() && !remoteEngineUrls.contains(singleRem)) {
                remoteEngineUrls.add(singleRem);
            }
            if (!resolvedLanUrl.isEmpty() || !remoteEngineUrls.isEmpty() || !e2eeKey.isEmpty() || tokenUpdated) {
                List<String> lanEngineUrls = new ArrayList<>();
                if (!resolvedLanUrl.isEmpty()) {
                    String normLan = ExoE2eeCrypto.normalizeEngineOriginOrBase(resolvedLanUrl);
                    if (!normLan.isEmpty()) lanEngineUrls.add(normLan);
                }
                for (String u : allUrls) {
                    String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
                    if (!norm.isEmpty() && !ConfigManager.isUsbLoopbackUrl(norm)
                            && isRfc1918PrivateLanHost(norm) && !lanEngineUrls.contains(norm)) {
                        lanEngineUrls.add(norm);
                    }
                }
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(ctx);
                String targetHostId = !hostId.isEmpty()
                        ? hostId
                        : (cur != null ? cur.hostId : "legacy-default");
                String effectiveName = !resolvedHostName.isEmpty()
                        ? resolvedHostName
                        : (cur != null ? cur.hostName : ExoHostProfileStore.DEFAULT_HOST_NAME);
                ExoHostProfileStore.HostProfile synced = new ExoHostProfileStore.HostProfile(
                        targetHostId,
                        effectiveName,
                        usbUrl,
                        lanEngineUrls,
                        remoteEngineUrls,
                        tokenUpdated ? apiToken : "",
                        ExoE2eeCrypto.isValidKeyBase64(e2eeKey) ? e2eeKey : "",
                        ExoE2eeCrypto.isValidKeyId(keyId) ? keyId : "",
                        cur != null ? cur.selectedAgentHostId : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID,
                        cur != null ? cur.selectedAgentHostName : ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                        cur != null ? cur.lastActiveChannel : ExoHostProfileStore.CHANNEL_OFFLINE,
                        cur != null ? cur.lastOnlineAtMs : 0L
                );
                ExoHostProfileStore.upsertHost(ctx, synced, true);
            }
        } catch (Throwable ignored) {}

        if (applied) {
            try {
                CommandCoordinator.notifyConfigUpdated();
            } catch (Throwable ignored) {}
        }

        return new BootstrapBundleResult(
                applied,
                resolvedLanUrl,
                tokenUpdated,
                resolvedHostName,
                appliedRemoteUrl,
                remoteRejected,
                200
        );
    }

    /**
     * 同步拉取 GET /api/workbench-v2/mobile/bootstrap-bundle 并自动灌入本机。
     */
    public static BootstrapBundleResult fetchAndApplyBootstrapBundle(
            Context ctx, String hubBaseUrl, String token) {
        if (ctx == null) {
            return new BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        String base = normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) {
            return new BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        String endpoint = base + "/mobile/bootstrap-bundle";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("x-workbench-remote", "1");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, "GET", headers, null, 1500, 2500);
            if (resp.code >= 200 && resp.code < 300) {
                JSONObject json = parseJsonSafe(resp.body);
                if (json != null) {
                    BootstrapBundleResult appliedRes = applyBootstrapBundle(ctx, json);
                    return new BootstrapBundleResult(
                            appliedRes.applied,
                            appliedRes.lanUrl,
                            appliedRes.tokenUpdated,
                            appliedRes.desktopName,
                            appliedRes.remoteWebUrl,
                            appliedRes.remoteWebUrlRejected,
                            resp.code
                    );
                }
            }
            return new BootstrapBundleResult(false, "", false, "", "", false, resp.code);
        } catch (Throwable ignored) {
            return new BootstrapBundleResult(false, "", false, "", "", false, -1);
        }
    }

    /**
     * 有线/局域网连通后静默异步拉取并灌入桌面端整包配置。
     */
    public static void fetchAndApplyBootstrapBundleAsync(
            Context ctx, String hubBaseUrl, String token) {
        fetchAndApplyBootstrapBundleAsync(ctx, hubBaseUrl, token, null);
    }

    public static void fetchAndApplyBootstrapBundleAsync(
            Context ctx,
            String hubBaseUrl,
            String token,
            java.util.function.Consumer<BootstrapBundleResult> callback
    ) {
        if (ctx == null) {
            if (callback != null) {
                try {
                    callback.accept(new BootstrapBundleResult(false, "", false, "", "", false, 0));
                } catch (Throwable ignored) {}
            }
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String base = normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) {
            if (callback != null) {
                try {
                    callback.accept(new BootstrapBundleResult(false, "", false, "", "", false, 0));
                } catch (Throwable ignored) {}
            }
            return;
        }
        final String safeToken = token != null ? token.trim() : "";
        BOOTSTRAP_SYNC_EXECUTOR.execute(() -> {
            BootstrapBundleResult res = fetchAndApplyBootstrapBundle(app, base, safeToken);
            if (callback != null) {
                try {
                    callback.accept(res);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void maybeSyncBootstrapBundleSilentlyAsync(
            Context ctx, String hubBaseUrl, String token) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) return;
        String base = normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) return;
        long now = System.currentTimeMillis();
        Long last = LAST_BOOTSTRAP_SYNC_MS.get(base);
        if (last != null && (now - last) < BOOTSTRAP_SILENT_SYNC_COOLDOWN_MS) {
            return;
        }
        LAST_BOOTSTRAP_SYNC_MS.put(base, now);
        fetchAndApplyBootstrapBundleAsync(ctx, base, token);
    }

    // ==================== v4.2.0 外骨骼引擎原生多宿主 API、E2EE 透明传输、USB 独立探活与 UDP 8956 自动发现 ====================

    public static final int DEFAULT_ENGINE_PORT = 8955;
    public static final int EXO_UDP_DISCOVERY_PORT = 8956;
    private static final long USB_DETECT_TTL_MS = 45_000L;

    private static volatile String lastDetectedUsbOrigin = "";
    private static volatile long lastUsbDetectedAtMs = 0L;
    private static volatile Boolean testUsbDirectOverride = null;
    static volatile int testEngineReadTimeoutMsOverride = 0;
    private static volatile List<DiscoveredEngineHost> lastDiscoveredEngineHosts = Collections.emptyList();
    private static final Pattern INTERNAL_URL_PATTERN = Pattern.compile("(?i)https?://[^\\s\\)\\]\"',}]+");
    private static final Pattern LOOPBACK_HOST_PATTERN = Pattern.compile("(?i)\\b(?:127\\.0\\.0\\.1|localhost)(?::\\d+)?(?:/[^\\s\"',}]*)?");

    public static final class MemoryRef {
        public final String id;
        public final String path;
        public final String title;
        public final String summary;
        public final String category;
        public final boolean stale;

        public MemoryRef(String id, String path, String title, String summary, String category, boolean stale) {
            this.id = id != null ? id.trim() : "";
            this.path = path != null ? path.trim() : "";
            this.title = title != null ? MonoIcons.stripColorEmoji(title).trim() : "";
            this.summary = summary != null ? MonoIcons.stripColorEmoji(summary).trim() : "";
            this.category = category != null ? MonoIcons.stripColorEmoji(category).trim() : "";
            this.stale = stale;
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
                    path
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

        public EngineQuestion(String questionId, String title, String detail, String hostName, List<String> options) {
            this.questionId = questionId != null ? questionId.trim() : "";
            this.title = title != null ? MonoIcons.stripColorEmoji(title).trim() : "";
            this.detail = detail != null ? MonoIcons.stripColorEmoji(detail).trim() : "";
            this.hostName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.options = options != null
                    ? Collections.unmodifiableList(new ArrayList<>(options))
                    : Collections.emptyList();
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

        public EngineApprovalResult(boolean ok, int status, String message, String error) {
            this.ok = ok;
            this.status = status;
            this.message = message != null ? MonoIcons.stripColorEmoji(message).trim() : "";
            this.error = error != null ? error : "";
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

    static void setUsbDirectOverrideForTest(Boolean override) {
        testUsbDirectOverride = override;
    }

    public static void clearUsbDirectCache() {
        lastDetectedUsbOrigin = "";
        lastUsbDetectedAtMs = 0L;
        ConfigManager.clearEphemeralUsbHubUrl();
    }

    public static boolean isUsbDirectDetected() {
        Boolean ov = testUsbDirectOverride;
        if (ov != null) return ov;
        if (!ConfigManager.getEphemeralUsbHubUrl().isEmpty()) return true;
        return !lastDetectedUsbOrigin.isEmpty()
                && (System.currentTimeMillis() - lastUsbDetectedAtMs) <= USB_DETECT_TTL_MS;
    }

    public static String getLastDetectedUsbOrigin() {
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
     * 独立短超时探测 USB 有线回环端点（127.0.0.1:8955 / 8952 或主机 usbUrl），
     * 绝不检查或依赖 Wi-Fi 状态，插 USB 线即自动亮起。
     */
    public static String probeUsbDirectEndpoint(Context ctx, ExoHostProfileStore.HostProfile host) {
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return "";
        }
        Set<String> usbCandidates = new LinkedHashSet<>();
        if (host != null && !host.usbUrl.isEmpty()) {
            usbCandidates.add(ExoE2eeCrypto.normalizeEngineOriginOrBase(host.usbUrl));
        }
        String eph = ConfigManager.getEphemeralUsbHubUrl();
        if (!eph.isEmpty()) {
            usbCandidates.add(ExoE2eeCrypto.normalizeEngineOriginOrBase(eph));
        }
        if (!testDisableLocalhostDefaultPortsDiscovery) {
            usbCandidates.add("http://127.0.0.1:" + DEFAULT_ENGINE_PORT);
            usbCandidates.add("http://127.0.0.1:" + DEFAULT_PORT);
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
            String[] probePaths = {"/api/exoskeleton/mobile/status", "/api/exoskeleton/health", "/api/workbench-v2/state"};
            for (String p : probePaths) {
                try {
                    HttpWireResponse r = executeHttpRequest(ctx, origin + p, "GET", headers, null, 350, 700);
                    if (r.code == 200 || r.code == 401 || r.code == 403) {
                        lastDetectedUsbOrigin = origin;
                        lastUsbDetectedAtMs = System.currentTimeMillis();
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
        String normPath = (path != null && path.startsWith("/")) ? path : ("/" + (path != null ? path : ""));
        String token = !host.token.isEmpty() ? host.token : (ctx != null ? ConfigManager.getHubToken(ctx) : "");
        boolean cellularOnly = isCellularOnlyWithoutLanOrHotspot(ctx);
        String lastErr = "unreachable";
        int lastStatus = 0;
        boolean usbAttemptedAndFailed = false;
        int overrideReadMs = testEngineReadTimeoutMsOverride;

        // 通道 1：USB 有线直连（最高优先级，绝不因未连 Wi-Fi 跳过）
        List<String> usbTargets = new ArrayList<>();
        if (host.hasUsb()) usbTargets.add(host.usbUrl);
        String detectedUsb = getLastDetectedUsbOrigin();
        if (!detectedUsb.isEmpty() && !usbTargets.contains(detectedUsb)) {
            usbTargets.add(detectedUsb);
        }
        for (String usbBase : usbTargets) {
            int usbReadMs = overrideReadMs > 0 ? overrideReadMs : 12_000;
            EngineJsonResponse r = executePlainEngineRequest(
                    ctx, usbBase, normMethod, normPath, bodyJson, token,
                    ExoHostProfileStore.CHANNEL_USB, 450, usbReadMs);
            if (r.ok || r.status == 401 || r.status == 403) {
                if (r.ok) {
                    lastDetectedUsbOrigin = usbBase;
                    lastUsbDetectedAtMs = System.currentTimeMillis();
                    markEngineHostOnline(ctx, host.hostId, ExoHostProfileStore.CHANNEL_USB);
                }
                return r;
            }
            if (!idempotentRead && r.outcomeUnknown) {
                return r;
            }
            usbAttemptedAndFailed = true;
            if (r.status > 0) lastStatus = r.status;
            if (!r.error.isEmpty()) lastErr = r.error;
        }
        if (usbAttemptedAndFailed) {
            clearUsbDirectCache();
        }

        // 通道 2：局域网 Wi-Fi / 个人热点直连（纯蜂窝无热点时快跳过私网 IP 省时，热点下正常直连）
        for (String lanBase : host.lanUrls) {
            if (shouldFastSkipLanProbe(cellularOnly, lanBase)) continue;
            int lanReadMs = overrideReadMs > 0 ? overrideReadMs : 15_000;
            EngineJsonResponse r = executePlainEngineRequest(
                    ctx, lanBase, normMethod, normPath, bodyJson, token,
                    ExoHostProfileStore.CHANNEL_LAN, 700, lanReadMs);
            if (r.ok || r.status == 401 || r.status == 403) {
                if (r.ok) {
                    clearUsbDirectCache();
                    markEngineHostOnline(ctx, host.hostId, ExoHostProfileStore.CHANNEL_LAN);
                }
                return r;
            }
            if (!idempotentRead && r.outcomeUnknown) {
                return r;
            }
            if (r.status > 0) lastStatus = r.status;
            if (!r.error.isEmpty()) lastErr = r.error;
        }

        // 通道 3：远程加密直连引擎（Tailscale / IPv6 / Cloudflare 隧道，4G/5G 畅通无阻）
        for (String remoteBase : host.remoteUrls) {
            int remReadMs = overrideReadMs > 0 ? overrideReadMs : 20_000;
            EngineJsonResponse r = host.hasE2ee()
                    ? executeE2eeEngineRequest(ctx, remoteBase, host.e2eeKey, host.keyId, token, normMethod, normPath, bodyJson)
                    : executePlainEngineRequest(ctx, remoteBase, normMethod, normPath, bodyJson, token,
                            ExoHostProfileStore.CHANNEL_REMOTE, 2500, remReadMs);
            if (r.ok || r.status == 401 || r.status == 403) {
                if (r.ok) {
                    clearUsbDirectCache();
                    markEngineHostOnline(ctx, host.hostId, ExoHostProfileStore.CHANNEL_REMOTE);
                }
                return r;
            }
            if (!idempotentRead && r.outcomeUnknown) {
                return r;
            }
            if (r.status > 0) lastStatus = r.status;
            if (!r.error.isEmpty()) lastErr = r.error;
        }

        return new EngineJsonResponse(false, lastStatus, new JSONObject(), "NONE", "", false, lastErr);
    }

    private static EngineJsonResponse executePlainEngineRequest(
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
        try {
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, method, headers, payload, connectMs, readMs);
            JSONObject parsed = parseJsonSafe(resp.body);
            if (parsed == null) parsed = new JSONObject();
            boolean ok = resp.code >= 200 && resp.code < 300;
            String err = ok ? "" : parsed.optString("error", "http_" + resp.code);
            return new EngineJsonResponse(ok, resp.code, parsed, channelTag, safeBase, false, err, false);
        } catch (HttpDispatchException hde) {
            boolean unknown = hde.requestSent && !isIdempotentReadMethod(method);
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
        String safeBase = ExoE2eeCrypto.normalizeEngineOriginOrBase(remoteBase);
        if (safeBase.isEmpty()) {
            return new EngineJsonResponse(false, 0, new JSONObject(), ExoHostProfileStore.CHANNEL_REMOTE, "", true, "invalid_remote_url");
        }
        try {
            ExoE2eeCrypto.EncryptedEnvelope env = ExoE2eeCrypto.encryptRequestEnvelope(
                    e2eeKeyB64, keyId, token, method, path, bodyJson);
            String endpoint = safeBase + ExoE2eeCrypto.E2EE_ENDPOINT_PATH;
            byte[] wireBytes = env.bodyJson.toString().getBytes(StandardCharsets.UTF_8);
            int readMs = testEngineReadTimeoutMsOverride > 0 ? testEngineReadTimeoutMsOverride : 22_000;
            HttpWireResponse resp = executeHttpRequest(ctx, endpoint, "POST", env.headers, wireBytes, 2500, readMs);
            JSONObject wireJson = parseJsonSafe(resp.body);
            if (resp.code == 401 || resp.code == 403) {
                return new EngineJsonResponse(false, resp.code, wireJson != null ? wireJson : new JSONObject(),
                        ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true,
                        wireJson != null ? wireJson.optString("error", "unauthorized") : "unauthorized");
            }
            if (resp.code < 200 || resp.code >= 300 || wireJson == null) {
                return new EngineJsonResponse(false, resp.code, wireJson != null ? wireJson : new JSONObject(),
                        ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true, "http_" + resp.code);
            }
            ExoE2eeCrypto.DecryptedResponse dec = ExoE2eeCrypto.decryptResponseEnvelope(
                    e2eeKeyB64, keyId, env.nonce, wireJson);
            boolean ok = dec.status >= 200 && dec.status < 300;
            String err = ok ? "" : dec.data.optString("error", "engine_status_" + dec.status);
            return new EngineJsonResponse(ok, dec.status, dec.data,
                    ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true, err);
        } catch (SecurityException se) {
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true,
                    se.getMessage() != null ? se.getMessage() : "e2ee_security_error");
        } catch (HttpDispatchException hde) {
            boolean unknown = hde.requestSent && !isIdempotentReadMethod(method);
            String msg = hde.getMessage() != null ? hde.getMessage() : "io_error";
            String err = unknown ? ("post_outcome_unknown: " + msg) : msg;
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true, err, unknown);
        } catch (Throwable t) {
            return new EngineJsonResponse(false, 0, new JSONObject(),
                    ExoHostProfileStore.CHANNEL_REMOTE, safeBase, true,
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    private static void markEngineHostOnline(Context ctx, String hostId, String channel) {
        markDesktopOnline();
        long now = System.currentTimeMillis();
        if (ctx != null) {
            ConfigManager.setHubLastOnlineAt(ctx, now);
            ExoHostProfileStore.updateLastChannelStatus(ctx, hostId, channel, now);
        }
    }

    // ---- 4 个引擎级原生多宿主 API ----

    public static EngineStatusResult fetchEngineStatus(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        EngineJsonResponse r = requestEngineJson(ctx, hostProfile, "GET", "/api/exoskeleton/mobile/status", null);
        if (!r.ok) {
            return new EngineStatusResult(false, r.status, "", "", r.channelUsed, r.encrypted,
                    Collections.emptyList(), null, Collections.emptyList(), Collections.emptyList(), r.error);
        }
        JSONObject d = r.data;
        String hostId = d.optString("hostId", hostProfile != null ? hostProfile.hostId : "");
        String hostName = d.optString("hostName", d.optString("desktopName",
                hostProfile != null ? hostProfile.hostName : ""));
        if (ctx != null && !hostName.trim().isEmpty()) {
            ConfigManager.saveDesktopName(ctx, hostName.trim());
        }
        List<AgentHostInfo> hosts = parseAgentHostsArray(d.optJSONArray("hosts"));
        TaskGlassInfo glass = parseTaskGlass(d.optJSONObject("taskGlass"));
        List<EngineQuestion> questions = parseEngineQuestions(d.optJSONArray("questions"));
        JSONArray resolvedArr = d.optJSONArray("recentlyResolvedApprovals");
        if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedApprovals");
        if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedQuestionIds");
        List<String> resolvedIds = parseResolvedApprovalIds(resolvedArr);
        return new EngineStatusResult(true, r.status, hostId, hostName, r.channelUsed, r.encrypted,
                hosts, glass, questions, resolvedIds, "");
    }

    public static EngineHostsResult fetchEngineHosts(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        EngineJsonResponse r = requestEngineJson(ctx, hostProfile, "GET", "/api/exoskeleton/mobile/hosts", null);
        if (!r.ok) {
            return new EngineHostsResult(false, r.status, r.channelUsed, r.encrypted, Collections.emptyList(), r.error);
        }
        JSONArray arr = r.data.optJSONArray("hosts");
        if (arr == null && r.data.opt("value") instanceof JSONArray) {
            arr = (JSONArray) r.data.opt("value");
        }
        List<AgentHostInfo> hosts = parseAgentHostsArray(arr);
        return new EngineHostsResult(true, r.status, r.channelUsed, r.encrypted, hosts, "");
    }

    public static EngineChatResult sendEngineChat(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId,
            String text
    ) {
        String cleanTarget = (targetHostId != null && !targetHostId.trim().isEmpty())
                ? targetHostId.trim() : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
        JSONObject body = new JSONObject();
        try {
            body.put("targetHostId", cleanTarget);
            body.put("text", text != null ? text : "");
        } catch (Throwable ignored) {}
        EngineJsonResponse r = requestEngineJson(ctx, hostProfile, "POST", "/api/exoskeleton/mobile/chat", body);
        if (!r.ok) {
            return new EngineChatResult(false, r.status, "", "", "", false, "",
                    r.channelUsed, r.encrypted, Collections.emptyList(), Collections.emptyList(),
                    r.outcomeUnknown, r.error);
        }
        JSONObject d = r.data;
        boolean ok = d.optBoolean("ok", true);
        String respHostId = d.optString("hostId", cleanTarget);
        String respHostName = resolveFriendlyAgentHostName(d, respHostId);
        if (respHostName.isEmpty()) {
            respHostName = ExoHostProfileStore.resolveDefaultAgentLabel(respHostId);
        }
        String reply = d.optString("reply", d.optString("message", ""));
        boolean queued = d.optBoolean("queued", false);
        String taskId = d.optString("taskId", d.optString("requestId", ""));
        List<EngineQuestion> questions = parseEngineQuestions(d.optJSONArray("questions"));
        JSONArray memRefArr = d.optJSONArray("memoryRefs");
        if (memRefArr == null) memRefArr = d.optJSONArray("memory_refs");
        List<MemoryRef> memoryRefs = parseMemoryRefs(memRefArr);
        String err = ok ? "" : d.optString("error", "chat_rejected");
        return new EngineChatResult(ok, r.status, respHostId, respHostName, reply, queued, taskId,
                r.channelUsed, r.encrypted, questions, memoryRefs, false, err);
    }

    public static EngineApprovalResult submitEngineApproval(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String questionId,
            String choice,
            String note
    ) {
        JSONObject body = new JSONObject();
        try {
            body.put("questionId", questionId != null ? questionId.trim() : "");
            body.put("choice", choice != null ? choice.trim() : "");
            body.put("note", note != null ? note.trim() : "");
        } catch (Throwable ignored) {}
        EngineJsonResponse r = requestEngineJson(ctx, hostProfile, "POST", "/api/exoskeleton/mobile/approve", body);
        if (!r.ok) {
            return new EngineApprovalResult(false, r.status, "", r.error);
        }
        boolean ok = r.data.optBoolean("ok", true);
        String msg = r.data.optString("message", ok ? "已提交你的选择" : "");
        String err = ok ? "" : r.data.optString("error", "approve_failed");
        return new EngineApprovalResult(ok, r.status, msg, err);
    }

    static String cleanHumanHostMeta(String raw) {
        if (raw == null) return "";
        String s = MonoIcons.stripColorEmoji(raw).trim();
        if (s.isEmpty()) return "";
        if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]"))) {
            return "";
        }
        s = INTERNAL_URL_PATTERN.matcher(s).replaceAll("");
        s = LOOPBACK_HOST_PATTERN.matcher(s).replaceAll("");
        s = s.replace("{", "").replace("}", "").replaceAll("\\s+", " ").trim();
        if (s.endsWith(":") || s.endsWith("·") || s.endsWith("/")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    static String sanitizeProvideLabel(Object rawElement) {
        if (rawElement == null || JSONObject.NULL.equals(rawElement)) return "";
        JSONObject obj = null;
        if (rawElement instanceof JSONObject) {
            obj = (JSONObject) rawElement;
        } else {
            String s = String.valueOf(rawElement).trim();
            if (s.isEmpty()) return "";
            if (s.startsWith("{") && s.endsWith("}")) {
                obj = parseJsonSafe(s);
                if (obj == null) return "";
            } else {
                String cleaned = cleanHumanHostMeta(s);
                if (cleaned.isEmpty() || cleaned.contains("\":")) return "";
                return cleaned.length() > 36 ? cleaned.substring(0, 35).trim() + "…" : cleaned;
            }
        }
        if (obj != null) {
            String[] keys = {"label", "title", "description", "name", "id"};
            for (String k : keys) {
                String val = obj.optString(k, "").trim();
                if (val.isEmpty()) continue;
                String cleaned = cleanHumanHostMeta(val);
                if (!cleaned.isEmpty() && !cleaned.contains("\":")) {
                    return cleaned.length() > 36 ? cleaned.substring(0, 35).trim() + "…" : cleaned;
                }
            }
        }
        return "";
    }

    public static String formatHostSubtitle(AgentHostInfo item) {
        if (item == null) return "";
        String mode = cleanHumanHostMeta(item.mode);
        List<String> labels = new ArrayList<>();
        for (String p : item.provides) {
            String clean = sanitizeProvideLabel(p);
            if (!clean.isEmpty() && !labels.contains(clean)) {
                labels.add(clean);
            }
        }
        String capSummary = "";
        if (labels.size() == 1) {
            capSummary = labels.get(0);
        } else if (labels.size() == 2 && (labels.get(0).length() + labels.get(1).length()) <= 24) {
            capSummary = labels.get(0) + " / " + labels.get(1);
        } else if (labels.size() >= 2) {
            capSummary = "支持 " + labels.size() + " 项能力";
        }
        if (!mode.isEmpty() && !capSummary.isEmpty()) {
            return mode + " · " + capSummary;
        }
        return !capSummary.isEmpty() ? capSummary : mode;
    }

    static String resolveFriendlyAgentHostName(JSONObject item, String hostId) {
        String cleanId = hostId != null ? hostId.trim() : "";
        if (item == null) {
            return cleanId;
        }
        String[] keys = {"displayName", "display_name", "hostName", "label", "name"};
        String firstNonEmpty = "";
        for (String k : keys) {
            String raw = item.optString(k, "");
            String cleaned = MonoIcons.stripColorEmoji(raw).trim();
            if (cleaned.isEmpty()) continue;
            if (firstNonEmpty.isEmpty()) firstNonEmpty = cleaned;
            if (cleanId.isEmpty() || !cleaned.equalsIgnoreCase(cleanId)) {
                return cleaned;
            }
        }
        return !firstNonEmpty.isEmpty() ? firstNonEmpty : cleanId;
    }

    static List<AgentHostInfo> parseAgentHostsArray(JSONArray arr) {
        List<AgentHostInfo> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("hostId", item.optString("id", "")).trim();
            if (id.isEmpty()) continue;
            String name = resolveFriendlyAgentHostName(item, id);
            boolean callable = item.optBoolean("callable", true);
            List<String> provides = new ArrayList<>();
            JSONArray pa = item.optJSONArray("provides");
            if (pa != null) {
                for (int j = 0; j < pa.length(); j++) {
                    String pv = sanitizeProvideLabel(pa.opt(j));
                    if (!pv.isEmpty() && !provides.contains(pv)) {
                        provides.add(pv);
                    }
                }
            }
            String mode = cleanHumanHostMeta(item.optString("mode", ""));
            String status = item.optString("status", callable ? "在线" : "离线");
            out.add(new AgentHostInfo(id, name, callable, provides, mode, status));
        }
        return out;
    }

    static List<MemoryRef> parseMemoryRefs(JSONArray arr) {
        List<MemoryRef> out = new ArrayList<>();
        if (arr == null) return out;
        Set<String> seen = new LinkedHashSet<>();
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
                if (id.isEmpty() && path.isEmpty() && title.isEmpty() && summary.isEmpty()) continue;
                String key = !path.isEmpty() ? path : (!id.isEmpty() ? id : (title + "|" + summary));
                if (!seen.add(key)) continue;
                out.add(new MemoryRef(id, path, title, summary, category, stale));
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
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            if (raw == null || JSONObject.NULL.equals(raw)) continue;
            String id = "";
            if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                id = o.optString("questionId", o.optString("approvalId", o.optString("id", ""))).trim();
            } else {
                id = String.valueOf(raw).trim();
            }
            if (!id.isEmpty() && seen.add(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static TaskGlassInfo parseTaskGlass(JSONObject obj) {
        if (obj == null) return null;
        boolean active = obj.optBoolean("active", false);
        String hostName = obj.optString("displayName",
                obj.optString("hostName", obj.optString("actor", "")));
        String summary = obj.optString("summary", obj.optString("title", ""));
        String detail = obj.optString("detail", obj.optString("step", ""));
        long elapsedMs = obj.optLong("elapsedMs", 0L);
        int progressMax = obj.optInt("progressMax", obj.optInt("totalSteps", obj.optInt("max", 0)));
        int progressCur = obj.optInt("progressCurrent", obj.optInt("currentStep", obj.optInt("progress", 0)));
        if (!active && summary.isEmpty()) return null;
        return new TaskGlassInfo(active, hostName, summary, detail, elapsedMs, progressCur, progressMax);
    }

    private static List<EngineQuestion> parseEngineQuestions(JSONArray arr) {
        List<EngineQuestion> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject q = arr.optJSONObject(i);
            if (q == null) continue;
            String qid = q.optString("questionId", q.optString("id", "")).trim();
            if (qid.isEmpty()) continue;
            String title = q.optString("title", q.optString("question", q.optString("prompt", "")));
            String detail = q.optString("detail", q.optString("context", ""));
            String hostName = q.optString("displayName",
                    q.optString("hostName", q.optString("sourceHost", "")));
            List<String> opts = new ArrayList<>();
            JSONArray oa = q.optJSONArray("options");
            if (oa != null) {
                for (int j = 0; j < oa.length(); j++) {
                    Object rawOpt = oa.opt(j);
                    if (rawOpt instanceof JSONObject) {
                        String lbl = ((JSONObject) rawOpt).optString("label",
                                ((JSONObject) rawOpt).optString("value", "")).trim();
                        if (!lbl.isEmpty()) opts.add(lbl);
                    } else if (rawOpt != null) {
                        String lbl = String.valueOf(rawOpt).trim();
                        if (!lbl.isEmpty()) opts.add(lbl);
                    }
                }
            }
            if (opts.isEmpty()) {
                opts.add("同意继续");
                opts.add("暂不执行");
            }
            out.add(new EngineQuestion(qid, title, detail, hostName, opts));
        }
        return out;
    }

    // ---- UDP 8956 热点/Wi-Fi 零延迟发现与已配对自动重连 ----

    public static String buildExoDiscoverPacket(String nonce) {
        String safeNonce = (nonce != null && !nonce.trim().isEmpty())
                ? nonce.trim() : ExoE2eeCrypto.generateRandomNonceHex();
        JSONObject obj = new JSONObject();
        try {
            obj.put("type", "exo_discover");
            obj.put("v", 1);
            obj.put("nonce", safeNonce);
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    public static DiscoveredEngineHost parseExoDiscoverAck(String jsonBody, String senderIp, String expectedNonce) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) return null;
        JSONObject obj = parseJsonSafe(jsonBody);
        if (obj == null) return null;
        String type = obj.optString("type", "").trim();
        if (!"exo_discover_ack".equals(type)) return null;
        String ackNonce = obj.optString("nonce", "").trim();
        if (expectedNonce != null && !expectedNonce.trim().isEmpty() && !ackNonce.isEmpty()
                && !expectedNonce.trim().equals(ackNonce)) {
            return null;
        }

        String hostId = obj.optString("hostId", "").trim();
        String hostName = obj.optString("hostName", obj.optString("desktopName", "")).trim();
        String keyId = obj.optString("keyId", "").trim().toLowerCase(java.util.Locale.ROOT);
        String usbUrl = ExoE2eeCrypto.normalizeEngineOriginOrBase(obj.optString("usbUrl", ""));

        Set<String> lanSet = new LinkedHashSet<>();
        JSONArray lanArr = obj.optJSONArray("lanUrls");
        if (lanArr != null) {
            for (int i = 0; i < lanArr.length(); i++) {
                String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(lanArr.optString(i, ""));
                if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) lanSet.add(u);
            }
        }
        int port = obj.optInt("port", 0);
        if (senderIp != null && !senderIp.trim().isEmpty() && isLocalOrVirtualLanHost(senderIp)) {
            int p = port > 0 ? port : DEFAULT_ENGINE_PORT;
            String fromSender = "http://" + senderIp.trim() + ":" + p;
            if (lanSet.isEmpty()) {
                lanSet.add(fromSender);
            }
        }

        Set<String> remSet = new LinkedHashSet<>();
        JSONArray remArr = obj.optJSONArray("remoteUrls");
        if (remArr != null) {
            for (int i = 0; i < remArr.length(); i++) {
                String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(remArr.optString(i, ""));
                if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) remSet.add(u);
            }
        }

        if (lanSet.isEmpty() && remSet.isEmpty() && hostId.isEmpty()) return null;
        return new DiscoveredEngineHost(
                hostId,
                hostName,
                keyId,
                new ArrayList<>(lanSet),
                usbUrl,
                new ArrayList<>(remSet),
                senderIp
        );
    }

    /**
     * 向所有热点/Wi-Fi 活跃 IPv4 网卡的子网广播地址与 255.255.255.255 发送 UDP:8956 exo_discover，
     * 短超时 1200ms 内收集桌面引擎回包（彻底绕开 Android 10+ /proc/net/arp 限制与 TUN VPN 劫持）。
     */
    public static List<DiscoveredEngineHost> discoverEnginesViaUdp8956(Context ctx, int timeoutMs) {
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return Collections.emptyList();
        }
        int effectiveTimeout = Math.max(300, Math.min(3000, timeoutMs));
        String nonce = ExoE2eeCrypto.generateRandomNonceHex();
        byte[] packetBytes = buildExoDiscoverPacket(nonce).getBytes(StandardCharsets.UTF_8);
        Map<String, DiscoveredEngineHost> deduped = new LinkedHashMap<>();

        List<LocalLanInterface> ifaces = listActiveLocalLanInterfaces();
        Set<String> selfIps = new LinkedHashSet<>();
        for (LocalLanInterface li : ifaces) {
            if (li.inet4 != null) selfIps.add(li.inet4.getHostAddress());
        }

        // 1. 按网卡绑定发送子网广播（热点 SoftAP + VPN 开启时直穿热点网段，不被 TUN 吞掉）
        int perSocketTimeout = ifaces.isEmpty()
                ? effectiveTimeout
                : Math.max(350, effectiveTimeout / Math.max(1, Math.min(3, ifaces.size() + 1)));

        for (LocalLanInterface li : ifaces) {
            if (li.inet4 == null) continue;
            try (DatagramSocket ds = new DatagramSocket(new InetSocketAddress(li.inet4, 0))) {
                ds.setBroadcast(true);
                ds.setSoTimeout(220);
                if (li.broadcast != null) {
                    ds.send(new DatagramPacket(packetBytes, packetBytes.length, li.broadcast, EXO_UDP_DISCOVERY_PORT));
                }
                try {
                    ds.send(new DatagramPacket(packetBytes, packetBytes.length,
                            InetAddress.getByName("255.255.255.255"), EXO_UDP_DISCOVERY_PORT));
                } catch (Throwable ignored) {}
                collectUdp8956Replies(ds, nonce, selfIps, perSocketTimeout, deduped);
            } catch (Throwable ignored) {}
        }

        // 2. 兜底通用套接字发往 255.255.255.255（兼顾模拟器与未枚举出的热点桥接）
        if (deduped.isEmpty()) {
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true);
                bindDatagramSocketToPhysicalLan(ctx, ds);
                ds.setSoTimeout(250);
                for (InetAddress bcast : collectBroadcastAddresses()) {
                    try {
                        ds.send(new DatagramPacket(packetBytes, packetBytes.length, bcast, EXO_UDP_DISCOVERY_PORT));
                    } catch (Throwable ignored) {}
                }
                collectUdp8956Replies(ds, nonce, selfIps, Math.min(effectiveTimeout, 800), deduped);
            } catch (Throwable ignored) {}
        }

        List<DiscoveredEngineHost> result = new ArrayList<>(deduped.values());
        lastDiscoveredEngineHosts = Collections.unmodifiableList(result);
        if (!result.isEmpty() && !result.get(0).primaryLanUrl().isEmpty()) {
            lastDiscoveredHubUrl = normalizeExoBaseUrl(result.get(0).primaryLanUrl());
        }
        return result;
    }

    private static void collectUdp8956Replies(
            DatagramSocket ds,
            String nonce,
            Set<String> selfIps,
            int budgetMs,
            Map<String, DiscoveredEngineHost> out
    ) {
        long deadline = System.currentTimeMillis() + budgetMs;
        byte[] buf = new byte[4096];
        while (System.currentTimeMillis() < deadline) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                ds.receive(pkt);
                String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                if (!senderIp.isEmpty() && selfIps.contains(senderIp)) continue;
                String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                DiscoveredEngineHost host = parseExoDiscoverAck(body, senderIp, nonce);
                if (host != null) {
                    String key = !host.hostId.isEmpty() ? host.hostId : (!host.primaryLanUrl().isEmpty() ? host.primaryLanUrl() : senderIp);
                    out.put(key, host);
                }
            } catch (java.net.SocketTimeoutException ignored) {
                // 继续等到 budgetMs 结束
            } catch (Throwable ignored) {
                break;
            }
        }
    }

    /**
     * 将 UDP 发现到的电脑与本地已保存主机档案匹配：
     * 命中（按 hostId 或 keyId）即把当前热点/Wi-Fi 网段的新 lanUrls 置顶合并并持久化，保留原 Token 与 E2EE 密钥零丢失。
     */
    public static ExoHostProfileStore.HostProfile matchAndMergeDiscoveredHost(
            Context ctx, DiscoveredEngineHost discovered) {
        if (ctx == null || discovered == null) return null;
        List<ExoHostProfileStore.HostProfile> savedList = ExoHostProfileStore.listHosts(ctx);
        ExoHostProfileStore.HostProfile matched = null;
        for (ExoHostProfileStore.HostProfile saved : savedList) {
            if (!discovered.hostId.isEmpty() && discovered.hostId.equals(saved.hostId)) {
                matched = saved;
                break;
            }
            if (!discovered.keyId.isEmpty() && !saved.keyId.isEmpty()
                    && discovered.keyId.equalsIgnoreCase(saved.keyId)) {
                matched = saved;
                break;
            }
        }
        if (matched == null && savedList.size() == 1) {
            ExoHostProfileStore.HostProfile only = savedList.get(0);
            if ("legacy-default".equals(only.hostId)
                    || (!discovered.hostName.isEmpty() && discovered.hostName.equalsIgnoreCase(only.hostName))) {
                matched = only;
            }
        }
        if (matched == null) return null;

        ExoHostProfileStore.HostProfile patch = new ExoHostProfileStore.HostProfile(
                matched.hostId,
                !discovered.hostName.isEmpty() ? discovered.hostName : matched.hostName,
                !discovered.usbUrl.isEmpty() ? discovered.usbUrl : matched.usbUrl,
                discovered.lanUrls,
                discovered.remoteUrls,
                "",
                "",
                "",
                matched.selectedAgentHostId,
                matched.selectedAgentHostName,
                matched.lastActiveChannel,
                matched.lastOnlineAtMs
        );
        return ExoHostProfileStore.upsertHost(ctx, patch, true);
    }

    /**
     * 热点/Wi-Fi 零延迟发现 + 已配对主机自动直连闭环：
     * 1. 发 UDP 8956 发现当前局域网/热点里的桌面引擎；
     * 2. 若匹配本地已保存电脑主机，自动更新其热点网段 IP 并调用 fetchEngineStatus 验活直连；
     * 3. 同步返回所有发现到的电脑清单供连接页直接点选配对。
     */
    public static AutoReconnectResult discoverAndAutoReconnectEngines(Context ctx) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new AutoReconnectResult(false, null, null, Collections.emptyList());
        }
        List<DiscoveredEngineHost> discovered = discoverEnginesViaUdp8956(ctx, 1200);
        for (DiscoveredEngineHost d : discovered) {
            ExoHostProfileStore.HostProfile updated = matchAndMergeDiscoveredHost(ctx, d);
            if (updated != null) {
                EngineStatusResult st = fetchEngineStatus(ctx, updated);
                if (st.ok) {
                    return new AutoReconnectResult(true, updated, st, discovered);
                }
            }
        }
        return new AutoReconnectResult(false, null, null, discovered);
    }
}
