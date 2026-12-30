package io.github.shellmind;

import android.Manifest;
import android.app.AppOpsManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.view.InputDevice;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * 本机持久化系统授权 (Privilege Grafting) + 脉冲幽灵无障碍 + 无线调试自复活 + 隐私与隐身护盾：
 * 1. 一次 ADB pm grant 授权 WRITE_SECURE_SETTINGS / DUMP / PACKAGE_USAGE_STATS 后，脱离电脑或重启均持续有效；
 * 2. 无障碍平时 0 驻留（enabled_accessibility_services 不含本应用），仅在读屏瞬间毫秒级脉冲开合；
 * 3. 游戏/银行「隐私隐身护盾」一键清零无障碍与无线调试（拔线状态下可同步关闭开发者选项与 USB 调试）。
 */
public class PrivilegeSeedManager {

    public static final String A11Y_COMPONENT =
            "io.github.shellmind/io.github.shellmind.ShellMindAccessibilityService";
    public static final String NOTIF_COMPONENT =
            "io.github.shellmind/io.github.shellmind.ShellMindNotificationService";

    public interface AccessibilityTask<T> {
        T run(ShellMindAccessibilityService svc) throws Exception;
    }

    public static final class WirelessEndpoint {
        public final String host;
        public final int port;

        public WirelessEndpoint(String host, int port) {
            this.host = (host != null && !host.trim().isEmpty()) ? host.trim() : "127.0.0.1";
            this.port = port;
        }
    }

    public static boolean hasWriteSecureSettings(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasDump(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.DUMP)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasWriteSettings(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.System.canWrite(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean canDrawOverlays(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasUsageStats(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isNotificationListenerEnabled(Context ctx) {
        String raw = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
        return raw != null && raw.contains(ctx.getPackageName());
    }

    public static boolean isAssistantRoleHeld(Context ctx) {
        String assist = Settings.Secure.getString(ctx.getContentResolver(), "assistant");
        String vis = Settings.Secure.getString(ctx.getContentResolver(), "voice_interaction_service");
        return (assist != null && assist.contains(ctx.getPackageName()))
                || (vis != null && vis.contains(ctx.getPackageName()));
    }

    /**
     * 可选开关：一键接管或退还「系统语音助手生态位」(无需连电脑，依靠永久 WRITE_SECURE_SETTINGS 火种原地切换)
     */
    public static String setAssistantNicheTakeover(Context ctx, boolean takeover) {
        String myVis = "io.github.shellmind/io.github.shellmind.ShellMindVoiceInteractionService";
        String myRec = "io.github.shellmind/io.github.shellmind.ShellMindRecognitionService";
        if (takeover) {
            String curAssist = Settings.Secure.getString(ctx.getContentResolver(), "assistant");
            String curVis = Settings.Secure.getString(ctx.getContentResolver(), "voice_interaction_service");
            String curRec = Settings.Secure.getString(ctx.getContentResolver(), "voice_recognition_service");
            if (curAssist != null && !curAssist.contains("io.github.shellmind") && !curAssist.isEmpty()) {
                ConfigManager.prefs(ctx).edit().putString("prev_system_assistant", curAssist).apply();
            }
            if (curVis != null && !curVis.contains("io.github.shellmind") && !curVis.isEmpty()) {
                ConfigManager.prefs(ctx).edit().putString("prev_voice_interaction", curVis).apply();
            }
            if (curRec != null && !curRec.contains("io.github.shellmind") && !curRec.isEmpty()) {
                ConfigManager.prefs(ctx).edit().putString("prev_voice_recognition", curRec).apply();
            }
            putSecure(ctx, "assistant", myVis);
            putSecure(ctx, "voice_interaction_service", myVis);
            putSecure(ctx, "voice_recognition_service", myRec);
            ConfigManager.prefs(ctx).edit().putBoolean("replace_assistant_niche", true).apply();
            return "已接管系统默认语音助手位置（唤起即语音直听）";
        } else {
            String prevAssist = ConfigManager.prefs(ctx).getString("prev_system_assistant",
                    "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService");
            String prevVis = ConfigManager.prefs(ctx).getString("prev_voice_interaction", "");
            String prevRec = ConfigManager.prefs(ctx).getString("prev_voice_recognition", "");
            putSecure(ctx, "assistant", prevAssist);
            putSecure(ctx, "voice_interaction_service", prevVis);
            putSecure(ctx, "voice_recognition_service", prevRec);
            ConfigManager.prefs(ctx).edit().putBoolean("replace_assistant_niche", false).apply();
            return "已恢复系统默认语音助手 (" + prevAssist + ")";
        }
    }

    public static boolean isUsbPlugged(Context ctx) {
        try {
            Intent sticky = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky == null) return false;
            int plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            return (plugged & BatteryManager.BATTERY_PLUGGED_USB) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final Object A11Y_PULSE_LOCK = new Object();
    private static final AtomicBoolean A11Y_PULSED_BY_SHELLMIND = new AtomicBoolean(false);

    public static boolean wasAccessibilityPulsedByShellMind() {
        return A11Y_PULSED_BY_SHELLMIND.get();
    }

    public static void setAccessibilityPulsedByShellMind(boolean pulsed) {
        A11Y_PULSED_BY_SHELLMIND.set(pulsed);
    }

    /**
     * 仅关闭本轮由 ShellMind 通过 WRITE_SECURE_SETTINGS 临时脉冲开启的无障碍；
     * 若无障碍是用户自己在系统设置里手动开启的，绝不调用 disableSelf() 误杀。
     */
    public static boolean disableOwnAccessibilityIfPulsedOnly(Context ctx) {
        if (!A11Y_PULSED_BY_SHELLMIND.compareAndSet(true, false)) {
            return false;
        }
        forceDisableOwnAccessibility(ctx);
        return true;
    }

    public static boolean putGlobal(Context ctx, String key, String value) {
        if (!PrivilegeExecutor.isValidSettingKey(key)) return false;
        try {
            if (hasWriteSecureSettings(ctx)) {
                return Settings.Global.putString(ctx.getContentResolver(), key, value);
            }
        } catch (Throwable ignored) {}
        PrivilegeExecutor.Mode mode = PrivilegeExecutor.detectBestMode();
        if (mode != PrivilegeExecutor.Mode.SHIZUKU && mode != PrivilegeExecutor.Mode.ROOT) {
            return false;
        }
        String out = PrivilegeExecutor.execute(mode,
                "settings put global " + key + " " + PrivilegeExecutor.shQuote(value));
        return !out.contains("失败") && !out.contains("SecurityException");
    }

    public static boolean putSecure(Context ctx, String key, String value) {
        if (!PrivilegeExecutor.isValidSettingKey(key)) return false;
        try {
            if (hasWriteSecureSettings(ctx)) {
                return Settings.Secure.putString(ctx.getContentResolver(), key, value);
            }
        } catch (Throwable ignored) {}
        PrivilegeExecutor.Mode mode = PrivilegeExecutor.detectBestMode();
        if (mode != PrivilegeExecutor.Mode.SHIZUKU && mode != PrivilegeExecutor.Mode.ROOT) {
            return false;
        }
        String out = PrivilegeExecutor.execute(mode,
                "settings put secure " + key + " " + PrivilegeExecutor.shQuote(value));
        return !out.contains("失败") && !out.contains("SecurityException");
    }

    public static boolean putSystem(Context ctx, String key, String value) {
        if (!PrivilegeExecutor.isValidSettingKey(key)) return false;
        try {
            if (hasWriteSettings(ctx)) {
                return Settings.System.putString(ctx.getContentResolver(), key, value);
            }
        } catch (Throwable ignored) {}
        PrivilegeExecutor.Mode mode = PrivilegeExecutor.detectBestMode();
        if (mode != PrivilegeExecutor.Mode.SHIZUKU && mode != PrivilegeExecutor.Mode.ROOT) {
            return false;
        }
        String out = PrivilegeExecutor.execute(mode,
                "settings put system " + key + " " + PrivilegeExecutor.shQuote(value));
        return !out.contains("失败") && !out.contains("SecurityException");
    }

    /**
     * 临时无障碍操作：平时自动关闭无障碍，只在需要读屏/点按的那一刻开启、完成后立即恢复原状
     */
    public static <T> T withAccessibilityPulse(Context ctx, long waitMs, AccessibilityTask<T> task) throws Exception {
        synchronized (A11Y_PULSE_LOCK) {
            ShellMindAccessibilityService already = ShellMindAccessibilityService.getActiveInstance();
            if (already != null) {
                return task.run(already);
            }
            if (!hasWriteSecureSettings(ctx)) {
                throw new IllegalStateException("无障碍服务未开启（可在系统「无障碍」设置中手动开启 ShellMind，或激活无线调试授权后自动按需开关）");
            }
            ContentResolver cr = ctx.getContentResolver();
            String prevServices = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String prevEnabled = Settings.Secure.getString(cr, Settings.Secure.ACCESSIBILITY_ENABLED);
            boolean wasAlreadyInSetting = prevServices != null && prevServices.contains(A11Y_COMPONENT);

            String merged;
            if (prevServices == null || prevServices.trim().isEmpty() || "null".equalsIgnoreCase(prevServices.trim())) {
                merged = A11Y_COMPONENT;
            } else if (wasAlreadyInSetting) {
                merged = prevServices;
            } else {
                merged = prevServices + ":" + A11Y_COMPONENT;
            }

            if (!wasAlreadyInSetting) {
                A11Y_PULSED_BY_SHELLMIND.set(true);
            }
            try {
                ShellMindAccessibilityService.prepareConnectLatch();
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, merged);
                Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "1");

                ShellMindAccessibilityService svc = ShellMindAccessibilityService.awaitInstance(waitMs);
                if (svc == null) {
                    throw new IllegalStateException("临时开启无障碍超时（" + waitMs + "ms）");
                }
                return task.run(svc);
            } finally {
                if (!wasAlreadyInSetting) {
                    restoreAccessibilityQuietly(cr, prevServices, prevEnabled);
                    A11Y_PULSED_BY_SHELLMIND.set(false);
                }
            }
        }
    }

    public static void forceDisableOwnAccessibility(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur != null && cur.contains(A11Y_COMPONENT)) {
                StringBuilder kept = new StringBuilder();
                for (String part : cur.split(":")) {
                    if (!part.trim().isEmpty() && !part.trim().equals(A11Y_COMPONENT)) {
                        if (kept.length() > 0) kept.append(':');
                        kept.append(part.trim());
                    }
                }
                if (kept.length() == 0) {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, null);
                    Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "0");
                } else {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, kept.toString());
                }
            }
            ShellMindAccessibilityService active = ShellMindAccessibilityService.getActiveInstance();
            if (active != null) {
                ShellMindAccessibilityService.markDisablingAndClearInstance();
                active.disableSelf();
            }
        } catch (Throwable ignored) {}
    }

    private static void restoreAccessibilityQuietly(ContentResolver cr, String prevServices, String prevEnabled) {
        try {
            if (prevServices == null || prevServices.trim().isEmpty() || "null".equalsIgnoreCase(prevServices.trim())) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, null);
                Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "0");
            } else {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, prevServices);
                Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED,
                        prevEnabled != null ? prevEnabled : "1");
            }
            ShellMindAccessibilityService active = ShellMindAccessibilityService.getActiveInstance();
            if (active != null && (prevServices == null || !prevServices.contains(A11Y_COMPONENT))) {
                ShellMindAccessibilityService.markDisablingAndClearInstance();
                active.disableSelf();
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isOwnAccessibilityEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            String raw = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return raw != null && raw.contains(A11Y_COMPONENT);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readGlobalSettingQuietly(Context ctx, String key) {
        if (ctx == null) return null;
        try {
            return Settings.Global.getString(ctx.getContentResolver(), key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 🛡️ 隐私隐身模式：
     * 销毁隐身虚拟副屏、静默关闭兼容中枢与自身无障碍及无线调试；拔线或强制模式下同步关闭 USB 调试与开发者选项，并回读核验真值。
     */
    public static String enterCleanShieldMode(Context ctx, boolean forceDisableUsbAndDevOpts) {
        if (ctx == null) {
            return "未能开启隐私隐身：上下文无效。";
        }
        SelfAdbReviver.cancelActiveAutoResume("clean_shield");
        PrivilegeExecutor.releaseBgDisplay();
        try {
            ConfigManager.setCleanShieldStealthActive(ctx, true);
        } catch (Throwable ignored) {}
        ExoRemoteClient.stopBackgroundNetworkActivity(ctx);
        MobileCompanionServer.stopQuietly();
        ShizukuCompatHub.stopHubQuietly();
        forceDisableOwnAccessibility(ctx);
        putGlobal(ctx, "adb_wifi_enabled", "0");

        boolean usbNow = isUsbPlugged(ctx);
        if (forceDisableUsbAndDevOpts || !usbNow) {
            putGlobal(ctx, "adb_enabled", "0");
            putGlobal(ctx, "development_settings_enabled", "0");
        }

        boolean adbOn = "1".equals(readGlobalSettingQuietly(ctx, "adb_enabled"));
        boolean wifiAdbOn = "1".equals(readGlobalSettingQuietly(ctx, "adb_wifi_enabled"));
        boolean devOn = "1".equals(readGlobalSettingQuietly(ctx, "development_settings_enabled"));
        boolean a11yOn = isOwnAccessibilityEnabled(ctx);
        boolean hasSeed = hasWriteSecureSettings(ctx);

        if (!forceDisableUsbAndDevOpts && usbNow && hasSeed && !wifiAdbOn && !a11yOn && adbOn) {
            FeedbackController.pulseSuccess(ctx);
            return "已开启「插线保护模式」：无障碍=0、无线调试=0（检测到正连电脑 USB，已保留 USB 调试；拔线前再点一次可全关开发者选项）。";
        }

        boolean verified = hasSeed && !adbOn && !wifiAdbOn && !a11yOn && (!forceDisableUsbAndDevOpts || !devOn);
        if (!verified) {
            return "未能开启隐私隐身：当前缺少「修改系统安全设置」高级授权，USB 调试或无障碍仍处于开启状态，请勿直接启动风控敏感应用。请从左侧抽屉「设置」→ 展开「更多设置」→「设备状态体检」开启权限，或手动在系统开发者选项关闭调试开关。";
        }

        FeedbackController.pulseSuccess(ctx);
        if (forceDisableUsbAndDevOpts) {
            return "已进入隐私隐身模式：无障碍=0、无线调试=0、USB调试=0、开发者选项=0（永久权限仍在）。";
        }
        return "已进入隐私隐身模式：无障碍=0、无线调试=0、USB调试=0、开发者选项=0，可放心启动游戏或银行应用。";
    }

    /**
     * 判断「开发者选项」当前是否处于被隐藏/关闭状态
     */
    public static boolean isDeveloperOptionsHidden(Context ctx) {
        if (ctx == null) return false;
        try {
            String dev = Settings.Global.getString(ctx.getContentResolver(), "development_settings_enabled");
            return !"1".equals(dev);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 🔓 一键退出「隐私隐身模式」：恢复隐藏的开发者选项与 USB 调试开关
     */
    public static String exitCleanShieldMode(Context ctx, boolean openDevSettingsIfAdbBlocked) {
        if (ctx == null) {
            return "未能自动恢复调试开关：上下文无效。";
        }
        try {
            ConfigManager.setCleanShieldStealthActive(ctx, false);
        } catch (Throwable ignored) {}
        putGlobal(ctx, "development_settings_enabled", "1");
        putGlobal(ctx, "adb_enabled", "1");

        boolean devOn = false;
        boolean adbOn = false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            devOn = "1".equals(Settings.Global.getString(cr, "development_settings_enabled"));
            adbOn = "1".equals(Settings.Global.getString(cr, "adb_enabled"));
        } catch (Throwable ignored) {}

        if (devOn && adbOn) {
            FeedbackController.pulseSuccess(ctx);
            return "已退出「隐私隐身模式」：开发者选项已恢复、USB调试已开启，插线即可直接连电脑（如需后台小屏幕可再点「本机无线调试唤醒」）。";
        }
        if (devOn) {
            FeedbackController.pulseSuccess(ctx);
            if (openDevSettingsIfAdbBlocked) {
                try {
                    ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable ignored) {}
            }
            return "已恢复隐藏的「开发者选项」；当前系统限制应用直接打开 USB 调试开关，已自动为你打开「开发者选项」页面，请顺手拨开「USB 调试」。";
        }
        return "未能自动恢复调试开关：当前缺少「修改系统安全设置」高级授权，请从左侧抽屉「设置」→ 展开「更多设置」→「设备状态体检」开启权限，或前往「设置 → 关于本机」连续点击 7 次版本号开启开发者选项。";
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
                    if (local == null) continue;
                    if (local.equals(host) || Arrays.equals(local.getAddress(), targetBytes)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static WifiManager.MulticastLock acquireMulticastLockQuietly(Context ctx, String tag) {
        if (ctx == null) return null;
        try {
            if (ctx.checkSelfPermission(Manifest.permission.CHANGE_WIFI_MULTICAST_STATE)
                    != PackageManager.PERMISSION_GRANTED) {
                return null;
            }
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiManager.MulticastLock lock = wm.createMulticastLock(tag != null ? tag : "shellmind_mdns");
            lock.setReferenceCounted(false);
            lock.acquire();
            return lock;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void releaseMulticastLockQuietly(WifiManager.MulticastLock lock) {
        if (lock == null) return;
        try {
            if (lock.isHeld()) {
                lock.release();
            }
        } catch (Throwable ignored) {}
    }

    static InetAddress selectBestHostAddress(List<InetAddress> addresses, InetAddress legacyHost) {
        InetAddress localIpv4 = null;
        InetAddress localAny = null;
        InetAddress fallbackIpv4 = null;
        InetAddress fallbackAny = null;
        if (addresses != null) {
            for (InetAddress addr : addresses) {
                if (addr == null) continue;
                boolean isLocal = isLocalHostAddress(addr);
                boolean isV4 = addr instanceof Inet4Address;
                if (isLocal) {
                    if (isV4 && !addr.isLoopbackAddress() && localIpv4 == null) localIpv4 = addr;
                    if (localAny == null) localAny = addr;
                } else {
                    if (isV4 && fallbackIpv4 == null) fallbackIpv4 = addr;
                    if (fallbackAny == null) fallbackAny = addr;
                }
            }
        }
        if (localIpv4 != null) return localIpv4;
        if (localAny != null) return localAny;
        if (legacyHost != null && isLocalHostAddress(legacyHost)) return legacyHost;
        if (fallbackIpv4 != null) return fallbackIpv4;
        if (fallbackAny != null) return fallbackAny;
        return legacyHost;
    }

    static final int ENDPOINT_PROBE_TIMEOUT_MS = 350;

    interface EndpointProbe {
        boolean isReachable(String host, int port, int timeoutMs);
    }

    static final EndpointProbe DEFAULT_ENDPOINT_PROBE = (host, port, timeoutMs) -> {
        if (host == null || host.trim().isEmpty() || port <= 0 || port > 65535) return false;
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(host.trim(), port), Math.max(100, timeoutMs));
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    };

    static boolean hasAnyHostAddress(List<InetAddress> addresses, InetAddress legacyHost) {
        if (addresses != null) {
            for (InetAddress addr : addresses) {
                if (addr != null) return true;
            }
        }
        return legacyHost != null;
    }

    /**
     * 对解析出来的无线调试连接端点执行轻量 TCP 连通探活（先测 host:port，再测 127.0.0.1:port）：
     * 若返回 ECONNREFUSED/超时等不可达情况（过期僵尸缓存端口），返回 null。
     */
    static WirelessEndpoint probeReachableWirelessEndpoint(String host, int port) {
        return probeReachableWirelessEndpoint(host, port, ENDPOINT_PROBE_TIMEOUT_MS, DEFAULT_ENDPOINT_PROBE);
    }

    static WirelessEndpoint probeReachableWirelessEndpoint(
            String host, int port, int timeoutMs, EndpointProbe probe) {
        if (port <= 0 || port > 65535) return null;
        EndpointProbe actualProbe = probe != null ? probe : DEFAULT_ENDPOINT_PROBE;
        String cleanHost = (host != null && !host.trim().isEmpty()) ? host.trim() : "127.0.0.1";
        if (actualProbe.isReachable(cleanHost, port, timeoutMs)) {
            return new WirelessEndpoint(cleanHost, port);
        }
        if (!"127.0.0.1".equals(cleanHost) && actualProbe.isReachable("127.0.0.1", port, timeoutMs)) {
            return new WirelessEndpoint("127.0.0.1", port);
        }
        return null;
    }

    static WirelessEndpoint selectFirstReachableEndpoint(
            List<WirelessEndpoint> candidates, int timeoutMs, EndpointProbe probe) {
        if (candidates == null || candidates.isEmpty()) return null;
        for (WirelessEndpoint candidate : candidates) {
            if (candidate == null || candidate.port <= 0) continue;
            WirelessEndpoint live = probeReachableWirelessEndpoint(candidate.host, candidate.port, timeoutMs, probe);
            if (live != null) {
                return live;
            }
        }
        return null;
    }

    static final class Api34UpdateAccumulator {
        private int pendingPortOnly = 0;
        private String resolvedHost = null;
        private int resolvedPort = 0;
        private boolean resolvedLocalMatch = false;

        synchronized boolean onServiceUpdate(int port, List<InetAddress> addresses, InetAddress legacyHost) {
            if (port <= 0 || port > 65535) return false;
            if (!hasAnyHostAddress(addresses, legacyHost)) {
                pendingPortOnly = port;
                return false;
            }
            InetAddress picked = selectBestHostAddress(addresses, legacyHost);
            if (picked == null) {
                pendingPortOnly = port;
                return false;
            }
            boolean localMatch = isLocalHostAddress(picked);
            if (!localMatch && addresses != null) {
                for (InetAddress a : addresses) {
                    if (isLocalHostAddress(a)) {
                        localMatch = true;
                        break;
                    }
                }
            }
            resolvedHost = picked.getHostAddress();
            resolvedPort = port;
            resolvedLocalMatch = localMatch;
            return true;
        }

        synchronized WirelessEndpoint getResolvedEndpoint() {
            return resolvedPort > 0 && resolvedHost != null
                    ? new WirelessEndpoint(resolvedHost, resolvedPort)
                    : null;
        }

        synchronized boolean isResolvedLocalMatch() {
            return resolvedLocalMatch;
        }

        synchronized int getPendingPortOnly() {
            return pendingPortOnly;
        }
    }

    private static final class Api34NsdResolver {
        private static final Executor DIRECT_EXECUTOR = Runnable::run;

        static void resolveOnce(
                NsdManager nsd,
                NsdServiceInfo candidate,
                long waitMs,
                AtomicReference<WirelessEndpoint> matchedLocalRef,
                AtomicReference<WirelessEndpoint> fallbackRef,
                CountDownLatch foundLatch
        ) {
            if (Build.VERSION.SDK_INT < 34) return;
            final CountDownLatch oneLatch = new CountDownLatch(1);
            final Api34UpdateAccumulator accumulator = new Api34UpdateAccumulator();
            NsdManager.ServiceInfoCallback cb = new NsdManager.ServiceInfoCallback() {
                @Override public void onServiceInfoCallbackRegistrationFailed(int errorCode) {
                    oneLatch.countDown();
                }

                @Override public void onServiceUpdated(NsdServiceInfo si) {
                    if (si == null || si.getPort() <= 0) {
                        return;
                    }
                    // API 34+ NSD 分包：收到 port > 0 但 hostAddresses 为空且 host 为 null 时先暂存兜底端口，
                    // 不立刻注销回调，继续等待携带真实本机地址的后续回调直至超时。
                    if (accumulator.onServiceUpdate(si.getPort(), si.getHostAddresses(), si.getHost())) {
                        oneLatch.countDown();
                    }
                }

                @Override public void onServiceLost() {}
                @Override public void onServiceInfoCallbackUnregistered() {}
            };
            try {
                nsd.registerServiceInfoCallback(candidate, DIRECT_EXECUTOR, cb);
                oneLatch.await(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
            } finally {
                try { nsd.unregisterServiceInfoCallback(cb); } catch (Throwable ignored) {}
            }

            WirelessEndpoint resolved = accumulator.getResolvedEndpoint();
            if (resolved != null) {
                WirelessEndpoint live = probeReachableWirelessEndpoint(resolved.host, resolved.port);
                if (live != null) {
                    if (accumulator.isResolvedLocalMatch() || "127.0.0.1".equals(live.host)) {
                        matchedLocalRef.compareAndSet(null, live);
                        foundLatch.countDown();
                    } else {
                        fallbackRef.compareAndSet(null, live);
                    }
                } else {
                    SelfDiagnostics.log("ADB_NSD",
                            "Skip stale/unreachable wireless ADB endpoint " + resolved.host + ":" + resolved.port);
                }
                return;
            }

            int fallbackPort = accumulator.getPendingPortOnly();
            if (fallbackPort > 0 && matchedLocalRef.get() == null) {
                WirelessEndpoint liveLoopback = probeReachableWirelessEndpoint("127.0.0.1", fallbackPort);
                if (liveLoopback != null) {
                    SelfDiagnostics.log("ADB_NSD",
                            "Verified port-only NSD fallback on loopback 127.0.0.1:" + fallbackPort);
                    matchedLocalRef.compareAndSet(null, liveLoopback);
                    foundLatch.countDown();
                } else {
                    SelfDiagnostics.log("ADB_NSD",
                            "Skip stale/unreachable port-only NSD fallback 127.0.0.1:" + fallbackPort);
                }
            }
        }
    }

    /**
     * 无线调试自复活端口探测：保留已开启的无线调试不重复刷新开关，
     * 通过 MulticastLock + mDNS (_adb-tls-connect._tcp) 扫描本机地址与端口（API 34+ 适配 ServiceInfoCallback），
     * 并对候选端点做轻量 TCP 探活以自动跳过过期僵尸缓存端口。
     */
    public static WirelessEndpoint autoReviveAndDiscoverWirelessAdbEndpoint(Context ctx, long timeoutMs) {
        return autoReviveAndDiscoverWirelessAdbEndpoint(ctx, timeoutMs, true, null);
    }

    /**
     * 可控无线调试端口探测重载：
     * - {@code toggleWifiAdbIfOff == false} 时由调用方统一管理 {@code adb_wifi_enabled} 开关与原值还原；
     * - 支持通过 {@code cancelChecker} 在隐私护盾开启或外部取消时 50ms 内中断 NSD 扫描并释放锁。
     */
    public static WirelessEndpoint autoReviveAndDiscoverWirelessAdbEndpoint(
            Context ctx, long timeoutMs, boolean toggleWifiAdbIfOff, BooleanSupplier cancelChecker) {
        if (ctx == null) return null;
        if (AutoStealthGuard.isAnyStealthActive(ctx)) return null;
        if (cancelChecker != null && cancelChecker.getAsBoolean()) return null;
        if (toggleWifiAdbIfOff) {
            boolean alreadyWifiAdbOn = "1".equals(readGlobalSettingQuietly(ctx, "adb_wifi_enabled"));
            if (!alreadyWifiAdbOn) {
                putGlobal(ctx, "development_settings_enabled", "1");
                putGlobal(ctx, "adb_wifi_enabled", "1");
            }
        }

        final NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return null;

        final AtomicReference<WirelessEndpoint> matchedLocal = new AtomicReference<>(null);
        final AtomicReference<WirelessEndpoint> fallbackCandidate = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(1);
        final BlockingQueue<NsdServiceInfo> resolveQueue = new LinkedBlockingQueue<>();
        final AtomicBoolean running = new AtomicBoolean(true);

        WifiManager.MulticastLock multicastLock = acquireMulticastLockQuietly(ctx, "sm_adb_connect_mdns");

        Thread resolverThread = new Thread(() -> {
            while (running.get() && matchedLocal.get() == null) {
                if ((cancelChecker != null && cancelChecker.getAsBoolean())
                        || AutoStealthGuard.isAnyStealthActive(ctx)) {
                    break;
                }
                try {
                    NsdServiceInfo candidate = resolveQueue.poll(120, TimeUnit.MILLISECONDS);
                    if (candidate == null) continue;
                    if ((cancelChecker != null && cancelChecker.getAsBoolean())
                            || AutoStealthGuard.isAnyStealthActive(ctx)) {
                        break;
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        Api34NsdResolver.resolveOnce(
                                nsd, candidate, 1800L, matchedLocal, fallbackCandidate, latch);
                    } else {
                        final CountDownLatch oneLatch = new CountDownLatch(1);
                        final AtomicReference<WirelessEndpoint> legacyEpRef = new AtomicReference<>(null);
                        final AtomicBoolean legacyLocalRef = new AtomicBoolean(false);
                        nsd.resolveService(candidate, new NsdManager.ResolveListener() {
                            @Override
                            public void onResolveFailed(NsdServiceInfo si, int err) {
                                oneLatch.countDown();
                            }

                            @Override
                            public void onServiceResolved(NsdServiceInfo si) {
                                try {
                                    if (si != null && si.getPort() > 0) {
                                        InetAddress host = si.getHost();
                                        String hostStr = host != null ? host.getHostAddress() : "127.0.0.1";
                                        legacyEpRef.set(new WirelessEndpoint(hostStr, si.getPort()));
                                        legacyLocalRef.set(isLocalHostAddress(host));
                                    }
                                } finally {
                                    oneLatch.countDown();
                                }
                            }
                        });
                        oneLatch.await(1500, TimeUnit.MILLISECONDS);
                        WirelessEndpoint legacyEp = legacyEpRef.get();
                        if (legacyEp != null) {
                            WirelessEndpoint live = probeReachableWirelessEndpoint(legacyEp.host, legacyEp.port);
                            if (live != null) {
                                if (legacyLocalRef.get() || "127.0.0.1".equals(live.host)) {
                                    matchedLocal.compareAndSet(null, live);
                                    latch.countDown();
                                } else {
                                    fallbackCandidate.compareAndSet(null, live);
                                }
                            } else {
                                SelfDiagnostics.log("ADB_NSD",
                                        "Skip stale/unreachable legacy NSD endpoint " + legacyEp.host + ":" + legacyEp.port);
                            }
                        }
                    }
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable ignored) {}
            }
        }, "sm-nsd-resolver");
        resolverThread.setDaemon(true);
        resolverThread.start();

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { latch.countDown(); }
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onDiscoveryStarted(String serviceType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (serviceInfo != null && running.get() && matchedLocal.get() == null) {
                    resolveQueue.offer(serviceInfo);
                }
            }
            @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
        };

        try {
            nsd.discoverServices("_adb-tls-connect._tcp.", NsdManager.PROTOCOL_DNS_SD, listener);
            long deadline = System.currentTimeMillis() + Math.max(100L, timeoutMs);
            while (System.currentTimeMillis() < deadline) {
                if ((cancelChecker != null && cancelChecker.getAsBoolean())
                        || AutoStealthGuard.isAnyStealthActive(ctx)
                        || Thread.currentThread().isInterrupted()) {
                    break;
                }
                long remaining = Math.min(50L, Math.max(1L, deadline - System.currentTimeMillis()));
                if (latch.await(remaining, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        } finally {
            running.set(false);
            resolverThread.interrupt();
            try { nsd.stopServiceDiscovery(listener); } catch (Throwable ignored) {}
            releaseMulticastLockQuietly(multicastLock);
        }
        if ((cancelChecker != null && cancelChecker.getAsBoolean())
                || AutoStealthGuard.isAnyStealthActive(ctx)) {
            return null;
        }
        PrivilegeExecutor.ensureUserServiceAsync();
        WirelessEndpoint best = matchedLocal.get();
        return best != null ? best : fallbackCandidate.get();
    }

    /**
     * 无线调试自复活端口探测：返回发现的无线调试连接端口（未找到返回 -1）
     */
    public static int autoReviveAndDiscoverWirelessAdbPort(Context ctx, long timeoutMs) {
        WirelessEndpoint ep = autoReviveAndDiscoverWirelessAdbEndpoint(ctx, timeoutMs);
        return (ep != null && ep.port > 0) ? ep.port : -1;
    }

    /**
     * 查找物理触控屏真实 deviceId，避免 input tap 默认使用虚拟 deviceId=-1
     */
    public static int findPhysicalTouchDeviceId() {
        try {
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice dev = InputDevice.getDevice(id);
                if (dev != null
                        && (dev.getSources() & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN
                        && !dev.isVirtual()) {
                    return id;
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    /**
     * 剪贴板快照零闪烁粘贴：保存原剪贴板 -> 写入目标文本 -> 触发粘贴 -> 260ms 后自动还原原剪贴板
     */
    public static String pasteTextZeroFlicker(Context ctx, String textToPaste) {
        if (textToPaste == null) return "空文本";
        final ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return "无法访问剪贴板服务";

        ClipData oldClip = null;
        try {
            if (cm.hasPrimaryClip()) oldClip = cm.getPrimaryClip();
        } catch (Throwable ignored) {}

        final ClipData snapshot = oldClip;
        cm.setPrimaryClip(ClipData.newPlainText("sm_paste", textToPaste));

        boolean pastedViaA11y = false;
        try {
            ShellMindAccessibilityService a11y = ShellMindAccessibilityService.getActiveInstance();
            if (a11y != null) {
                pastedViaA11y = a11y.pasteIntoFocusedNode();
            }
        } catch (Throwable ignored) {}

        if (!pastedViaA11y) {
            PrivilegeExecutor.execute(PrivilegeExecutor.detectBestMode(), "input keyevent 279");
        }

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (snapshot != null) {
                    cm.setPrimaryClip(snapshot);
                }
            } catch (Throwable ignored) {}
        }, 280);

        return pastedViaA11y ? "已通过聚焦控件零闪烁粘贴" : "已通过 KEYCODE_PASTE (279) 零闪烁粘贴";
    }

    public static String describeBestPrivilegeSummary(Context ctx) {
        boolean seed = hasWriteSecureSettings(ctx);
        boolean shi = PrivilegeExecutor.isShizukuGranted();
        boolean root = PrivilegeExecutor.hasSuBinary();
        if (seed && (shi || root)) return "完整管家模式";
        if (seed || shi || root) return "高级设置已就绪（后台副屏待激活）";
        return "基础对话模式";
    }

    public static String describeInternalPrivilegeTag(Context ctx) {
        boolean seed = hasWriteSecureSettings(ctx);
        boolean shi = PrivilegeExecutor.isShizukuGranted();
        boolean root = PrivilegeExecutor.hasSuBinary();
        if (seed && shi) return "SEED+ADB (免电脑长期授权 + Shizuku)";
        if (seed && root) return "SEED+SU (免电脑长期授权 + Root)";
        if (seed) return "SEED(已开启免电脑长期授权)";
        if (root) return "SU (Root 超级用户)";
        if (shi) return "ADB(Shizuku UserService)";
        return "SH (基础沙箱模式)";
    }
}
