package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * ShellMind 阶段二全双工端到端加密实时流客户端 (ExoE2eeStreamClient)：
 * 1. 纯 Java 17 + JDK/Android 标准库实现 RFC 6455 WebSocket（支持 ws:// 与 wss://，零第三方依赖），
 *    自动将 http:// frp 裸 IP 端口或 https:// 域名转换为 /api/exoskeleton/v1/e2ee/stream；
 * 2. HKDF-SHA256 双向会话密钥派生（c2sKey / s2cKey）+ hello_ok HMAC-SHA256 服务端验签防伪造；
 * 3. 帧级 AES-256-GCM 加密（{ s, iv, ct, tag } + direction|seq|deviceId AAD 绑定）+ 严格单调递增 seq 防乱序重放；
 * 4. Wi-Fi / 5G 切换断线无缝续传：记住 lastAckSeq 并在 hello 中携带 resumeFromSeq，超窗口触发 onResyncRequired；
 * 5. 五类多路复用业务帧：session.mirror / session.delta / decision.sync / relay.command(+秒回 relay.ack 与安全红线 relay.result) / control.ack；
 * 6. 指数退避重连（1s -> 2s -> 5s -> 15s -> 30s）与主动 close() 全量线程/Socket 清理，不影响阶段一 RemoteRelayCommandPoller。
 */
public final class ExoE2eeStreamClient {

    public static final String STREAM_PATH = "/api/exoskeleton/v1/e2ee/stream";
    public static final int PROTOCOL_VERSION = 1;
    public static final int DEFAULT_MAX_FRAME_BYTES = 1024 * 1024; // 1 MB 单帧上限防内存 DoS
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 8_000;
    public static final int DEFAULT_HANDSHAKE_TIMEOUT_MS = 10_000;
    public static final long DEFAULT_PING_INTERVAL_MS = 20_000L;
    public static final long DEFAULT_PONG_TIMEOUT_MS = 12_000L;
    public static final long[] RECONNECT_BACKOFF_MS = { 1_000L, 2_000L, 5_000L, 15_000L, 30_000L };

    public static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    public static final String HKDF_INFO_C2S = "exo-e2ee-stream-c2s-v1";
    public static final String HKDF_INFO_S2C = "exo-e2ee-stream-s2c-v1";
    public static final String DIR_C2S = "c2s";
    public static final String DIR_S2C = "s2c";

    public static final int OPCODE_CONT = 0x0;
    public static final int OPCODE_TEXT = 0x1;
    public static final int OPCODE_BINARY = 0x2;
    public static final int OPCODE_CLOSE = 0x8;
    public static final int OPCODE_PING = 0x9;
    public static final int OPCODE_PONG = 0xA;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static final class Config {
        public final String baseUrl;
        public final String deviceId;
        public final String keyId;
        public final String e2eeKeyB64;
        public final String bearerToken;
        public final String initialSessionId;
        public final int maxFrameBytes;
        public final int connectTimeoutMs;
        public final int handshakeTimeoutMs;
        public final long pingIntervalMs;
        public final long pongTimeoutMs;
        public final boolean autoReconnect;

        public Config(
                String baseUrl,
                String deviceId,
                String keyId,
                String e2eeKeyB64,
                String bearerToken,
                String initialSessionId,
                int maxFrameBytes,
                int connectTimeoutMs,
                int handshakeTimeoutMs,
                long pingIntervalMs,
                long pongTimeoutMs,
                boolean autoReconnect
        ) {
            this.baseUrl = baseUrl != null ? baseUrl.trim() : "";
            this.deviceId = RemoteRelayCommandPoller.sanitizeRelayDeviceId(deviceId);
            this.keyId = keyId != null ? keyId.trim().toLowerCase(Locale.ROOT) : "";
            this.e2eeKeyB64 = e2eeKeyB64 != null ? e2eeKeyB64.trim() : "";
            this.bearerToken = bearerToken != null ? bearerToken.trim() : "";
            this.initialSessionId = initialSessionId != null ? initialSessionId.trim() : "";
            this.maxFrameBytes = maxFrameBytes > 0 ? Math.min(maxFrameBytes, 4 * 1024 * 1024) : DEFAULT_MAX_FRAME_BYTES;
            this.connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : DEFAULT_CONNECT_TIMEOUT_MS;
            this.handshakeTimeoutMs = handshakeTimeoutMs > 0 ? handshakeTimeoutMs : DEFAULT_HANDSHAKE_TIMEOUT_MS;
            this.pingIntervalMs = pingIntervalMs > 0 ? pingIntervalMs : DEFAULT_PING_INTERVAL_MS;
            this.pongTimeoutMs = pongTimeoutMs > 0 ? pongTimeoutMs : DEFAULT_PONG_TIMEOUT_MS;
            this.autoReconnect = autoReconnect;
        }

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private String baseUrl = "";
            private String deviceId = "shellmind-mobile";
            private String keyId = "";
            private String e2eeKeyB64 = "";
            private String bearerToken = "";
            private String initialSessionId = "";
            private int maxFrameBytes = DEFAULT_MAX_FRAME_BYTES;
            private int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
            private int handshakeTimeoutMs = DEFAULT_HANDSHAKE_TIMEOUT_MS;
            private long pingIntervalMs = DEFAULT_PING_INTERVAL_MS;
            private long pongTimeoutMs = DEFAULT_PONG_TIMEOUT_MS;
            private boolean autoReconnect = true;

            public Builder baseUrl(String v) { this.baseUrl = v; return this; }
            public Builder deviceId(String v) { this.deviceId = v; return this; }
            public Builder keyId(String v) { this.keyId = v; return this; }
            public Builder e2eeKeyB64(String v) { this.e2eeKeyB64 = v; return this; }
            public Builder bearerToken(String v) { this.bearerToken = v; return this; }
            public Builder initialSessionId(String v) { this.initialSessionId = v; return this; }
            public Builder maxFrameBytes(int v) { this.maxFrameBytes = v; return this; }
            public Builder connectTimeoutMs(int v) { this.connectTimeoutMs = v; return this; }
            public Builder handshakeTimeoutMs(int v) { this.handshakeTimeoutMs = v; return this; }
            public Builder pingIntervalMs(long v) { this.pingIntervalMs = v; return this; }
            public Builder pongTimeoutMs(long v) { this.pongTimeoutMs = v; return this; }
            public Builder autoReconnect(boolean v) { this.autoReconnect = v; return this; }

            public Config build() {
                return new Config(
                        baseUrl, deviceId, keyId, e2eeKeyB64, bearerToken, initialSessionId,
                        maxFrameBytes, connectTimeoutMs, handshakeTimeoutMs,
                        pingIntervalMs, pongTimeoutMs, autoReconnect);
            }
        }
    }

    public static final class HandshakeInfo {
        public final String sessionId;
        public final int resumedCount;
        public final long latestSeq;
        public final String serverNonceB64;
        public final boolean sessionReset;

        public HandshakeInfo(String sessionId, int resumedCount, long latestSeq, String serverNonceB64) {
            this(sessionId, resumedCount, latestSeq, serverNonceB64, false);
        }

        public HandshakeInfo(
                String sessionId,
                int resumedCount,
                long latestSeq,
                String serverNonceB64,
                boolean sessionReset
        ) {
            this.sessionId = sessionId != null ? sessionId : "";
            this.resumedCount = Math.max(0, resumedCount);
            this.latestSeq = Math.max(0L, latestSeq);
            this.serverNonceB64 = serverNonceB64 != null ? serverNonceB64 : "";
            this.sessionReset = sessionReset;
        }
    }

    public static final class SessionKeys {
        public final byte[] c2sKey;
        public final byte[] s2cKey;

        public SessionKeys(byte[] c2sKey, byte[] s2cKey) {
            this.c2sKey = Arrays.copyOf(c2sKey, c2sKey.length);
            this.s2cKey = Arrays.copyOf(s2cKey, s2cKey.length);
        }
    }

    public static final class WsFrame {
        public final boolean fin;
        public final int opcode;
        public final byte[] payload;

        public WsFrame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload != null ? payload : new byte[0];
        }
    }

    public interface StreamListener {
        default void onConnected(HandshakeInfo info) {}
        default void onDisconnected(String reason, Throwable error) {}
        default void onConnectAttemptFailed(int attempt, String reason, Throwable error) {}
        default void onSecurityError(String code, String message) {}
        default void onResyncRequired(long earliestSeq, long latestSeq, JSONObject rawFrame) {}
        default void onSessionMirror(String sessionId, JSONObject frame) {}
        default void onSessionDelta(String sessionId, JSONObject frame) {}
        default void onSessionSendAck(JSONObject frame) {}
        default void onDecisionSync(JSONObject frame) {}
        default void onDecisionResolveAck(JSONObject frame) {}
        default void onRelayCommand(RemoteRelayCommandPoller.RelayCommand cmd) {}
        default void onControlAck(JSONObject frame) {}
        default void onStreamError(String code, String error, String requestId, JSONObject rawFrame) {}
        default void onUnhandledFrame(String type, JSONObject frame) {}
    }

    public interface NetworkAvailability {
        boolean isNetworkAvailable();
    }

    /**
     * 底层 TCP Socket 连接工厂：默认对局域网目标绕过 TRANSPORT_VPN 直走物理网卡，
     * 同时也支持纯 JVM 单测注入替身验证绕过行为与并发流数量。
     */
    public interface SocketConnector {
        Socket openTcpSocket(String host, int port, int connectTimeoutMs) throws IOException;
    }

    private final Config config;
    private Context reportApp;
    private volatile boolean reportReceiptsEnabled;
    private volatile boolean packageReportStarted;
    private final java.util.concurrent.ConcurrentHashMap<String,Long> sentOpens = new java.util.concurrent.ConcurrentHashMap<>();
    private final StreamListener listener;
    private final RemoteRelayCommandPoller.CommandExecutor relayExecutor;
    private final RemoteRelayCommandPoller.CommandJournalStore journalStore;
    private final NetworkAvailability networkAvailability;
    private final RemoteRelayCommandPoller.Sleeper sleeper;
    private final boolean useInterruptibleLockBackoff;
    private final SocketConnector socketConnector;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicLong lastAckSeq = new AtomicLong(0L);
    private final AtomicLong clientOutSeq = new AtomicLong(0L);
    private final AtomicLong networkWakeSeq = new AtomicLong(0L);
    private final AtomicInteger activeStreamSocketCount = new AtomicInteger(0);
    private final AtomicInteger peakStreamSocketCount = new AtomicInteger(0);

    private final ReentrantLock writeLock = new ReentrantLock();
    private final Object reconnectLock = new Object();

    private volatile String activeSessionId;
    private volatile SessionKeys activeKeys;
    private volatile Socket activeSocket;
    private volatile OutputStream activeOut;
    private volatile Thread loopThread;
    private volatile long lastInboundActivityMs = 0L;
    private volatile long pendingPingSentAtMs = 0L;
    private volatile int consecutiveFailures = 0;
    private volatile String lastSendRejectReason = "";

    private final ExecutorService relayExecPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sm-e2ee-stream-relay-exec");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sm-e2ee-stream-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private volatile ScheduledFuture<?> heartbeatTask;

    public ExoE2eeStreamClient(Config config, StreamListener listener) {
        this(config, listener, (RemoteRelayCommandPoller.CommandExecutor) null, null, null, null, null);
    }

    public ExoE2eeStreamClient(
            Config config,
            StreamListener listener,
            Context androidContext
    ) {
        this(
                config,
                listener,
                androidContext != null
                        ? cmd -> DesktopReports.TYPE.equals(cmd.commandType)
                                ? DesktopReports.receive(androidContext.getApplicationContext(), config.keyId, cmd.payload)
                                : RemoteRelayCommandPoller.dispatchAndroidCommand(androidContext.getApplicationContext(), cmd)
                        : null,
                androidContext != null
                        ? () -> RemoteRelayCommandPoller.isAnyNetworkAvailable(androidContext.getApplicationContext())
                        : () -> true,
                null,
                androidContext != null
                        ? pairedJournal(androidContext.getApplicationContext(),config)
                        : new RemoteRelayCommandPoller.InMemoryCommandJournalStore(),
                null
        );
        this.reportApp = androidContext == null ? null : androidContext.getApplicationContext();
    }

    public ExoE2eeStreamClient(
            Config config,
            StreamListener listener,
            RemoteRelayCommandPoller.CommandExecutor relayExecutor,
            NetworkAvailability networkAvailability,
            RemoteRelayCommandPoller.Sleeper sleeper
    ) {
        this(config, listener, relayExecutor, networkAvailability, sleeper, null, null);
    }

    public ExoE2eeStreamClient(
            Config config,
            StreamListener listener,
            RemoteRelayCommandPoller.CommandExecutor relayExecutor,
            NetworkAvailability networkAvailability,
            RemoteRelayCommandPoller.Sleeper sleeper,
            RemoteRelayCommandPoller.CommandJournalStore journalStore
    ) {
        this(config, listener, relayExecutor, networkAvailability, sleeper, journalStore, null);
    }

    public ExoE2eeStreamClient(
            Config config,
            StreamListener listener,
            RemoteRelayCommandPoller.CommandExecutor relayExecutor,
            NetworkAvailability networkAvailability,
            RemoteRelayCommandPoller.Sleeper sleeper,
            RemoteRelayCommandPoller.CommandJournalStore journalStore,
            SocketConnector socketConnector
    ) {
        if (config == null) throw new IllegalArgumentException("config required");
        if (!ExoE2eeCrypto.isValidKeyBase64(config.e2eeKeyB64)) {
            throw new IllegalArgumentException("invalid_e2ee_key_base64");
        }
        if (!ExoE2eeCrypto.isValidKeyId(config.keyId)) {
            throw new IllegalArgumentException("invalid_key_id");
        }
        this.config = config;
        this.listener = listener != null ? listener : new StreamListener() {};
        this.relayExecutor = relayExecutor;
        this.journalStore = journalStore != null
                ? journalStore
                : new RemoteRelayCommandPoller.InMemoryCommandJournalStore();
        this.networkAvailability = networkAvailability != null ? networkAvailability : () -> true;
        this.useInterruptibleLockBackoff = (sleeper == null);
        this.sleeper = sleeper != null ? sleeper : Thread::sleep;
        this.socketConnector = socketConnector;
        this.activeSessionId = config.initialSessionId;
    }

    // ==================== URL 规范化与纯加密原语（字节级对齐 #82） ====================

    /**
     * 将 http(s):// 或 ws(s):// 引擎/frp 根地址安全转换为标准 WebSocket 实时流地址：
     * - http://47.100.12.34:18957 -> ws://47.100.12.34:18957/api/exoskeleton/v1/e2ee/stream
     * - https://frp.example.org   -> wss://frp.example.org/api/exoskeleton/v1/e2ee/stream
     */
    public static URI resolveWebSocketUri(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("empty_stream_base_url");
        }
        String trimmed = rawBaseUrl.trim();
        String low = trimmed.toLowerCase(Locale.ROOT);
        String normalized;
        if (low.startsWith("ws://") || low.startsWith("wss://")) {
            normalized = trimmed;
        } else {
            String safeHttp = ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(trimmed);
            if (safeHttp.isEmpty()) {
                throw new IllegalArgumentException("invalid_stream_base_url:" + trimmed);
            }
            if (safeHttp.toLowerCase(Locale.ROOT).startsWith("https://")) {
                normalized = "wss://" + safeHttp.substring("https://".length());
            } else if (safeHttp.toLowerCase(Locale.ROOT).startsWith("http://")) {
                normalized = "ws://" + safeHttp.substring("http://".length());
            } else {
                throw new IllegalArgumentException("unsupported_scheme:" + trimmed);
            }
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        URI parsed = URI.create(normalized);
        String scheme = parsed.getScheme() != null ? parsed.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"ws".equals(scheme) && !"wss".equals(scheme)) {
            throw new IllegalArgumentException("invalid_ws_scheme:" + scheme);
        }
        String host = parsed.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new IllegalArgumentException("missing_ws_host");
        }
        String path = parsed.getRawPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            path = STREAM_PATH;
        } else if (!path.endsWith(STREAM_PATH)) {
            path = path + STREAM_PATH;
        }
        String query = parsed.getRawQuery();
        int port = parsed.getPort();
        String hostLiteral = host.contains(":") && !host.startsWith("[") ? ("[" + host + "]") : host;
        StringBuilder sb = new StringBuilder();
        sb.append(scheme).append("://").append(hostLiteral);
        if (port > 0) sb.append(":").append(port);
        sb.append(path);
        if (query != null && !query.isEmpty()) sb.append("?").append(query);
        return URI.create(sb.toString());
    }

    /**
     * 标准 RFC 5869 HKDF-SHA256 实现（纯 javax.crypto.Mac，零外部依赖）。
     */
    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int outLen) throws Exception {
        if (ikm == null || ikm.length == 0) throw new IllegalArgumentException("empty_ikm");
        if (outLen <= 0 || outLen > 255 * 32) throw new IllegalArgumentException("invalid_hkdf_length");
        byte[] actualSalt = (salt != null && salt.length > 0) ? salt : new byte[32];
        byte[] prk = hmacSha256(actualSalt, ikm);
        byte[] infoBytes = info != null ? info : new byte[0];

        ByteArrayOutputStream okm = new ByteArrayOutputStream(outLen);
        byte[] prevT = new byte[0];
        int counter = 1;
        while (okm.size() < outLen) {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            if (prevT.length > 0) mac.update(prevT);
            if (infoBytes.length > 0) mac.update(infoBytes);
            mac.update((byte) counter);
            prevT = mac.doFinal();
            int need = Math.min(prevT.length, outLen - okm.size());
            okm.write(prevT, 0, need);
            counter++;
        }
        return okm.toByteArray();
    }

    public static byte[] hmacSha256(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data != null ? data : new byte[0]);
    }

    /**
     * 按 #82 协议派生双向独立会话密钥（c2sKey 与 s2cKey）：
     * salt = concat(decodeBase64(clientNonceB64), decodeBase64(serverNonceB64))
     */
    public static SessionKeys deriveSessionKeys(
            byte[] e2eeKey32,
            String clientNonceB64,
            String serverNonceB64
    ) throws Exception {
        if (e2eeKey32 == null || e2eeKey32.length != ExoE2eeCrypto.KEY_BYTES) {
            throw new IllegalArgumentException("e2ee_key_must_be_32_bytes");
        }
        byte[] cNonce = ExoE2eeCrypto.decodeBase64(clientNonceB64);
        byte[] sNonce = ExoE2eeCrypto.decodeBase64(serverNonceB64);
        if (cNonce.length < 12 || sNonce.length < 12) {
            throw new SecurityException("e2ee_stream_nonce_too_short");
        }
        byte[] salt = new byte[cNonce.length + sNonce.length];
        System.arraycopy(cNonce, 0, salt, 0, cNonce.length);
        System.arraycopy(sNonce, 0, salt, cNonce.length, sNonce.length);
        byte[] c2sKey = hkdfSha256(e2eeKey32, salt, HKDF_INFO_C2S.getBytes(StandardCharsets.UTF_8), 32);
        byte[] s2cKey = hkdfSha256(e2eeKey32, salt, HKDF_INFO_S2C.getBytes(StandardCharsets.UTF_8), 32);
        return new SessionKeys(c2sKey, s2cKey);
    }

    /**
     * 计算客户端握手鉴权标签（对齐电脑端 #88 防伪造踢线机制）：
     * Base64(HMAC-SHA256(e2eeKey, "hello|" + clientNonceB64 + "|" + deviceId))
     */
    public static String computeClientHelloAuthTagB64(
            byte[] e2eeKey32,
            String clientNonceB64,
            String deviceId
    ) throws Exception {
        if (e2eeKey32 == null || e2eeKey32.length != ExoE2eeCrypto.KEY_BYTES) {
            throw new IllegalArgumentException("e2ee_key_must_be_32_bytes");
        }
        String msg = "hello|" + safeTrim(clientNonceB64) + "|" + safeTrim(deviceId);
        byte[] tag = hmacSha256(e2eeKey32, msg.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(tag);
    }

    /**
     * 计算服务端 hello_ok 鉴权标签：HMAC-SHA256(s2cKey, "hello_ok|" + clientNonceB64 + "|" + serverNonceB64 + "|" + deviceId)
     */
    public static String computeServerHelloAuthTagB64(
            byte[] s2cKey,
            String clientNonceB64,
            String serverNonceB64,
            String deviceId
    ) throws Exception {
        String msg = "hello_ok|" + safeTrim(clientNonceB64) + "|" + safeTrim(serverNonceB64) + "|" + safeTrim(deviceId);
        byte[] tag = hmacSha256(s2cKey, msg.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(tag);
    }

    public static byte[] buildFrameAad(String direction, long seq, String deviceId) {
        String aad = safeTrim(direction) + "|" + seq + "|" + safeTrim(deviceId);
        return aad.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 加密单条业务帧为标准信封：{ s, iv, ct, tag }。
     */
    public static JSONObject encryptStreamEnvelope(
            byte[] key32,
            String direction,
            long seq,
            String deviceId,
            JSONObject payloadObj,
            byte[] iv12Override
    ) throws Exception {
        byte[] plaintext = (payloadObj != null ? payloadObj : new JSONObject())
                .toString().getBytes(StandardCharsets.UTF_8);
        return encryptStreamRawBytes(key32, direction, seq, deviceId, plaintext, iv12Override);
    }

    /**
     * 对已序列化 UTF-8 明文字节加密为标准信封（供跨端 Node.js 逐字节确定性向量对拍）。
     */
    public static JSONObject encryptStreamRawBytes(
            byte[] key32,
            String direction,
            long seq,
            String deviceId,
            byte[] plaintextBytes,
            byte[] iv12Override
    ) throws Exception {
        if (seq <= 0L) throw new IllegalArgumentException("seq_must_be_positive");
        byte[] iv12 = iv12Override != null ? iv12Override : ExoE2eeCrypto.generateRandomIv12();
        if (iv12.length != ExoE2eeCrypto.IV_BYTES) {
            throw new IllegalArgumentException("iv_must_be_12_bytes");
        }
        byte[] aad = buildFrameAad(direction, seq, deviceId);
        byte[] plaintext = plaintextBytes != null ? plaintextBytes : new byte[0];

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(128, iv12));
        cipher.updateAAD(aad);
        byte[] combined = cipher.doFinal(plaintext);
        int tagLen = 16;
        int ctLen = combined.length - tagLen;
        byte[] ctBytes = Arrays.copyOfRange(combined, 0, ctLen);
        byte[] tagBytes = Arrays.copyOfRange(combined, ctLen, combined.length);

        JSONObject env = new JSONObject();
        env.put("s", seq);
        env.put("iv", Base64.getEncoder().encodeToString(iv12));
        env.put("ct", Base64.getEncoder().encodeToString(ctBytes));
        env.put("tag", Base64.getEncoder().encodeToString(tagBytes));
        return env;
    }

    /**
     * 解密并校验单条加密业务帧信封（强验 AES-GCM AuthTag 与 direction|seq|deviceId AAD）。
     */
    public static JSONObject decryptStreamEnvelope(
            byte[] key32,
            String direction,
            String deviceId,
            JSONObject envelope
    ) throws Exception {
        if (envelope == null) throw new SecurityException("e2ee_stream_empty_envelope");
        long seq = envelope.optLong("s", -1L);
        String ivB64 = envelope.optString("iv", "").trim();
        String ctB64 = envelope.optString("ct", "").trim();
        String tagB64 = envelope.optString("tag", "").trim();
        if (seq <= 0L || ivB64.isEmpty() || tagB64.isEmpty()) {
            throw new SecurityException("e2ee_stream_malformed_envelope");
        }
        byte[] iv12 = ExoE2eeCrypto.decodeBase64(ivB64);
        byte[] ctBytes = ctB64.isEmpty() ? new byte[0] : ExoE2eeCrypto.decodeBase64(ctB64);
        byte[] tagBytes = ExoE2eeCrypto.decodeBase64(tagB64);
        if (iv12.length != ExoE2eeCrypto.IV_BYTES || tagBytes.length != 16) {
            throw new SecurityException("e2ee_stream_invalid_iv_or_tag_length");
        }
        byte[] combined = new byte[ctBytes.length + tagBytes.length];
        System.arraycopy(ctBytes, 0, combined, 0, ctBytes.length);
        System.arraycopy(tagBytes, 0, combined, ctBytes.length, tagBytes.length);

        byte[] aad = buildFrameAad(direction, seq, deviceId);
        byte[] ptBytes;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(128, iv12));
            cipher.updateAAD(aad);
            ptBytes = cipher.doFinal(combined);
        } catch (Exception ex) {
            throw new SecurityException("e2ee_stream_decrypt_failed", ex);
        }
        return new JSONObject(new String(ptBytes, StandardCharsets.UTF_8));
    }

    public static String computeWebSocketAccept(String secWebSocketKey) throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] digest = sha1.digest((secWebSocketKey + WS_GUID).getBytes(StandardCharsets.US_ASCII));
        return Base64.getEncoder().encodeToString(digest);
    }

    public static long computeReconnectBackoffMs(int failureStreak) {
        if (failureStreak <= 0) return RECONNECT_BACKOFF_MS[0];
        int idx = Math.min(failureStreak - 1, RECONNECT_BACKOFF_MS.length - 1);
        return RECONNECT_BACKOFF_MS[idx];
    }

    // ==================== 生命周期控制 ====================

    public void start() {
        if (closed.get()) throw new IllegalStateException("stream_client_already_closed");
        if (!started.compareAndSet(false, true)) return;
        Thread t = new Thread(this::connectionLoop, "sm-e2ee-stream-io");
        t.setDaemon(true);
        loopThread = t;
        t.start();
    }

    public boolean isConnected() {
        return connected.get() && !closed.get();
    }

    public boolean isClosed() {
        return closed.get();
    }

    public long getLastAckSeq() {
        return lastAckSeq.get();
    }

    public void setLastAckSeqForResume(long seq) {
        lastAckSeq.set(Math.max(0L, seq));
    }

    public String getActiveSessionId() {
        return activeSessionId != null ? activeSessionId : "";
    }

    /**
     * 网络切换（如 Wi-Fi 切 5G，即便公网 URL 未变）时立即递增唤醒序号并唤醒退避等待，
     * 打破最长 30 秒退避、零延迟单流重连并携带 lastAckSeq 无缝补帧。
     */
    public void notifyNetworkChanged() {
        if (closed.get()) return;
        synchronized (reconnectLock) {
            networkWakeSeq.incrementAndGet();
            consecutiveFailures = 0;
            reconnectLock.notifyAll();
        }
        closeActiveSocketQuietly(false);
    }

    public int getActiveStreamSocketCount() {
        return activeStreamSocketCount.get();
    }

    public int getPeakStreamSocketCount() {
        return peakStreamSocketCount.get();
    }

    public long getNetworkWakeSeq() {
        return networkWakeSeq.get();
    }

    public String getLastSendRejectReason() {
        return lastSendRejectReason != null ? lastSendRejectReason : "";
    }

    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        connected.set(false);
        stopHeartbeat();
        closeActiveSocketQuietly(true);
        synchronized (reconnectLock) {
            reconnectLock.notifyAll();
        }
        Thread t = loopThread;
        loopThread = null;
        if (t != null) {
            try { t.interrupt(); } catch (Throwable ignored) {}
        }
        try { heartbeatScheduler.shutdownNow(); } catch (Throwable ignored) {}
        try { relayExecPool.shutdownNow(); } catch (Throwable ignored) {}
    }

    // ==================== 5 类业务出站发送 API ====================

    public boolean sendSessionAttach(String sessionId, int tailLimit) {
        return sendSessionAttach("", "", sessionId, "", tailLimit);
    }

    public boolean sendSessionAttach(
            String requestId,
            String hostId,
            String sessionId,
            String workspaceDir,
            int tailLimit
    ) {
        JSONObject frame = new JSONObject();
        try {
            frame.put("type", "session.attach");
            if (!safeTrim(requestId).isEmpty()) frame.put("requestId", safeTrim(requestId));
            if (!safeTrim(hostId).isEmpty()) frame.put("hostId", safeTrim(hostId));
            frame.put("sessionId", safeTrim(sessionId));
            if (!safeTrim(workspaceDir).isEmpty()) frame.put("workspaceDir", safeTrim(workspaceDir));
            if (tailLimit > 0) frame.put("tailLimit", tailLimit);
        } catch (Throwable ignored) {}
        // The handshake identifier is only for resuming this transport.
        return sendEncryptedFrame(frame);
    }

    public boolean sendSessionMessage(String sessionId, String text, JSONArray attachments) {
        return sendSessionMessage("", "", sessionId, "", text, "text", attachments);
    }

    public boolean sendSessionMessage(
            String requestId,
            String hostId,
            String sessionId,
            String workspaceDir,
            String text,
            String inputMode,
            JSONArray attachments
    ) {
        JSONObject frame = new JSONObject();
        try {
            frame.put("type", "session.send");
            if (!safeTrim(requestId).isEmpty()) frame.put("requestId", safeTrim(requestId));
            if (!safeTrim(hostId).isEmpty()) frame.put("hostId", safeTrim(hostId));
            String sid = safeTrim(sessionId);
            // Empty values deliberately clear any previously attached target.
            frame.put("sessionId", sid);
            frame.put("workspaceDir", safeTrim(workspaceDir));
            if (!sid.isEmpty()) {
                frame.put("mode", "existing");
                frame.put("autoActivateIdle", true);
            }
            frame.put("text", text != null ? text : "");
            if ("voice".equalsIgnoreCase(safeTrim(inputMode))) {
                frame.put("inputMode", "voice");
            } else {
                frame.put("inputMode", "text");
            }
            if (attachments != null && attachments.length() > 0) {
                frame.put("attachments", attachments);
            }
        } catch (Throwable ignored) {}
        return sendEncryptedFrame(frame);
    }

    public boolean sendDecisionResolve(String questionId, String choice, String note) {
        return sendDecisionResolve("", questionId, choice, note, "", false);
    }

    public boolean sendDecisionResolve(
            String requestId,
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            boolean override
    ) {
        return sendDecisionResolve(requestId, questionId, choice, note, workspaceDir, override, "");
    }

    public boolean sendDecisionResolve(
            String requestId,
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            boolean override,
            String seenArtifactVersion
    ) {
        JSONObject frame = new JSONObject();
        try {
            frame.put("type", "decision.resolve");
            if (!safeTrim(requestId).isEmpty()) frame.put("requestId", safeTrim(requestId));
            frame.put("questionId", safeTrim(questionId));
            frame.put("choice", safeTrim(choice));
            if (note != null && !note.trim().isEmpty()) {
                frame.put("note", note.trim());
            }
            if (!safeTrim(workspaceDir).isEmpty()) {
                frame.put("workspaceDir", safeTrim(workspaceDir));
            }
            if (override) {
                frame.put("override", true);
            }
            if (!safeTrim(seenArtifactVersion).isEmpty()) {
                frame.put("seenArtifactVersion", safeTrim(seenArtifactVersion));
                frame.put("artifactVersion", safeTrim(seenArtifactVersion));
            }
        } catch (Throwable ignored) {}
        return sendEncryptedFrame(frame);
    }

    public boolean sendRelayAck(String commandId) {
        JSONObject frame = new JSONObject();
        try {
            frame.put("type", "relay.ack");
            frame.put("deviceId", config.deviceId);
            frame.put("commandId", safeTrim(commandId));
            frame.put("receivedAt", System.currentTimeMillis());
        } catch (Throwable ignored) {}
        return sendEncryptedFrame(frame);
    }

    public boolean sendRelayResult(String commandId, RemoteRelayCommandPoller.ExecutionOutcome outcome) {
        JSONObject frame = RemoteRelayCommandPoller.buildResultRequestBody(config.deviceId, commandId, outcome);
        try {
            frame.put("type", "relay.result");
        } catch (Throwable ignored) {}
        return sendEncryptedFrame(frame);
    }

    public boolean sendControlAction(String action, JSONObject payload) {
        return sendControlAction("", action, payload);
    }

    public boolean sendControlAction(String requestId, String action, JSONObject payload) {
        JSONObject frame = new JSONObject();
        try {
            frame.put("type", "control.action");
            if (!safeTrim(requestId).isEmpty()) frame.put("requestId", safeTrim(requestId));
            frame.put("action", safeTrim(action));
            if (payload != null) frame.put("payload", payload);
        } catch (Throwable ignored) {}
        return sendEncryptedFrame(frame);
    }

    /**
     * 线程安全加密发送任意业务 JSON 帧（单调递增 seq + AES-256-GCM + RFC 6455 掩码发送）。
     */
    public boolean sendEncryptedFrame(JSONObject businessFrame) {
        return sendOnConnection(businessFrame, null);
    }

    private boolean sendOnConnection(JSONObject businessFrame, SessionKeys expected) {
        if (!isConnected() || businessFrame == null) return false;
        byte[] plaintextBytes = businessFrame.toString().getBytes(StandardCharsets.UTF_8);
        if (plaintextBytes.length > config.maxFrameBytes) {
            lastSendRejectReason = "outbound_frame_exceeds_max_bytes:" + plaintextBytes.length;
            ExoRemoteClient.logWarn("E2eeStream", "sendOnConnection:oversized_plaintext",
                    new IOException(lastSendRejectReason + " > " + config.maxFrameBytes));
            return false;
        }
        boolean shouldCloseAfterUnlock = false;
        writeLock.lock();
        try {
            final SessionKeys session = activeKeys;
            final OutputStream output = activeOut;
            if (!connected.get() || output == null || session == null
                    || (expected != null && expected != session)) {
                return false;
            }
            long candidateSeq = clientOutSeq.get() + 1L;
            byte[] wireBytes;
            try {
                JSONObject env = encryptStreamRawBytes(
                        session.c2sKey, DIR_C2S, candidateSeq, config.deviceId, plaintextBytes, null);
                wireBytes = env.toString().getBytes(StandardCharsets.UTF_8);
            } catch (Throwable encryptErr) {
                lastSendRejectReason = "outbound_frame_encrypt_error:" + encryptErr.getClass().getSimpleName();
                ExoRemoteClient.logWarn("E2eeStream", "sendOnConnection:encrypt", encryptErr);
                return false;
            }
            // 超限帧仅返回 false 并记录原因，绝不递增 clientOutSeq，也绝不掐断健康的 WebSocket 连接！
            if (wireBytes.length > config.maxFrameBytes) {
                lastSendRejectReason = "outbound_frame_exceeds_max_bytes:" + wireBytes.length;
                ExoRemoteClient.logWarn("E2eeStream", "sendOnConnection:oversized_wire",
                        new IOException(lastSendRejectReason + " > " + config.maxFrameBytes));
                return false;
            }
            try {
                clientOutSeq.set(candidateSeq);
                writeWsFrame(output, OPCODE_TEXT, wireBytes, true);
                lastSendRejectReason = "";
                return true;
            } catch (Throwable ioErr) {
                lastSendRejectReason = "outbound_frame_write_error:" + ioErr.getClass().getSimpleName();
                if (activeKeys == session && activeOut == output) {
                    shouldCloseAfterUnlock = true;
                }
                return false;
            }
        } finally {
            writeLock.unlock();
            if (shouldCloseAfterUnlock) {
                closeActiveSocketQuietly(false);
            }
        }
    }

    // ==================== 内部连接循环、握手与读帧引擎 ====================

    private void connectionLoop() {
        while (!closed.get() && !Thread.currentThread().isInterrupted()) {
            if (!networkAvailability.isNetworkAvailable()) {
                synchronized (reconnectLock) {
                    while (!closed.get() && !networkAvailability.isNetworkAvailable()) {
                        try {
                            reconnectLock.wait(30_000L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                if (closed.get()) break;
            }

            final long attemptWakeSeq = networkWakeSeq.get();
            boolean securityFatal = false;
            String disconnectReason = "connection_closed";
            Throwable disconnectErr = null;
            Socket sock = null;
            boolean countedSocket = false;

            try {
                URI wsUri = resolveWebSocketUri(config.baseUrl);
                sock = openSocket(wsUri);
                countedSocket = true;
                int nowActive = activeStreamSocketCount.incrementAndGet();
                peakStreamSocketCount.accumulateAndGet(nowActive, Math::max);
                activeSocket = sock;
                sock.setSoTimeout(config.handshakeTimeoutMs);

                BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 16 * 1024);
                OutputStream out = sock.getOutputStream();
                writeLock.lock();
                try {
                    activeOut = out;
                } finally {
                    writeLock.unlock();
                }

                // 1. RFC 6455 HTTP 101 升级握手
                performWebSocketUpgrade(wsUri, in, out);

                // 2. 应用层 hello / hello_ok + HKDF 密钥派生 + HMAC-SHA256 服务端验签
                HandshakeInfo hs = performE2eeHelloHandshake(in, out);

                // 3. 握手成功进入全双工加密态
                sock.setSoTimeout(0);
                consecutiveFailures = 0;
                lastInboundActivityMs = System.currentTimeMillis();
                pendingPingSentAtMs = 0L;
                connected.set(true);
                startHeartbeat();
                safeCallback(() -> listener.onConnected(hs));
                // Only after hello_ok and key verification. Older hubs can ignore this encrypted extension.
                if (reportApp != null) sendEncryptedFrame(DesktopReports.capabilities().put("packageReceipt",true));

                // 3.5 重连后异步补发持久化账本中上次断链尚未确认的 relay.result
                if (relayExecutor != null && !closed.get()) {
                    relayExecPool.execute(() -> {
                        if (closed.get() || !isConnected()) return;
                        RemoteRelayCommandPoller.flushPendingReportsWithSender(
                                config.deviceId,
                                journalStore,
                                (devId, cmdId, outcome) -> sendRelayResult(cmdId, outcome));
                    });
                }

                // 4. 持续读取并解密业务帧（严格 seq 单调递增）
                readEncryptedFramesLoop(in, out);
                disconnectReason = closed.get() ? "closed_by_client" : "eof";
            } catch (SecurityException se) {
                securityFatal = true;
                disconnectReason = se.getMessage() != null ? se.getMessage() : "security_error";
                disconnectErr = se;
                String finalReason = disconnectReason;
                safeCallback(() -> listener.onSecurityError(finalReason, finalReason));
            } catch (Throwable t) {
                disconnectReason = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                disconnectErr = t;
            } finally {
                boolean wasConnected = connected.getAndSet(false);
                reportReceiptsEnabled = false;
                packageReportStarted = false;
                sentOpens.clear();
                stopHeartbeat();
                // 先在锁外关闭底层 Socket，立刻打断可能阻塞在 out.write 中的线程，避免与 writeLock 死锁
                closeSocketQuietly(sock);
                writeLock.lock();
                try {
                    activeKeys = null;
                    activeOut = null;
                    if (activeSocket == sock) activeSocket = null;
                } finally {
                    writeLock.unlock();
                }
                if (countedSocket) {
                    activeStreamSocketCount.decrementAndGet();
                }
                if (wasConnected || !config.autoReconnect || securityFatal) {
                    String r = disconnectReason;
                    Throwable e = disconnectErr;
                    safeCallback(() -> listener.onDisconnected(r, e));
                } else {
                    int attemptNum = consecutiveFailures + 1;
                    String r = disconnectReason;
                    Throwable e = disconnectErr;
                    safeCallback(() -> listener.onConnectAttemptFailed(attemptNum, r, e));
                }
            }

            if (closed.get() || !config.autoReconnect) {
                break;
            }
            // 安全验签失败或重放攻击：严禁盲目死循环秒重连，若服务端伪造身份则至少按长退避或停止
            if (securityFatal && disconnectReason.contains("invalid_server_auth_tag")) {
                break;
            }

            // 若本轮期间已经收到切网通知，立即零延迟重连，绝不进入退避睡眠！
            if (networkWakeSeq.get() != attemptWakeSeq) {
                consecutiveFailures = 0;
                continue;
            }

            consecutiveFailures++;
            boolean upgradeUnsupported = isUpgradeUnsupportedReason(disconnectReason);
            long delayMs = upgradeUnsupported
                    ? RECONNECT_BACKOFF_MS[RECONNECT_BACKOFF_MS.length - 1]
                    : computeReconnectBackoffMs(consecutiveFailures);
            try {
                waitForReconnectBackoff(delayMs, attemptWakeSeq);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void waitForReconnectBackoff(long delayMs, long attemptWakeSeq) throws InterruptedException {
        if (delayMs <= 0L) return;
        if (!useInterruptibleLockBackoff) {
            if (networkWakeSeq.get() != attemptWakeSeq) return;
            sleeper.sleep(delayMs);
            return;
        }
        long deadline = System.currentTimeMillis() + delayMs;
        synchronized (reconnectLock) {
            while (!closed.get() && networkWakeSeq.get() == attemptWakeSeq) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) break;
                reconnectLock.wait(remaining);
            }
        }
    }

    private Socket openSocket(URI wsUri) throws IOException {
        boolean isWss = "wss".equalsIgnoreCase(wsUri.getScheme());
        String host = wsUri.getHost();
        int port = wsUri.getPort() > 0 ? wsUri.getPort() : (isWss ? 443 : 80);

        Socket raw;
        if (socketConnector != null) {
            raw = socketConnector.openTcpSocket(host, port, config.connectTimeoutMs);
        } else {
            raw = ExoRemoteClient.openLanAwareRawSocket(reportApp, host, port, config.connectTimeoutMs);
        }
        raw.setTcpNoDelay(true);
        raw.setSoTimeout(config.handshakeTimeoutMs);
        if (!isWss) {
            return raw;
        }
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
        try {
            SSLParameters params = ssl.getSSLParameters();
            if (params != null) {
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
            }
            ssl.setTcpNoDelay(true);
            // WSS TLS 握手前强制设置读超时，彻底消除网络黑洞下 startHandshake 无限挂死
            ssl.setSoTimeout(config.handshakeTimeoutMs);
            ssl.startHandshake();
            return ssl;
        } catch (IOException ioe) {
            closeSocketQuietly(ssl);
            throw ioe;
        } catch (Throwable t) {
            closeSocketQuietly(ssl);
            throw new IOException("wss_handshake_failed", t);
        }
    }

    private void performWebSocketUpgrade(URI wsUri, BufferedInputStream in, OutputStream out) throws Exception {
        byte[] keyRaw = new byte[16];
        SECURE_RANDOM.nextBytes(keyRaw);
        String wsKey = Base64.getEncoder().encodeToString(keyRaw);

        String path = wsUri.getRawPath();
        if (path == null || path.isEmpty()) path = STREAM_PATH;
        if (wsUri.getRawQuery() != null && !wsUri.getRawQuery().isEmpty()) {
            path = path + "?" + wsUri.getRawQuery();
        }
        int port = wsUri.getPort();
        String hostHdr = wsUri.getHost() + (port > 0 ? (":" + port) : "");

        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(hostHdr).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        if (!config.bearerToken.isEmpty()) {
            req.append("Authorization: Bearer ").append(config.bearerToken).append("\r\n");
        }
        req.append(ExoE2eeCrypto.HEADER_KEY_ID).append(": ").append(config.keyId).append("\r\n");
        req.append("\r\n");

        out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        // 从 BufferedInputStream 逐字节读到 \r\n\r\n，绝不吞掉后续 WebSocket 帧
        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream(512);
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException("ws_upgrade_eof");
            hdrBuf.write(b);
            if (hdrBuf.size() > 16 * 1024) {
                throw new IOException("ws_upgrade_header_too_large");
            }
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        String headerBlock = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
        String[] lines = headerBlock.split("\r\n");
        if (lines.length == 0 || !lines[0].startsWith("HTTP/1.1 101")) {
            throw new IOException("ws_upgrade_rejected:" + (lines.length > 0 ? lines[0] : "empty"));
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx <= 0) continue;
            headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.ROOT),
                    lines[i].substring(idx + 1).trim());
        }
        String accept = headers.getOrDefault("sec-websocket-accept", "");
        String expectedAccept = computeWebSocketAccept(wsKey);
        if (!ExoE2eeCrypto.constantTimeEquals(expectedAccept, accept)) {
            throw new SecurityException("ws_upgrade_invalid_accept");
        }
    }

    private HandshakeInfo performE2eeHelloHandshake(BufferedInputStream in, OutputStream out) throws Exception {
        byte[] clientNonceBytes = new byte[16];
        SECURE_RANDOM.nextBytes(clientNonceBytes);
        String clientNonceB64 = Base64.getEncoder().encodeToString(clientNonceBytes);
        byte[] e2eeKey32 = ExoE2eeCrypto.decodeBase64(config.e2eeKeyB64);
        String clientAuthTagB64 = computeClientHelloAuthTagB64(e2eeKey32, clientNonceB64, config.deviceId);

        long resumeSeq = lastAckSeq.get();
        JSONObject hello = new JSONObject();
        hello.put("type", "hello");
        hello.put("v", PROTOCOL_VERSION);
        hello.put("deviceId", config.deviceId);
        hello.put("keyId", config.keyId);
        hello.put("clientNonceB64", clientNonceB64);
        hello.put("clientAuthTagB64", clientAuthTagB64);
        if (resumeSeq > 0L) {
            hello.put("resumeFromSeq", resumeSeq);
        }
        String sid = getActiveSessionId();
        if (!sid.isEmpty()) {
            hello.put("sessionId", sid);
        }

        writeLock.lock();
        try {
            writeWsFrame(out, OPCODE_TEXT, hello.toString().getBytes(StandardCharsets.UTF_8), true);
        } finally {
            writeLock.unlock();
        }

        // 等待服务端返回 hello_ok 明文文本帧（期间容忍服务端 Ping）
        while (true) {
            WsFrame f = readCompleteMessage(in, out, config.maxFrameBytes);
            if (f == null) throw new EOFException("ws_hello_eof");
            if (f.opcode == OPCODE_CLOSE) {
                throw new IOException("ws_closed_during_hello");
            }
            if (f.opcode != OPCODE_TEXT) continue;

            JSONObject resp = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
            String type = resp.optString("type", "").trim();
            if ("error".equals(type) || "hello_error".equals(type)) {
                throw new SecurityException("e2ee_stream_hello_rejected:" + resp.optString("error", "rejected"));
            }
            if (!"hello_ok".equals(type)) {
                throw new SecurityException("e2ee_stream_unexpected_hello_type:" + type);
            }
            int ver = resp.optInt("v", 0);
            if (ver != PROTOCOL_VERSION) {
                throw new SecurityException("e2ee_stream_unsupported_version:" + ver);
            }
            String serverNonceB64 = resp.optString("serverNonceB64", "").trim();
            String authTagB64 = resp.optString("authTagB64", "").trim();
            if (serverNonceB64.isEmpty() || authTagB64.isEmpty()) {
                throw new SecurityException("e2ee_stream_missing_server_nonce_or_tag");
            }

            byte[] key32 = ExoE2eeCrypto.decodeBase64(config.e2eeKeyB64);
            SessionKeys derived = deriveSessionKeys(key32, clientNonceB64, serverNonceB64);
            String expectedAuthTagB64 = computeServerHelloAuthTagB64(
                    derived.s2cKey, clientNonceB64, serverNonceB64, config.deviceId);
            if (!ExoE2eeCrypto.constantTimeEquals(expectedAuthTagB64, authTagB64)) {
                throw new SecurityException("e2ee_stream_invalid_server_auth_tag");
            }

            writeLock.lock();
            try {
                this.activeKeys = derived;
                this.clientOutSeq.set(0L);
            } finally {
                writeLock.unlock();
            }
            String prevSid = sid;
            String respSid = resp.optString("sessionId", "").trim();
            int resumedCount = resp.optInt("resumedCount", 0);
            long latestSeq = resp.optLong("latestSeq", 0L);

            // 服务端重启（latestSeq < resumeFromSeq）或服务端切换到新会话周期时，
            // 重置本地 lastAckSeq = 0，确保能顺利解密接收服务端紧接着发来的 seq=1 resync_required 帧。
            boolean sessionChanged = !prevSid.isEmpty() && !respSid.isEmpty() && !prevSid.equals(respSid);
            boolean serverSeqRestarted = resumeSeq > 0L && latestSeq < resumeSeq;
            boolean sessionReset = (resumeSeq > 0L) && (sessionChanged || serverSeqRestarted);
            if (sessionReset) {
                this.lastAckSeq.set(0L);
            }
            if (!respSid.isEmpty()) {
                this.activeSessionId = respSid;
            }
            return new HandshakeInfo(this.activeSessionId, resumedCount, latestSeq, serverNonceB64, sessionReset);
        }
    }

    private void readEncryptedFramesLoop(BufferedInputStream in, OutputStream out) throws Exception {
        // 本连接期望下一帧 seq > expectedFloorSeq（初次为 0，断线续传为 resumeFromSeq）
        long expectedFloorSeq = lastAckSeq.get();

        while (!closed.get() && !Thread.currentThread().isInterrupted()) {
            WsFrame msg = readCompleteMessage(in, out, config.maxFrameBytes);
            if (msg == null) return;
            lastInboundActivityMs = System.currentTimeMillis();
            if (msg.opcode == OPCODE_CLOSE) {
                if (writeLock.tryLock()) {
                    try {
                        writeWsFrame(out, OPCODE_CLOSE, new byte[0], true);
                    } catch (Throwable ignored) {
                    } finally {
                        writeLock.unlock();
                    }
                }
                return;
            }
            if (msg.opcode != OPCODE_TEXT) continue;

            JSONObject env = new JSONObject(new String(msg.payload, StandardCharsets.UTF_8));
            long seq = env.optLong("s", -1L);
            if (seq <= expectedFloorSeq) {
                throw new SecurityException("e2ee_stream_replay_or_out_of_order_seq:" + seq + "<=" + expectedFloorSeq);
            }
            SessionKeys keys = this.activeKeys;
            if (keys == null) {
                throw new SecurityException("e2ee_stream_missing_session_keys");
            }
            JSONObject business = decryptStreamEnvelope(keys.s2cKey, DIR_S2C, config.deviceId, env);
            expectedFloorSeq = seq;
            lastAckSeq.set(seq);

            dispatchInboundBusinessFrame(business);
        }
    }

    private static RemoteRelayCommandPoller.CommandJournalStore pairedJournal(Context app,Config config) {
        ExoHostProfileStore.HostProfile host=ExoHostProfileStore.getActiveHost(app);
        if(host==null || !host.keyId.equalsIgnoreCase(config.keyId) || !host.token.equals(config.bearerToken)
                || !host.e2eeKey.equals(config.e2eeKeyB64))
            return new RemoteRelayCommandPoller.InMemoryCommandJournalStore();
        return RemoteRelayCommandPoller.FileCommandJournalStore.forPair(app,host);
    }

    private ExoHostProfileStore.HostProfile reportHost() {
        if (reportApp == null || closed.get() || !isConnected() || ConfigManager.isCleanShieldStealthActive(reportApp)
                || AutoStealthGuard.isTrueStealthActive(reportApp)) return null;
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(reportApp);
        if (host == null || !host.keyId.equalsIgnoreCase(config.keyId) || !host.e2eeKey.equals(config.e2eeKeyB64)
                || !host.token.equals(config.bearerToken)) return null;
        return host;
    }
    private void reportRunningPackage(JSONObject ack) {
        if (!reportReceiptsEnabled || packageReportStarted || !Boolean.TRUE.equals(ack.opt("packageReceipt"))) return;
        final SessionKeys expected = activeKeys;
        final ExoHostProfileStore.HostProfile initial = reportHost();
        if (expected == null || initial == null || initial.hostId == null || initial.hostId.isEmpty()) return;
        final String hostId = initial.hostId;
        packageReportStarted = true;
        RunningPackage.report(reportApp, new RunningPackage.Channel() {
            @Override public boolean current() {
                if (activeKeys != expected || !reportReceiptsEnabled) return false;
                ExoHostProfileStore.HostProfile now = reportHost();
                return now != null && hostId.equals(now.hostId);
            }
            @Override public void emit(JSONObject data) {
                if (current()) sendOnConnection(data, expected);
            }
        });
    }
    void flushReportOpens() {
        if (!reportReceiptsEnabled || closed.get() || !isConnected()) return;
        try {
            relayExecPool.execute(() -> {
                try {
                    ExoHostProfileStore.HostProfile host = reportHost();
                    if (host == null || !reportReceiptsEnabled) return;
                    for (String id : DesktopReports.pending(DesktopReports.read(reportApp,host))) {
                        long now = android.os.SystemClock.elapsedRealtime();
                        Long last = sentOpens.get(id);
                        if (last != null && now-last < 30000) continue;
                        if (!reportReceiptsEnabled || !isConnected()) return;
                        sentOpens.put(id,now);
                        if (!sendEncryptedFrame(DesktopReports.openedFrame(id))) sentOpens.remove(id);
                    }
                } catch (Exception ignored) { /* Keep unconfirmed rows on this phone. */ }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* Closing connection. */ }
    }

    private void dispatchInboundBusinessFrame(JSONObject frame) {
        if (frame == null) return;
        String type = frame.optString("type", "").trim();
        switch (type) {
            case "session.mirror": {
                String sid = frame.optString("sessionId", "").trim();
                safeCallback(() -> listener.onSessionMirror(sid, frame));
                break;
            }
            case "session.delta": {
                String sid = frame.optString("sessionId", "").trim();
                safeCallback(() -> listener.onSessionDelta(sid, frame));
                break;
            }
            case "session.send_ack":
                safeCallback(() -> listener.onSessionSendAck(frame));
                break;
            case "decision.sync":
                safeCallback(() -> listener.onDecisionSync(frame));
                break;
            case "decision.resolve_ack":
                safeCallback(() -> listener.onDecisionResolveAck(frame));
                break;
            case "mobile.capabilities_ack":
                reportReceiptsEnabled = DesktopReports.acknowledgesCapabilities(frame);
                if (reportReceiptsEnabled) flushReportOpens();
                try { reportRunningPackage(frame); } catch (RuntimeException ignored) { /* optional */ }
                TurnReplyAlerts.pulse(reportApp,this::reportHost);
                break;
            case "mobile.installed_package_ack":
                // The desktop recorded its comparison. This is not a new message or a read receipt.
                break;
            case "mobile.report_ack": {
                String id = frame.optString("reportId","");
                if (reportReceiptsEnabled && Boolean.TRUE.equals(frame.opt("ok")) && sentOpens.remove(id) != null) {
                    ExoHostProfileStore.HostProfile host = reportHost();
                    if (host != null) DesktopReports.acknowledged(reportApp,host,frame);
                }
                break;
            }
            case "relay.command":
                handleInboundRelayCommand(frame);
                break;
            case "control.ack":
                safeCallback(() -> listener.onControlAck(frame));
                break;
            case "error": {
                String code = frame.optString("code", "").trim();
                String err = frame.optString("error", "").trim();
                String reqId = frame.optString("requestId", "").trim();
                safeCallback(() -> listener.onStreamError(code, err, reqId, frame));
                break;
            }
            case "pong":
                break;
            case "resync_required": {
                long earliest = frame.optLong("earliestSeq", 0L);
                long latest = frame.optLong("latestSeq", 0L);
                if (latest > lastAckSeq.get()) {
                    lastAckSeq.set(latest);
                }
                safeCallback(() -> listener.onResyncRequired(earliest, latest, frame));
                break;
            }
            default:
                safeCallback(() -> listener.onUnhandledFrame(type, frame));
                break;
        }
    }

    private void handleInboundRelayCommand(JSONObject frame) {
        String cmdId = firstNonEmpty(frame.optString("commandId", ""), frame.optString("id", ""));
        String cmdType = firstNonEmpty(
                frame.optString("commandType", ""),
                frame.optString("command", ""),
                frame.optString("op", ""));
        JSONObject payload = frame.optJSONObject("payload");
        if (payload == null) {
            Object rawPayload = frame.opt("payload");
            if (rawPayload instanceof String) {
                String s = ((String) rawPayload).trim();
                if (s.startsWith("{") && s.endsWith("}")) {
                    try {
                        payload = new JSONObject(s);
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (payload == null) {
            payload = RemoteRelayCommandPoller.extractFallbackPayloadFromEnvelope(frame);
        }
        Object rawCreated = frame.opt("createdAt");
        String createdAt = rawCreated != null && rawCreated != JSONObject.NULL ? String.valueOf(rawCreated) : "";
        RemoteRelayCommandPoller.RelayCommand cmd = new RemoteRelayCommandPoller.RelayCommand(
                cmdId, cmdType, payload, createdAt);

        // 1. 收到瞬间立即回发加密 relay.ack，彻底消除半开连接丢指令隐患
        if (!cmd.commandId.isEmpty()) {
            sendRelayAck(cmd.commandId);
        }

        // 2. 通知上层监听器
        safeCallback(() -> listener.onRelayCommand(cmd));

        // 3. 若挂载了本地指令执行器（含持久化账本 A4 + 三层支付/密码物理硬红线 + A5 诚实四字段），异步执行并回传加密 relay.result
        if (relayExecutor != null && !cmd.commandId.isEmpty() && !closed.get()) {
            relayExecPool.execute(() -> {
                if (closed.get()) return;
                RemoteRelayCommandPoller.executeRelayCommandWithJournal(
                        config.deviceId,
                        cmd,
                        journalStore,
                        relayExecutor,
                        null,
                        (devId, cid, outcome) -> sendRelayResult(cid, outcome));
            });
        }
    }

    public static boolean isUpgradeUnsupportedReason(String reason) {
        if (reason == null || reason.isEmpty()) return false;
        return reason.contains("ws_upgrade_rejected:HTTP/1.1 404")
                || reason.contains("ws_upgrade_rejected:HTTP/1.1 405")
                || reason.contains("ws_upgrade_rejected:HTTP/1.1 426")
                || reason.contains("ws_upgrade_rejected:HTTP/1.1 501")
                || reason.contains("ws_upgrade_rejected:HTTP/1.1 400");
    }

    // ==================== 心跳 Ping/Pong 与 RFC 6455 底层帧读写 ====================

    private void startHeartbeat() {
        stopHeartbeat();
        long interval = Math.max(1_000L, config.pingIntervalMs);
        heartbeatTask = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (!isConnected()) return;
            long now = System.currentTimeMillis();
            long pendingAt = pendingPingSentAtMs;
            if (pendingAt > 0L && (now - pendingAt) > config.pongTimeoutMs
                    && (now - lastInboundActivityMs) > config.pongTimeoutMs) {
                // 心跳 Pong 超时，判定半开连接，强制断链触发重连补帧
                closeActiveSocketQuietly(false);
                return;
            }
            boolean pingWriteFailed = false;
            writeLock.lock();
            try {
                if (!connected.get() || activeOut == null) return;
                byte[] pingPayload = Long.toString(now).getBytes(StandardCharsets.US_ASCII);
                pendingPingSentAtMs = now;
                writeWsFrame(activeOut, OPCODE_PING, pingPayload, true);
            } catch (Throwable ignored) {
                pingWriteFailed = true;
            } finally {
                writeLock.unlock();
            }
            if (pingWriteFailed) {
                closeActiveSocketQuietly(false);
                return;
            }
            if(isConnected())TurnReplyAlerts.pulse(reportApp,this::reportHost);
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    private void stopHeartbeat() {
        ScheduledFuture<?> task = heartbeatTask;
        heartbeatTask = null;
        if (task != null) {
            task.cancel(false);
        }
        pendingPingSentAtMs = 0L;
    }

    private WsFrame readCompleteMessage(InputStream in, OutputStream out, int maxBytes) throws IOException {
        ByteArrayOutputStream fragBuf = null;
        int fragOpcode = -1;

        while (true) {
            WsFrame raw = readSingleWsFrame(in, maxBytes);
            if (raw == null) return null;

            // 控制帧可穿插在分片之间
            if (raw.opcode == OPCODE_PING) {
                lastInboundActivityMs = System.currentTimeMillis();
                writeLock.lock();
                try {
                    if (out != null) {
                        writeWsFrame(out, OPCODE_PONG, raw.payload, true);
                    }
                } finally {
                    writeLock.unlock();
                }
                continue;
            }
            if (raw.opcode == OPCODE_PONG) {
                lastInboundActivityMs = System.currentTimeMillis();
                pendingPingSentAtMs = 0L;
                continue;
            }
            if (raw.opcode == OPCODE_CLOSE) {
                return raw;
            }

            if (raw.fin && fragBuf == null) {
                return raw;
            }

            if (fragBuf == null) {
                if (raw.opcode == OPCODE_CONT) {
                    throw new IOException("ws_unexpected_continuation_frame");
                }
                fragOpcode = raw.opcode;
                fragBuf = new ByteArrayOutputStream(Math.min(maxBytes, Math.max(256, raw.payload.length * 2)));
            } else if (raw.opcode != OPCODE_CONT) {
                throw new IOException("ws_expected_continuation_frame");
            }

            if (fragBuf.size() + raw.payload.length > maxBytes) {
                throw new IOException("ws_fragmented_frame_exceeds_limit");
            }
            fragBuf.write(raw.payload);
            if (raw.fin) {
                return new WsFrame(true, fragOpcode, fragBuf.toByteArray());
            }
        }
    }

    public static WsFrame readSingleWsFrame(InputStream in, int maxPayloadBytes) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = in.read();
        if (b1 < 0) throw new EOFException("ws_frame_header_eof");

        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long payloadLen = b1 & 0x7F;

        if (payloadLen == 126) {
            int hi = readByteOrEof(in);
            int lo = readByteOrEof(in);
            payloadLen = ((hi & 0xFF) << 8) | (lo & 0xFF);
        } else if (payloadLen == 127) {
            long len = 0L;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | (readByteOrEof(in) & 0xFFL);
            }
            if (len < 0L) throw new IOException("ws_negative_payload_len");
            payloadLen = len;
        }
        int limit = maxPayloadBytes > 0 ? maxPayloadBytes : DEFAULT_MAX_FRAME_BYTES;
        if (payloadLen > limit) {
            throw new IOException("ws_frame_too_large:" + payloadLen + ">" + limit);
        }

        byte[] maskKey = null;
        if (masked) {
            maskKey = new byte[4];
            readFully(in, maskKey);
        }
        byte[] payload = new byte[(int) payloadLen];
        if (payload.length > 0) {
            readFully(in, payload);
            if (maskKey != null) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] = (byte) (payload[i] ^ maskKey[i & 3]);
                }
            }
        }
        return new WsFrame(fin, opcode, payload);
    }

    public static void writeWsFrame(OutputStream out, int opcode, byte[] payload, boolean mask) throws IOException {
        byte[] data = payload != null ? payload : new byte[0];
        ByteArrayOutputStream frame = new ByteArrayOutputStream(data.length + 14);
        frame.write(0x80 | (opcode & 0x0F));

        int maskBit = mask ? 0x80 : 0x00;
        int len = data.length;
        if (len <= 125) {
            frame.write(maskBit | len);
        } else if (len <= 65535) {
            frame.write(maskBit | 126);
            frame.write((len >>> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(maskBit | 127);
            long l64 = len & 0xFFFFFFFFL;
            for (int shift = 56; shift >= 0; shift -= 8) {
                frame.write((int) ((l64 >>> shift) & 0xFF));
            }
        }

        if (mask) {
            byte[] maskKey = new byte[4];
            SECURE_RANDOM.nextBytes(maskKey);
            frame.write(maskKey);
            byte[] masked = new byte[data.length];
            for (int i = 0; i < data.length; i++) {
                masked[i] = (byte) (data[i] ^ maskKey[i & 3]);
            }
            frame.write(masked);
        } else {
            frame.write(data);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    private void closeActiveSocketQuietly(boolean sendCloseFrame) {
        Socket s = activeSocket;
        OutputStream o = activeOut;
        // 严禁在关闭/切网路径阻塞争抢 writeLock（若写线程正卡在半开连接，直接关闭 Socket 唤醒写线程）
        if (sendCloseFrame && o != null && writeLock.tryLock()) {
            try {
                if (activeOut == o && s != null && !s.isClosed()) {
                    try { s.setSoTimeout(300); } catch (Throwable ignored) {}
                    writeWsFrame(o, OPCODE_CLOSE, new byte[0], true);
                }
            } catch (Throwable ignored) {
            } finally {
                writeLock.unlock();
            }
        }
        closeSocketQuietly(s);
    }

    private static void closeSocketQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static int readByteOrEof(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("ws_unexpected_eof");
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException("ws_payload_eof");
            off += n;
        }
    }

    private static void safeCallback(Runnable r) {
        try {
            r.run();
        } catch (Throwable ignored) {}
    }

    private static String safeTrim(String s) {
        return s != null ? s.trim() : "";
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
