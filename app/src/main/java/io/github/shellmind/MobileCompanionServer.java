package io.github.shellmind;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * 反向免防火墙手机端伴侣服务端 (MobileCompanionServer v3.3.0 · 动态 HTTP 端口 + 双向 1 步确认配对 + UDP + mDNS + MCP)：
 * 1. 默认优先绑定 8953，端口占用时自动回退系统可用动态端口 (port 0)，并通过 mDNS/UDP 广播真实端口与 role="mobile-companion"；
 * 2. 提供方向 A「1 步点允许」配对 (/companion/pair/request + /companion/pair/status)、限时限次 6 位码交换 Token (/companion/pair)、
 *    自描述 Manifest (/companion/manifest)、动态 Skill 文档 (/companion/skill.md)、标准 Streamable-HTTP MCP (/mcp) 与后台执行 (/companion/exec)。
 */
public class MobileCompanionServer {

    public static final int DEFAULT_HTTP_PORT = 8953;
    public static final int DEFAULT_DISCOVERY_PORT = 8954;
    public static final long PAIR_REQUEST_TTL_MS = 60_000L;
    public static final int PAIR_REQUEST_MAX_PENDING = 3;
    public static final int PAIR_REQUEST_RATE_LIMIT_PER_MIN = 5;
    public static final long PAIR_REQUEST_RATE_WINDOW_MS = 60_000L;
    private static final int MAX_REQUEST_BODY_BYTES = 2 * 1024 * 1024;
    static final String DISCOVERY_MAGIC = "DSH_EXOSKELETON_DISCOVER";
    static final String DISCOVERY_FIND_HUB = "DSH_EXOSKELETON_FIND_HUB";
    static final String DISCOVERY_SHELLMIND = "SHELLMIND_DISCOVER";

    public static final class IncomingPairRequest {
        public final String requestId;
        public final String pcDeviceId;
        public final String desktopName;
        public final String verifyCode;
        public final String hubUrl;
        public final JSONArray hubUrls;
        public final int lanPort;
        public final String hubToken;
        public final String remoteIp;
        public final long createdAtMs;
        public final long expiresAtMs;
        public final JSONObject bootstrapPayload;
        public final String remoteWebUrl;
        volatile String status; // "pending", "approved", "rejected", "expired"
        volatile String issuedToken;
        volatile boolean approvedPayloadConsumed;

        public IncomingPairRequest(
                String requestId,
                String pcDeviceId,
                String desktopName,
                String verifyCode,
                String hubUrl,
                JSONArray hubUrls,
                int lanPort,
                String hubToken,
                String remoteIp,
                long createdAtMs,
                long expiresAtMs
        ) {
            this(requestId, pcDeviceId, desktopName, verifyCode, hubUrl, hubUrls,
                    lanPort, hubToken, remoteIp, createdAtMs, expiresAtMs, null);
        }

        public IncomingPairRequest(
                String requestId,
                String pcDeviceId,
                String desktopName,
                String verifyCode,
                String hubUrl,
                JSONArray hubUrls,
                int lanPort,
                String hubToken,
                String remoteIp,
                long createdAtMs,
                long expiresAtMs,
                JSONObject bootstrapPayload
        ) {
            this.requestId = requestId;
            this.pcDeviceId = pcDeviceId != null ? pcDeviceId : "";
            this.desktopName = desktopName != null ? desktopName : "";
            this.verifyCode = verifyCode != null ? verifyCode : "";
            this.hubUrl = hubUrl != null ? hubUrl : "";
            this.hubUrls = hubUrls != null ? hubUrls : new JSONArray();
            this.lanPort = lanPort;
            this.hubToken = hubToken != null ? hubToken : "";
            this.remoteIp = remoteIp != null ? remoteIp : "";
            this.createdAtMs = createdAtMs;
            this.expiresAtMs = expiresAtMs;
            this.bootstrapPayload = bootstrapPayload;
            this.remoteWebUrl = extractRemoteWebUrlFromPayload(bootstrapPayload);
            this.status = "pending";
            this.issuedToken = "";
            this.approvedPayloadConsumed = false;
        }
    }

    public interface ConfigBridge {
        String getPairCode();
        String getHubToken();
        void savePairing(String hubUrl, String hubToken, String desktopName);
        String getDeviceId();
        String getDeviceName();
        JSONArray getCapabilities();
        boolean isVirtualDisplayReady();
        JSONObject executeMobileOp(String op, JSONObject params);

        default ConfigManager.PairCodeVerifyResult verifyPairCode(String submittedCode) {
            String saved = getPairCode() != null ? getPairCode().trim() : "";
            String sub = submittedCode != null ? submittedCode.trim() : "";
            boolean match = !saved.isEmpty() && !sub.isEmpty() && constantTimeEquals(saved, sub);
            return new ConfigManager.PairCodeVerifyResult(
                    match,
                    false,
                    false,
                    match ? ConfigManager.PAIR_CODE_MAX_FAILURES : ConfigManager.PAIR_CODE_MAX_FAILURES - 1,
                    match ? "" : "invalid_pairing_code");
        }

        default void onIncomingPairRequest(IncomingPairRequest req) {}

        default void onPairRequestResolved(String requestId, boolean approved) {}

        default JSONArray getCompanionUrls(int activePort) {
            return collectCompanionUrls(activePort);
        }

        default JSONObject getCompanionManifest(int activePort, JSONArray companionUrls) {
            return BgVirtualDisplayManager.buildCompanionManifest(null, activePort, companionUrls);
        }

        default void savePairingWithCandidates(
                String hubUrl, JSONArray hubUrls, int lanPort, String hubToken, String desktopName) {
            String primary = hubUrl;
            if ((primary == null || primary.trim().isEmpty()) && hubUrls != null && hubUrls.length() > 0) {
                primary = hubUrls.optString(0, "").trim();
            }
            savePairing(primary != null ? primary : "", hubToken, desktopName);
        }

        default void applyBootstrapPayload(JSONObject payload) {}

        default void onDesktopProgress(
                String requestId,
                String mobileSessionId,
                String stepText,
                boolean backgroundAppActive,
                String appName
        ) {}

        default void onDesktopProgress(
                String requestId,
                String mobileSessionId,
                String stepText,
                boolean backgroundAppActive,
                String appName,
                String approvalId,
                String approvalSummary,
                String humanReason,
                String riskLevel,
                String stepReached
        ) {
            onDesktopProgress(requestId, mobileSessionId, stepText, backgroundAppActive, appName);
        }

        default void onDesktopAsyncReply(
                String requestId,
                String mobileSessionId,
                boolean ok,
                String reply,
                String model,
                String tier,
                String sessionScope,
                String error
        ) {}

        default void onDesktopAsyncReply(
                String requestId,
                String mobileSessionId,
                boolean ok,
                String reply,
                String model,
                String tier,
                String sessionScope,
                String error,
                String failureKind,
                String stepReached,
                String humanReason,
                String handoffPackage,
                String approvalId
        ) {
            onDesktopAsyncReply(requestId, mobileSessionId, ok, reply, model, tier, sessionScope, error);
        }
    }

    private static final class PendingRequest {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile JSONObject response;
    }

    private static volatile MobileCompanionServer sActiveInstance;
    private static final SecureRandom TOKEN_RNG = new SecureRandom();

    private final int requestedPort;
    private final int requestedDiscoveryPort;
    private final boolean enableDiscovery;
    private final ConfigBridge bridge;
    private final Context appContext;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ConcurrentLinkedQueue<JSONObject> pendingOutbox = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, PendingRequest> pendingAwaiters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, IncomingPairRequest> incomingPairRequests = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<Long>> pairRequestIpHits = new ConcurrentHashMap<>();
    private volatile LongSupplier clock = System::currentTimeMillis;
    private volatile long lastDesktopContactAtMs = 0L;

    private volatile ServerSocket serverSocket;
    private volatile DatagramSocket udpSocket;
    private volatile int actualPort = -1;
    private volatile int actualDiscoveryPort = -1;
    private volatile ExecutorService workerPool;
    private volatile Thread acceptThread;
    private volatile Thread udpThread;
    private volatile NsdManager.RegistrationListener nsdListener;

    public MobileCompanionServer(Context ctx) {
        this(ctx, DEFAULT_HTTP_PORT, true, DEFAULT_DISCOVERY_PORT);
    }

    public MobileCompanionServer(Context ctx, int port, boolean enableDiscovery) {
        this(ctx, port, enableDiscovery, DEFAULT_DISCOVERY_PORT);
    }

    public MobileCompanionServer(Context ctx, int port, boolean enableDiscovery, int discoveryPort) {
        this.appContext = ctx != null ? ctx.getApplicationContext() : null;
        this.requestedPort = Math.max(0, port);
        this.requestedDiscoveryPort = Math.max(0, discoveryPort);
        this.enableDiscovery = enableDiscovery;
        this.bridge = new AndroidConfigBridge(this.appContext);
    }

    public MobileCompanionServer(int port, boolean enableDiscovery, ConfigBridge bridge) {
        this(port, enableDiscovery, DEFAULT_DISCOVERY_PORT, bridge);
    }

    public MobileCompanionServer(int port, boolean enableDiscovery, int discoveryPort, ConfigBridge bridge) {
        if (bridge == null) throw new IllegalArgumentException("bridge must not be null");
        this.appContext = null;
        this.requestedPort = Math.max(0, port);
        this.requestedDiscoveryPort = Math.max(0, discoveryPort);
        this.enableDiscovery = enableDiscovery;
        this.bridge = bridge;
    }

    void setClockForTest(LongSupplier testClock) {
        this.clock = testClock != null ? testClock : System::currentTimeMillis;
    }

    public static synchronized void ensureStarted(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        if (!ConfigManager.isPartEnabled(app, "exo-remote")) return;
        if (ConfigManager.isCleanShieldStealthActive(app)) return;
        if (sActiveInstance != null && sActiveInstance.isAlive()) return;
        MobileCompanionServer srv = new MobileCompanionServer(app, DEFAULT_HTTP_PORT, true);
        try {
            srv.start();
            sActiveInstance = srv;
            SelfDiagnostics.log("COMPANION_SRV", "Companion listener started on :" + srv.getPort());
        } catch (Throwable t) {
            SelfDiagnostics.log("COMPANION_SRV", "Failed to start companion listener: " + t.getMessage());
            srv.stop();
        }
    }

    public static synchronized void stopQuietly() {
        MobileCompanionServer srv = sActiveInstance;
        sActiveInstance = null;
        if (srv != null) {
            srv.stop();
        }
    }

    public static boolean isRunning() {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null && srv.isAlive();
    }

    public static int getActivePort() {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null && srv.isAlive() ? srv.getPort() : -1;
    }

    public static boolean hasRecentDesktopContact(long maxAgeMs) {
        MobileCompanionServer srv = sActiveInstance;
        if (srv == null || !srv.isAlive()) return false;
        long last = srv.lastDesktopContactAtMs;
        if (last <= 0L) return false;
        long now = srv.clock.getAsLong();
        return now >= last && (now - last) <= Math.max(0L, maxAgeMs);
    }

    private void markDesktopContact() {
        lastDesktopContactAtMs = clock.getAsLong();
    }

    public static boolean approveActivePairRequest(String requestId) {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null && srv.approvePairRequest(requestId);
    }

    public static boolean rejectActivePairRequest(String requestId) {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null && srv.rejectPairRequest(requestId);
    }

    public static List<IncomingPairRequest> listActivePendingPairRequests() {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null ? srv.listPendingPairRequests() : Collections.emptyList();
    }

    public static IncomingPairRequest getActivePendingPairRequest(String requestId) {
        MobileCompanionServer srv = sActiveInstance;
        return srv != null ? srv.getPendingPairRequest(requestId) : null;
    }

    public List<IncomingPairRequest> listPendingPairRequests() {
        long now = clock.getAsLong();
        pruneExpiredPairRequests(now);
        List<IncomingPairRequest> out = new ArrayList<>();
        for (IncomingPairRequest r : incomingPairRequests.values()) {
            if ("pending".equals(r.status) && now < r.expiresAtMs) {
                out.add(r);
            }
        }
        return out;
    }

    public IncomingPairRequest getPendingPairRequest(String requestId) {
        String id = safeTrim(requestId);
        if (id.isEmpty()) return null;
        long now = clock.getAsLong();
        IncomingPairRequest r = incomingPairRequests.get(id);
        if (r == null) return null;
        synchronized (r) {
            if ("pending".equals(r.status) && now >= r.expiresAtMs) {
                r.status = "expired";
                return null;
            }
            return "pending".equals(r.status) ? r : null;
        }
    }

    public boolean approvePairRequest(String requestId) {
        String id = safeTrim(requestId);
        if (id.isEmpty()) return false;
        IncomingPairRequest req = incomingPairRequests.get(id);
        if (req == null) return false;
        long now = clock.getAsLong();
        synchronized (req) {
            if (!"pending".equals(req.status)) {
                return false;
            }
            if (now >= req.expiresAtMs) {
                req.status = "expired";
                return false;
            }
            String savedToken = safeTrim(bridge.getHubToken());
            String effectiveToken = !req.hubToken.isEmpty()
                    ? req.hubToken
                    : (!savedToken.isEmpty() ? savedToken : generateHexToken32());
            bridge.savePairingWithCandidates(
                    req.hubUrl, req.hubUrls, req.lanPort, effectiveToken, req.desktopName);
            if (req.bootstrapPayload != null) {
                try {
                    bridge.applyBootstrapPayload(req.bootstrapPayload);
                } catch (Throwable ignored) {}
            }
            req.issuedToken = effectiveToken;
            req.status = "approved";
        }
        try {
            bridge.onPairRequestResolved(id, true);
        } catch (Throwable ignored) {}
        SelfDiagnostics.log("COMPANION", "pair/request approved: requestId=" + id
                + " desktop=" + (req.desktopName.isEmpty() ? "-" : req.desktopName));
        CommandCoordinator.notifyConfigUpdated();
        return true;
    }

    public boolean rejectPairRequest(String requestId) {
        String id = safeTrim(requestId);
        if (id.isEmpty()) return false;
        IncomingPairRequest req = incomingPairRequests.get(id);
        if (req == null) return false;
        long now = clock.getAsLong();
        synchronized (req) {
            if (!"pending".equals(req.status)) {
                return false;
            }
            if (now >= req.expiresAtMs) {
                req.status = "expired";
                return false;
            }
            req.status = "rejected";
        }
        try {
            bridge.onPairRequestResolved(id, false);
        } catch (Throwable ignored) {}
        SelfDiagnostics.log("COMPANION", "pair/request rejected: requestId=" + id);
        return true;
    }

    private void pruneExpiredPairRequests(long now) {
        for (Map.Entry<String, IncomingPairRequest> e : incomingPairRequests.entrySet()) {
            IncomingPairRequest r = e.getValue();
            if (r == null) continue;
            synchronized (r) {
                if ("pending".equals(r.status) && now >= r.expiresAtMs) {
                    r.status = "expired";
                }
            }
            // Drop stale resolved/expired entries after 5 minutes to prevent unbounded memory growth
            if (now - r.createdAtMs > 5L * 60L * 1000L && !"pending".equals(r.status)) {
                incomingPairRequests.remove(e.getKey(), r);
            }
        }
    }

    private boolean allowPairRequestFromIp(String ip, long now) {
        String key = (ip != null && !ip.trim().isEmpty()) ? ip.trim() : "unknown";
        Deque<Long> hits = pairRequestIpHits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (hits) {
            long cutoff = now - PAIR_REQUEST_RATE_WINDOW_MS;
            while (!hits.isEmpty() && hits.peekFirst() <= cutoff) {
                hits.pollFirst();
            }
            if (hits.size() >= PAIR_REQUEST_RATE_LIMIT_PER_MIN) {
                return false;
            }
            hits.addLast(now);
            return true;
        }
    }

    private int countActivePendingPairRequests(long now) {
        pruneExpiredPairRequests(now);
        int count = 0;
        for (IncomingPairRequest r : incomingPairRequests.values()) {
            if (r != null && "pending".equals(r.status) && now < r.expiresAtMs) {
                count++;
            }
        }
        return count;
    }

    private static String generateVerifyCode4() {
        return String.valueOf(1000 + TOKEN_RNG.nextInt(9000));
    }

    public static JSONArray collectCompanionUrls(int port) {
        JSONArray arr = new JSONArray();
        if (port <= 0) return arr;
        Set<String> urls = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address)) continue;
                    String ip = addr.getHostAddress();
                    if (ip != null && !ip.startsWith("127.") && ExoRemoteClient.isLocalOrVirtualLanHost(ip)) {
                        urls.add("http://" + ip + ":" + port);
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (urls.isEmpty()) {
            urls.add("http://127.0.0.1:" + port);
        }
        for (String u : urls) {
            arr.put(u);
        }
        return arr;
    }

    public static JSONObject enqueueReverseCommandAndAwait(JSONObject payload, long timeoutMs) {
        MobileCompanionServer srv = sActiveInstance;
        if (srv == null || !srv.isAlive()) return null;
        return srv.enqueueAndAwaitReverse(payload, timeoutMs);
    }

    public synchronized void start() throws IOException {
        if (running.get()) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        // JVM tests use a ConfigBridge and no discovery. Never expose these mock servers on the LAN.
        InetAddress bindAddress = appContext == null && !enableDiscovery ? InetAddress.getByName("127.0.0.1") : null;
        try {
            ss.bind(new InetSocketAddress(bindAddress, requestedPort));
        } catch (IOException bindErr) {
            if (requestedPort == 0) {
                try { ss.close(); } catch (Throwable ignored) {}
                throw bindErr;
            }
            try { ss.close(); } catch (Throwable ignored) {}
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(bindAddress, 0));
            SelfDiagnostics.log("COMPANION_SRV",
                    "Port :" + requestedPort + " busy, dynamically fell back to :" + ss.getLocalPort());
        }
        this.serverSocket = ss;
        this.actualPort = ss.getLocalPort();
        this.running.set(true);
        sActiveInstance = this;

        this.workerPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "sm_companion_http_worker");
            t.setDaemon(true);
            return t;
        });

        Thread at = new Thread(this::acceptLoop, "sm_companion_http_accept");
        at.setDaemon(true);
        this.acceptThread = at;
        at.start();

        if (enableDiscovery) {
            startUdpDiscovery();
            registerNsdServiceQuietly();
        }
    }

    public synchronized void stop() {
        running.set(false);
        if (sActiveInstance == this) {
            sActiveInstance = null;
        }
        unregisterNsdServiceQuietly();
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Throwable ignored) {}
        try {
            if (udpSocket != null) udpSocket.close();
        } catch (Throwable ignored) {}
        serverSocket = null;
        udpSocket = null;
        actualPort = -1;
        actualDiscoveryPort = -1;

        for (Map.Entry<String, PendingRequest> entry : pendingAwaiters.entrySet()) {
            entry.getValue().latch.countDown();
        }
        pendingAwaiters.clear();
        pendingOutbox.clear();
        incomingPairRequests.clear();
        pairRequestIpHits.clear();

        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
    }

    public boolean isAlive() {
        ServerSocket ss = serverSocket;
        return running.get() && ss != null && !ss.isClosed();
    }

    public int getPort() {
        return actualPort;
    }

    public int getDiscoveryPort() {
        return actualDiscoveryPort;
    }

    int getPendingOutboxSizeForTest() {
        return pendingOutbox.size();
    }

    public JSONObject enqueueAndAwaitReverse(JSONObject payload, long timeoutMs) {
        if (!isAlive() || payload == null) return null;
        String reqId = "rev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long effectiveTimeoutMs = Math.max(100L, timeoutMs);
        long expiresAtMs = clock.getAsLong() + effectiveTimeoutMs;
        PendingRequest pending = new PendingRequest();
        pendingAwaiters.put(reqId, pending);
        JSONObject item = null;
        boolean done = false;
        try {
            item = new JSONObject();
            item.put("reqId", reqId);
            item.put("payload", payload);
            item.put("_expiresAtMs", expiresAtMs);
            pendingOutbox.offer(item);

            done = pending.latch.await(effectiveTimeoutMs, TimeUnit.MILLISECONDS);
            return done ? pending.response : null;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            pendingAwaiters.remove(reqId, pending);
            // 超时或中断退出时彻底清除 pendingOutbox 中的未取走命令，杜绝电脑重连后幽灵重放
            if (!done && item != null) {
                pendingOutbox.remove(item);
            }
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = serverSocket;
            if (ss == null || ss.isClosed()) break;
            try {
                Socket client = ss.accept();
                ExecutorService pool = workerPool;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleClient(client));
                } else {
                    client.close();
                }
            } catch (IOException ioe) {
                if (!running.get()) break;
            }
        }
    }

    private void handleClient(Socket client) {
        try (Socket sock = client) {
            sock.setSoTimeout(10000);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String requestLine = readHeaderLine(in);
            if (requestLine == null || requestLine.trim().isEmpty()) {
                return;
            }
            String[] reqParts = requestLine.trim().split("\\s+");
            if (reqParts.length < 2) {
                writeJsonResponse(out, 400, errorJson("bad_request"));
                return;
            }
            String method = reqParts[0].toUpperCase(Locale.ROOT);
            String rawPath = reqParts[1];
            int qIdx = rawPath.indexOf('?');
            String path = qIdx >= 0 ? rawPath.substring(0, qIdx) : rawPath;
            String queryStr = qIdx >= 0 ? rawPath.substring(qIdx + 1) : "";

            int contentLength = 0;
            boolean chunked = false;
            String authHeader = "";
            String companionTokenHeader = "";
            String acceptHeader = "";
            String line;
            while ((line = readHeaderLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if ("content-length".equals(name)) {
                    try {
                        contentLength = Math.max(0, Integer.parseInt(val));
                    } catch (NumberFormatException ignored) {}
                } else if ("transfer-encoding".equals(name) && val.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                } else if ("authorization".equals(name)) {
                    authHeader = val;
                } else if ("x-companion-token".equals(name)) {
                    companionTokenHeader = val;
                } else if ("accept".equals(name)) {
                    acceptHeader = val;
                }
            }

            byte[] bodyBytes = new byte[0];
            if (chunked) {
                bodyBytes = readChunkedBody(in);
            } else if (contentLength > 0) {
                if (contentLength > MAX_REQUEST_BODY_BYTES) {
                    writeJsonResponse(out, 413, errorJson("payload_too_large"));
                    return;
                }
                bodyBytes = readExactBytes(in, contentLength);
            }

            String resolvedToken = resolveRequestToken(authHeader, companionTokenHeader, queryStr);
            routeRequest(sock.getInetAddress(), method, path, queryStr, resolvedToken, acceptHeader,
                    new String(bodyBytes, StandardCharsets.UTF_8), out);
        } catch (Throwable ignored) {
        }
    }

    private void routeRequest(
            InetAddress remoteAddr,
            String method,
            String path,
            String queryStr,
            String authToken,
            String acceptHeader,
            String bodyStr,
            OutputStream out
    ) throws IOException {
        if ("GET".equals(method) && "/companion/ping".equals(path)) {
            JSONObject resp = new JSONObject();
            try {
                String tok = safeTrim(bridge.getHubToken());
                int port = getPort();
                JSONArray urls = bridge.getCompanionUrls(port);
                JSONObject manifest = bridge.getCompanionManifest(port, urls);
                JSONArray savedRecipes = manifest != null ? manifest.optJSONArray("savedRecipes") : null;
                int recipeCount = savedRecipes != null ? savedRecipes.length() : 0;

                resp.put("ok", true);
                resp.put("service", "shellmind-mobile");
                resp.put("version", BuildConfig.VERSION_NAME);
                resp.put("contractVersion", 2);
                resp.put("port", port);
                if (actualDiscoveryPort > 0) {
                    resp.put("discoveryPort", actualDiscoveryPort);
                }
                resp.put("mcpPath", "/mcp");
                resp.put("skillPath", "/companion/skill.md");
                resp.put("companionUrls", urls);
                resp.put("manifestSummary", "ShellMind (Pocket Exoskeleton) v" + BuildConfig.VERSION_NAME + " offscreen Android virtual display & MCP companion");
                resp.put("savedRecipeCount", recipeCount);
                resp.put("deviceId", safeTrim(bridge.getDeviceId()));
                resp.put("deviceName", safeTrim(bridge.getDeviceName()));
                resp.put("capabilities", bridge.getCapabilities());
                resp.put("virtualDisplayReady", bridge.isVirtualDisplayReady());
                resp.put("paired", !tok.isEmpty());
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("GET".equals(method) && "/companion/manifest".equals(path)) {
            if (!isAuthorized(authToken)) {
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            int port = getPort();
            JSONArray urls = bridge.getCompanionUrls(port);
            JSONObject manifest = bridge.getCompanionManifest(port, urls);
            if (manifest == null) manifest = new JSONObject();
            try {
                if (!manifest.has("ok")) manifest.put("ok", true);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, manifest);
            return;
        }

        if ("GET".equals(method) && "/companion/skill.md".equals(path)) {
            String savedToken = safeTrim(bridge.getHubToken());
            if (!savedToken.isEmpty() && !isAuthorized(authToken)) {
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            int port = getPort();
            JSONArray urls = bridge.getCompanionUrls(port);
            JSONObject manifest = bridge.getCompanionManifest(port, urls);
            String md = buildDynamicSkillMarkdown(port, urls, manifest);
            writeTextResponse(out, 200, "text/markdown; charset=UTF-8", md);
            return;
        }

        if ("/mcp".equals(path)) {
            if (!isAuthorized(authToken)) {
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            if ("GET".equals(method)) {
                if (acceptHeader != null && acceptHeader.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
                    writeMethodNotAllowedResponse(out, "POST");
                    return;
                }
                JSONObject meta = new JSONObject();
                try {
                    meta.put("ok", true);
                    meta.put("protocol", "mcp-streamable-http");
                    meta.put("protocolVersion", "2025-03-26");
                    meta.put("endpoint", "/mcp");
                    meta.put("port", getPort());
                    meta.put("methods", new JSONArray()
                            .put("initialize")
                            .put("notifications/initialized")
                            .put("ping")
                            .put("tools/list")
                            .put("tools/call"));
                    meta.put("serverInfo", new JSONObject()
                            .put("name", "ShellMind")
                            .put("version", BuildConfig.VERSION_NAME));
                } catch (Throwable ignored) {}
                writeJsonResponse(out, 200, meta);
                return;
            }
            if ("POST".equals(method)) {
                handleMcpPost(bodyStr, out);
                return;
            }
            writeMethodNotAllowedResponse(out, "GET, POST");
            return;
        }

        if ("POST".equals(method) && "/companion/pair/request".equals(path)) {
            if (!isLoopbackOrLanAddress(remoteAddr)) {
                SelfDiagnostics.log("COMPANION", "pair/request rejected: non_lan_remote");
                writeJsonResponse(out, 403, errorJson("forbidden_remote_host"));
                return;
            }
            long now = clock.getAsLong();
            String remoteIp = remoteAddr != null && remoteAddr.getHostAddress() != null
                    ? remoteAddr.getHostAddress() : "127.0.0.1";
            if (!allowPairRequestFromIp(remoteIp, now)) {
                SelfDiagnostics.log("COMPANION", "pair/request rate_limited ip=" + remoteIp);
                writeJsonResponse(out, 429, errorJson("rate_limited"));
                return;
            }
            if (countActivePendingPairRequests(now) >= PAIR_REQUEST_MAX_PENDING) {
                SelfDiagnostics.log("COMPANION", "pair/request rejected: too_many_pending_requests");
                writeJsonResponse(out, 429, errorJson("too_many_pending_requests"));
                return;
            }
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String requestId = firstNonEmptyStr(req.optString("requestId", ""), UUID.randomUUID().toString());
            String pcDeviceId = firstNonEmptyStr(req.optString("pcDeviceId", ""), req.optString("deviceId", ""));
            String desktopName = firstNonEmptyStr(
                    req.optString("desktopName", ""),
                    req.optString("clientName", ""),
                    req.optString("hostName", ""),
                    "电脑工作台");
            String verifyCode = safeTrim(req.optString("verifyCode", ""));
            if (verifyCode.isEmpty()) {
                verifyCode = generateVerifyCode4();
            }
            String hubUrl = safeTrim(req.optString("hubUrl",
                    req.optString("apiBase", req.optString("url", ""))));
            JSONArray hubUrls = req.optJSONArray("hubUrls");
            if (hubUrls == null) hubUrls = req.optJSONArray("candidateUrls");
            if (hubUrls == null) hubUrls = req.optJSONArray("urls");
            int lanPort = req.optInt("lanPort", -1);
            if (hubUrl.isEmpty() && (hubUrls == null || hubUrls.length() == 0)
                    && lanPort > 0 && lanPort <= 65535 && ExoRemoteClient.isLocalOrVirtualLanHost(remoteIp)) {
                hubUrl = "http://" + remoteIp + ":" + lanPort + "/api/workbench-v2";
                hubUrls = new JSONArray().put(hubUrl);
            }
            String hubToken = safeTrim(req.optString("hubToken", req.optString("token", "")));
            JSONObject bootstrapPayload = extractBootstrapPayloadFromPairRequest(req);

            IncomingPairRequest pairReq = new IncomingPairRequest(
                    requestId,
                    pcDeviceId,
                    desktopName,
                    verifyCode,
                    hubUrl,
                    hubUrls,
                    lanPort,
                    hubToken,
                    remoteIp,
                    now,
                    now + PAIR_REQUEST_TTL_MS,
                    bootstrapPayload);
            incomingPairRequests.put(requestId, pairReq);
            SelfDiagnostics.log("COMPANION", "pair/request pending: requestId=" + requestId
                    + " desktop=" + desktopName + " code=" + verifyCode);
            try {
                bridge.onIncomingPairRequest(pairReq);
            } catch (Throwable ignored) {}

            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
                resp.put("status", "pending");
                resp.put("requestId", requestId);
                resp.put("verifyCode", verifyCode);
                resp.put("deviceId", safeTrim(bridge.getDeviceId()));
                resp.put("deviceName", safeTrim(bridge.getDeviceName()));
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("GET".equals(method) && "/companion/pair/status".equals(path)) {
            if (!isLoopbackOrLanAddress(remoteAddr)) {
                writeJsonResponse(out, 403, errorJson("forbidden_remote_host"));
                return;
            }
            String requestId = extractQueryParam(queryStr, "requestId");
            if (requestId.isEmpty()) {
                writeJsonResponse(out, 400, errorJson("missing_requestId"));
                return;
            }
            long now = clock.getAsLong();
            IncomingPairRequest pairReq = incomingPairRequests.get(requestId);
            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
                resp.put("requestId", requestId);
                if (pairReq == null) {
                    resp.put("status", "expired");
                } else {
                    synchronized (pairReq) {
                        if ("pending".equals(pairReq.status) && now >= pairReq.expiresAtMs) {
                            pairReq.status = "expired";
                        }
                        if ("pending".equals(pairReq.status)) {
                            resp.put("status", "pending");
                            resp.put("verifyCode", pairReq.verifyCode);
                            resp.put("deviceId", safeTrim(bridge.getDeviceId()));
                            resp.put("deviceName", safeTrim(bridge.getDeviceName()));
                        } else if ("approved".equals(pairReq.status)) {
                            if (pairReq.approvedPayloadConsumed) {
                                resp.put("status", "expired");
                                resp.put("consumed", true);
                            } else {
                                pairReq.approvedPayloadConsumed = true;
                                int activePort = getPort();
                                String issuedTok = !safeTrim(pairReq.issuedToken).isEmpty()
                                        ? safeTrim(pairReq.issuedToken)
                                        : safeTrim(bridge.getHubToken());
                                resp.put("status", "approved");
                                if (!issuedTok.isEmpty()) {
                                    resp.put("token", issuedTok);
                                    resp.put("hubToken", issuedTok);
                                }
                                resp.put("deviceId", safeTrim(bridge.getDeviceId()));
                                resp.put("deviceName", safeTrim(bridge.getDeviceName()));
                                resp.put("companionPort", activePort);
                                resp.put("port", activePort);
                                resp.put("mcpPath", "/mcp");
                                resp.put("skillPath", "/companion/skill.md");
                                resp.put("companionUrls", bridge.getCompanionUrls(activePort));
                            }
                        } else if ("rejected".equals(pairReq.status)) {
                            resp.put("status", "rejected");
                        } else {
                            resp.put("status", "expired");
                        }
                    }
                }
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/companion/pair".equals(path)) {
            if (!isLoopbackOrLanAddress(remoteAddr)) {
                SelfDiagnostics.log("COMPANION", "pair rejected: non_lan_remote");
                writeJsonResponse(out, 403, errorJson("forbidden_remote_host"));
                return;
            }
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                SelfDiagnostics.log("COMPANION", "pair failed: invalid_json");
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String pairingCode = firstNonEmptyStr(
                    req.optString("pairingCode", ""),
                    req.optString("code", ""),
                    req.optString("pairCode", ""));
            String savedToken = safeTrim(bridge.getHubToken());
            boolean bearerMatch = !savedToken.isEmpty() && !authToken.isEmpty()
                    && constantTimeEquals(savedToken, authToken);
            String desktopName = firstNonEmptyStr(
                    req.optString("desktopName", ""),
                    req.optString("clientName", ""));
            if (!bearerMatch) {
                ConfigManager.PairCodeVerifyResult vr = bridge.verifyPairCode(pairingCode);
                if (vr == null || !vr.ok) {
                    String errCode = (vr != null && !vr.error.isEmpty()) ? vr.error : "invalid_pairing_code";
                    SelfDiagnostics.log("COMPANION", "pair failed: " + errCode + " desktop="
                            + (desktopName.isEmpty() ? "-" : desktopName));
                    JSONObject errResp = errorJson(errCode);
                    try {
                        if (vr != null) {
                            errResp.put("expired", vr.expired);
                            errResp.put("rotated", vr.rotated);
                            errResp.put("remainingAttempts", vr.remainingAttempts);
                        }
                    } catch (Throwable ignored) {}
                    writeJsonResponse(out, 403, errResp);
                    return;
                }
            }

            String hubUrl = safeTrim(req.optString("hubUrl",
                    req.optString("apiBase", req.optString("url", ""))));
            JSONArray hubUrls = req.optJSONArray("hubUrls");
            if (hubUrls == null) hubUrls = req.optJSONArray("candidateUrls");
            int lanPort = req.optInt("lanPort", -1);
            String reqToken = safeTrim(req.optString("hubToken", req.optString("token", "")));
            String effectiveToken = !reqToken.isEmpty()
                    ? reqToken
                    : (!savedToken.isEmpty() ? savedToken : generateHexToken32());
            bridge.savePairingWithCandidates(hubUrl, hubUrls, lanPort, effectiveToken, desktopName);
            JSONObject bootstrapPayload = extractBootstrapPayloadFromPairRequest(req);
            if (bootstrapPayload != null) {
                try {
                    bridge.applyBootstrapPayload(bootstrapPayload);
                } catch (Throwable ignored) {}
            }
            SelfDiagnostics.log("COMPANION", "pair ok: desktop="
                    + (desktopName.isEmpty() ? "-" : desktopName)
                    + " url=" + (hubUrl.isEmpty() ? "-" : hubUrl)
                    + " hasBootstrap=" + (bootstrapPayload != null));
            CommandCoordinator.notifyConfigUpdated();

            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
                resp.put("token", effectiveToken);
                resp.put("hubToken", effectiveToken);
                resp.put("bootstrapApplied", bootstrapPayload != null);
                resp.put("port", getPort());
                resp.put("mcpPath", "/mcp");
                resp.put("skillPath", "/companion/skill.md");
                resp.put("deviceId", safeTrim(bridge.getDeviceId()));
                resp.put("deviceName", safeTrim(bridge.getDeviceName()));
                resp.put("capabilities", bridge.getCapabilities());
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/companion/exec".equals(path)) {
            if (!isAuthorized(authToken)) {
                SelfDiagnostics.log("COMPANION", "exec failed: unauthorized");
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                SelfDiagnostics.log("COMPANION", "exec failed: invalid_json");
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String actionId = safeTrim(req.optString("actionId", ""));
            String ticketId = safeTrim(req.optString("ticketId", ""));
            String op = safeTrim(req.optString("op", ""));
            JSONObject params = req.optJSONObject("params");
            if (params == null) params = req.optJSONObject("args");
            if (params == null) params = new JSONObject();

            JSONObject rawRes = executeUnifiedMobileOp(op, params);
            JSONObject res = normalizeCompanionExecResult(rawRes, actionId, ticketId);
            boolean ok = res.optBoolean("ok", !res.has("error"));
            SelfDiagnostics.log("COMPANION", "exec op=" + (op.isEmpty() ? "-" : op)
                    + " ticketId=" + (ticketId.isEmpty() ? "-" : ticketId)
                    + " ok=" + ok);
            writeJsonResponse(out, 200, res);
            return;
        }

        if ("GET".equals(method) && "/companion/outbox".equals(path)) {
            if (!isAuthorized(authToken)) {
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            markDesktopContact();
            long now = clock.getAsLong();
            JSONArray requests = new JSONArray();
            int scanned = 0;
            while (requests.length() < 32 && scanned < 256) {
                JSONObject next = pendingOutbox.poll();
                if (next == null) break;
                scanned++;
                String reqId = safeTrim(next.optString("reqId", ""));
                long expAt = next.optLong("_expiresAtMs", 0L);
                if (reqId.isEmpty() || !pendingAwaiters.containsKey(reqId) || (expAt > 0L && now >= expAt)) {
                    continue;
                }
                JSONObject cleanItem = new JSONObject();
                try {
                    cleanItem.put("reqId", reqId);
                    cleanItem.put("payload", next.opt("payload"));
                } catch (Throwable ignored) {}
                requests.put(cleanItem);
            }
            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
                resp.put("requests", requests);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/companion/inbox".equals(path)) {
            if (!isAuthorized(authToken)) {
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            markDesktopContact();
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String reqId = safeTrim(req.optString("reqId", ""));
            if (reqId.isEmpty()) {
                writeJsonResponse(out, 400, errorJson("missing_reqId"));
                return;
            }
            PendingRequest pending = pendingAwaiters.get(reqId);
            if (pending != null) {
                pending.response = req;
                pending.latch.countDown();
            }
            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/companion/progress".equals(path)) {
            if (!isAuthorized(authToken)) {
                SelfDiagnostics.log("COMPANION", "progress failed: unauthorized");
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                SelfDiagnostics.log("COMPANION", "progress failed: invalid_json");
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String requestId = safeTrim(req.optString("requestId", ""));
            String mobileSessionId = safeTrim(req.optString("mobileSessionId", ""));
            String stepText = safeTrim(req.optString("stepText",
                    req.optString("progressText", req.optString("step", req.optString("message", "")))));
            boolean backgroundAppActive = req.optBoolean("backgroundAppActive", false);
            String appName = safeTrim(req.optString("appName", req.optString("app", "")));
            JSONObject approvalObj = req.optJSONObject("approval");
            String approvalId = firstNonEmptyStr(
                    req.optString("approvalId", ""),
                    approvalObj != null ? approvalObj.optString("approvalId", "") : "",
                    approvalObj != null ? approvalObj.optString("id", "") : "");
            String approvalSummary = firstNonEmptyStr(
                    req.optString("approvalSummary", ""),
                    approvalObj != null ? approvalObj.optString("approvalSummary", "") : "",
                    approvalObj != null ? approvalObj.optString("summary", "") : "",
                    req.optString("summary", ""),
                    req.optString("command", ""),
                    approvalObj != null ? approvalObj.optString("command", "") : "");
            String humanReason = firstNonEmptyStr(
                    req.optString("humanReason", ""),
                    approvalObj != null ? approvalObj.optString("humanReason", "") : "",
                    req.optString("reason", ""),
                    approvalObj != null ? approvalObj.optString("reason", "") : "",
                    approvalSummary,
                    stepText);
            String riskLevel = firstNonEmptyStr(
                    req.optString("riskLevel", ""),
                    approvalObj != null ? approvalObj.optString("riskLevel", "") : "",
                    req.optString("risk", ""),
                    approvalObj != null ? approvalObj.optString("risk", "") : "");
            String stepReached = firstNonEmptyStr(
                    req.optString("stepReached", ""),
                    stepText);

            bridge.onDesktopProgress(
                    requestId, mobileSessionId, stepText, backgroundAppActive, appName,
                    approvalId, approvalSummary, humanReason, riskLevel, stepReached);

            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/companion/reply".equals(path)) {
            if (!isAuthorized(authToken)) {
                SelfDiagnostics.log("COMPANION", "reply failed: unauthorized");
                writeJsonResponse(out, 401, errorJson("unauthorized"));
                return;
            }
            JSONObject req = parseJsonObjectSafe(bodyStr);
            if (req == null) {
                SelfDiagnostics.log("COMPANION", "reply failed: invalid_json");
                writeJsonResponse(out, 400, errorJson("invalid_json"));
                return;
            }
            String requestId = safeTrim(req.optString("requestId", ""));
            String mobileSessionId = safeTrim(req.optString("mobileSessionId", ""));
            boolean ok = req.optBoolean("ok", true);
            String reply = req.optString("reply", "");
            String model = safeTrim(req.optString("model", ""));
            String tier = safeTrim(req.optString("tier", req.optString("effectiveTier", "")));
            String sessionScope = safeTrim(req.optString("sessionScope", ""));
            String error = safeTrim(req.optString("error", ""));
            String failureKind = safeTrim(req.optString("failureKind", ""));
            String stepReached = safeTrim(req.optString("stepReached", ""));
            String humanReason = safeTrim(req.optString("humanReason", ""));
            String handoffPackage = ExoRemoteClient.extractHandoffPackage(appContext, req);
            String approvalId = safeTrim(req.optString("approvalId", ""));

            SelfDiagnostics.log("COMPANION", "reply push requestId="
                    + (requestId.isEmpty() ? "-" : requestId)
                    + " ok=" + ok + " scope=" + (sessionScope.isEmpty() ? "-" : sessionScope));
            bridge.onDesktopAsyncReply(
                    requestId, mobileSessionId, ok, reply, model, tier, sessionScope, error,
                    failureKind, stepReached, humanReason, handoffPackage, approvalId);

            JSONObject resp = new JSONObject();
            try {
                resp.put("ok", true);
                resp.put("delivered", true);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, resp);
            return;
        }

        writeJsonResponse(out, 404, errorJson("not_found"));
    }

    private void handleMcpPost(String bodyStr, OutputStream out) throws IOException {
        JSONObject req = parseJsonObjectSafe(bodyStr);
        if (req == null) {
            writeJsonResponse(out, 400, mcpErrorJson(JSONObject.NULL, -32700, "Parse error"));
            return;
        }
        boolean hasId = req.has("id") && !req.isNull("id");
        Object id = hasId ? req.opt("id") : JSONObject.NULL;
        String method = safeTrim(req.optString("method", ""));
        JSONObject params = req.optJSONObject("params");
        if (params == null) params = new JSONObject();

        if (!hasId || method.startsWith("notifications/")) {
            writeEmptyResponse(out, 202, "Accepted");
            return;
        }

        if ("initialize".equals(method)) {
            String reqProto = safeTrim(params.optString("protocolVersion", ""));
            String proto = "2024-11-05".equals(reqProto) ? "2024-11-05" : "2025-03-26";
            JSONObject result = new JSONObject();
            try {
                result.put("protocolVersion", proto);
                result.put("capabilities", new JSONObject()
                        .put("tools", new JSONObject().put("listChanged", false)));
                result.put("serverInfo", new JSONObject()
                        .put("name", "ShellMind")
                        .put("version", BuildConfig.VERSION_NAME));
                result.put("instructions",
                        "Isolated offscreen Android virtual display MCP server. "
                                + "Pass natural app display names directly to mobile_search or mobile_open. "
                                + "Prefer delegating multi-step UI navigation to an isolated lightweight worker/subagent when supported so only compact summaries and screenshots return to the main context. "
                                + "Call mobile_handoff on login or verification prompts; payment confirmation clicks are physically guarded.");
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, mcpSuccessJson(id, result));
            return;
        }

        if ("ping".equals(method)) {
            writeJsonResponse(out, 200, mcpSuccessJson(id, new JSONObject()));
            return;
        }

        if ("tools/list".equals(method)) {
            JSONObject result = new JSONObject();
            try {
                result.put("tools", buildMcpToolsList());
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, mcpSuccessJson(id, result));
            return;
        }

        if ("tools/call".equals(method)) {
            String toolName = safeTrim(params.optString("name", ""));
            String mappedOp = mapMcpToolToMobileOp(toolName);
            if (mappedOp.isEmpty()) {
                writeJsonResponse(out, 200, mcpErrorJson(id, -32602, "Unknown tool: " + toolName));
                return;
            }
            JSONObject args = params.optJSONObject("arguments");
            if (args == null) args = new JSONObject();

            JSONObject rawRes = executeUnifiedMobileOp(mappedOp, args);
            String imageB64 = extractSingleScreenshotB64(rawRes);
            JSONObject normalized = normalizeCompanionExecResult(rawRes, "", "");
            JSONObject textPayload = stripScreenshotFieldsForMcpText(normalized);

            JSONArray content = new JSONArray();
            try {
                content.put(new JSONObject()
                        .put("type", "text")
                        .put("text", textPayload.toString()));
                if (!imageB64.isEmpty()) {
                    content.put(new JSONObject()
                            .put("type", "image")
                            .put("data", imageB64)
                            .put("mimeType", "image/jpeg"));
                }
            } catch (Throwable ignored) {}

            boolean isErr = !normalized.optBoolean("ok", !normalized.has("error"));
            JSONObject toolResult = new JSONObject();
            try {
                toolResult.put("content", content);
                toolResult.put("isError", isErr);
            } catch (Throwable ignored) {}
            writeJsonResponse(out, 200, mcpSuccessJson(id, toolResult));
            return;
        }

        writeJsonResponse(out, 200, mcpErrorJson(id, -32601, "Method not found: " + method));
    }

    private JSONObject executeUnifiedMobileOp(String rawOpOrToolName, JSONObject params) {
        String cleanOp = safeTrim(rawOpOrToolName);
        String mapped = mapMcpToolToMobileOp(cleanOp);
        String effectiveOp = !mapped.isEmpty() ? mapped : cleanOp;
        JSONObject safeParams = params != null ? params : new JSONObject();
        JSONObject res = "mobile_status".equals(effectiveOp)
                ? buildMobileStatusJson()
                : bridge.executeMobileOp(effectiveOp, safeParams);
        return res != null ? res : errorJson("exec_returned_null");
    }

    static String extractSingleScreenshotB64(JSONObject rawRes) {
        if (rawRes == null) return "";
        String imageB64 = safeTrim(rawRes.optString("imageJpegB64", ""));
        if (imageB64.isEmpty()) imageB64 = safeTrim(rawRes.optString("screenshotJpegB64", ""));
        if (imageB64.isEmpty()) imageB64 = safeTrim(rawRes.optString("jpegBase64", ""));
        return imageB64;
    }

    /**
     * 统一规范化 /companion/exec 与 /mcp 返回体：
     * 消除同一张截图 Base64 在 imageJpegB64 / screenshotJpegB64 / jpegBase64 重复塞 3 份造成的 3 倍体积膨胀，
     * 只保留唯一规范字段 imageJpegB64，并统一 ok / currentApp / actionId / ticketId 结构。
     */
    static JSONObject normalizeCompanionExecResult(JSONObject rawRes, String actionId, String ticketId) {
        JSONObject src = rawRes != null ? rawRes : errorJson("exec_returned_null");
        JSONObject out = new JSONObject();
        try {
            java.util.Iterator<String> keys = src.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("imageJpegB64".equals(k) || "screenshotJpegB64".equals(k) || "jpegBase64".equals(k)) {
                    continue;
                }
                out.put(k, src.opt(k));
            }
            if (!out.has("ok")) {
                out.put("ok", !out.has("error"));
            }
            String imageB64 = extractSingleScreenshotB64(src);
            if (!imageB64.isEmpty()) {
                out.put("imageJpegB64", imageB64);
            }
            if (actionId != null && !actionId.trim().isEmpty()) {
                out.put("actionId", actionId.trim());
            }
            if (ticketId != null && !ticketId.trim().isEmpty()) {
                out.put("ticketId", ticketId.trim());
            }
            String currentApp = out.optString("currentApp",
                    out.optString("packageName", out.optString("pkg", "")));
            if (!currentApp.isEmpty()) {
                out.put("currentApp", currentApp);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static JSONObject stripScreenshotFieldsForMcpText(JSONObject normalized) {
        JSONObject textPayload = new JSONObject();
        if (normalized == null) return textPayload;
        try {
            java.util.Iterator<String> keys = normalized.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("imageJpegB64".equals(k) || "screenshotJpegB64".equals(k) || "jpegBase64".equals(k)) {
                    continue;
                }
                textPayload.put(k, normalized.opt(k));
            }
        } catch (Throwable ignored) {}
        return textPayload;
    }

    private JSONObject buildMobileStatusJson() {
        JSONObject resp = new JSONObject();
        try {
            String tok = safeTrim(bridge.getHubToken());
            int port = getPort();
            JSONArray urls = bridge.getCompanionUrls(port);
            JSONObject manifest = bridge.getCompanionManifest(port, urls);
            JSONArray savedRecipes = manifest != null ? manifest.optJSONArray("savedRecipes") : null;
            int recipeCount = savedRecipes != null ? savedRecipes.length() : 0;
            boolean vdReady = bridge.isVirtualDisplayReady();
            resp.put("ok", true);
            resp.put("service", "shellmind-mobile");
            resp.put("version", BuildConfig.VERSION_NAME);
            resp.put("contractVersion", 2);
            resp.put("port", port);
            resp.put("mcpPath", "/mcp");
            resp.put("companionUrls", urls != null ? urls : new JSONArray());
            resp.put("deviceId", safeTrim(bridge.getDeviceId()));
            resp.put("deviceName", safeTrim(bridge.getDeviceName()));
            resp.put("capabilities", bridge.getCapabilities() != null ? bridge.getCapabilities() : new JSONArray());
            resp.put("virtualDisplayReady", vdReady);
            resp.put("bgDisplayReady", vdReady);
            resp.put("paired", !tok.isEmpty());
            resp.put("savedRecipeCount", recipeCount);
            resp.put("lastDesktopContactMs", lastDesktopContactAtMs);
        } catch (Throwable ignored) {}
        return resp;
    }

    static String mapMcpToolToMobileOp(String toolName) {
        if (toolName == null) return "";
        switch (toolName.trim()) {
            case "mobile_search":
            case "mobile_bg_search":
                return "bg_search";
            case "mobile_open":
            case "mobile_bg_open":
                return "bg_open";
            case "mobile_act":
            case "mobile_bg_act":
            case "mobile_bg_act_batch":
                return "bg_act_batch";
            case "mobile_snapshot":
            case "mobile_bg_snapshot":
                return "bg_snapshot";
            case "mobile_scroll_collect":
            case "mobile_bg_scroll_collect":
                return "bg_scroll_collect";
            case "mobile_recipe":
            case "mobile_bg_recipe":
                return "bg_recipe";
            case "mobile_handoff":
            case "mobile_bg_handoff":
            case "mobile_bg_handoff_human":
                return "bg_handoff_human";
            case "mobile_catalog":
            case "mobile_bg_catalog":
                return "bg_catalog";
            case "mobile_close":
            case "mobile_bg_close":
                return "bg_close";
            case "mobile_status":
            case "mobile_bg_status":
                return "mobile_status";
            default:
                return "";
        }
    }

    private static JSONObject makeMcpTool(
            String name, String description, JSONObject properties, String... required) throws Exception {
        JSONObject schema = new JSONObject()
                .put("type", "object")
                .put("properties", properties != null ? properties : new JSONObject());
        if (required != null && required.length > 0) {
            JSONArray reqArr = new JSONArray();
            for (String r : required) reqArr.put(r);
            schema.put("required", reqArr);
        }
        return new JSONObject()
                .put("name", name)
                .put("description", description)
                .put("inputSchema", schema);
    }

    private static JSONObject prop(String type, String desc) throws Exception {
        return new JSONObject().put("type", type).put("description", desc);
    }

    static JSONArray buildMcpToolsList() {
        JSONArray tools = new JSONArray();
        try {
            tools.put(makeMcpTool(
                    "mobile_search",
                    "Launch an app by natural display name on the isolated offscreen virtual display, dismiss splash popups, and search a query.",
                    new JSONObject()
                            .put("app", prop("string", "Natural app display name or package name"))
                            .put("query", prop("string", "Search keywords"))
                            .put("recipeId", prop("string", "Optional saved recipe id"))
                            .put("includeScreenshot", prop("boolean", "Force attaching latest offscreen JPEG screenshot"))
                            .put("registerPreview", prop("boolean", "Whether to prepare preview screenshot")),
                    "app", "query"));

            tools.put(makeMcpTool(
                    "mobile_open",
                    "Open an app or deep-link URI on the isolated offscreen virtual display without disturbing Display 0.",
                    new JSONObject()
                            .put("app", prop("string", "Natural app display name"))
                            .put("packageName", prop("string", "Optional Android package name"))
                            .put("recipeId", prop("string", "Optional saved recipe id"))
                            .put("uri", prop("string", "Optional deep-link URI"))
                            .put("includeScreenshot", prop("boolean", "Force attaching latest offscreen JPEG screenshot"))
                            .put("registerPreview", prop("boolean", "Whether to prepare preview screenshot"))));

            tools.put(makeMcpTool(
                    "mobile_act",
                    "Execute batched UI actions (click_text, tap_xy, set_text, swipe, back, enter, wait) on the offscreen virtual display.",
                    new JSONObject()
                            .put("steps", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Ordered list of UI steps")
                                    .put("items", new JSONObject().put("type", "object")))
                            .put("app", prop("string", "Optional app display name if auto-boot needed"))
                            .put("packageName", prop("string", "Optional Android package name"))
                            .put("includeScreenshot", prop("boolean", "Force attaching latest offscreen JPEG screenshot"))
                            .put("registerPreview", prop("boolean", "Whether to prepare preview screenshot")),
                    "steps"));

            tools.put(makeMcpTool(
                    "mobile_snapshot",
                    "Capture the current offscreen virtual display UI tree digest and JPEG screenshot.",
                    new JSONObject()
                            .put("includeImage", prop("boolean", "Include JPEG screenshot (defaults to true)"))
                            .put("includeScreenshot", prop("boolean", "Include JPEG screenshot (defaults to true)"))
                            .put("registerPreview", prop("boolean", "Whether caller requests preview image"))
                            .put("previewLabel", prop("string", "Optional label for the captured snapshot"))));

            tools.put(makeMcpTool(
                    "mobile_scroll_collect",
                    "Text-first batch scroll collection on the offscreen virtual display with deduplication and bottom detection (no screenshots by default).",
                    new JSONObject()
                            .put("app", prop("string", "Optional natural app display name"))
                            .put("packageName", prop("string", "Optional Android package name"))
                            .put("query", prop("string", "Optional search keywords before collecting"))
                            .put("maxPages", prop("integer", "Maximum scroll pages to collect (default 5, max 12)"))
                            .put("direction", prop("string", "Scroll direction: down (default) or up"))
                            .put("stopKeywords", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Stop early when any keyword appears")
                                    .put("items", new JSONObject().put("type", "string")))
                            .put("includeScreenshot", prop("boolean", "Attach fallback JPEG screenshot (defaults to false)"))));

            tools.put(makeMcpTool(
                    "mobile_recipe",
                    "List, get, save, or delete device-local app navigation recipes.",
                    new JSONObject()
                            .put("action", new JSONObject()
                                    .put("type", "string")
                                    .put("enum", new JSONArray().put("list").put("get").put("save").put("delete"))
                                    .put("description", "Recipe action"))
                            .put("app", prop("string", "Natural app display name"))
                            .put("packageName", prop("string", "Android package name"))
                            .put("recipeId", prop("string", "Saved recipe id"))
                            .put("recipe", new JSONObject().put("type", "object").put("description", "Recipe payload when action=save")),
                    "action"));

            tools.put(makeMcpTool(
                    "mobile_handoff",
                    "Hand off login, verification, or manual confirmation safely to the phone user.",
                    new JSONObject()
                            .put("app", prop("string", "Natural app display name"))
                            .put("packageName", prop("string", "Android package name"))
                            .put("reason", prop("string", "Short explanation shown to the user"))));

            tools.put(makeMcpTool(
                    "mobile_catalog",
                    "On-demand discovery of saved app recipes and installed launchable apps on the device.",
                    new JSONObject()
                            .put("query", prop("string", "Optional filter text"))
                            .put("limit", prop("integer", "Maximum installed apps to return (default 50)"))));

            tools.put(makeMcpTool(
                    "mobile_close",
                    "Close and release the offscreen virtual display session.",
                    new JSONObject()));

            tools.put(makeMcpTool(
                    "mobile_status",
                    "Inspect paired phone companion status, current dynamically bound port, capabilities, virtual display readiness, and saved recipe count.",
                    new JSONObject()));
        } catch (Throwable ignored) {}
        return tools;
    }

    private static JSONObject mcpSuccessJson(Object id, JSONObject result) {
        JSONObject resp = new JSONObject();
        try {
            resp.put("jsonrpc", "2.0");
            resp.put("id", id != null ? id : JSONObject.NULL);
            resp.put("result", result != null ? result : new JSONObject());
        } catch (Throwable ignored) {}
        return resp;
    }

    private static JSONObject mcpErrorJson(Object id, int code, String message) {
        JSONObject resp = new JSONObject();
        try {
            resp.put("jsonrpc", "2.0");
            resp.put("id", id != null ? id : JSONObject.NULL);
            resp.put("error", new JSONObject()
                    .put("code", code)
                    .put("message", message != null ? message : "error"));
        } catch (Throwable ignored) {}
        return resp;
    }

    static String buildDynamicSkillMarkdown(int activePort, JSONArray companionUrls, JSONObject manifest) {
        String primaryUrl = (companionUrls != null && companionUrls.length() > 0)
                ? companionUrls.optString(0, "http://127.0.0.1:" + activePort)
                : ("http://127.0.0.1:" + Math.max(1, activePort));
        StringBuilder urlList = new StringBuilder();
        if (companionUrls != null && companionUrls.length() > 0) {
            for (int i = 0; i < companionUrls.length(); i++) {
                String u = companionUrls.optString(i, "").trim();
                if (!u.isEmpty()) {
                    urlList.append("- `").append(u).append("`\n");
                }
            }
        } else {
            urlList.append("- `").append(primaryUrl).append("`\n");
        }

        int recipeCount = 0;
        if (manifest != null && manifest.optJSONArray("savedRecipes") != null) {
            recipeCount = manifest.optJSONArray("savedRecipes").length();
        }

        return "---\n"
                + "name: shellmind-mobile\n"
                + "description: Operate the user's paired Android device in an isolated offscreen virtual display via ShellMind's universal MCP and companion HTTP endpoints.\n"
                + "---\n\n"
                + "# ShellMind (Pocket Exoskeleton) Mobile Companion (v" + BuildConfig.VERSION_NAME + ")\n\n"
                + "## Live Endpoints\n"
                + "- Active HTTP Port: `" + activePort + "`\n"
                + "- Streamable HTTP MCP: `" + primaryUrl + "/mcp`\n"
                + "- Dynamic Manifest: `" + primaryUrl + "/companion/manifest`\n"
                + "- Companion Exec RPC: `" + primaryUrl + "/companion/exec`\n"
                + "- Reachable Base URLs:\n"
                + urlList
                + "\n## Authentication\n"
                + "Send the pairing token using any of:\n"
                + "- `Authorization: Bearer <token>`\n"
                + "- `X-Companion-Token: <token>`\n"
                + "- Query parameter `?token=<token>`\n\n"
                + "## MCP Tools\n"
                + "- `mobile_search(app, query, recipeId?, registerPreview?)`: Open any installed app by its natural display name (`app: \"<App Display Name>\"`, `query: \"<Search Terms>\"`), dismiss splash popups, and search offscreen.\n"
                + "- `mobile_open(app?, packageName?, recipeId?, uri?)`: Open an app or deep link on the offscreen virtual display.\n"
                + "- `mobile_act(steps, app?, packageName?)`: Run batched UI actions (`click_text`, `tap_xy`, `set_text`, `swipe`, `back`, `enter`, `wait`).\n"
                + "- `mobile_snapshot(includeImage?, registerPreview?, previewLabel?)`: Capture compact UI digest plus JPEG screenshot.\n"
                + "- `mobile_scroll_collect(app?, packageName?, query?, maxPages?, direction?, stopKeywords?, includeScreenshot?)`: Text-first multi-page scroll collection with deduplication and automatic bottom stop (no screenshots by default).\n"
                + "- `mobile_recipe(action, app?, packageName?, recipeId?, recipe?)`: Manage device-local navigation recipes (`list` / `get` / `save` / `delete`; currently `" + recipeCount + "` saved on device).\n"
                + "- `mobile_handoff(app?, packageName?, reason?)`: Hand off login, verification, or manual confirmation safely to the user.\n"
                + "- `mobile_catalog(query?, limit?)`: On-demand discovery of saved recipes and installed launchable apps.\n"
                + "- `mobile_close()`: Release the offscreen virtual display.\n"
                + "- `mobile_status()`: Inspect paired phone companion status, active bound port, capabilities, and virtual display readiness.\n\n"
                + "## Context Hygiene & Safety Rules\n"
                + "1. Single quick checks can run directly with `mobile_search` or `mobile_snapshot`.\n"
                + "2. Multi-step UI exploration generates large accessibility trees and screenshots; if your host supports isolated lightweight workers or subagents, delegate multi-step phone navigation there and return only compact summaries and key screenshots to the main context.\n"
                + "3. Pass natural display names directly (`app: \"<App Display Name>\"`); call `mobile_catalog` only if an app name fails to resolve.\n"
                + "4. Never attempt to click final payment confirmation buttons (physically blocked by ShellMind); always call `mobile_handoff` on login, verification, or payment steps.\n";
    }

    private boolean isAuthorized(String bearer) {
        String savedToken = safeTrim(bridge.getHubToken());
        if (savedToken.isEmpty()) return false;
        return !bearer.isEmpty() && constantTimeEquals(savedToken, bearer);
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isLoopbackOrLanAddress(InetAddress addr) {
        if (addr == null) return true;
        if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress()) {
            return true;
        }
        String host = addr.getHostAddress();
        return ExoRemoteClient.isLocalOrVirtualLanHost(host);
    }

    private static String firstNonEmptyStr(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static String generateHexToken32() {
        byte[] bytes = new byte[16];
        TOKEN_RNG.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    static boolean shouldRespondToUdpDiscovery(String msg) {
        if (msg == null) return false;
        String trimmed = msg.trim();
        if (trimmed.isEmpty()) return false;
        // 绝不响应手机找电脑的 FIND_HUB / discover_hub 广播，彻底消灭自回声冒充电脑
        if (trimmed.contains(DISCOVERY_FIND_HUB) || trimmed.contains("\"discover_hub\"")) {
            return false;
        }
        if (trimmed.startsWith("{")) {
            try {
                JSONObject j = new JSONObject(trimmed);
                if ("discover_hub".equals(j.optString("op", ""))) {
                    return false;
                }
            } catch (Throwable ignored) {}
        }
        return trimmed.contains(DISCOVERY_MAGIC) || trimmed.contains(DISCOVERY_SHELLMIND);
    }

    JSONObject buildUdpDiscoveryReplyJson() {
        int port = getPort();
        JSONObject reply = new JSONObject();
        try {
            reply.put("service", "dsh-exoskeleton");
            reply.put("role", "mobile-companion");
            reply.put("version", BuildConfig.VERSION_NAME);
            reply.put("contractVersion", 2);
            reply.put("port", port);
            if (actualDiscoveryPort > 0) {
                reply.put("discoveryPort", actualDiscoveryPort);
            }
            reply.put("mcpPath", "/mcp");
            reply.put("skillPath", "/companion/skill.md");
            reply.put("urls", bridge.getCompanionUrls(port));
            reply.put("deviceId", safeTrim(bridge.getDeviceId()));
            reply.put("deviceName", safeTrim(bridge.getDeviceName()));
        } catch (Throwable ignored) {}
        return reply;
    }

    private void startUdpDiscovery() {
        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            try {
                ds.bind(new InetSocketAddress(requestedDiscoveryPort));
            } catch (IOException bindErr) {
                if (requestedDiscoveryPort == 0) {
                    try { ds.close(); } catch (Throwable ignored) {}
                    throw bindErr;
                }
                try { ds.close(); } catch (Throwable ignored) {}
                ds = new DatagramSocket(null);
                ds.setReuseAddress(true);
                ds.bind(new InetSocketAddress(0));
            }
            this.udpSocket = ds;
            this.actualDiscoveryPort = ds.getLocalPort();
            final DatagramSocket activeDs = ds;
            Thread ut = new Thread(() -> {
                byte[] buf = new byte[512];
                while (running.get() && !activeDs.isClosed()) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        activeDs.receive(pkt);
                        String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8).trim();
                        if (shouldRespondToUdpDiscovery(msg)) {
                            JSONObject reply = buildUdpDiscoveryReplyJson();
                            byte[] outBytes = reply.toString().getBytes(StandardCharsets.UTF_8);
                            DatagramPacket respPkt = new DatagramPacket(
                                    outBytes, outBytes.length, pkt.getAddress(), pkt.getPort());
                            activeDs.send(respPkt);
                        }
                    } catch (Throwable ignored) {
                        if (!running.get()) break;
                    }
                }
            }, "sm_companion_udp_discovery");
            ut.setDaemon(true);
            this.udpThread = ut;
            ut.start();
        } catch (Throwable t) {
            SelfDiagnostics.log("COMPANION_SRV", "UDP discovery bind skipped: " + t.getMessage());
        }
    }

    private void registerNsdServiceQuietly() {
        if (appContext == null || actualPort <= 0) return;
        try {
            NsdManager nsd = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("ShellMind-" + safeTrim(bridge.getDeviceId()));
            info.setServiceType("_shellmind._tcp.");
            info.setPort(actualPort);
            NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo si, int errorCode) {}
                @Override public void onUnregistrationFailed(NsdServiceInfo si, int errorCode) {}
                @Override public void onServiceRegistered(NsdServiceInfo si) {}
                @Override public void onServiceUnregistered(NsdServiceInfo si) {}
            };
            this.nsdListener = listener;
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Throwable ignored) {}
    }

    private void unregisterNsdServiceQuietly() {
        if (appContext == null || nsdListener == null) return;
        try {
            NsdManager nsd = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
            if (nsd != null) nsd.unregisterService(nsdListener);
        } catch (Throwable ignored) {
        } finally {
            nsdListener = null;
        }
    }

    private static String resolveRequestToken(String authHeader, String companionHeader, String queryStr) {
        String bearer = extractBearerToken(authHeader);
        if (!bearer.isEmpty()) return bearer;
        String xTok = safeTrim(companionHeader);
        if (!xTok.isEmpty()) return xTok;
        return extractQueryToken(queryStr);
    }

    private static String extractQueryToken(String queryStr) {
        return extractQueryParam(queryStr, "token");
    }

    private static String extractQueryParam(String queryStr, String key) {
        if (queryStr == null || queryStr.isEmpty() || key == null || key.isEmpty()) return "";
        String[] pairs = queryStr.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq).trim();
            if (key.equals(k)) {
                String rawVal = pair.substring(eq + 1);
                try {
                    return URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name()).trim();
                } catch (Throwable ignored) {
                    return rawVal.trim();
                }
            }
        }
        return "";
    }

    private static String extractBearerToken(String authHeader) {
        if (authHeader == null) return "";
        String trimmed = authHeader.trim();
        if (trimmed.length() >= 7 && trimmed.substring(0, 7).equalsIgnoreCase("Bearer ")) {
            return trimmed.substring(7).trim();
        }
        return "";
    }

    private static JSONObject parseJsonObjectSafe(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject errorJson(String err) {
        JSONObject j = new JSONObject();
        try {
            j.put("ok", false);
            j.put("error", err);
        } catch (Throwable ignored) {}
        return j;
    }

    private static String safeTrim(String s) {
        return s != null ? s.trim() : "";
    }

    private static String statusTextFor(int statusCode) {
        switch (statusCode) {
            case 200: return "OK";
            case 202: return "Accepted";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            default: return "Error";
        }
    }

    private static void writeJsonResponse(OutputStream out, int statusCode, JSONObject body) throws IOException {
        byte[] bodyBytes = (body != null ? body.toString() : "{}").getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + statusCode + " " + statusTextFor(statusCode) + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private static void writeTextResponse(
            OutputStream out, int statusCode, String contentType, String text) throws IOException {
        byte[] bodyBytes = (text != null ? text : "").getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + statusCode + " " + statusTextFor(statusCode) + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private static void writeEmptyResponse(OutputStream out, int statusCode, String reason) throws IOException {
        String headers = "HTTP/1.1 " + statusCode + " " + (reason != null ? reason : statusTextFor(statusCode)) + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeMethodNotAllowedResponse(OutputStream out, String allow) throws IOException {
        byte[] bodyBytes = errorJson("method_not_allowed").toString().getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 405 Method Not Allowed\r\n"
                + "Allow: " + allow + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("HTTP header line too long");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] readExactBytes(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        if (off < len) {
            byte[] partial = new byte[off];
            System.arraycopy(buf, 0, partial, 0, off);
            return partial;
        }
        return buf;
    }

    private static byte[] readChunkedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readHeaderLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hex.isEmpty()) continue;
            int chunkSize = Integer.parseInt(hex, 16);
            if (chunkSize <= 0) {
                readHeaderLine(in);
                break;
            }
            if (out.size() + chunkSize > MAX_REQUEST_BODY_BYTES) {
                throw new IOException("Chunked payload too large");
            }
            byte[] chunk = readExactBytes(in, chunkSize);
            out.write(chunk);
            readHeaderLine(in);
        }
        return out.toByteArray();
    }

    /**
     * 从反向配对请求（/companion/pair 或 /companion/pair/request）中提取桌面端下发的
     * bootstrapBundle / remoteWebUrl / remoteChannelUrl / lanUrl / apiToken，确保反向配对不丢远程通道与无线凭据。
     */
    static JSONObject extractBootstrapPayloadFromPairRequest(JSONObject req) {
        if (req == null) return null;
        JSONObject inner = req.optJSONObject("bootstrapBundle");
        JSONObject dataObj = req.optJSONObject("data");
        if (inner == null && dataObj != null) {
            inner = dataObj.optJSONObject("bootstrapBundle");
        }
        String remoteUrl = extractRemoteWebUrlFromPayload(req);
        boolean hasDirectKeys = !safeTrim(req.optString("lanUrl", "")).isEmpty()
                || !safeTrim(req.optString("wirelessUrl", "")).isEmpty()
                || !safeTrim(req.optString("apiToken", "")).isEmpty()
                || !remoteUrl.isEmpty();
        if (inner == null && !hasDirectKeys) {
            return null;
        }
        try {
            JSONObject out = new JSONObject(req.toString());
            if (inner != null && out.optJSONObject("bootstrapBundle") == null) {
                out.put("bootstrapBundle", new JSONObject(inner.toString()));
            }
            if (!remoteUrl.isEmpty() && safeTrim(out.optString("remoteWebUrl", "")).isEmpty()) {
                out.put("remoteWebUrl", remoteUrl);
            }
            return out;
        } catch (Throwable ignored) {
            return req;
        }
    }

    static String extractRemoteWebUrlFromPayload(JSONObject payload) {
        if (payload == null) return "";
        JSONObject bundle = payload.optJSONObject("bootstrapBundle");
        JSONObject dataObj = payload.optJSONObject("data");
        JSONObject dataBundle = dataObj != null ? dataObj.optJSONObject("bootstrapBundle") : null;
        JSONObject[] sources = new JSONObject[]{bundle, dataBundle, dataObj, payload};
        for (JSONObject src : sources) {
            if (src == null) continue;
            String v = firstNonEmptyStr(
                    src.optString("remoteWebUrl", ""),
                    src.optString("remoteChannelUrl", ""),
                    src.optString("remoteUrl", ""));
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    private static final class AndroidConfigBridge implements ConfigBridge {
        private final Context appCtx;

        AndroidConfigBridge(Context appCtx) {
            this.appCtx = appCtx;
        }

        @Override
        public String getPairCode() {
            return appCtx != null ? ConfigManager.getOrCreateHubPairCode(appCtx) : "";
        }

        @Override
        public ConfigManager.PairCodeVerifyResult verifyPairCode(String submittedCode) {
            return appCtx != null
                    ? ConfigManager.verifyCompanionPairCode(appCtx, submittedCode)
                    : new ConfigManager.PairCodeVerifyResult(false, false, false, 0, "missing_context");
        }

        @Override
        public void onIncomingPairRequest(IncomingPairRequest req) {
            if (appCtx != null && req != null) {
                CommandCoordinator.onIncomingDesktopPairRequest(appCtx, req);
            }
        }

        @Override
        public void onPairRequestResolved(String requestId, boolean approved) {
            if (appCtx != null) {
                CommandCoordinator.cancelIncomingPairRequestNotification(appCtx, requestId);
            }
        }

        @Override
        public String getHubToken() {
            return appCtx != null ? ConfigManager.getHubToken(appCtx) : "";
        }

        @Override
        public void savePairing(String hubUrl, String hubToken, String desktopName) {
            savePairingWithCandidates(hubUrl, null, -1, hubToken, desktopName);
        }

        @Override
        public void savePairingWithCandidates(
                String hubUrl, JSONArray hubUrls, int lanPort, String hubToken, String desktopName) {
            if (appCtx == null) return;
            List<String> candidates = new ArrayList<>();
            String cleanPrimary = (hubUrl != null && !hubUrl.trim().isEmpty())
                    ? ExoRemoteClient.normalizeExoBaseUrl(hubUrl)
                    : "";
            if (!cleanPrimary.isEmpty()) {
                candidates.add(cleanPrimary);
            }
            if (hubUrls != null) {
                for (int i = 0; i < hubUrls.length(); i++) {
                    String raw = hubUrls.optString(i, "").trim();
                    if (!raw.isEmpty()) {
                        String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
                        if (!norm.isEmpty()) candidates.add(norm);
                    }
                }
            }
            if (cleanPrimary.isEmpty() && !candidates.isEmpty()) {
                cleanPrimary = candidates.get(0);
            }
            if (!candidates.isEmpty()) {
                ExoRemoteClient.mergeAndSaveCandidateUrls(appCtx, candidates);
            }
            ConfigManager.saveExoPairing(appCtx, cleanPrimary, hubToken, null);
            if (desktopName != null && !desktopName.isEmpty()) {
                ConfigManager.setHubDesktopName(appCtx, desktopName);
            }
            ConfigManager.setHubLastOnlineAt(appCtx, System.currentTimeMillis());
            if (hubToken != null && !hubToken.isEmpty() && !ConfigManager.isCleanShieldStealthActive(appCtx)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(appCtx);
            }
        }

        @Override
        public void applyBootstrapPayload(JSONObject payload) {
            if (appCtx != null && payload != null) {
                ExoRemoteClient.applyBootstrapBundle(appCtx, payload);
            }
        }

        @Override
        public JSONObject getCompanionManifest(int activePort, JSONArray companionUrls) {
            return BgVirtualDisplayManager.buildCompanionManifest(appCtx, activePort, companionUrls);
        }

        @Override
        public String getDeviceId() {
            String name = getDeviceName();
            if (appCtx == null) return "shellmind-android";
            String id = "";
            try {
                id = Settings.Secure.getString(appCtx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignored) {}
            if (id == null || id.trim().isEmpty()) {
                id = "shellmind-" + Math.abs(name.hashCode());
            }
            return id.trim();
        }

        @Override
        public String getDeviceName() {
            String m = Build.MODEL;
            return (m != null && !m.trim().isEmpty()) ? m.trim() : "Android-Phone";
        }

        @Override
        public JSONArray getCapabilities() {
            JSONArray capList = new JSONArray();
            if (PrivilegeExecutor.isShizukuGranted()) capList.put("virtual_display");
            capList.put("a11y_enhanced_web");
            capList.put("app_recipes");
            capList.put("handoff_human");
            capList.put("reverse_companion");
            capList.put("mcp_streamable_http");
            return capList;
        }

        @Override
        public boolean isVirtualDisplayReady() {
            return PrivilegeExecutor.isShizukuGranted();
        }

        @Override
        public JSONObject executeMobileOp(String op, JSONObject params) {
            return BgVirtualDisplayManager.executeMobileOp(appCtx, op, params);
        }

        @Override
        public void onDesktopProgress(
                String requestId,
                String mobileSessionId,
                String stepText,
                boolean backgroundAppActive,
                String appName
        ) {
            onDesktopProgress(
                    requestId, mobileSessionId, stepText, backgroundAppActive, appName,
                    "", "", "", "", "");
        }

        @Override
        public void onDesktopProgress(
                String requestId,
                String mobileSessionId,
                String stepText,
                boolean backgroundAppActive,
                String appName,
                String approvalId,
                String approvalSummary,
                String humanReason,
                String riskLevel,
                String stepReached
        ) {
            if (appCtx != null) {
                CommandCoordinator.onDesktopProgress(
                        appCtx, requestId, mobileSessionId, stepText, backgroundAppActive, appName,
                        approvalId, approvalSummary, humanReason, riskLevel, stepReached);
            }
        }

        @Override
        public void onDesktopAsyncReply(
                String requestId,
                String mobileSessionId,
                boolean ok,
                String reply,
                String model,
                String tier,
                String sessionScope,
                String error
        ) {
            onDesktopAsyncReply(
                    requestId, mobileSessionId, ok, reply, model, tier, sessionScope, error,
                    "", "", "", "", "");
        }

        @Override
        public void onDesktopAsyncReply(
                String requestId,
                String mobileSessionId,
                boolean ok,
                String reply,
                String model,
                String tier,
                String sessionScope,
                String error,
                String failureKind,
                String stepReached,
                String humanReason,
                String handoffPackage,
                String approvalId
        ) {
            if (appCtx != null) {
                CommandCoordinator.onDesktopAsyncReply(
                        appCtx, requestId, mobileSessionId, ok, reply, model, tier, sessionScope, error,
                        failureKind, stepReached, humanReason, handoffPackage, approvalId);
            }
        }
    }
}
