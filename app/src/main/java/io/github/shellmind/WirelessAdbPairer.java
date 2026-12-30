package io.github.shellmind;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.ssl.SSLSockets;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 纯 Java 零依赖 Android 11+ (API 30+) 本机无线调试 SPAKE2 + TLS 1.3 配对引擎 (WirelessAdbPairer)：
 * 1. 基于 Twisted Edwards Ed25519 (BigInteger) 严格对齐 BoringSSL spake25519.cc（含 cofactor*8 与 password_scalar hack）；
 * 2. 严格对齐 AOSP adbd pairing_auth / pairing_connection / tls_connection 线协议：
 *    - 角色名 "adb pair client\0" / "adb pair server\0" (16 字节含 NUL)
 *    - TLS 1.3 Keying Material Exporter: label="adb-label\0" (10 字节), len=64
 *    - PairingPacketHeader (6 字节 big-endian): version=1, type=(SPAKE2_MSG=0 | PEER_INFO=1), payloadLen
 *    - HKDF-SHA256 (空 salt, info="adb pairing_auth aes-128-gcm key") -> 16 字节 AES-128-GCM 密钥，12 字节 LE 序号 IV
 *    - PeerInfo (8192 字节): type=0 (ADB_RSA_PUB_KEY) + NUL 结尾 zero-padded Base64 RSA 公钥串
 * 3. 提供通知栏 RemoteInput 交互配对流 + mDNS (_adb-tls-pairing._tcp.) 自动发现，无需电脑即可完成本机首次授信。
 */
public class WirelessAdbPairer {

    public static final String PAIRING_CHANNEL_ID = "sm_wireless_pair_v2";
    public static final int PAIRING_NOTIF_ID = 3072;
    public static final String PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp.";
    public static final long DISCOVERY_HARD_TIMEOUT_MS = 180_000L;

    public static final byte PACKET_VERSION = 1;
    public static final byte PACKET_TYPE_SPAKE2_MSG = 0;
    public static final byte PACKET_TYPE_PEER_INFO = 1;
    public static final int PACKET_HEADER_SIZE = 6;
    public static final int MAX_PAYLOAD_SIZE = 8192 * 2;

    public static final int PEER_INFO_SIZE = 8192;
    public static final byte PEER_INFO_TYPE_ADB_RSA_PUB_KEY = 0;
    public static final byte PEER_INFO_TYPE_ADB_DEVICE_GUID = 1;

    static final String EXPORTED_KEY_LABEL = "adb-label\0";
    static final int EXPORTED_KEY_SIZE = 64;

    static final byte[] ADB_CLIENT_NAME = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
    static final byte[] ADB_SERVER_NAME = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);
    static final byte[] HKDF_INFO = "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII);

    // ---- Twisted Edwards Ed25519 & BoringSSL SPAKE2 Constants ----

    static final BigInteger FIELD_P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    static final BigInteger GROUP_L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    static final BigInteger CURVE_D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(FIELD_P))
            .mod(FIELD_P);
    static final BigInteger CURVE_TWO_D = CURVE_D.shiftLeft(1).mod(FIELD_P);
    static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
            .modPow(FIELD_P.subtract(BigInteger.ONE).shiftRight(2), FIELD_P);
    static final BigInteger P_MINUS_5_DIV_8 = FIELD_P.subtract(BigInteger.valueOf(5)).shiftRight(3);

    static final ExtendedPoint BASE_B = ExtendedPoint.fromAffine(
            new BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            new BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")
    );

    // BoringSSL kSpakeMSmallPrecomp base point M
    static final ExtendedPoint SPAKE_M = ExtendedPoint.fromAffine(
            new BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"),
            new BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114")
    );

    // BoringSSL kSpakeNSmallPrecomp base point N
    static final ExtendedPoint SPAKE_N = ExtendedPoint.fromAffine(
            new BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"),
            new BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000")
    );

    public enum Role {
        CLIENT,
        SERVER
    }

    public static final class DiscoveredEndpoint {
        public final InetAddress host;
        public final int port;

        public DiscoveredEndpoint(InetAddress host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    public static final class PairingPacketHeader {
        public final byte version;
        public final byte type;
        public final int payloadLength;

        public PairingPacketHeader(byte version, byte type, int payloadLength) {
            this.version = version;
            this.type = type;
            this.payloadLength = payloadLength;
        }
    }

    public static final class PeerInfo {
        public final byte type;
        public final byte[] data;
        public final String textValue;

        public PeerInfo(byte type, byte[] data) {
            this.type = type;
            this.data = data != null ? data : new byte[PEER_INFO_SIZE - 1];
            int nul = 0;
            while (nul < this.data.length && this.data[nul] != 0) {
                nul++;
            }
            this.textValue = new String(this.data, 0, nul, StandardCharsets.UTF_8);
        }
    }

    public static final class PairResult {
        public final boolean success;
        public final String host;
        public final int port;
        public final String detail;
        public final PeerInfo peerInfo;

        public PairResult(boolean success, String host, int port, String detail, PeerInfo peerInfo) {
            this.success = success;
            this.host = host;
            this.port = port;
            this.detail = detail;
            this.peerInfo = peerInfo;
        }
    }

    public enum PairingLaunchStatus {
        LAUNCHED_SPLIT_ADJACENT,
        LAUNCHED_OVERLAY_AND_NOTIF,
        LAUNCHED_NOTIF_ONLY,
        BLOCKED_ANDROID_VERSION,
        BLOCKED_NO_WIFI,
        BLOCKED_NO_DEV_OPTIONS,
        BLOCKED_NO_NOTIF_PERMISSION
    }

    public interface EndpointListener {
        void onEndpointChanged(DiscoveredEndpoint endpoint);
    }

    public static final class SplitPairLaunchResult {
        public final PairingLaunchStatus status;
        public final boolean launched;
        public final boolean launchedAdjacentSplit;
        public final boolean inMultiWindowOrLargeScreen;
        public final boolean overlayHudShown;
        public final boolean notificationPosted;
        public final String guidanceText;

        public SplitPairLaunchResult(
                PairingLaunchStatus status,
                boolean launched,
                boolean launchedAdjacentSplit,
                boolean inMultiWindowOrLargeScreen,
                boolean overlayHudShown,
                boolean notificationPosted,
                String guidanceText
        ) {
            this.status = status != null ? status : PairingLaunchStatus.BLOCKED_ANDROID_VERSION;
            this.launched = launched;
            this.launchedAdjacentSplit = launchedAdjacentSplit;
            this.inMultiWindowOrLargeScreen = inMultiWindowOrLargeScreen;
            this.overlayHudShown = overlayHudShown;
            this.notificationPosted = notificationPosted;
            this.guidanceText = guidanceText != null ? guidanceText : "";
        }
    }

    public interface PairCallback {
        void onProgress(String stageText);
        void onSuccess(PairResult pairResult, boolean hubAlive, int connectPort, String summary);
        void onFailure(String humanReason, boolean needManualPort);
    }

    public static final class WakeOutcome {
        public final boolean hubAlive;
        public final int connectPort;
        public final String summary;
        public final String detail;

        public WakeOutcome(boolean hubAlive, int connectPort, String summary) {
            this(hubAlive, connectPort, summary, summary);
        }

        public WakeOutcome(boolean hubAlive, int connectPort, String summary, String detail) {
            this.hubAlive = hubAlive;
            this.connectPort = connectPort;
            this.summary = summary != null ? summary : "";
            this.detail = detail != null ? detail : "";
        }
    }

    // ---- NSD Discovery Cache & Async Pair Executor ----

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService ASYNC_PAIR_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sm-pair-async");
        t.setDaemon(true);
        return t;
    });
    private static final Object NSD_LOCK = new Object();
    private static final CopyOnWriteArrayList<EndpointListener> ENDPOINT_LISTENERS =
            new CopyOnWriteArrayList<>();
    private static final ScheduledExecutorService DISCOVERY_TIMEOUT_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "sm-pair-nsd-timeout");
                t.setDaemon(true);
                return t;
            });
    private static final AtomicLong DISCOVERY_SESSION_GEN = new AtomicLong(0L);
    private static NsdManager activeNsdManager;
    private static NsdManager.DiscoveryListener activeDiscoveryListener;
    private static WifiManager.MulticastLock activeMulticastLock;
    private static ExecutorService nsdResolveExecutor;
    private static ScheduledFuture<?> activeDiscoveryTimeoutFuture;
    private static volatile DiscoveredEndpoint discoveredEndpoint;
    private static volatile boolean discoveryActive = false;

    static final class ExtendedPoint {
        static final ExtendedPoint IDENTITY = new ExtendedPoint(
                BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

        final BigInteger x;
        final BigInteger y;
        final BigInteger z;
        final BigInteger t;

        ExtendedPoint(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.t = t;
        }

        static ExtendedPoint fromAffine(BigInteger ax, BigInteger ay) {
            BigInteger nx = ax.mod(FIELD_P);
            BigInteger ny = ay.mod(FIELD_P);
            return new ExtendedPoint(nx, ny, BigInteger.ONE, nx.multiply(ny).mod(FIELD_P));
        }

        ExtendedPoint negate() {
            return new ExtendedPoint(
                    FIELD_P.subtract(x).mod(FIELD_P),
                    y,
                    z,
                    FIELD_P.subtract(t).mod(FIELD_P)
            );
        }

        ExtendedPoint add(ExtendedPoint q) {
            BigInteger yMinusX1 = y.subtract(x).mod(FIELD_P);
            BigInteger yMinusX2 = q.y.subtract(q.x).mod(FIELD_P);
            BigInteger a = yMinusX1.multiply(yMinusX2).mod(FIELD_P);

            BigInteger yPlusX1 = y.add(x).mod(FIELD_P);
            BigInteger yPlusX2 = q.y.add(q.x).mod(FIELD_P);
            BigInteger b = yPlusX1.multiply(yPlusX2).mod(FIELD_P);

            BigInteger c = t.multiply(CURVE_TWO_D).mod(FIELD_P).multiply(q.t).mod(FIELD_P);
            BigInteger d = z.multiply(q.z).shiftLeft(1).mod(FIELD_P);

            BigInteger e = b.subtract(a).mod(FIELD_P);
            BigInteger f = d.subtract(c).mod(FIELD_P);
            BigInteger g = d.add(c).mod(FIELD_P);
            BigInteger h = b.add(a).mod(FIELD_P);

            return new ExtendedPoint(
                    e.multiply(f).mod(FIELD_P),
                    g.multiply(h).mod(FIELD_P),
                    f.multiply(g).mod(FIELD_P),
                    e.multiply(h).mod(FIELD_P)
            );
        }

        ExtendedPoint sub(ExtendedPoint q) {
            return add(q.negate());
        }

        ExtendedPoint scalarMult(BigInteger k) {
            if (k.signum() < 0) {
                throw new IllegalArgumentException("Negative scalar not supported");
            }
            ExtendedPoint res = IDENTITY;
            for (int i = k.bitLength() - 1; i >= 0; i--) {
                res = res.add(res);
                if (k.testBit(i)) {
                    res = res.add(this);
                }
            }
            return res;
        }

        byte[] encode() {
            BigInteger zInv = z.modInverse(FIELD_P);
            BigInteger ax = x.multiply(zInv).mod(FIELD_P);
            BigInteger ay = y.multiply(zInv).mod(FIELD_P);
            byte[] out = toLittleEndian32(ay);
            if (ax.testBit(0)) {
                out[31] |= (byte) 0x80;
            }
            return out;
        }

        boolean isIdentity() {
            BigInteger nz = z.mod(FIELD_P);
            if (nz.signum() == 0) return false;
            return x.mod(FIELD_P).signum() == 0 && y.mod(FIELD_P).equals(nz);
        }

        boolean isOnCurve() {
            BigInteger nx = x.mod(FIELD_P);
            BigInteger ny = y.mod(FIELD_P);
            BigInteger nz = z.mod(FIELD_P);
            BigInteger nt = t.mod(FIELD_P);
            if (nz.signum() == 0) return false;
            if (!nx.multiply(ny).mod(FIELD_P).equals(nz.multiply(nt).mod(FIELD_P))) {
                return false;
            }
            BigInteger x2 = nx.multiply(nx).mod(FIELD_P);
            BigInteger y2 = ny.multiply(ny).mod(FIELD_P);
            BigInteger z2 = nz.multiply(nz).mod(FIELD_P);
            BigInteger z4 = z2.multiply(z2).mod(FIELD_P);
            BigInteger lhs = y2.subtract(x2).mod(FIELD_P).multiply(z2).mod(FIELD_P);
            BigInteger rhs = z4.add(CURVE_D.multiply(x2).mod(FIELD_P).multiply(y2).mod(FIELD_P)).mod(FIELD_P);
            return lhs.equals(rhs);
        }

        boolean isSmallOrder() {
            if (isIdentity()) return true;
            ExtendedPoint p2 = this.add(this);
            ExtendedPoint p4 = p2.add(p2);
            ExtendedPoint p8 = p4.add(p4);
            return p8.isIdentity();
        }

        static ExtendedPoint decode(byte[] encoded) {
            if (encoded == null || encoded.length != 32) {
                throw new IllegalArgumentException("Ed25519 point must be 32 bytes");
            }
            int sign = (encoded[31] >> 7) & 1;
            byte[] yLe = Arrays.copyOf(encoded, 32);
            yLe[31] &= 0x7f;
            BigInteger ayRaw = fromLittleEndian(yLe);
            if (ayRaw.compareTo(FIELD_P) >= 0) {
                throw new IllegalArgumentException("Non-canonical Ed25519 y coordinate (>= p)");
            }
            BigInteger ay = ayRaw;

            BigInteger y2 = ay.multiply(ay).mod(FIELD_P);
            BigInteger u = y2.subtract(BigInteger.ONE).mod(FIELD_P);
            BigInteger v = CURVE_D.multiply(y2).add(BigInteger.ONE).mod(FIELD_P);

            BigInteger uv = u.multiply(v).mod(FIELD_P);
            BigInteger ax = u.multiply(uv.modPow(P_MINUS_5_DIV_8, FIELD_P)).mod(FIELD_P);

            BigInteger vx2 = v.multiply(ax).mod(FIELD_P).multiply(ax).mod(FIELD_P);
            if (!vx2.equals(u)) {
                BigInteger negU = FIELD_P.subtract(u).mod(FIELD_P);
                if (!vx2.equals(negU)) {
                    throw new IllegalArgumentException("Point is not on Ed25519 curve");
                }
                ax = ax.multiply(SQRT_M1).mod(FIELD_P);
            }

            if (ax.signum() == 0 && sign == 1) {
                throw new IllegalArgumentException("Non-canonical negative zero x on Ed25519 curve");
            }
            if (ax.testBit(0) != (sign == 1)) {
                ax = FIELD_P.subtract(ax).mod(FIELD_P);
            }
            ExtendedPoint decoded = fromAffine(ax, ay);
            if (!decoded.isOnCurve()) {
                throw new IllegalArgumentException("Decoded point failed Ed25519 curve equation");
            }
            return decoded;
        }
    }

    /**
     * BoringSSL spake25519.cc 精确等价的 SPAKE2 会话状态机（支持纯 JVM 单元测试与真机 ADB 配对）。
     */
    public static final class Spake2Session {
        private final Role role;
        private final byte[] myName;
        private final byte[] theirName;
        private final BigInteger privateScalar;
        private final byte[] passwordHash;
        private final BigInteger passwordScalar;
        private final byte[] myMsg;
        private boolean processed = false;

        public static Spake2Session forAdbPairing(Role role, byte[] password) {
            if (role == Role.CLIENT) {
                return new Spake2Session(Role.CLIENT, ADB_CLIENT_NAME, ADB_SERVER_NAME, password);
            }
            return new Spake2Session(Role.SERVER, ADB_SERVER_NAME, ADB_CLIENT_NAME, password);
        }

        public Spake2Session(Role role, byte[] myName, byte[] theirName, byte[] password) {
            this(role, myName, theirName, password, null);
        }

        Spake2Session(Role role, byte[] myName, byte[] theirName, byte[] password, byte[] random64Seed) {
            if (role == null || myName == null || theirName == null || password == null || password.length == 0) {
                throw new IllegalArgumentException("Invalid SPAKE2 parameters");
            }
            this.role = role;
            this.myName = Arrays.copyOf(myName, myName.length);
            this.theirName = Arrays.copyOf(theirName, theirName.length);

            byte[] rand = new byte[64];
            if (random64Seed != null) {
                if (random64Seed.length != 64) {
                    throw new IllegalArgumentException("random64Seed must be 64 bytes");
                }
                System.arraycopy(random64Seed, 0, rand, 0, 64);
            } else {
                new SecureRandom().nextBytes(rand);
            }

            // x25519_sc_reduce(private_tmp) + left_shift_3 (multiply by cofactor 8)
            this.privateScalar = fromLittleEndian(rand).mod(GROUP_L).shiftLeft(3);

            this.passwordHash = sha512(password);
            BigInteger pwScalar = fromLittleEndian(this.passwordHash).mod(GROUP_L);
            // BoringSSL password_scalar cofactor-8 hack: add L, 2L, 4L so bottom 3 bits are 0
            if (pwScalar.testBit(0)) pwScalar = pwScalar.add(GROUP_L);
            if (pwScalar.testBit(1)) pwScalar = pwScalar.add(GROUP_L.shiftLeft(1));
            if (pwScalar.testBit(2)) pwScalar = pwScalar.add(GROUP_L.shiftLeft(2));
            this.passwordScalar = pwScalar;

            ExtendedPoint p = BASE_B.scalarMult(this.privateScalar);
            ExtendedPoint maskPoint = (role == Role.CLIENT ? SPAKE_M : SPAKE_N).scalarMult(this.passwordScalar);
            this.myMsg = p.add(maskPoint).encode();
        }

        public byte[] getMyMessage() {
            return Arrays.copyOf(myMsg, myMsg.length);
        }

        public byte[] processPeerMessage(byte[] theirMsg) {
            if (processed) {
                throw new IllegalStateException("SPAKE2 peer message already processed");
            }
            if (theirMsg == null || theirMsg.length != 32) {
                throw new IllegalArgumentException("SPAKE2 peer message must be 32 bytes");
            }

            ExtendedPoint qStar = ExtendedPoint.decode(theirMsg);
            if (qStar.isIdentity() || qStar.isSmallOrder()) {
                throw new IllegalArgumentException("Invalid SPAKE2 peer point (identity or small-order)");
            }
            ExtendedPoint peersMask = (role == Role.CLIENT ? SPAKE_N : SPAKE_M).scalarMult(passwordScalar);
            ExtendedPoint q = qStar.sub(peersMask);
            if (!q.isOnCurve() || q.isIdentity() || q.isSmallOrder()) {
                throw new IllegalArgumentException("Invalid SPAKE2 unmasked point (identity or small-order)");
            }
            ExtendedPoint dhPoint = q.scalarMult(privateScalar);
            if (!dhPoint.isOnCurve() || dhPoint.isIdentity()) {
                throw new IllegalArgumentException("SPAKE2 shared secret collapsed to identity");
            }
            processed = true;
            byte[] dhShared = dhPoint.encode();

            try {
                MessageDigest md = MessageDigest.getInstance("SHA-512");
                if (role == Role.CLIENT) {
                    updateWithLengthPrefix(md, myName);
                    updateWithLengthPrefix(md, theirName);
                    updateWithLengthPrefix(md, myMsg);
                    updateWithLengthPrefix(md, theirMsg);
                } else {
                    updateWithLengthPrefix(md, theirName);
                    updateWithLengthPrefix(md, myName);
                    updateWithLengthPrefix(md, theirMsg);
                    updateWithLengthPrefix(md, myMsg);
                }
                updateWithLengthPrefix(md, dhShared);
                updateWithLengthPrefix(md, passwordHash);
                return md.digest();
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-512 unavailable", e);
            }
        }
    }

    /**
     * AOSP aes_128_gcm.cpp 精确等价的会话加密器：
     * HKDF-SHA256(ikm=spake2KeyMaterial, salt="", info="adb pairing_auth aes-128-gcm key") -> 16B key,
     * 12B nonce = 8B little-endian sequence + 4B 0x00, 16B GCM tag, empty AAD.
     */
    public static final class PairingAuthCipher {
        private final SecretKeySpec keySpec;
        private long encSequence = 0L;
        private long decSequence = 0L;

        public PairingAuthCipher(byte[] spake2KeyMaterial) {
            if (spake2KeyMaterial == null || spake2KeyMaterial.length == 0) {
                throw new IllegalArgumentException("Empty SPAKE2 key material");
            }
            byte[] aesKey = hkdfSha256(spake2KeyMaterial, null, HKDF_INFO, 16);
            this.keySpec = new SecretKeySpec(aesKey, "AES");
        }

        public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
            byte[] nonce = buildLeSequenceNonce(encSequence);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
            byte[] out = cipher.doFinal(plaintext);
            encSequence++;
            return out;
        }

        public byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException {
            byte[] nonce = buildLeSequenceNonce(decSequence);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
            byte[] out = cipher.doFinal(ciphertext);
            decSequence++;
            return out;
        }

        private static byte[] buildLeSequenceNonce(long seq) {
            byte[] nonce = new byte[12];
            ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(0, seq);
            return nonce;
        }
    }

    // ---- Crypto & Packet Helpers ----

    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int outLen) {
        if (ikm == null || outLen <= 0 || outLen > 255 * 32) {
            throw new IllegalArgumentException("Invalid HKDF parameters");
        }
        try {
            byte[] actualSalt = (salt == null || salt.length == 0) ? new byte[32] : salt;
            Mac extractMac = Mac.getInstance("HmacSHA256");
            extractMac.init(new SecretKeySpec(actualSalt, "HmacSHA256"));
            byte[] prk = extractMac.doFinal(ikm);

            Mac expandMac = Mac.getInstance("HmacSHA256");
            expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));

            byte[] okm = new byte[outLen];
            byte[] t = new byte[0];
            int offset = 0;
            byte counter = 1;
            while (offset < outLen) {
                expandMac.reset();
                expandMac.update(t);
                if (info != null && info.length > 0) {
                    expandMac.update(info);
                }
                expandMac.update(counter);
                t = expandMac.doFinal();
                int toCopy = Math.min(t.length, outLen - offset);
                System.arraycopy(t, 0, okm, offset, toCopy);
                offset += toCopy;
                counter++;
            }
            return okm;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public static byte[] encodePairingPacketHeader(byte type, int payloadLength) {
        if (payloadLength <= 0 || payloadLength > MAX_PAYLOAD_SIZE) {
            throw new IllegalArgumentException("Invalid pairing payload length: " + payloadLength);
        }
        ByteBuffer bb = ByteBuffer.allocate(PACKET_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN);
        bb.put(PACKET_VERSION);
        bb.put(type);
        bb.putInt(payloadLength);
        return bb.array();
    }

    public static PairingPacketHeader decodePairingPacketHeader(byte[] hdrBytes) throws IOException {
        if (hdrBytes == null || hdrBytes.length != PACKET_HEADER_SIZE) {
            throw new IOException("Invalid pairing header size");
        }
        ByteBuffer bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN);
        byte version = bb.get();
        byte type = bb.get();
        int len = bb.getInt();
        if (version != PACKET_VERSION) {
            throw new IOException("Unsupported pairing packet version: " + version);
        }
        if (type != PACKET_TYPE_SPAKE2_MSG && type != PACKET_TYPE_PEER_INFO) {
            throw new IOException("Unknown pairing packet type: " + type);
        }
        if (len <= 0 || len > MAX_PAYLOAD_SIZE) {
            throw new IOException("Invalid pairing payload length: " + len);
        }
        return new PairingPacketHeader(version, type, len);
    }

    public static byte[] buildPeerInfoPacket(byte type, byte[] payload) {
        byte[] packet = new byte[PEER_INFO_SIZE];
        packet[0] = type;
        if (payload != null && payload.length > 0) {
            int copyLen = Math.min(payload.length, PEER_INFO_SIZE - 1);
            System.arraycopy(payload, 0, packet, 1, copyLen);
        }
        return packet;
    }

    public static PeerInfo parsePeerInfoPacket(byte[] raw) throws IOException {
        if (raw == null || raw.length != PEER_INFO_SIZE) {
            throw new IOException("Unexpected PeerInfo size: " + (raw == null ? -1 : raw.length));
        }
        byte type = raw[0];
        byte[] data = Arrays.copyOfRange(raw, 1, PEER_INFO_SIZE);
        return new PeerInfo(type, data);
    }

    // ---- Network Pairing Execution ----

    public static PairResult pairWithCode(Context ctx, String host, int port, String pairingCode) {
        if (ctx == null) {
            return new PairResult(false, host, port, "内部上下文为空。", null);
        }
        if (port <= 0 || port > 65535) {
            return new PairResult(false, host, port, "配对端口号无效 (" + port + ")。", null);
        }
        String code = pairingCode != null ? pairingCode.trim() : "";
        if (code.isEmpty()) {
            return new PairResult(false, host, port, "请输入屏幕上显示的 6 位配对码。", null);
        }
        String targetHost = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();

        Socket plain = null;
        SSLSocket sslSocket = null;
        try {
            KeyPair kp = SelfAdbReviver.getOrCreateKeyPair(ctx);
            SSLContext sslCtx = SelfAdbReviver.createTls13Context(kp);

            plain = new Socket();
            plain.connect(new InetSocketAddress(targetHost, port), 5000);
            plain.setTcpNoDelay(true);
            plain.setSoTimeout(12000);

            SSLSocketFactory factory = sslCtx.getSocketFactory();
            sslSocket = (SSLSocket) factory.createSocket(plain, targetHost, port, true);
            sslSocket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            sslSocket.setUseClientMode(true);
            sslSocket.startHandshake();

            byte[] exportedKeyMaterial = exportKeyingMaterial(sslSocket);
            if (exportedKeyMaterial == null || exportedKeyMaterial.length != EXPORTED_KEY_SIZE) {
                SelfDiagnostics.log("ADB_PAIR", "Failed to export TLS keying material");
                return new PairResult(false, targetHost, port,
                        "无线调试校验失败，请关闭再重开系统「无线调试」后重试。", null);
            }

            byte[] codeBytes = code.getBytes(StandardCharsets.UTF_8);
            byte[] spakePassword = new byte[codeBytes.length + exportedKeyMaterial.length];
            System.arraycopy(codeBytes, 0, spakePassword, 0, codeBytes.length);
            System.arraycopy(exportedKeyMaterial, 0, spakePassword, codeBytes.length, exportedKeyMaterial.length);

            Spake2Session spake2 = Spake2Session.forAdbPairing(Role.CLIENT, spakePassword);
            DataInputStream in = new DataInputStream(sslSocket.getInputStream());
            OutputStream out = sslSocket.getOutputStream();

            // 1. Exchange SPAKE2_MSG
            byte[] ourSpakeMsg = spake2.getMyMessage();
            writePairingPacket(out, PACKET_TYPE_SPAKE2_MSG, ourSpakeMsg);

            PairingPacketHeader theirSpakeHdr = readPairingHeader(in);
            if (theirSpakeHdr.type != PACKET_TYPE_SPAKE2_MSG) {
                SelfDiagnostics.log("ADB_PAIR", "Unexpected pairing packet type=" + theirSpakeHdr.type);
                return new PairResult(false, targetHost, port,
                        "系统配对响应异常，请重新打开 6 位配对码后再试。", null);
            }
            byte[] theirSpakeMsg = new byte[theirSpakeHdr.payloadLength];
            in.readFully(theirSpakeMsg);

            byte[] sharedSecret = spake2.processPeerMessage(theirSpakeMsg);
            PairingAuthCipher cipher = new PairingAuthCipher(sharedSecret);

            // 2. Exchange encrypted PeerInfo (our RSA public key <-> peer device GUID)
            byte[] adbPubBytes = SelfAdbReviver.buildAdbPublicKeyPayloadBytes((RSAPublicKey) kp.getPublic());
            byte[] ourPeerInfo = buildPeerInfoPacket(PEER_INFO_TYPE_ADB_RSA_PUB_KEY, adbPubBytes);
            byte[] encryptedPeerInfo = cipher.encrypt(ourPeerInfo);
            writePairingPacket(out, PACKET_TYPE_PEER_INFO, encryptedPeerInfo);

            PairingPacketHeader theirInfoHdr = readPairingHeader(in);
            if (theirInfoHdr.type != PACKET_TYPE_PEER_INFO) {
                SelfDiagnostics.log("ADB_PAIR", "Missing peer info packet type=" + theirInfoHdr.type);
                return new PairResult(false, targetHost, port,
                        "系统配对响应不完整，请重新打开 6 位配对码后再试。", null);
            }
            byte[] theirEncPeerInfo = new byte[theirInfoHdr.payloadLength];
            in.readFully(theirEncPeerInfo);

            byte[] decryptedPeerInfo;
            try {
                decryptedPeerInfo = cipher.decrypt(theirEncPeerInfo);
            } catch (AEADBadTagException badTag) {
                return new PairResult(false, targetHost, port,
                        "配对码错误或校验失败，请核对屏幕上最新的 6 位数字配对码后重试。", null);
            } catch (GeneralSecurityException gse) {
                SelfDiagnostics.log("ADB_PAIR", "Pairing decrypt failed: " + gse.getMessage());
                return new PairResult(false, targetHost, port,
                        "配对码不对或已过期，请核对屏幕上最新 6 位数字后重试。", null);
            }

            PeerInfo peerInfo = parsePeerInfoPacket(decryptedPeerInfo);
            ConfigManager.markWirelessAdbPaired(ctx, true);
            SelfDiagnostics.log("ADB_PAIR", "Pairing succeeded host=" + targetHost + " port=" + port
                    + " peerType=" + peerInfo.type + " guid=" + peerInfo.textValue);
            return new PairResult(true, targetHost, port,
                    "无线调试配对成功。", peerInfo);
        } catch (Throwable t) {
            SelfDiagnostics.log("ADB_PAIR", "Pairing error host=" + targetHost + " port=" + port
                    + " err=" + t.getClass().getSimpleName() + ": " + t.getMessage());
            return new PairResult(false, targetHost, port,
                    "连接无线调试失败，请确认屏幕上的 6 位配对码弹窗没有关闭。", null);
        } finally {
            try { if (sslSocket != null) sslSocket.close(); } catch (Throwable ignored) {}
            try { if (plain != null) plain.close(); } catch (Throwable ignored) {}
        }
    }

    private static void writePairingPacket(OutputStream out, byte type, byte[] payload) throws IOException {
        out.write(encodePairingPacketHeader(type, payload.length));
        out.write(payload);
        out.flush();
    }

    private static PairingPacketHeader readPairingHeader(DataInputStream in) throws IOException {
        byte[] hdr = new byte[PACKET_HEADER_SIZE];
        in.readFully(hdr);
        return decodePairingPacketHeader(hdr);
    }

    static byte[] exportKeyingMaterial(SSLSocket sslSocket) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                byte[] res = SSLSockets.exportKeyingMaterial(
                        sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE);
                if (res != null && res.length == EXPORTED_KEY_SIZE) {
                    return res;
                }
            } catch (Throwable t) {
                SelfDiagnostics.log("ADB_PAIR", "SSLSockets.exportKeyingMaterial fallback: " + t.getMessage());
            }
        }
        // Reflection fallback for Conscrypt hidden API / JVM compatibility
        try {
            Class<?> conscryptCls = Class.forName("com.android.org.conscrypt.Conscrypt");
            Method m = conscryptCls.getMethod("exportKeyingMaterial",
                    SSLSocket.class, String.class, byte[].class, int.class);
            Object res = m.invoke(null, sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE);
            if (res instanceof byte[]) {
                return (byte[]) res;
            }
        } catch (Throwable ignored) {}
        Method direct = sslSocket.getClass().getMethod("exportKeyingMaterial",
                String.class, byte[].class, int.class);
        Object res = direct.invoke(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE);
        return (res instanceof byte[]) ? (byte[]) res : null;
    }

    // ---- Pre-flight Physical Checks & Targeted Settings Navigation ----

    /**
     * 判断手机当前是否真实连接着 Wi-Fi（纯 4G/5G 蜂窝网络返回 false）。
     */
    public static boolean isWifiConnected(Context ctx) {
        if (ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network active = cm.getActiveNetwork();
            if (active != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return true;
                }
            }
            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network net : all) {
                    if (net == null) continue;
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps != null
                            && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 判断系统「开发者选项」是否已开启。
     */
    public static boolean isDeveloperOptionsEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.Global.getInt(
                    ctx.getContentResolver(),
                    Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                    0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 判断当前应用是否已拥有「显示在其他应用上层」悬浮窗权限。
     */
    public static boolean canDrawOverlays(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 直达系统 Wi-Fi 设置页。
     */
    public static boolean openWifiSettings(Context ctx) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (tryStartSettingsIntent(app, new Intent(Settings.ACTION_WIFI_SETTINGS))) {
            return true;
        }
        return tryStartSettingsIntent(app, new Intent(Settings.ACTION_SETTINGS));
    }

    /**
     * 直达系统「关于手机」页面（用于未开开发者选项时连续点击版本号）。
     */
    public static boolean openAboutPhoneSettings(Context ctx) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (tryStartSettingsIntent(app, new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) {
            return true;
        }
        return tryStartSettingsIntent(app, new Intent(Settings.ACTION_SETTINGS));
    }

    /**
     * 直达本应用专属悬浮窗授权页（不再盲跳全应用列表；ROM 不支持包 URI 时优雅降级）。
     */
    public static boolean openOverlayPermissionSettings(Context ctx) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        String pkg = app.getPackageName();
        if (pkg != null && !pkg.trim().isEmpty()) {
            Intent pkgOverlay = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + pkg.trim()));
            if (tryStartSettingsIntent(app, pkgOverlay)) {
                return true;
            }
        }
        if (tryStartSettingsIntent(app, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))) {
            return true;
        }
        if (pkg != null && !pkg.trim().isEmpty()) {
            Intent appDetails = new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + pkg.trim()));
            if (tryStartSettingsIntent(app, appDetails)) {
                return true;
            }
        }
        return tryStartSettingsIntent(app, new Intent(Settings.ACTION_SETTINGS));
    }

    /**
     * 仅在已确认开启开发者选项时才打开开发者选项页；未开启绝不静默调用无效 Intent。
     */
    public static boolean openDeveloperOptionsSettings(Context ctx) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!isDeveloperOptionsEnabled(app)) {
            SelfDiagnostics.log("ADB_PAIR", "Developer options disabled; refuse blind jump to development settings");
            return false;
        }
        if (tryStartSettingsIntent(app, new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) {
            return true;
        }
        return tryStartSettingsIntent(app, new Intent(Settings.ACTION_SETTINGS));
    }

    private static boolean tryStartSettingsIntent(Context app, Intent intent) {
        if (app == null || intent == null) return false;
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- Android 11+ Split-Screen / Overlay HUD + Notification RemoteInput + NSD Discovery Flow ----

    public static boolean hasNotificationPermission(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 33) return true;
        return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 判断当前 Activity 是否处于多窗口/分屏模式或平板大屏宽度（>= 600dp）。
     */
    public static boolean isInMultiWindowOrLargeScreen(Activity activity) {
        if (activity == null) return false;
        boolean inMultiWindow = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                inMultiWindow = activity.isInMultiWindowMode();
            }
        } catch (Throwable ignored) {}
        int swDp = 0;
        int wDp = 0;
        try {
            if (activity.getResources() != null && activity.getResources().getConfiguration() != null) {
                Configuration cfg = activity.getResources().getConfiguration();
                swDp = cfg.smallestScreenWidthDp;
                wDp = cfg.screenWidthDp;
            }
        } catch (Throwable ignored) {}
        return isLargeScreenConfig(inMultiWindow, swDp, wDp);
    }

    static boolean isLargeScreenConfig(boolean inMultiWindowMode, int smallestScreenWidthDp, int screenWidthDp) {
        return inMultiWindowMode || smallestScreenWidthDp >= 600 || screenWidthDp >= 600;
    }

    public static String buildSplitPairingGuidanceText(boolean inMultiWindowOrLargeScreen) {
        if (inMultiWindowOrLargeScreen) {
            return "当前已开启分屏/大屏，可直接并排看着 6 位码填在这里";
        }
        return "看到 6 位码后直接点顶部弹出的通知横幅填进去";
    }

    static PairingLaunchStatus evaluateSplitPreFlight(
            int sdkInt,
            boolean wifiConnected,
            boolean devOptionsEnabled,
            boolean notifPermGranted
    ) {
        if (sdkInt < Build.VERSION_CODES.R) {
            return PairingLaunchStatus.BLOCKED_ANDROID_VERSION;
        }
        if (!wifiConnected) {
            return PairingLaunchStatus.BLOCKED_NO_WIFI;
        }
        if (!devOptionsEnabled) {
            return PairingLaunchStatus.BLOCKED_NO_DEV_OPTIONS;
        }
        if (!notifPermGranted) {
            return PairingLaunchStatus.BLOCKED_NO_NOTIF_PERMISSION;
        }
        return null;
    }

    static int computeWirelessDebugIntentFlags(int sdkInt, boolean launchAdjacent) {
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK;
        if (launchAdjacent && sdkInt >= Build.VERSION_CODES.N) {
            flags |= Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT;
        }
        return flags;
    }

    static Intent buildWirelessDebugSettingsIntent(boolean launchAdjacent) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        intent.addFlags(computeWirelessDebugIntentFlags(Build.VERSION.SDK_INT, launchAdjacent));
        return intent;
    }

    /**
     * 纯手机无线调试「分屏优先物理防丢码」启动入口：
     * 1. 严密检查 3 关物理前置（Wi-Fi、开发者选项、通知权限），缺一即拦截并明确返回受阻原因，绝不盲跳；
     * 2. 启动 NSD _adb-tls-pairing._tcp. 监听并建立 sm_wireless_pair_v2 高优横幅通道兜底；
     * 3. API >= 24 时优先附加 FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK 并排拉起开发者选项，
     *    在分屏/平板大屏下与本应用输码区同屏并排；在普通单屏竖屏手机上自动平滑回落 NEW_TASK + SystemUI 高优横幅。
     */
    public static SplitPairLaunchResult launchSplitScreenPairing(
            Activity activity, boolean preferOverlayHud) {
        if (activity == null) {
            return new SplitPairLaunchResult(
                    PairingLaunchStatus.BLOCKED_ANDROID_VERSION,
                    false, false, false, false, false,
                    "当前页面上下文不可用，请重试");
        }
        final Context app = activity.getApplicationContext() != null
                ? activity.getApplicationContext() : activity;
        final boolean multiOrLarge = isInMultiWindowOrLargeScreen(activity);

        PairingLaunchStatus blocked = evaluateSplitPreFlight(
                Build.VERSION.SDK_INT,
                isWifiConnected(app),
                isDeveloperOptionsEnabled(app),
                hasNotificationPermission(app)
        );
        if (blocked != null) {
            String blockHint;
            if (blocked == PairingLaunchStatus.BLOCKED_ANDROID_VERSION) {
                blockHint = "无线调试配对需要 Android 11 及以上系统，请改用电脑数据线授权一次";
            } else if (blocked == PairingLaunchStatus.BLOCKED_NO_WIFI) {
                blockHint = "先连任意 Wi-Fi 后自动亮起";
            } else if (blocked == PairingLaunchStatus.BLOCKED_NO_DEV_OPTIONS) {
                blockHint = "先在关于手机连点 7 次版本号开启开发者选项";
            } else {
                blockHint = "先允许通知权限后自动亮起";
            }
            return new SplitPairLaunchResult(
                    blocked, false, false, multiOrLarge, false, false, blockHint);
        }

        // 前置全部就绪：先启 NSD 监听 + 高优通知通道兜底（NSD 首次发现端口将强弹 Heads-Up 横幅）
        startPairingDiscovery(app);
        ensurePairingChannel(app);
        postPairingInputNotification(app, null, false);

        boolean overlayShown = false;
        if (preferOverlayHud && !multiOrLarge && canDrawOverlays(app)) {
            try {
                WirelessPairOverlayHud.show(app);
                overlayShown = true;
            } catch (Throwable ignored) {}
        }

        boolean wantAdjacent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N;
        boolean startedWithAdjacent = false;
        boolean started = false;
        if (wantAdjacent) {
            Intent adjIntent = buildWirelessDebugSettingsIntent(true);
            try {
                activity.startActivity(adjIntent);
                started = true;
                startedWithAdjacent = true;
            } catch (Throwable ignored) {
                try {
                    app.startActivity(adjIntent);
                    started = true;
                    startedWithAdjacent = true;
                } catch (Throwable ignored2) {}
            }
        }
        if (!started) {
            Intent normalIntent = buildWirelessDebugSettingsIntent(false);
            try {
                activity.startActivity(normalIntent);
                started = true;
            } catch (Throwable ignored) {
                started = tryStartSettingsIntent(app, normalIntent);
            }
        }
        if (!started) {
            started = tryStartSettingsIntent(app, new Intent(Settings.ACTION_SETTINGS));
        }

        boolean launchedAdjacentSplit = startedWithAdjacent && multiOrLarge;
        PairingLaunchStatus launchStatus = launchedAdjacentSplit
                ? PairingLaunchStatus.LAUNCHED_SPLIT_ADJACENT
                : (overlayShown
                        ? PairingLaunchStatus.LAUNCHED_OVERLAY_AND_NOTIF
                        : PairingLaunchStatus.LAUNCHED_NOTIF_ONLY);

        return new SplitPairLaunchResult(
                launchStatus,
                started,
                launchedAdjacentSplit,
                multiOrLarge,
                overlayShown,
                true,
                buildSplitPairingGuidanceText(multiOrLarge)
        );
    }

    public static void addEndpointListener(EndpointListener listener) {
        if (listener == null) return;
        ENDPOINT_LISTENERS.addIfAbsent(listener);
        DiscoveredEndpoint current = discoveredEndpoint;
        if (current != null) {
            dispatchEndpointCallback(listener, current);
        }
    }

    public static void removeEndpointListener(EndpointListener listener) {
        if (listener == null) return;
        ENDPOINT_LISTENERS.remove(listener);
    }

    static void notifyEndpointListeners(DiscoveredEndpoint ep) {
        for (EndpointListener listener : ENDPOINT_LISTENERS) {
            dispatchEndpointCallback(listener, ep);
        }
    }

    private static void dispatchEndpointCallback(EndpointListener listener, DiscoveredEndpoint ep) {
        if (listener == null) return;
        Runnable task = () -> {
            try {
                listener.onEndpointChanged(ep);
            } catch (Throwable ignored) {}
        };
        if (Looper.getMainLooper() != null) {
            MAIN_HANDLER.post(task);
        } else {
            task.run();
        }
    }

    static void setDiscoveredEndpointForTest(DiscoveredEndpoint ep) {
        synchronized (NSD_LOCK) {
            discoveredEndpoint = ep;
            NSD_LOCK.notifyAll();
        }
        notifyEndpointListeners(ep);
    }

    public static void startNotificationPairingFlow(Context ctx) {
        startPairingFlowChecked(ctx, false);
    }

    public static PairingLaunchStatus startPairingFlowChecked(Context ctx, boolean preferOverlayHud) {
        if (ctx == null) return PairingLaunchStatus.BLOCKED_ANDROID_VERSION;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showToastMain(app, "无线调试配对需要 Android 11 及以上系统，当前系统请用电脑数据线授权一次。");
            return PairingLaunchStatus.BLOCKED_ANDROID_VERSION;
        }

        if (!isWifiConnected(app)) {
            showToastMain(app, "请先让手机连上 Wi-Fi，系统无线调试只能在连接 Wi-Fi 时开启。");
            return PairingLaunchStatus.BLOCKED_NO_WIFI;
        }

        if (!isDeveloperOptionsEnabled(app)) {
            showToastMain(app, "请先开启「开发者选项」：在「关于手机」连续点 7 次版本号，再回来配对。");
            openAboutPhoneSettings(app);
            return PairingLaunchStatus.BLOCKED_NO_DEV_OPTIONS;
        }

        boolean overlayReady = preferOverlayHud && canDrawOverlays(app);
        boolean notifReady = hasNotificationPermission(app);
        if (!overlayReady && !notifReady) {
            showToastMain(app, "请先允许通知权限，才能在不退出配对弹窗的情况下通过顶部通知横幅输入 6 位配对码。");
            return PairingLaunchStatus.BLOCKED_NO_NOTIF_PERMISSION;
        }

        startPairingDiscovery(app);
        if (notifReady) {
            ensurePairingChannel(app);
            postPairingInputNotification(app, null, false);
        }
        if (overlayReady) {
            WirelessPairOverlayHud.show(app);
            showToastMain(app, "已开启通知横幅与悬浮小卡：看到 6 位配对码后别关弹窗，直接填入即可。");
        } else {
            showToastMain(app, "进入「无线调试」点出 6 位配对码后，屏幕顶部会自动弹出通知横幅，点「输入配对码」直接填。");
        }
        openDeveloperOptionsSettings(app);
        return overlayReady
                ? PairingLaunchStatus.LAUNCHED_OVERLAY_AND_NOTIF
                : PairingLaunchStatus.LAUNCHED_NOTIF_ONLY;
    }

    /**
     * 公开异步本机配对入口（供悬浮小卡与 UI 直接调用）：
     * 封装 SPAKE2 + TLS 1.3 配对，成功后自动触发后台副屏与权限共享中枢唤醒。
     */
    public static void pairWithCodeAsync(
            Context ctx,
            String code6,
            int explicitPortOrZero,
            PairCallback cb
    ) {
        if (ctx == null) {
            notifyPairFailure(cb, "内部上下文为空，请重试。", false);
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String cleanCode = code6 != null ? code6.replaceAll("\\s+", "") : "";
        if (!cleanCode.matches("\\d{6}")) {
            notifyPairFailure(cb, "请输入完整的 6 位数字配对码。", false);
            return;
        }
        if (explicitPortOrZero < 0 || explicitPortOrZero > 65535) {
            notifyPairFailure(cb, "端口号无效，请检查弹窗上的 5 位数字端口。", true);
            return;
        }

        notifyPairProgress(cb, "正在连接本机无线调试配对端口…");
        ASYNC_PAIR_EXECUTOR.execute(() -> {
            try {
                String targetHost;
                int targetPort;
                if (explicitPortOrZero > 0) {
                    DiscoveredEndpoint cached = getDiscoveredEndpoint();
                    targetHost = (cached != null && cached.host != null)
                            ? cached.host.getHostAddress()
                            : "127.0.0.1";
                    targetPort = explicitPortOrZero;
                } else {
                    DiscoveredEndpoint ep = awaitDiscoveredEndpoint(3000L);
                    if (ep == null || ep.port <= 0) {
                        notifyPairFailure(cb,
                                "暂未自动扫到配对端口，请确认 6 位码弹窗仍开着，或点「手动填端口」输入 5 位端口。",
                                true);
                        return;
                    }
                    targetHost = ep.host != null ? ep.host.getHostAddress() : "127.0.0.1";
                    targetPort = ep.port;
                }

                notifyPairProgress(cb, "正在核验 6 位配对码…");
                PairResult pairRes = pairWithCode(app, targetHost, targetPort, cleanCode);
                if (!pairRes.success) {
                    String humanErr = humanizePairingFailure(pairRes.detail);
                    if (hasNotificationPermission(app)) {
                        postPairingInputNotification(app, humanErr);
                    }
                    notifyPairFailure(cb, humanErr, false);
                    return;
                }

                stopPairingDiscovery();
                notifyPairProgress(cb, "配对已通过，正在开启后台小窗…");
                if (hasNotificationPermission(app)) {
                    postPairingStatusNotification(
                            app,
                            "无线调试配对成功",
                            "正在开启后台小窗…",
                            true);
                }

                WakeOutcome wake = wakeWirelessHubAfterPairing(app);
                notifyPairSuccess(cb, pairRes, wake.hubAlive, wake.connectPort, wake.summary);
            } catch (Throwable t) {
                SelfDiagnostics.log("ADB_PAIR", "pairWithCodeAsync error: " + t.getMessage());
                notifyPairFailure(cb, humanizePairingFailure(t.getMessage()), false);
            }
        });
    }

    static WakeOutcome wakeWirelessHubAfterPairing(Context app) {
        PrivilegeSeedManager.WirelessEndpoint connectEp =
                PrivilegeSeedManager.autoReviveAndDiscoverWirelessAdbEndpoint(app, 4500);
        int connectPort = connectEp != null ? connectEp.port : -1;
        String connectHost = connectEp != null ? connectEp.host : "127.0.0.1";

        if (connectPort <= 0) {
            String detail = "配对已完成，但暂未找到无线调试连接端口，请确认系统「无线调试」开关仍保持开启。";
            postPairingStatusNotification(app, "配对完成 · 待连接无线调试", detail, false);
            return new WakeOutcome(false, -1, detail, detail);
        }

        SelfAdbReviver.ReviveResult reviveRes =
                SelfAdbReviver.autoEnsureShizukuHubOnPort(app, connectPort, connectHost);
        boolean hubAlive = reviveRes != null && reviveRes.hubAlive;
        String rawDetail = (reviveRes != null && reviveRes.detail != null) ? reviveRes.detail.trim() : "";

        String summary;
        if (hubAlive) {
            SelfAdbReviver.ensurePermissionsAutoGrantedViaHub(app);
            summary = "后台小窗已开启，拔线也能继续用，可以回到随身助理继续使用。";
            postPairingStatusNotification(app, "后台小窗已开启", summary, false);
        } else {
            String reason = !rawDetail.isEmpty() ? rawDetail : "暂时未能启动后台小窗";
            summary = "配对已完成，但暂未连上无线调试：" + reason;
            postPairingStatusNotification(app, "配对完成 · 后台小窗待开启", summary, false);
        }
        return new WakeOutcome(hubAlive, connectPort, summary, rawDetail.isEmpty() ? summary : rawDetail);
    }

    static String humanizePairingFailure(String rawDetail) {
        if (rawDetail == null || rawDetail.trim().isEmpty()) {
            return "配对码不对或已过期，请核对屏幕上最新 6 位数字。";
        }
        String s = rawDetail.trim();
        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("配对码错误") || s.contains("解密失败")
                || low.contains("bad tag") || low.contains("aead")
                || low.contains("eofexception") || low.contains("connection reset")) {
            return "配对码不对或已过期，请核对屏幕上最新 6 位数字。";
        }
        if (low.contains("econnrefused") || low.contains("connection refused") || low.contains("timed out")) {
            return "连接配对端口失败，请确认屏幕上的 6 位配对码弹窗没有关闭。";
        }
        return s;
    }

    private static void notifyPairProgress(PairCallback cb, String stageText) {
        if (cb == null) return;
        MAIN_HANDLER.post(() -> {
            try { cb.onProgress(stageText); } catch (Throwable ignored) {}
        });
    }

    private static void notifyPairSuccess(
            PairCallback cb, PairResult res, boolean hubAlive, int connectPort, String summary) {
        if (cb == null) return;
        MAIN_HANDLER.post(() -> {
            try { cb.onSuccess(res, hubAlive, connectPort, summary); } catch (Throwable ignored) {}
        });
    }

    private static void notifyPairFailure(PairCallback cb, String reason, boolean needManualPort) {
        if (cb == null) return;
        MAIN_HANDLER.post(() -> {
            try { cb.onFailure(reason, needManualPort); } catch (Throwable ignored) {}
        });
    }

    public static void startPairingDiscovery(Context ctx) {
        startPairingDiscovery(ctx, DISCOVERY_HARD_TIMEOUT_MS);
    }

    static void startPairingDiscovery(Context ctx, long hardTimeoutMs) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        final NsdManager nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return;

        final long sessionGen;
        final long effectiveTimeoutMs = hardTimeoutMs > 0L ? hardTimeoutMs : DISCOVERY_HARD_TIMEOUT_MS;
        synchronized (NSD_LOCK) {
            stopPairingDiscoveryLocked();
            discoveredEndpoint = null;
            discoveryActive = true;
            sessionGen = DISCOVERY_SESSION_GEN.incrementAndGet();
            activeNsdManager = nsd;
            activeMulticastLock = PrivilegeSeedManager.acquireMulticastLockQuietly(app, "sm_adb_pair_mdns");
            nsdResolveExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "sm-pair-nsd");
                t.setDaemon(true);
                return t;
            });
        }
        notifyEndpointListeners(null);

        boolean started = false;
        synchronized (NSD_LOCK) {
            if (!discoveryActive || activeNsdManager != nsd || DISCOVERY_SESSION_GEN.get() != sessionGen) {
                return;
            }

            NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
                @Override
                public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                    SelfDiagnostics.log("ADB_PAIR", "NSD startDiscoveryFailed err=" + errorCode);
                    stopPairingDiscoveryIfSession(sessionGen);
                }

                @Override
                public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

                @Override
                public void onDiscoveryStarted(String serviceType) {
                    SelfDiagnostics.log("ADB_PAIR", "NSD pairing discovery started");
                }

                @Override
                public void onDiscoveryStopped(String serviceType) {}

                @Override
                public void onServiceFound(NsdServiceInfo serviceInfo) {
                    if (serviceInfo == null || !discoveryActive) return;
                    ExecutorService exec;
                    synchronized (NSD_LOCK) {
                        exec = nsdResolveExecutor;
                    }
                    if (exec == null || exec.isShutdown()) return;
                    exec.execute(() -> resolveCandidateSynchronously(app, nsd, serviceInfo));
                }

                @Override
                public void onServiceLost(NsdServiceInfo serviceInfo) {
                    SelfDiagnostics.log("ADB_PAIR", "NSD pairing service lost: "
                            + (serviceInfo != null ? serviceInfo.getServiceName() : "null"));
                }
            };

            activeDiscoveryListener = listener;
            try {
                nsd.discoverServices(PAIRING_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
                started = true;
                scheduleDiscoveryHardTimeoutLocked(sessionGen, effectiveTimeoutMs);
            } catch (Throwable t) {
                SelfDiagnostics.log("ADB_PAIR", "NSD discoverServices err: " + t.getMessage());
            } finally {
                if (!started) {
                    stopPairingDiscoveryLocked();
                }
            }
        }
    }

    private static void scheduleDiscoveryHardTimeoutLocked(long sessionGen, long timeoutMs) {
        if (activeDiscoveryTimeoutFuture != null) {
            try { activeDiscoveryTimeoutFuture.cancel(false); } catch (Throwable ignored) {}
            activeDiscoveryTimeoutFuture = null;
        }
        activeDiscoveryTimeoutFuture = DISCOVERY_TIMEOUT_SCHEDULER.schedule(() -> {
            if (stopPairingDiscoveryIfSession(sessionGen)) {
                SelfDiagnostics.log("ADB_PAIR",
                        "NSD pairing discovery auto-stopped after hard timeout (" + timeoutMs + "ms)");
            }
        }, Math.max(50L, timeoutMs), TimeUnit.MILLISECONDS);
    }

    static boolean stopPairingDiscoveryIfSession(long sessionGen) {
        synchronized (NSD_LOCK) {
            if (!discoveryActive || DISCOVERY_SESSION_GEN.get() != sessionGen) {
                return false;
            }
            stopPairingDiscoveryLocked();
            return true;
        }
    }

    /**
     * 供纯 JVM 单测验证 NSD/MulticastLock 硬超时自动释放机制。
     */
    static long armDiscoverySessionForTimeoutTest(long timeoutMs, Runnable onAutoReleased) {
        synchronized (NSD_LOCK) {
            stopPairingDiscoveryLocked();
            discoveryActive = true;
            long sessionGen = DISCOVERY_SESSION_GEN.incrementAndGet();
            activeDiscoveryTimeoutFuture = DISCOVERY_TIMEOUT_SCHEDULER.schedule(() -> {
                if (stopPairingDiscoveryIfSession(sessionGen) && onAutoReleased != null) {
                    onAutoReleased.run();
                }
            }, Math.max(20L, timeoutMs), TimeUnit.MILLISECONDS);
            return sessionGen;
        }
    }

    static boolean isDiscoveryActive() {
        return discoveryActive;
    }

    private static void handleResolvedPairingService(Context app, InetAddress host, int port, List<InetAddress> allHosts) {
        if (port <= 0) return;
        InetAddress chosen = PrivilegeSeedManager.selectBestHostAddress(allHosts, host);
        if (chosen == null) return;
        boolean localHit = isLocalHostAddress(chosen);
        if (!localHit && allHosts != null) {
            for (InetAddress a : allHosts) {
                if (isLocalHostAddress(a)) {
                    chosen = a;
                    localHit = true;
                    break;
                }
            }
        }
        if (localHit || discoveredEndpoint == null) {
            DiscoveredEndpoint ep = new DiscoveredEndpoint(chosen, port);
            boolean shouldForceHeadsUp;
            synchronized (NSD_LOCK) {
                shouldForceHeadsUp = shouldTriggerHeadsUpOnEndpointUpdate(discoveredEndpoint, ep);
                discoveredEndpoint = ep;
                NSD_LOCK.notifyAll();
            }
            SelfDiagnostics.log("ADB_PAIR", "Resolved _adb-tls-pairing._tcp: "
                    + ep.host.getHostAddress() + ":" + ep.port
                    + " headsUp=" + shouldForceHeadsUp);
            postPairingInputNotification(app, null, shouldForceHeadsUp);
            WirelessPairOverlayHud.onEndpointDiscovered(ep);
            notifyEndpointListeners(ep);
        }
    }

    private static final class Api34PairNsdHelper {
        private static final Executor DIRECT_EXECUTOR = Runnable::run;

        static void resolveOnce(Context app, NsdManager nsd, NsdServiceInfo candidate) {
            if (Build.VERSION.SDK_INT < 34) return;
            final Object doneLock = new Object();
            final AtomicBoolean done = new AtomicBoolean(false);
            final AtomicInteger pendingPortOnly = new AtomicInteger(0);
            NsdManager.ServiceInfoCallback cb = new NsdManager.ServiceInfoCallback() {
                @Override public void onServiceInfoCallbackRegistrationFailed(int errorCode) {
                    synchronized (doneLock) {
                        done.set(true);
                        doneLock.notifyAll();
                    }
                }

                @Override public void onServiceUpdated(NsdServiceInfo si) {
                    if (si == null || si.getPort() <= 0) {
                        return;
                    }
                    List<InetAddress> addrs = si.getHostAddresses();
                    InetAddress legacyHost = si.getHost();
                    // API 34+ NSD 分包：收到 port > 0 但 hostAddresses 为空且 host 为 null 时先暂存兜底端口，
                    // 不立刻注销回调，继续等待携带真实本机地址的后续回调直至超时。
                    if (!PrivilegeSeedManager.hasAnyHostAddress(addrs, legacyHost)) {
                        pendingPortOnly.set(si.getPort());
                        return;
                    }
                    handleResolvedPairingService(app, legacyHost, si.getPort(), addrs);
                    synchronized (doneLock) {
                        done.set(true);
                        doneLock.notifyAll();
                    }
                }

                @Override public void onServiceLost() {}
                @Override public void onServiceInfoCallbackUnregistered() {}
            };
            try {
                nsd.registerServiceInfoCallback(candidate, DIRECT_EXECUTOR, cb);
                synchronized (doneLock) {
                    long deadline = System.currentTimeMillis() + 2200L;
                    while (!done.get()) {
                        long rem = deadline - System.currentTimeMillis();
                        if (rem <= 0) break;
                        doneLock.wait(rem);
                    }
                }
            } catch (Throwable t) {
                SelfDiagnostics.log("ADB_PAIR", "registerServiceInfoCallback err: " + t.getMessage());
            } finally {
                try { nsd.unregisterServiceInfoCallback(cb); } catch (Throwable ignored) {}
            }
            if (!done.get() && pendingPortOnly.get() > 0) {
                int fallbackPort = pendingPortOnly.get();
                SelfDiagnostics.log("ADB_PAIR",
                        "NSD pairing callback timed out without host address; fallback loopback port=" + fallbackPort);
                handleResolvedPairingService(app, InetAddress.getLoopbackAddress(), fallbackPort, null);
            }
        }
    }

    private static void resolveCandidateSynchronously(Context app, NsdManager nsd, NsdServiceInfo candidate) {
        if (Build.VERSION.SDK_INT >= 34) {
            Api34PairNsdHelper.resolveOnce(app, nsd, candidate);
            return;
        }
        final Object doneLock = new Object();
        final AtomicBoolean done = new AtomicBoolean(false);
        try {
            nsd.resolveService(candidate, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo si, int errorCode) {
                    synchronized (doneLock) {
                        done.set(true);
                        doneLock.notifyAll();
                    }
                }

                @Override
                public void onServiceResolved(NsdServiceInfo si) {
                    try {
                        if (si != null && si.getPort() > 0 && si.getHost() != null) {
                            handleResolvedPairingService(app, si.getHost(), si.getPort(), null);
                        }
                    } finally {
                        synchronized (doneLock) {
                            done.set(true);
                            doneLock.notifyAll();
                        }
                    }
                }
            });
            synchronized (doneLock) {
                long deadline = System.currentTimeMillis() + 1800L;
                while (!done.get()) {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0) break;
                    doneLock.wait(rem);
                }
            }
        } catch (Throwable t) {
            SelfDiagnostics.log("ADB_PAIR", "resolveService err: " + t.getMessage());
        }
    }

    public static DiscoveredEndpoint getDiscoveredEndpoint() {
        return discoveredEndpoint;
    }

    public static DiscoveredEndpoint awaitDiscoveredEndpoint(long timeoutMs) {
        DiscoveredEndpoint current = discoveredEndpoint;
        if (current != null) return current;
        synchronized (NSD_LOCK) {
            long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
            while (discoveredEndpoint == null) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) break;
                try {
                    NSD_LOCK.wait(rem);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return discoveredEndpoint;
        }
    }

    public static void stopPairingDiscovery() {
        synchronized (NSD_LOCK) {
            stopPairingDiscoveryLocked();
        }
    }

    private static void stopPairingDiscoveryLocked() {
        discoveryActive = false;
        DISCOVERY_SESSION_GEN.incrementAndGet();
        ScheduledFuture<?> timeoutFuture = activeDiscoveryTimeoutFuture;
        activeDiscoveryTimeoutFuture = null;
        if (timeoutFuture != null) {
            try { timeoutFuture.cancel(false); } catch (Throwable ignored) {}
        }

        NsdManager nsd = activeNsdManager;
        NsdManager.DiscoveryListener listener = activeDiscoveryListener;
        activeDiscoveryListener = null;
        activeNsdManager = null;

        WifiManager.MulticastLock lock = activeMulticastLock;
        activeMulticastLock = null;

        ExecutorService exec = nsdResolveExecutor;
        nsdResolveExecutor = null;

        try {
            if (nsd != null && listener != null) {
                try {
                    nsd.stopServiceDiscovery(listener);
                } catch (Throwable ignored) {}
            }
        } finally {
            try {
                PrivilegeSeedManager.releaseMulticastLockQuietly(lock);
            } finally {
                if (exec != null) {
                    try { exec.shutdownNow(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    static boolean shouldTriggerHeadsUpOnEndpointUpdate(DiscoveredEndpoint prev, DiscoveredEndpoint next) {
        if (next == null || next.port <= 0) return false;
        return prev == null || prev.port != next.port;
    }

    static String buildPairingNotifTitle(DiscoveredEndpoint ep) {
        return ep != null
                ? "已找到配对窗口 · 点下方填 6 位码"
                : "无线调试配对 · 等待系统 6 位配对码";
    }

    static String buildPairingNotifBody(DiscoveredEndpoint ep, String errorHint) {
        if (errorHint != null && !errorHint.trim().isEmpty()) {
            return errorHint.trim();
        }
        if (ep != null) {
            return "别切回助理！直接点「输入配对码」填屏幕上这 6 位数字";
        }
        return "点开「无线调试」→「使用配对码配对设备」看到 6 位数字后，别切回这里，直接点「输入配对码」填进 6 位数字。";
    }

    static void ensurePairingChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                PAIRING_CHANNEL_ID, "无线调试本机配对（高优横幅）", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("发现系统 6 位配对码弹窗时立即在顶部弹横幅，无需切回应用即可输入配对码");
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0L, 120L});
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    static void postPairingInputNotification(Context ctx, String errorHint) {
        postPairingInputNotification(ctx, errorHint, errorHint != null);
    }

    @SuppressWarnings("deprecation")
    static void postPairingInputNotification(Context ctx, String errorHint, boolean forceHeadsUp) {
        if (ctx == null) return;
        if (!hasNotificationPermission(ctx)) {
            SelfDiagnostics.log("ADB_PAIR", "POST_NOTIFICATIONS missing; skip input notification");
            return;
        }
        ensurePairingChannel(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        DiscoveredEndpoint ep = discoveredEndpoint;
        String title = buildPairingNotifTitle(ep);
        String body = buildPairingNotifBody(ep, errorHint);

        RemoteInput remoteInput = new RemoteInput.Builder(WirelessAdbPairReceiver.KEY_PAIRING_CODE)
                .setLabel("输入屏幕上的 6 位配对码")
                .build();

        Intent submitIntent = new Intent(ctx, WirelessAdbPairReceiver.class);
        submitIntent.setAction(WirelessAdbPairReceiver.ACTION_SUBMIT_CODE);
        int submitFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent submitPi = PendingIntent.getBroadcast(ctx, 30721, submitIntent, submitFlags);

        Notification.Action replyAction = new Notification.Action.Builder(
                null, "输入配对码", submitPi)
                .addRemoteInput(remoteInput)
                .build();

        Intent cancelIntent = new Intent(ctx, WirelessAdbPairReceiver.class);
        cancelIntent.setAction(WirelessAdbPairReceiver.ACTION_CANCEL);
        PendingIntent cancelPi = PendingIntent.getBroadcast(
                ctx, 30722, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action cancelAction = new Notification.Action.Builder(
                null, "取消", cancelPi).build();

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, PAIRING_CHANNEL_ID)
                : new Notification.Builder(ctx);
        builder.setSmallIcon(R.drawable.ic_tile_shield)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(!forceHeadsUp)
                .addAction(replyAction)
                .addAction(cancelAction);
        if (forceHeadsUp && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            builder.setDefaults(Notification.DEFAULT_ALL);
        }
        Notification n = builder.build();
        if (forceHeadsUp) {
            nm.cancel(PAIRING_NOTIF_ID);
        }
        nm.notify(PAIRING_NOTIF_ID, n);
    }

    static void postPairingStatusNotification(Context ctx, String title, String body, boolean ongoing) {
        if (ctx == null) return;
        if (!hasNotificationPermission(ctx)) {
            SelfDiagnostics.log("ADB_PAIR", "POST_NOTIFICATIONS missing; skip status notification");
            return;
        }
        ensurePairingChannel(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, PAIRING_CHANNEL_ID)
                : new Notification.Builder(ctx);
        Notification n = builder
                .setSmallIcon(R.drawable.ic_tile_shield)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .build();
        nm.notify(PAIRING_NOTIF_ID, n);
    }

    static void cancelPairingNotification(Context ctx) {
        if (ctx == null) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(PAIRING_NOTIF_ID);
        }
    }

    private static void showToastMain(Context app, String msg) {
        if (app == null || msg == null) return;
        final Context toastCtx = app.getApplicationContext() != null ? app.getApplicationContext() : app;
        MAIN_HANDLER.post(() ->
                Toast.makeText(toastCtx, msg, Toast.LENGTH_LONG).show());
    }

    private static boolean isLocalHostAddress(InetAddress host) {
        if (host == null) return false;
        if (host.isLoopbackAddress()) return true;
        try {
            byte[] targetBytes = host.getAddress();
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return false;
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress local = addrs.nextElement();
                    if (local != null && (local.equals(host) || Arrays.equals(local.getAddress(), targetBytes))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ---- Low-level Byte / BigInteger / Hash Utilities ----

    private static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 unavailable", e);
        }
    }

    private static void updateWithLengthPrefix(MessageDigest md, byte[] data) {
        byte[] lenLe = new byte[8];
        ByteBuffer.wrap(lenLe).order(ByteOrder.LITTLE_ENDIAN).putLong(0, data.length);
        md.update(lenLe);
        md.update(data);
    }

    static BigInteger fromLittleEndian(byte[] le) {
        byte[] be = new byte[le.length];
        for (int i = 0; i < le.length; i++) {
            be[i] = le[le.length - 1 - i];
        }
        return new BigInteger(1, be);
    }

    static byte[] toLittleEndian32(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[32];
        int copyLen = Math.min(32, be.length);
        for (int i = 0; i < copyLen; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    /**
     * Helper to concatenate byte arrays cleanly.
     */
    static byte[] concat(byte[]... arrays) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (byte[] a : arrays) {
            if (a != null && a.length > 0) {
                bos.write(a, 0, a.length);
            }
        }
        return bos.toByteArray();
    }
}
