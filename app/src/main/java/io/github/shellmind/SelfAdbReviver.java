package io.github.shellmind;

import android.app.KeyguardManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import javax.crypto.Cipher;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * 脱机无限自复活纯 Java TLS 1.3 Wireless ADB 本地握手引擎 (SelfAdbReviver v2.3)：
 * 1. 通过 PrivilegeSeedManager.autoReviveAndDiscoverWirelessAdbPort() 自动开启无线调试并发现本机 TLS 端口；
 * 2. 在 127.0.0.1 上执行标准 ADB 线协议握手：CNXN -> STLS -> 纯 Java TLSv1.3 升级（自签 DER X.509 证书 + 持久化 RSA-2048）；
 * 3. 若本机 adbd 已授权该密钥，即刻通过 OPEN shell:<cmd> 脱机拉起 Shizuku 隐身供血中枢 (sm_shz_hub)！
 */
public class SelfAdbReviver {

    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_CLSE = 0x45534c43;
    static final int A_WRTE = 0x45545257;
    static final int A_STLS = 0x534c5453;

    static final int A_VERSION = 0x01000001;
    static final int A_STLS_VERSION = 0x01000000;
    static final int MAX_PAYLOAD = 1024 * 1024;
    private static final int A_AUTH_TOKEN = 1;
    private static final int A_AUTH_SIGNATURE = 2;
    private static final int A_AUTH_RSAPUBLICKEY = 3;
    private static final int ANDROID_PUBKEY_MODULUS_SIZE_WORDS = 64;
    private static final int ANDROID_PUBKEY_MODULUS_SIZE = ANDROID_PUBKEY_MODULUS_SIZE_WORDS * 4;
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[]{
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final String FEATURES_STR =
            "host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir,apex,abb,sendrecv_v2,openscreen_mdns\0";

    public enum ReviveOutcomeCode {
        ALREADY_ALIVE,
        REVIVED,
        BLOCKED_STEALTH,
        BLOCKED_LOCKED,
        BLOCKED_NO_PERMISSION,
        BLOCKED_NO_KEY,
        BLOCKED_NO_WIFI,
        CACHED_FAILURE,
        CANCELLED_BY_STEALTH,
        PAIRING_REQUIRED,
        FAILED
    }

    public static class ReviveResult {
        public final boolean portFound;
        public final int port;
        public final boolean tlsHandshakeOk;
        public final boolean hubAlive;
        public final String detail;
        public final ReviveOutcomeCode outcomeCode;
        public final boolean preservedPreExistingWifiAdb;
        public final boolean wifiAdbRestoredToOff;

        public ReviveResult(boolean portFound, int port, boolean tlsHandshakeOk, boolean hubAlive, String detail) {
            this(portFound, port, tlsHandshakeOk, hubAlive, detail,
                    inferOutcomeCode(hubAlive, detail), false, false);
        }

        public ReviveResult(
                boolean portFound,
                int port,
                boolean tlsHandshakeOk,
                boolean hubAlive,
                String detail,
                ReviveOutcomeCode outcomeCode,
                boolean preservedPreExistingWifiAdb,
                boolean wifiAdbRestoredToOff
        ) {
            this.portFound = portFound;
            this.port = port;
            this.tlsHandshakeOk = tlsHandshakeOk;
            this.hubAlive = hubAlive;
            this.detail = detail != null ? detail : "";
            this.outcomeCode = outcomeCode != null ? outcomeCode : inferOutcomeCode(hubAlive, detail);
            this.preservedPreExistingWifiAdb = preservedPreExistingWifiAdb;
            this.wifiAdbRestoredToOff = wifiAdbRestoredToOff;
        }

        private static ReviveOutcomeCode inferOutcomeCode(boolean hubAlive, String detail) {
            if (hubAlive) return ReviveOutcomeCode.REVIVED;
            if (isExplicitUnpairedDetail(detail)) return ReviveOutcomeCode.PAIRING_REQUIRED;
            return ReviveOutcomeCode.FAILED;
        }
    }

    /**
     * 按需静默自动恢复环境接口（解耦 Android 系统依赖，支持纯 JVM 全路径红队测试）。
     */
    public interface AutoResumeEnv {
        boolean isHubAlive();
        boolean isKeyguardLocked();
        boolean isManualStealthActive();
        boolean isAutoStealthActive();
        boolean hasWriteSecureSettings();
        boolean hasPersistedWirelessKey();
        boolean isWifiConnected();
        String getNetworkSignature();
        boolean isWifiAdbEnabled();
        boolean setWifiAdbEnabled(boolean enabled);
        boolean enableDeveloperOptions();
        ReviveResult performLocalAdbRevive(BooleanSupplier cancelChecker);
    }

    enum FailureCacheKind {
        TRANSIENT_NETWORK,
        PAIRING_REQUIRED,
        PERMISSION_REVOKED
    }

    static final class FailureCacheEntry {
        final String networkSignature;
        final FailureCacheKind kind;
        final String detail;
        final long recordedAtMs;

        FailureCacheEntry(String networkSignature, FailureCacheKind kind, String detail, long recordedAtMs) {
            this.networkSignature = networkSignature != null ? networkSignature : "";
            this.kind = kind;
            this.detail = detail != null ? detail : "";
            this.recordedAtMs = recordedAtMs;
        }
    }

    /**
     * 后台副屏按需静默自动恢复协调器：
     * - 绝不在开机或切网广播时主动拨动无线调试，仅在真实发起后台副屏操作时按需触发；
     * - 强门控：解锁态 + 非手动/自动隐身 + WRITE_SECURE_SETTINGS + 持久化无线密钥 + Wi-Fi 在线；
     * - 单飞合并（Single-flight coalescing）：并发请求共享唯一在飞尝试，杜绝重复开关 adb_wifi_enabled；
     * - 原值守恒：仅当我们自己将 adb_wifi_enabled 从 0 打开为 1 时，才在 finally 恢复为 0；
     * - 网络签名防循环缓存：同网失败后绝不盲目重试，换网/显式重试/配对成功后自动清除；
     * - 隐私盾瞬间取消：手动或自动隐私隐身激活时立刻中止在飞尝试并还原无线调试状态。
     */
    public static final class OnDemandAutoResumeCoordinator {
        private static final class InFlightAttempt {
            final CountDownLatch doneLatch = new CountDownLatch(1);
            final AtomicBoolean cancelled = new AtomicBoolean(false);
            volatile Thread workerThread;
            volatile ReviveResult result;
        }

        private final Object lock = new Object();
        private InFlightAttempt activeAttempt = null;
        private FailureCacheEntry failureCache = null;

        public ReviveResult ensureHubReadyOnDemand(AutoResumeEnv env, boolean userExplicitRetry) {
            if (env == null) {
                return new ReviveResult(false, -1, false, false,
                        "上下文不可用，无法执行按需自动恢复。",
                        ReviveOutcomeCode.FAILED, false, false);
            }
            if (env.isHubAlive()) {
                synchronized (lock) {
                    failureCache = null;
                }
                return new ReviveResult(true, 0, true, true,
                        "后台小窗已在线，可直接运行。",
                        ReviveOutcomeCode.ALREADY_ALIVE, false, false);
            }
            if (env.isManualStealthActive() || env.isAutoStealthActive()) {
                return new ReviveResult(false, -1, false, false,
                        "当前处于隐私隐身护盾状态，已跳过后台小屏自动恢复。",
                        ReviveOutcomeCode.BLOCKED_STEALTH, false, false);
            }
            if (env.isKeyguardLocked()) {
                return new ReviveResult(false, -1, false, false,
                        "手机处于锁屏状态，解锁后再试即可按需自动恢复后台小屏。",
                        ReviveOutcomeCode.BLOCKED_LOCKED, false, false);
            }
            if (!env.hasWriteSecureSettings()) {
                String msg = "缺少修改系统安全设置授权，请到「设备状态体检」开启一次权限后再试。";
                synchronized (lock) {
                    failureCache = new FailureCacheEntry(
                            safeSig(env.getNetworkSignature()),
                            FailureCacheKind.PERMISSION_REVOKED,
                            msg,
                            System.currentTimeMillis());
                }
                return new ReviveResult(false, -1, false, false,
                        msg, ReviveOutcomeCode.BLOCKED_NO_PERMISSION, false, false);
            }
            if (!env.hasPersistedWirelessKey()) {
                String msg = "本机尚未完成无线调试首次配对，请到「设置 → 后台小屏」完成一次 6 位码配对。";
                synchronized (lock) {
                    failureCache = new FailureCacheEntry(
                            safeSig(env.getNetworkSignature()),
                            FailureCacheKind.PAIRING_REQUIRED,
                            msg,
                            System.currentTimeMillis());
                }
                return new ReviveResult(false, -1, false, false,
                        msg, ReviveOutcomeCode.BLOCKED_NO_KEY, false, false);
            }
            if (!env.isWifiConnected()) {
                return new ReviveResult(false, -1, false, false,
                        "重启或断开后首次自动唤醒需要连上 Wi-Fi，连上 Wi-Fi 后再试即可自动恢复（拉起后拔线或切 4G/5G 也能继续用）。",
                        ReviveOutcomeCode.BLOCKED_NO_WIFI, false, false);
            }

            final String currentNetSig = safeSig(env.getNetworkSignature());
            InFlightAttempt leader = null;
            InFlightAttempt joinTarget = null;

            synchronized (lock) {
                if (activeAttempt != null) {
                    joinTarget = activeAttempt;
                } else {
                    if (userExplicitRetry) {
                        failureCache = null;
                    } else if (failureCache != null) {
                        if (failureCache.kind == FailureCacheKind.PAIRING_REQUIRED) {
                            return new ReviveResult(false, -1, false, false,
                                    failureCache.detail,
                                    ReviveOutcomeCode.PAIRING_REQUIRED, false, false);
                        }
                        if (failureCache.kind == FailureCacheKind.PERMISSION_REVOKED) {
                            return new ReviveResult(false, -1, false, false,
                                    failureCache.detail,
                                    ReviveOutcomeCode.BLOCKED_NO_PERMISSION, false, false);
                        }
                        if (currentNetSig.equals(failureCache.networkSignature)) {
                            return new ReviveResult(false, -1, false, false,
                                    failureCache.detail,
                                    ReviveOutcomeCode.CACHED_FAILURE, false, false);
                        }
                        // 网络签名确实变化：清除旧网缓存，允许在新网络尝试一次
                        failureCache = null;
                    }
                    leader = new InFlightAttempt();
                    leader.workerThread = Thread.currentThread();
                    activeAttempt = leader;
                }
            }

            if (joinTarget != null) {
                try {
                    joinTarget.doneLatch.await();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return new ReviveResult(false, -1, false, env.isHubAlive(),
                            "等待后台小屏自动恢复时被中断。",
                            ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                }
                ReviveResult shared = joinTarget.result;
                return shared != null ? shared : new ReviveResult(false, -1, false, env.isHubAlive(),
                        "后台小屏自动恢复未完成。", ReviveOutcomeCode.FAILED, false, false);
            }

            final InFlightAttempt myAttempt = leader;
            boolean wasWifiAdbAlreadyOn = false;
            boolean weEnabledWifiAdb = false;
            boolean restoredToOff = false;
            ReviveResult finalResult = null;

            final BooleanSupplier isCancelled = () -> myAttempt.cancelled.get()
                    || env.isManualStealthActive()
                    || env.isAutoStealthActive()
                    || Thread.currentThread().isInterrupted();

            try {
                if (isCancelled.getAsBoolean()) {
                    finalResult = new ReviveResult(false, -1, false, false,
                            "检测到隐私保护或取消信号，已停止后台小屏自动恢复。",
                            ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                } else if (env.isHubAlive()) {
                    synchronized (lock) { failureCache = null; }
                    finalResult = new ReviveResult(true, 0, true, true,
                            "后台小窗已在线，可直接运行。",
                            ReviveOutcomeCode.ALREADY_ALIVE, false, false);
                } else {
                    wasWifiAdbAlreadyOn = env.isWifiAdbEnabled();
                    if (!wasWifiAdbAlreadyOn) {
                        if (isCancelled.getAsBoolean()) {
                            finalResult = new ReviveResult(false, -1, false, false,
                                    "检测到隐私保护或取消信号，已停止后台小屏自动恢复。",
                                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                        } else {
                            env.enableDeveloperOptions();
                            weEnabledWifiAdb = env.setWifiAdbEnabled(true);
                        }
                    }

                    if (finalResult == null && isCancelled.getAsBoolean()) {
                        finalResult = new ReviveResult(false, -1, false, false,
                                "检测到隐私保护已开启，已中止无线调试唤醒。",
                                ReviveOutcomeCode.CANCELLED_BY_STEALTH, wasWifiAdbAlreadyOn, false);
                    }

                    if (finalResult == null) {
                        ReviveResult raw = env.performLocalAdbRevive(isCancelled);
                        boolean cancelledAfter = isCancelled.getAsBoolean();
                        boolean aliveNow = !cancelledAfter && ((raw != null && raw.hubAlive) || env.isHubAlive());
                        if (cancelledAfter) {
                            finalResult = new ReviveResult(false, -1, false, false,
                                    "隐私保护已生效，已安全中止本次后台小屏唤醒。",
                                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, wasWifiAdbAlreadyOn, false);
                        } else if (aliveNow) {
                            synchronized (lock) { failureCache = null; }
                            int port = raw != null ? raw.port : 0;
                            String detail = (raw != null && !raw.detail.isEmpty())
                                    ? raw.detail : "后台小窗已静默自动恢复，拔线也能继续用。";
                            finalResult = new ReviveResult(true, port, true, true, detail,
                                    ReviveOutcomeCode.REVIVED, wasWifiAdbAlreadyOn, false);
                        } else {
                            String rawDetail = raw != null ? raw.detail : "";
                            boolean pairingNeeded = (raw != null && raw.outcomeCode == ReviveOutcomeCode.PAIRING_REQUIRED)
                                    || isExplicitUnpairedDetail(rawDetail);
                            boolean permRevoked = !env.hasWriteSecureSettings()
                                    || (raw != null && raw.outcomeCode == ReviveOutcomeCode.BLOCKED_NO_PERMISSION);

                            if (permRevoked) {
                                String msg = "系统修改安全设置授权已失效，请到「设备状态体检」重新开启后再试。";
                                synchronized (lock) {
                                    failureCache = new FailureCacheEntry(
                                            currentNetSig, FailureCacheKind.PERMISSION_REVOKED, msg, System.currentTimeMillis());
                                }
                                finalResult = new ReviveResult(false, -1, false, false, msg,
                                        ReviveOutcomeCode.BLOCKED_NO_PERMISSION, wasWifiAdbAlreadyOn, false);
                            } else if (pairingNeeded) {
                                String msg = !rawDetail.isEmpty() ? rawDetail
                                        : "本机无线调试配对已失效，请到「设置 → 后台小屏」用 6 位码重新配对一次。";
                                synchronized (lock) {
                                    failureCache = new FailureCacheEntry(
                                            currentNetSig, FailureCacheKind.PAIRING_REQUIRED, msg, System.currentTimeMillis());
                                }
                                finalResult = new ReviveResult(raw != null && raw.portFound, raw != null ? raw.port : -1,
                                        false, false, msg, ReviveOutcomeCode.PAIRING_REQUIRED, wasWifiAdbAlreadyOn, false);
                            } else {
                                String failMsg = !rawDetail.isEmpty() ? rawDetail
                                        : "当前网络下暂未自动唤醒后台小屏（已避免重复重试），可检查 Wi-Fi 后手动点「重新唤醒」。";
                                synchronized (lock) {
                                    failureCache = new FailureCacheEntry(
                                            currentNetSig, FailureCacheKind.TRANSIENT_NETWORK, failMsg, System.currentTimeMillis());
                                }
                                finalResult = new ReviveResult(raw != null && raw.portFound, raw != null ? raw.port : -1,
                                        raw != null && raw.tlsHandshakeOk, false, failMsg,
                                        ReviveOutcomeCode.FAILED, wasWifiAdbAlreadyOn, false);
                            }
                        }
                    }
                }
            } finally {
                // 原值守恒：仅当我们自己将 adb_wifi_enabled 从 0 打开为 1 时才恢复回 0；
                // 用户原本已开启无线调试时绝不擅自关闭！
                if (weEnabledWifiAdb) {
                    try {
                        restoredToOff = env.setWifiAdbEnabled(false);
                    } catch (Throwable ignored) {}
                }
                if (finalResult != null && restoredToOff && !finalResult.wifiAdbRestoredToOff) {
                    finalResult = new ReviveResult(
                            finalResult.portFound,
                            finalResult.port,
                            finalResult.tlsHandshakeOk,
                            finalResult.hubAlive,
                            finalResult.detail,
                            finalResult.outcomeCode,
                            finalResult.preservedPreExistingWifiAdb,
                            true);
                }
                myAttempt.result = finalResult;
                synchronized (lock) {
                    if (activeAttempt == myAttempt) {
                        activeAttempt = null;
                    }
                }
                myAttempt.doneLatch.countDown();
            }
            return finalResult;
        }

        public boolean cancelActiveAttempt(String reason) {
            InFlightAttempt cur;
            synchronized (lock) {
                cur = activeAttempt;
            }
            if (cur == null) return false;
            cur.cancelled.set(true);
            Thread wt = cur.workerThread;
            if (wt != null && wt != Thread.currentThread()) {
                try { wt.interrupt(); } catch (Throwable ignored) {}
            }
            SelfDiagnostics.log("ADB_REVIVE", "Cancelled active on-demand auto-resume: reason=" + reason);
            return true;
        }

        public void invalidateFailureCache(String reason) {
            synchronized (lock) {
                failureCache = null;
            }
            SelfDiagnostics.log("ADB_REVIVE", "Invalidated auto-resume failure cache: reason=" + reason);
        }

        public boolean hasActiveAttempt() {
            synchronized (lock) {
                return activeAttempt != null;
            }
        }

        public boolean hasCachedFailureForNetwork(String networkSignature) {
            synchronized (lock) {
                if (failureCache == null) return false;
                if (failureCache.kind != FailureCacheKind.TRANSIENT_NETWORK) return true;
                return safeSig(networkSignature).equals(failureCache.networkSignature);
            }
        }

        private static String safeSig(String sig) {
            return sig == null ? "" : sig.trim();
        }
    }

    private static final OnDemandAutoResumeCoordinator GLOBAL_AUTO_RESUME = new OnDemandAutoResumeCoordinator();
    private static volatile Socket activeReviveSocket = null;

    public static void cancelActiveAutoResume(String reason) {
        GLOBAL_AUTO_RESUME.cancelActiveAttempt(reason);
        Socket sock = activeReviveSocket;
        if (sock != null) {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    public static void invalidateAutoResumeFailureCache(String reason) {
        GLOBAL_AUTO_RESUME.invalidateFailureCache(reason);
    }

    public static boolean hasPersistedWirelessKeyFiles(Context ctx) {
        if (ctx == null) return false;
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return false;
            File priv = new File(dir, "adb_reviver.pk8");
            File pub = new File(dir, "adb_reviver.pub");
            return priv.isFile() && priv.length() > 0 && pub.isFile() && pub.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String computeNetworkSignature(Context ctx) {
        if (ctx == null) return "no_ctx";
        if (!WirelessAdbPairer.isWifiConnected(ctx)) {
            return "no_wifi";
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "wifi_unknown";
            Network active = cm.getActiveNetwork();
            if (active == null) return "no_wifi";
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return "no_wifi";
            }
            StringBuilder sb = new StringBuilder("wifi:");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                sb.append(active.getNetworkHandle());
            }
            LinkProperties lp = cm.getLinkProperties(active);
            if (lp != null) {
                if (lp.getInterfaceName() != null) {
                    sb.append('|').append(lp.getInterfaceName());
                }
                List<String> v4s = new ArrayList<>();
                for (LinkAddress la : lp.getLinkAddresses()) {
                    if (la == null || la.getAddress() == null) continue;
                    InetAddress addr = la.getAddress();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        v4s.add(addr.getHostAddress());
                    }
                }
                Collections.sort(v4s);
                for (String ip : v4s) {
                    sb.append('|').append(ip);
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "wifi_fallback";
        }
    }

    private static AutoResumeEnv createAndroidAutoResumeEnv(Context ctx) {
        final Context app = ctx != null && ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        return new AutoResumeEnv() {
            @Override public boolean isHubAlive() {
                return ShizukuCompatHub.isHubAlive();
            }

            @Override public boolean isKeyguardLocked() {
                if (app == null) return false;
                try {
                    KeyguardManager km = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
                    return km != null && km.isKeyguardLocked();
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override public boolean isManualStealthActive() {
                return app != null && AutoStealthGuard.isTrueStealthActive(app);
            }

            @Override public boolean isAutoStealthActive() {
                return AutoStealthGuard.isAutoStealthCurrentlyActive();
            }

            @Override public boolean hasWriteSecureSettings() {
                return PrivilegeSeedManager.hasWriteSecureSettings(app);
            }

            @Override public boolean hasPersistedWirelessKey() {
                return hasPersistedWirelessKeyFiles(app);
            }

            @Override public boolean isWifiConnected() {
                return app != null && WirelessAdbPairer.isWifiConnected(app);
            }

            @Override public String getNetworkSignature() {
                return computeNetworkSignature(app);
            }

            @Override public boolean isWifiAdbEnabled() {
                if (app == null) return false;
                try {
                    return "1".equals(Settings.Global.getString(app.getContentResolver(), "adb_wifi_enabled"));
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override public boolean setWifiAdbEnabled(boolean enabled) {
                return app != null && PrivilegeSeedManager.putGlobal(app, "adb_wifi_enabled", enabled ? "1" : "0");
            }

            @Override public boolean enableDeveloperOptions() {
                return app != null && PrivilegeSeedManager.putGlobal(app, "development_settings_enabled", "1");
            }

            @Override public ReviveResult performLocalAdbRevive(BooleanSupplier cancelChecker) {
                return reviveShizukuHubOverLocalTlsInternal(app, false, cancelChecker);
            }
        };
    }

    /**
     * 后台副屏按需静默自动恢复统一入口（推荐 BgVirtualDisplayManager / CommandCoordinator 调用）。
     */
    public static ReviveResult ensureHubReadyOnDemand(Context ctx, boolean userExplicitRetry) {
        if (ctx == null) {
            return new ReviveResult(false, -1, false, false,
                    "上下文不可用，无法执行按需自动恢复。",
                    ReviveOutcomeCode.FAILED, false, false);
        }
        return GLOBAL_AUTO_RESUME.ensureHubReadyOnDemand(createAndroidAutoResumeEnv(ctx), userExplicitRetry);
    }

    private static class AdbPacket {
        final int cmd;
        final int arg0;
        final int arg1;
        final byte[] payload;

        AdbPacket(int cmd, int arg0, int arg1, byte[] payload) {
            this.cmd = cmd;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload != null ? payload : new byte[0];
        }
    }

    public static void ensurePermissionsAutoGrantedViaHub(Context ctx) {
        if (ctx == null) return;
        try {
            if (PrivilegeSeedManager.hasWriteSecureSettings(ctx)
                    && PrivilegeSeedManager.hasDump(ctx)
                    && PrivilegeSeedManager.hasWriteSettings(ctx)
                    && PrivilegeSeedManager.hasUsageStats(ctx)
                    && PrivilegeSeedManager.canDrawOverlays(ctx)) {
                return;
            }
            if (ShizukuCompatHub.isHubAlive()) {
                PrivilegeExecutor.execute(PrivilegeExecutor.Mode.SHIZUKU, ShizukuCompatHub.AUTO_GRANT_PERMISSIONS_CMD);
            }
        } catch (Throwable ignored) {}
    }

    private static final long HUB_ALIVE_POLL_MS = 5500L;
    static final int POST_TLS_INITIAL_READ_TIMEOUT_MS = 1200;
    static final int POST_TLS_AFTER_SEND_READ_TIMEOUT_MS = 3500;
    static final long INTERACTIVE_KEY_BIND_WAIT_MS = 25000L;

    enum PostTlsCnxnStatus {
        CONNECTED,
        TIMEOUT,
        PEER_REJECTED,
        UNEXPECTED_PACKET,
        IO_ERROR
    }

    static final class PostTlsCnxnOutcome {
        final PostTlsCnxnStatus status;
        final boolean sentClientCnxn;
        final String errorDetail;

        PostTlsCnxnOutcome(PostTlsCnxnStatus status, boolean sentClientCnxn, String errorDetail) {
            this.status = status;
            this.sentClientCnxn = sentClientCnxn;
            this.errorDetail = errorDetail != null ? errorDetail : "";
        }
    }

    private static boolean isExplicitUnpairedDetail(String detail) {
        return detail != null && (detail.contains("尚未授信") || detail.contains("重新用 6 位配对码") || detail.contains("授权已失效"));
    }

    private static boolean isRsaAuthPendingDetail(String detail) {
        return detail != null && (detail.contains("允许 USB 调试吗") || detail.contains("一律允许"));
    }

    public static ReviveResult autoEnsureShizukuHub(Context ctx, boolean interactiveKeyBind) {
        if (ShizukuCompatHub.isHubAlive()) {
            ensurePermissionsAutoGrantedViaHub(ctx);
            return new ReviveResult(true, 0, true, true, "后台小窗已开启，拔线也能继续用。",
                    ReviveOutcomeCode.ALREADY_ALIVE, false, false);
        }
        if (ctx != null && AutoStealthGuard.isAnyStealthActive(ctx)) {
            return new ReviveResult(false, -1, false, false,
                    "当前处于隐私隐身护盾状态，已跳过无线调试唤醒。",
                    ReviveOutcomeCode.BLOCKED_STEALTH, false, false);
        }
        if (!interactiveKeyBind) {
            return ensureHubReadyOnDemand(ctx, false);
        }
        String bootCmd = ShizukuCompatHub.buildAppProcessBootCommand(ctx);
        ReviveResult r5555 = executeLocalAdbShellInternal(
                ctx, "127.0.0.1", 5555, bootCmd,
                INTERACTIVE_KEY_BIND_WAIT_MS,
                true, null);
        ReviveResult r5555BootFailure = null;
        if (r5555.tlsHandshakeOk) {
            boolean alive = r5555.hubAlive || pollHubAlive(HUB_ALIVE_POLL_MS, null);
            if (alive) {
                ensurePermissionsAutoGrantedViaHub(ctx);
                invalidateAutoResumeFailureCache("revived_5555");
                return new ReviveResult(true, 5555, true, true,
                        "后台小窗已开启，拔线也能继续用。");
            }
            String logTail = readShzBootLogTail(ctx, "127.0.0.1", 5555);
            if (!logTail.isEmpty()) {
                SelfDiagnostics.log("ADB_REVIVE", "5555 hub boot log tail: " + logTail);
            }
            r5555BootFailure = new ReviveResult(true, 5555, true, false,
                    "已连上无线调试，但后台小窗暂时未能启动，请稍后重试。");
        }
        boolean port5555AwaitingRsaAuth = isRsaAuthPendingDetail(r5555.detail);

        ReviveResult tlsRes = ensureHubReadyOnDemand(ctx, true);
        if (tlsRes != null && tlsRes.hubAlive) {
            return tlsRes;
        }
        if (port5555AwaitingRsaAuth && (tlsRes == null || !tlsRes.portFound)) {
            return r5555;
        }
        if (r5555BootFailure != null && (tlsRes == null || !tlsRes.portFound)) {
            return r5555BootFailure;
        }
        return tlsRes != null ? tlsRes : r5555;
    }

    /**
     * 直连已知无线调试连接端口唤醒 sm_shz_hub，避免配对后丢弃已发现端口再次重扫 mDNS、盲连 5555 或重写 adb_wifi_enabled。
     */
    public static ReviveResult autoEnsureShizukuHubOnPort(Context ctx, int knownConnectPort, String knownHost) {
        return autoEnsureShizukuHubOnPort(ctx, knownConnectPort, knownHost, false);
    }

    public static ReviveResult autoEnsureShizukuHubOnPort(
            Context ctx, int knownConnectPort, String knownHost, boolean interactiveKeyBind) {
        return autoEnsureShizukuHubOnPortInternal(ctx, knownConnectPort, knownHost, interactiveKeyBind, null);
    }

    private static ReviveResult autoEnsureShizukuHubOnPortInternal(
            Context ctx, int knownConnectPort, String knownHost, boolean interactiveKeyBind, BooleanSupplier cancelChecker) {
        if (ShizukuCompatHub.isHubAlive()) {
            ensurePermissionsAutoGrantedViaHub(ctx);
            return new ReviveResult(true, knownConnectPort, true, true, "后台小窗已开启，拔线也能继续用。",
                    ReviveOutcomeCode.ALREADY_ALIVE, false, false);
        }
        if ((cancelChecker != null && cancelChecker.getAsBoolean())
                || (ctx != null && AutoStealthGuard.isAnyStealthActive(ctx))) {
            return new ReviveResult(false, -1, false, false,
                    "隐私保护已生效，已停止后台小屏唤醒。",
                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
        }
        if (knownConnectPort <= 0) {
            return reviveShizukuHubOverLocalTlsInternal(ctx, true, cancelChecker);
        }
        String bootCmd = ShizukuCompatHub.buildAppProcessBootCommand(ctx);
        SelfDiagnostics.log("ADB_REVIVE", "Direct connect known port=" + knownConnectPort
                + " host=" + (knownHost != null ? knownHost : "127.0.0.1")
                + " interactiveKeyBind=" + interactiveKeyBind);
        long authWaitMs = interactiveKeyBind ? INTERACTIVE_KEY_BIND_WAIT_MS : 4500L;
        ReviveResult res = executeLocalAdbShellOnHosts(
                ctx, knownHost, knownConnectPort, bootCmd, authWaitMs, interactiveKeyBind, cancelChecker);
        if (res.tlsHandshakeOk) {
            if (knownConnectPort != 5555) {
                ConfigManager.saveLastWirelessAdbEndpoint(ctx, knownHost, knownConnectPort);
            }
            boolean alive = res.hubAlive || pollHubAlive(HUB_ALIVE_POLL_MS, cancelChecker);
            if (alive) {
                ensurePermissionsAutoGrantedViaHub(ctx);
                invalidateAutoResumeFailureCache("revived_on_port");
                return new ReviveResult(true, knownConnectPort, true, true,
                        "后台小窗已开启，拔线也能继续用。");
            }
            String logTail = readShzBootLogTail(ctx, knownHost, knownConnectPort);
            SelfDiagnostics.log("ADB_REVIVE", "Hub not alive after " + HUB_ALIVE_POLL_MS + "ms; logTail=" + logTail);
            return new ReviveResult(true, knownConnectPort, true, false,
                    "已连上无线调试，但后台小窗暂时未能启动，请稍后重试。");
        }
        return res;
    }

    private static boolean pollHubAlive(long maxWaitMs) {
        return pollHubAlive(maxWaitMs, null);
    }

    private static boolean pollHubAlive(long maxWaitMs, BooleanSupplier cancelChecker) {
        long deadline = System.currentTimeMillis() + Math.max(0L, maxWaitMs);
        while (System.currentTimeMillis() < deadline) {
            if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                return false;
            }
            if (ShizukuCompatHub.isHubAlive()) {
                return true;
            }
            try {
                Thread.sleep(80L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (cancelChecker != null && cancelChecker.getAsBoolean()) {
            return false;
        }
        return ShizukuCompatHub.isHubAlive();
    }

    private static String readShzBootLogTail(Context ctx, String knownHost, int knownPort) {
        try {
            File f = new File("/data/local/tmp/sm_shz.log");
            if (f.exists() && f.canRead() && f.length() > 0) {
                byte[] raw = readAll(f);
                String text = new String(raw, StandardCharsets.UTF_8).trim();
                if (!text.isEmpty()) {
                    return text.length() > 280 ? text.substring(text.length() - 280) : text;
                }
            }
        } catch (Throwable ignored) {}
        if (ctx != null && knownPort > 0) {
            try {
                ReviveResult tailRes = executeLocalAdbShellOnHosts(
                        ctx, knownHost, knownPort, "tail -n 10 /data/local/tmp/sm_shz.log 2>/dev/null || true", 2000L, false);
                if (tailRes != null && tailRes.detail != null) {
                    int idx = tailRes.detail.indexOf("输出：");
                    if (idx >= 0) {
                        String tail = tailRes.detail.substring(idx + 3).trim();
                        if (!tail.isEmpty()) {
                            return tail.length() > 280 ? tail.substring(tail.length() - 280) : tail;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return "";
    }

    public static ReviveResult reviveShizukuHubOverLocalTls(Context ctx) {
        return ensureHubReadyOnDemand(ctx, true);
    }

    private static ReviveResult reviveShizukuHubOverLocalTlsInternal(
            Context ctx, boolean toggleWifiAdbIfOff, BooleanSupplier cancelChecker) {
        if (ShizukuCompatHub.isHubAlive()) {
            ensurePermissionsAutoGrantedViaHub(ctx);
            return new ReviveResult(true, 0, true, true, "后台小窗已开启，拔线也能继续用。",
                    ReviveOutcomeCode.ALREADY_ALIVE, false, false);
        }
        if ((cancelChecker != null && cancelChecker.getAsBoolean())
                || (ctx != null && AutoStealthGuard.isAnyStealthActive(ctx))) {
            return new ReviveResult(false, -1, false, false,
                    "隐私保护已生效，已停止后台小屏唤醒。",
                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
        }

        // 优先复用最近一次成功连接的无线调试 (host, port)，先做 350ms TCP 连通探活
        int rememberedPort = ConfigManager.getLastWirelessAdbPort(ctx);
        String rememberedHost = ConfigManager.getLastWirelessAdbHost(ctx);
        ReviveResult rememberedFail = null;
        if (rememberedPort > 0 && rememberedPort != 5555) {
            PrivilegeSeedManager.WirelessEndpoint liveRemembered =
                    PrivilegeSeedManager.probeReachableWirelessEndpoint(rememberedHost, rememberedPort);
            if (liveRemembered != null) {
                if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                    return new ReviveResult(false, -1, false, false,
                            "隐私保护已生效，已停止后台小屏唤醒。",
                            ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                }
                SelfDiagnostics.log("ADB_REVIVE",
                        "Reusing reachable remembered wireless endpoint "
                                + liveRemembered.host + ":" + liveRemembered.port);
                ReviveResult r = autoEnsureShizukuHubOnPortInternal(
                        ctx, liveRemembered.port, liveRemembered.host, false, cancelChecker);
                if (r != null && r.hubAlive) {
                    return r;
                }
                rememberedFail = r;
                if (r != null && (isExplicitUnpairedDetail(r.detail)
                        || r.outcomeCode == ReviveOutcomeCode.CANCELLED_BY_STEALTH)) {
                    return r;
                }
            } else {
                SelfDiagnostics.log("ADB_REVIVE",
                        "Remembered wireless endpoint unreachable, fallback to NSD: "
                                + (rememberedHost.isEmpty() ? "127.0.0.1" : rememberedHost) + ":" + rememberedPort);
            }
        }

        if (cancelChecker != null && cancelChecker.getAsBoolean()) {
            return new ReviveResult(false, -1, false, false,
                    "隐私保护已生效，已停止后台小屏唤醒。",
                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
        }

        PrivilegeSeedManager.WirelessEndpoint ep =
                PrivilegeSeedManager.autoReviveAndDiscoverWirelessAdbEndpoint(
                        ctx, 4500, toggleWifiAdbIfOff, cancelChecker);
        if (cancelChecker != null && cancelChecker.getAsBoolean()) {
            return new ReviveResult(false, -1, false, false,
                    "隐私保护已生效，已停止后台小屏唤醒。",
                    ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
        }
        if (ep == null || ep.port <= 0) {
            if (rememberedFail != null) {
                return rememberedFail;
            }
            SelfDiagnostics.log("ADB_REVIVE", "autoRevive port=-1 (no wifi or adb_wifi blocked)");
            return new ReviveResult(false, -1, false, false,
                    "未找到无线调试连接端口，请确认已连 Wi-Fi 并开启系统「无线调试」，也可点下方手动填 5 位连接端口。");
        }

        SelfDiagnostics.log("ADB_REVIVE", "Discovered local _adb-tls-connect " + ep.host + ":" + ep.port);
        return autoEnsureShizukuHubOnPortInternal(ctx, ep.port, ep.host, false, cancelChecker);
    }

    public static ReviveResult executeLocalShellOverTls(Context ctx, int port, String shellCommand) {
        return executeLocalAdbShell(ctx, port, shellCommand, 4500L);
    }

    public static ReviveResult executeLocalShellOverTls(Context ctx, String knownHost, int port, String shellCommand) {
        return executeLocalAdbShellOnHosts(ctx, knownHost, port, shellCommand, 4500L, false, null);
    }

    public static ReviveResult executeLocalAdbShell(Context ctx, int port, String shellCommand, long authWaitMs) {
        return executeLocalAdbShellOnHosts(ctx, null, port, shellCommand, authWaitMs, authWaitMs >= 5000L, null);
    }

    private static ReviveResult executeLocalAdbShellOnHosts(
            Context ctx, String knownHost, int port, String shellCommand, long authWaitMs, boolean interactiveKeyBind) {
        return executeLocalAdbShellOnHosts(ctx, knownHost, port, shellCommand, authWaitMs, interactiveKeyBind, null);
    }

    private static ReviveResult executeLocalAdbShellOnHosts(
            Context ctx, String knownHost, int port, String shellCommand, long authWaitMs,
            boolean interactiveKeyBind, BooleanSupplier cancelChecker) {
        List<String> hosts = new ArrayList<>(2);
        if (knownHost != null && !knownHost.trim().isEmpty() && !"127.0.0.1".equals(knownHost.trim())) {
            hosts.add(knownHost.trim());
        }
        hosts.add("127.0.0.1");

        ReviveResult lastRes = null;
        for (int i = 0; i < hosts.size(); i++) {
            if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                return new ReviveResult(false, port, false, false,
                        "隐私保护已生效，已停止后台小屏唤醒。",
                        ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
            }
            String h = hosts.get(i);
            ReviveResult r = executeLocalAdbShellInternal(
                    ctx, h, port, shellCommand, authWaitMs, interactiveKeyBind, cancelChecker);
            if (r.tlsHandshakeOk || r.hubAlive) {
                return r;
            }
            lastRes = r;
            // 若已连通并走完协议判断（例如明确未授信密钥、RSA 鉴权等待或隐私盾取消），无需对另一路重复握手
            if (isExplicitUnpairedDetail(r.detail)
                    || isRsaAuthPendingDetail(r.detail)
                    || r.outcomeCode == ReviveOutcomeCode.CANCELLED_BY_STEALTH) {
                return r;
            }
        }
        return lastRes != null ? lastRes
                : new ReviveResult(false, port, false, ShizukuCompatHub.isHubAlive(), "连接无线调试端口失败。");
    }

    static PostTlsCnxnOutcome exchangePostTlsCnxn(
            Socket sock, InputStream in, OutputStream out,
            int initialReadTimeoutMs, int postSendReadTimeoutMs) {
        boolean needSendClientCnxn = false;
        try {
            sock.setSoTimeout(Math.max(200, initialReadTimeoutMs));
            AdbPacket postTls = readPacketStrict(in);
            if (postTls.cmd == A_CNXN) {
                return new PostTlsCnxnOutcome(PostTlsCnxnStatus.CONNECTED, false, "");
            }
            needSendClientCnxn = true;
        } catch (SocketTimeoutException ste) {
            needSendClientCnxn = true;
        } catch (EOFException | SSLException | SocketException rejectErr) {
            return new PostTlsCnxnOutcome(
                    PostTlsCnxnStatus.PEER_REJECTED,
                    false,
                    rejectErr.getClass().getSimpleName() + ": " + rejectErr.getMessage());
        } catch (IOException ioe) {
            return new PostTlsCnxnOutcome(
                    PostTlsCnxnStatus.IO_ERROR,
                    false,
                    ioe.getClass().getSimpleName() + ": " + ioe.getMessage());
        }

        if (needSendClientCnxn) {
            try {
                sock.setSoTimeout(Math.max(500, postSendReadTimeoutMs));
                sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, FEATURES_STR.getBytes(StandardCharsets.UTF_8));
                AdbPacket postTls = readPacketStrict(in);
                if (postTls.cmd == A_CNXN) {
                    return new PostTlsCnxnOutcome(PostTlsCnxnStatus.CONNECTED, true, "");
                }
                return new PostTlsCnxnOutcome(
                        PostTlsCnxnStatus.UNEXPECTED_PACKET,
                        true,
                        "unexpected cmd=0x" + Integer.toHexString(postTls.cmd));
            } catch (SocketTimeoutException ste) {
                return new PostTlsCnxnOutcome(
                        PostTlsCnxnStatus.TIMEOUT,
                        true,
                        "SocketTimeoutException: " + ste.getMessage());
            } catch (EOFException | SSLException | SocketException rejectErr) {
                return new PostTlsCnxnOutcome(
                        PostTlsCnxnStatus.PEER_REJECTED,
                        true,
                        rejectErr.getClass().getSimpleName() + ": " + rejectErr.getMessage());
            } catch (IOException ioe) {
                return new PostTlsCnxnOutcome(
                        PostTlsCnxnStatus.IO_ERROR,
                        true,
                        ioe.getClass().getSimpleName() + ": " + ioe.getMessage());
            }
        }
        return new PostTlsCnxnOutcome(PostTlsCnxnStatus.IO_ERROR, false, "unknown");
    }

    /**
     * 根据 TLS 升级后的 CNXN 交换结果决策状态持久化与返回错误：
     * - CONNECTED：标记已配对并记住端口，返回 null 继续执行 shell；
     * - TIMEOUT / IO_ERROR / UNEXPECTED_PACKET：严禁误清已配对标记，返回明确重试提示；
     * - PEER_REJECTED：仅在对端明确立即 EOF/断开拒绝时清除配对标记并提示重新配对。
     */
    static ReviveResult evaluatePostTlsCnxnOutcome(
            Context ctx, String host, int port, PostTlsCnxnOutcome outcome) {
        if (outcome == null) {
            return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                    "无线调试连接状态异常，请稍后重试。");
        }
        if (outcome.status == PostTlsCnxnStatus.CONNECTED) {
            ConfigManager.markWirelessAdbPaired(ctx, true);
            ConfigManager.saveLastWirelessAdbEndpoint(ctx, host, port);
            invalidateAutoResumeFailureCache("post_tls_connected");
            return null;
        }
        if (outcome.status == PostTlsCnxnStatus.TIMEOUT) {
            SelfDiagnostics.log("ADB_REVIVE",
                    "TLS 1.3 post-handshake CNXN timeout on " + host + ":" + port
                            + " (preserve paired flag): " + outcome.errorDetail);
            return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                    "连接无线调试超时，请关闭再重开一次系统「无线调试」后重试（已保留配对状态）。");
        }
        if (outcome.status == PostTlsCnxnStatus.PEER_REJECTED) {
            ConfigManager.markWirelessAdbPaired(ctx, false);
            SelfDiagnostics.log("ADB_REVIVE",
                    "TLS 1.3 handshake ok, peer rejected/closed on CNXN (unpaired key): " + outcome.errorDetail);
            return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                    "无线调试授权已失效（尚未授信），请重新用 6 位配对码配对一次。");
        }
        SelfDiagnostics.log("ADB_REVIVE",
                "TLS 1.3 post-handshake error on " + host + ":" + port + ": " + outcome.errorDetail);
        return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                "连接无线调试出现异常，请稍后重试（已保留配对状态）。");
    }

    private static ReviveResult executeLocalAdbShellInternal(
            Context ctx, String targetHost, int port, String shellCommand, long authWaitMs,
            boolean interactiveKeyBind, BooleanSupplier cancelChecker) {
        String host = (targetHost != null && !targetHost.trim().isEmpty()) ? targetHost.trim() : "127.0.0.1";
        Socket plain = null;
        SSLSocket sslSocket = null;
        try {
            if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                return new ReviveResult(false, port, false, false,
                        "隐私保护已生效，已停止后台小屏唤醒。",
                        ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
            }
            KeyPair kp = loadOrCreateKeyPair(ctx);
            X509Certificate cert = buildSelfSignedX509(kp);

            int connectTimeoutMs = Math.max(1500, (int) Math.min(3500L, authWaitMs));
            plain = new Socket();
            activeReviveSocket = plain;
            plain.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            plain.setSoTimeout(5000);

            InputStream in = plain.getInputStream();
            OutputStream out = plain.getOutputStream();

            // 1. 发送初始 CNXN（触发 adbd 返回 STLS 或 AUTH）
            sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, FEATURES_STR.getBytes(StandardCharsets.UTF_8));
            AdbPacket first = readPacket(in);
            if (first == null) {
                return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                        "已连上无线调试，但系统暂时没有回应，请稍后重试。");
            }

            boolean usedTls = false;
            Socket activeSocket = plain;
            if (first.cmd == A_STLS) {
                // 2. 回应 STLS 并升级 Socket 为纯 Java TLSv1.3 客户端握手
                sendPacket(out, A_STLS, A_STLS_VERSION, 0, null);
                SSLContext sslCtx = createTls13Context(kp.getPrivate(), cert);
                SSLSocketFactory factory = sslCtx.getSocketFactory();
                sslSocket = (SSLSocket) factory.createSocket(plain, host, port, true);
                activeReviveSocket = sslSocket;
                sslSocket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                sslSocket.setUseClientMode(true);
                sslSocket.startHandshake();
                usedTls = true;
                activeSocket = sslSocket;

                in = sslSocket.getInputStream();
                out = sslSocket.getOutputStream();

                // 3. TLS 加密信道内短超时探测服务端是否先发 CNXN，超时或非 CNXN 立即补发 CNXN，区分超时与拒绝
                PostTlsCnxnOutcome cnxnOutcome = exchangePostTlsCnxn(
                        sslSocket, in, out,
                        POST_TLS_INITIAL_READ_TIMEOUT_MS,
                        POST_TLS_AFTER_SEND_READ_TIMEOUT_MS);
                ReviveResult cnxnFailure = evaluatePostTlsCnxnOutcome(ctx, host, port, cnxnOutcome);
                if (cnxnFailure != null) {
                    return cnxnFailure;
                }
                sslSocket.setSoTimeout(5000);
            } else if (first.cmd == A_AUTH) {
                if (first.arg0 != A_AUTH_TOKEN || first.payload.length == 0) {
                    SelfDiagnostics.log("ADB_REVIVE", "Unexpected AUTH challenge arg0=" + first.arg0);
                    return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                            "系统调试授权异常，请重新开关一次无线调试后再试。");
                }
                byte[] sig = signAdbAuthToken(kp.getPrivate(), first.payload);
                sendPacket(out, A_AUTH, A_AUTH_SIGNATURE, 0, sig);
                AdbPacket authResp = readPacket(in);
                if (authResp != null && authResp.cmd == A_AUTH && authResp.arg0 == A_AUTH_TOKEN) {
                    byte[] pubPayload = encodeAndroidAdbPublicKeyPayload((RSAPublicKey) kp.getPublic());
                    sendPacket(out, A_AUTH, A_AUTH_RSAPUBLICKEY, 0, pubPayload);
                    int waitMs = interactiveKeyBind
                            ? (int) Math.max(INTERACTIVE_KEY_BIND_WAIT_MS, authWaitMs)
                            : (int) Math.max(1500L, Math.min(3500L, authWaitMs));
                    SelfDiagnostics.log("ADB_REVIVE",
                            "Port " + host + ":" + port + " requires RSA AUTH approval; waitMs=" + waitMs
                                    + " interactive=" + interactiveKeyBind);
                    plain.setSoTimeout(waitMs);
                    authResp = readPacket(in);
                    plain.setSoTimeout(5000);
                }
                if (authResp == null || authResp.cmd != A_CNXN) {
                    return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                            "请在屏幕弹出「允许 USB 调试吗？」弹窗时勾选「一律允许」并确认，确认一次后拔线也能继续用。");
                }
            } else if (first.cmd != A_CNXN) {
                SelfDiagnostics.log("ADB_REVIVE", "Unexpected ADB packet cmd=0x" + Integer.toHexString(first.cmd));
                return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                        "无线调试连接响应异常，请关闭再重开一次系统「无线调试」后重试。");
            }

            // 4. OPEN shell:<command> 并接收输出（预留足够窗口接完 sm_shz_hub 驻留确认与日志首行）
            int localId = 1;
            String dest = "shell:" + shellCommand + "\0";
            sendPacket(out, A_OPEN, localId, 0, dest.getBytes(StandardCharsets.UTF_8));

            StringBuilder output = new StringBuilder();
            long deadline = System.currentTimeMillis() + 5500L;
            activeSocket.setSoTimeout(600);
            while (System.currentTimeMillis() < deadline) {
                if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                    return new ReviveResult(true, port, usedTls, false,
                            "隐私保护已生效，已停止后台小屏唤醒。",
                            ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                }
                AdbPacket p;
                try {
                    p = readPacketStrict(in);
                } catch (SocketTimeoutException ste) {
                    continue;
                } catch (IOException ioe) {
                    break;
                }
                if (p.cmd == A_OKAY) {
                    continue;
                } else if (p.cmd == A_WRTE) {
                    if (p.payload.length > 0) {
                        output.append(new String(p.payload, StandardCharsets.UTF_8));
                    }
                    sendPacket(out, A_OKAY, localId, p.arg0, null);
                } else if (p.cmd == A_CLSE) {
                    sendPacket(out, A_CLSE, localId, p.arg0, null);
                    break;
                }
            }

            boolean alive = pollHubAlive(1200L, cancelChecker);
            String protoLabel = usedTls ? "TLSv1.3 本地无线 ADB" : "本地 RSA ADB";
            String trimmedOut = output.toString().trim();
            SelfDiagnostics.log("ADB_REVIVE", protoLabel + " shell exec finished " + host + ":" + port
                    + " hubAlive=" + alive
                    + (trimmedOut.isEmpty() ? "" : " out=" + (trimmedOut.length() > 160 ? trimmedOut.substring(0, 160) : trimmedOut)));
            return new ReviveResult(true, port, true, alive,
                    alive ? "后台小窗已开启，拔线也能继续用。"
                            : "已向系统发送启动指令，但后台小窗暂未就绪，请稍后重试。");
        } catch (Throwable e) {
            if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                return new ReviveResult(false, port, false, false,
                        "隐私保护已生效，已停止后台小屏唤醒。",
                        ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
            }
            SelfDiagnostics.log("ADB_REVIVE", "ADB revive err " + host + ":" + port + " msg=" + e.getMessage());
            return new ReviveResult(true, port, false, ShizukuCompatHub.isHubAlive(),
                    "连接无线调试失败，请确认系统「无线调试」已开启后重试。");
        } finally {
            if (activeReviveSocket == sslSocket || activeReviveSocket == plain) {
                activeReviveSocket = null;
            }
            try { if (sslSocket != null) sslSocket.close(); } catch (Throwable ignored) {}
            try { if (plain != null) plain.close(); } catch (Throwable ignored) {}
        }
    }

    static byte[] encodeAndroidRsaPublicKeyBytes(RSAPublicKey pub) {
        BigInteger mod = pub.getModulus();
        BigInteger two32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = two32.subtract(mod.mod(two32).modInverse(two32)).mod(two32);
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(mod);

        byte[] modLe = toLittleEndian256(mod);
        byte[] rrLe = toLittleEndian256(rr);

        ByteBuffer bb = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ANDROID_PUBKEY_MODULUS_SIZE_WORDS);
        bb.putInt(n0inv.intValue());
        bb.put(modLe);
        bb.put(rrLe);
        bb.putInt(pub.getPublicExponent().intValue());
        return bb.array();
    }

    static byte[] buildAdbPublicKeyPayloadBytes(RSAPublicKey pub) {
        return encodeAndroidAdbPublicKeyPayload(pub);
    }

    static byte[] encodeAndroidAdbPublicKeyPayload(RSAPublicKey pub) {
        byte[] raw = encodeAndroidRsaPublicKeyBytes(pub);
        String b64 = java.util.Base64.getEncoder().encodeToString(raw);
        return (b64 + " shellmind@local\0").getBytes(StandardCharsets.UTF_8);
    }

    static byte[] signAdbAuthToken(PrivateKey priv, byte[] token20) throws Exception {
        if (priv == null || token20 == null || token20.length == 0) {
            throw new IllegalArgumentException("Invalid private key or auth token");
        }
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token20.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token20, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token20.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, priv);
        return cipher.doFinal(digestInfo);
    }

    private static byte[] toLittleEndian256(BigInteger val) {
        byte[] be = val.toByteArray();
        byte[] fixedBe = new byte[ANDROID_PUBKEY_MODULUS_SIZE];
        if (be.length >= ANDROID_PUBKEY_MODULUS_SIZE) {
            System.arraycopy(be, be.length - ANDROID_PUBKEY_MODULUS_SIZE, fixedBe, 0, ANDROID_PUBKEY_MODULUS_SIZE);
        } else {
            System.arraycopy(be, 0, fixedBe, ANDROID_PUBKEY_MODULUS_SIZE - be.length, be.length);
        }
        byte[] le = new byte[ANDROID_PUBKEY_MODULUS_SIZE];
        for (int i = 0; i < ANDROID_PUBKEY_MODULUS_SIZE; i++) {
            le[i] = fixedBe[ANDROID_PUBKEY_MODULUS_SIZE - 1 - i];
        }
        return le;
    }

    static void sendPacket(OutputStream out, int cmd, int arg0, int arg1, byte[] payload) throws IOException {
        byte[] data = payload != null ? payload : new byte[0];
        int checksum = 0;
        for (byte b : data) checksum += (b & 0xff);

        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(data.length);
        hdr.putInt(checksum);
        hdr.putInt(cmd ^ 0xffffffff);
        out.write(hdr.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static AdbPacket readPacketStrict(InputStream in) throws IOException {
        byte[] hdrBytes = new byte[24];
        DataInputStream dis = new DataInputStream(in);
        dis.readFully(hdrBytes);
        ByteBuffer bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = bb.getInt();
        int arg0 = bb.getInt();
        int arg1 = bb.getInt();
        int len = bb.getInt();
        bb.getInt(); // checksum
        bb.getInt(); // magic
        byte[] payload = new byte[0];
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new IOException("ADB frame length out of bounds: " + len);
        }
        if (len > 0) {
            payload = new byte[len];
            dis.readFully(payload);
        }
        return new AdbPacket(cmd, arg0, arg1, payload);
    }

    private static AdbPacket readPacket(InputStream in) throws IOException {
        try {
            return readPacketStrict(in);
        } catch (IOException e) {
            return null;
        }
    }

    static SSLContext createTls13Context(KeyPair kp) throws Exception {
        X509Certificate cert = buildSelfSignedX509(kp);
        return createTls13Context(kp.getPrivate(), cert);
    }

    static X509ExtendedKeyManager createClientKeyManager(PrivateKey privKey, X509Certificate cert) {
        final String alias = "shellmind_adb";
        final X509Certificate[] chain = new X509Certificate[]{cert};
        return new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String keyType, java.security.Principal[] issuers) { return new String[]{alias}; }
            @Override public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, Socket socket) { return alias; }
            @Override public String chooseEngineClientAlias(String[] keyType, java.security.Principal[] issuers, SSLEngine engine) { return alias; }
            @Override public String[] getServerAliases(String keyType, java.security.Principal[] issuers) { return null; }
            @Override public String chooseServerAlias(String keyType, java.security.Principal[] issuers, Socket socket) { return null; }
            @Override public String chooseEngineServerAlias(String keyType, java.security.Principal[] issuers, SSLEngine engine) { return null; }
            @Override public X509Certificate[] getCertificateChain(String al) { return chain; }
            @Override public PrivateKey getPrivateKey(String al) { return privKey; }
        };
    }

    private static SSLContext createTls13Context(PrivateKey privKey, X509Certificate cert) throws Exception {
        KeyManager km = createClientKeyManager(privKey, cert);
        TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
            @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return ctx;
    }

    static synchronized KeyPair getOrCreateKeyPair(Context ctx) throws Exception {
        return loadOrCreateKeyPair(ctx);
    }

    private static synchronized KeyPair loadOrCreateKeyPair(Context ctx) throws Exception {
        File privFile = new File(ctx.getFilesDir(), "adb_reviver.pk8");
        File pubFile = new File(ctx.getFilesDir(), "adb_reviver.pub");
        if (privFile.exists() && pubFile.exists()) {
            try {
                byte[] privBytes = readAll(privFile);
                byte[] pubBytes = readAll(pubFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes));
                PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(pubBytes));
                return new KeyPair(pub, priv);
            } catch (Throwable ignored) {}
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        try (FileOutputStream fos = new FileOutputStream(privFile)) {
            fos.write(kp.getPrivate().getEncoded());
        }
        try (FileOutputStream fos = new FileOutputStream(pubFile)) {
            fos.write(kp.getPublic().getEncoded());
        }
        return kp;
    }

    public static String getPublicKeyFingerprintHint(Context ctx) {
        try {
            KeyPair kp = loadOrCreateKeyPair(ctx);
            byte[] b = kp.getPublic().getEncoded();
            String b64 = Base64.encodeToString(b, Base64.NO_WRAP);
            return b64.length() > 16 ? b64.substring(0, 16) + "..." : b64;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /**
     * 纯 Java 构建极简 DER 编码自签名 X.509 v3 证书（RFC 5280 §4.1.2.5 UTCTime，无第三方库依赖）
     */
    static X509Certificate buildSelfSignedX509(KeyPair kp) throws Exception {
        byte[] ver = derExplicit(0, derInteger(BigInteger.valueOf(2))); // v3 = 2
        byte[] serial = derInteger(BigInteger.valueOf(System.currentTimeMillis()));
        // sha256WithRSAEncryption OID: 1.2.840.113549.1.1.11
        byte[] algId = derSequence(derConcat(new byte[]{0x06, 0x09, 0x2a, (byte) 0x86, 0x48,
                (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}, new byte[]{0x05, 0x00}));
        // CN=ShellMind
        byte[] name = derSequence(derSet(derSequence(derConcat(
                new byte[]{0x06, 0x03, 0x55, 0x04, 0x03},
                derUtf8("ShellMind")))));
        // Validity: UTCTime (0x17) 240101000000Z .. 450101000000Z (RFC 5280 §4.1.2.5: years <= 2049 MUST use UTCTime)
        byte[] validity = derSequence(derConcat(
                derUtcTime("240101000000Z"),
                derUtcTime("450101000000Z")));
        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbs = derSequence(derConcat(ver, serial, algId, name, validity, name, spki));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(kp.getPrivate());
        signer.update(tbs);
        byte[] sigBytes = signer.sign();

        byte[] bitString = new byte[sigBytes.length + 1];
        bitString[0] = 0x00;
        System.arraycopy(sigBytes, 0, bitString, 1, sigBytes.length);

        byte[] certDer = derSequence(derConcat(tbs, algId, derWrap(0x03, bitString)));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
    }

    private static byte[] derInteger(BigInteger v) { return derWrap(0x02, v.toByteArray()); }
    private static byte[] derUtf8(String s) { return derWrap(0x0c, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtcTime(String s) { return derWrap(0x17, s.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derSequence(byte[] body) { return derWrap(0x30, body); }
    private static byte[] derSet(byte[] body) { return derWrap(0x31, body); }
    private static byte[] derExplicit(int tag, byte[] body) { return derWrap(0xa0 | tag, body); }

    private static byte[] derWrap(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] derConcat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return buf;
        }
    }
}
