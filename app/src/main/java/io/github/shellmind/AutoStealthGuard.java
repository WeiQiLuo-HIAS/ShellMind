package io.github.shellmind;

import android.Manifest;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 自动场景隐身本能 (AutoStealthGuard)：
 * 1. 零商业包名硬编码：隐身盾综合判定（a）用户在隐私黑名单 ConfigManager.getPrivacyBlacklistSet
 *    中勾选的 App，（b）系统游戏分类与通用游戏包结构特征，以及（c）真正的密码输入框或付款确认弹窗；
 * 2. 当前台切入受保护敏感场景时自动暂缓后台虚拟副屏与非必要调试辅助状态并记入诊断日志，
 *    退出切回常规应用后按需自动恢复；
 * 3. 严格尊重用户手动隐身覆盖权（若用户手动开启了隐身模式，自动护卫绝不擅自恢复）。
 */
public final class AutoStealthGuard {

    public static final int CATEGORY_GAME_COMPAT = 0; // ApplicationInfo.CATEGORY_GAME == 0 (API 26+)
    public static final int CATEGORY_UNDEFINED_COMPAT = -1;

    private static final Set<String> SAFE_SYSTEM_PACKAGES = new HashSet<>(Arrays.asList(
            "io.github.shellmind",
            "android",
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.inputmethod.latin"
    ));

    public static final class Decision {
        public final boolean shouldStealth;
        public final String category; // "none" | "custom" | "sensitive_control"
        public final String reason;

        public Decision(boolean shouldStealth, String category, String reason) {
            this.shouldStealth = shouldStealth;
            this.category = category != null ? category : "none";
            this.reason = reason != null ? reason : "";
        }
    }

    public static final class Transition {
        public final String action; // "noop" | "enter_auto_stealth" | "exit_auto_stealth"
        public final Decision decision;

        public Transition(String action, Decision decision) {
            this.action = action;
            this.decision = decision;
        }
    }

    /**
     * 可独立纯 JVM 单测的确定性状态机：追踪自动暂缓与退出恢复，并严格尊重用户手动隐身锁定权。
     */
    public static final class RuntimeState {
        private boolean autoStealthActive = false;
        private boolean manualStealthLocked = false;
        private String lastProtectedPackage = "";
        private String lastProtectedCategory = "none";

        public synchronized void setManualStealthLocked(boolean locked) {
            this.manualStealthLocked = locked;
            if (!locked) {
                this.autoStealthActive = false;
                this.lastProtectedPackage = "";
                this.lastProtectedCategory = "none";
            }
        }

        public synchronized boolean isAutoStealthActive() {
            return autoStealthActive;
        }

        public synchronized boolean isManualStealthLocked() {
            return manualStealthLocked;
        }

        public synchronized String getLastProtectedPackage() {
            return lastProtectedPackage;
        }

        public synchronized Transition onForegroundEvaluated(
                boolean guardEnabled,
                String packageName,
                Decision decision
        ) {
            Decision safeDecision = decision != null ? decision : new Decision(false, "none", "");
            if (!guardEnabled) {
                if (autoStealthActive && !manualStealthLocked) {
                    autoStealthActive = false;
                    lastProtectedPackage = "";
                    lastProtectedCategory = "none";
                    return new Transition("exit_auto_stealth", safeDecision);
                }
                return new Transition("noop", safeDecision);
            }

            if (safeDecision.shouldStealth) {
                lastProtectedPackage = packageName != null ? packageName.trim() : "";
                lastProtectedCategory = safeDecision.category;
                if (manualStealthLocked || autoStealthActive) {
                    return new Transition("noop", safeDecision);
                }
                autoStealthActive = true;
                return new Transition("enter_auto_stealth", safeDecision);
            }

            // 切回普通非受保护应用：若之前是自动隐身触发且用户未手动锁定，则按需恢复
            if (autoStealthActive && !manualStealthLocked) {
                autoStealthActive = false;
                lastProtectedPackage = "";
                lastProtectedCategory = "none";
                return new Transition("exit_auto_stealth", safeDecision);
            }
            return new Transition("noop", safeDecision);
        }

        public synchronized void reset() {
            autoStealthActive = false;
            manualStealthLocked = false;
            lastProtectedPackage = "";
            lastProtectedCategory = "none";
        }
    }

    private static final RuntimeState GLOBAL_STATE = new RuntimeState();
    private static final String PREF_PREV_ADB_WIFI = "stealth_prev_adb_wifi";
    private static final String PREF_PREV_ADB = "stealth_prev_adb";
    private static final String PREF_PREV_DEV = "stealth_prev_dev";
    private static final String PREF_PREV_HUD_ACTIVE = "stealth_prev_hud_active";
    private static final String PREF_PREV_SNAPSHOT_SAVED = "stealth_prev_snapshot_saved";

    private AutoStealthGuard() {}

    /**
     * 纯函数校验系统 AppOps 模式与权限检查结果：
     * - 仅当 mode == MODE_ALLOWED，或 mode == MODE_DEFAULT 且显式持有 PACKAGE_USAGE_STATS 时返回 true；
     * - 绝不把普通未授权裸机的 MODE_DEFAULT 或 MODE_IGNORED / MODE_ERRORED 误判为已授权。
     */
    static boolean isUsageStatsGrantedFromMode(int appOpsMode, int permissionCheckResult) {
        if (appOpsMode == AppOpsManager.MODE_ALLOWED) {
            return true;
        }
        if (appOpsMode == AppOpsManager.MODE_DEFAULT) {
            return permissionCheckResult == PackageManager.PERMISSION_GRANTED;
        }
        return false;
    }

    /**
     * 统一读取用户 2 级银行与游戏自动隐身开关状态。
     */
    public static boolean isAutoStealthEnabled(Context ctx) {
        return ConfigManager.isAutoStealthEnabled(ctx);
    }

    /**
     * 真实检测是否已获系统「使用情况访问权限 (PACKAGE_USAGE_STATS)」。
     */
    public static boolean hasUsageStatsPermission(Context ctx) {
        if (ctx == null) return false;
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            AppOpsManager appOps = (AppOpsManager) app.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        app.getPackageName());
            } else {
                mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        app.getPackageName());
            }
            if (mode == AppOpsManager.MODE_ALLOWED) {
                return true;
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                int perm = app.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS);
                return isUsageStatsGrantedFromMode(mode, perm);
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 直达系统「使用情况访问权限」授权页（供 2 级银行/游戏自动隐身解锁）。
     */
    public static boolean openUsageStatsSettings(Context ctx) {
        if (ctx == null) return false;
        try {
            Intent pkgIntent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            pkgIntent.setData(Uri.parse("package:" + ctx.getPackageName()));
            pkgIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(pkgIntent);
            return true;
        } catch (Throwable ignored) {}
        try {
            Intent generic = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(generic);
            return true;
        } catch (Throwable ignored) {}
        try {
            Intent fallback = new Intent(Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(fallback);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 两级隐身门控纯函数判定：只有已授 PACKAGE_USAGE_STATS 且用户开启开关时，2 级自动隐身才真正激活。
     */
    public static boolean canActivateLevel2AutoStealth(boolean userSwitchEnabled, boolean usageStatsGranted) {
        return userSwitchEnabled && usageStatsGranted;
    }

    public static boolean isLevel1ManualStealthActive(Context ctx) {
        if (ctx == null) return false;
        return ConfigManager.isCleanShieldStealthActive(ctx);
    }

    /**
     * 手动隐身状态别名（与 {@link #isTrueStealthActive(Context)} 保持单一真值）。
     */
    public static boolean isManualStealthActive(Context ctx) {
        return isLevel1ManualStealthActive(ctx);
    }

    /**
     * 统一真隐身状态判定（与 1 级手动真隐身保持单一真值）。
     */
    public static boolean isTrueStealthActive(Context ctx) {
        return isLevel1ManualStealthActive(ctx);
    }

    /**
     * 统一检查是否处于任意隐私护盾状态（1 级手动真隐身 OR 2 级隐私应用自动隐身）。
     */
    public static boolean isAnyStealthActive(Context ctx) {
        return isTrueStealthActive(ctx) || isAutoStealthCurrentlyActive();
    }

    public static final class StealthToggleResult {
        public final boolean stealthActive;
        public final boolean failed;
        public final String title;
        public final String message;

        public StealthToggleResult(boolean stealthActive, boolean failed, String title, String message) {
            this.stealthActive = stealthActive;
            this.failed = failed;
            this.title = title != null ? title : "";
            this.message = message != null ? message : "";
        }
    }

    /**
     * 统一全端真隐身切换入口（长按快捷方式 / 磁贴 / 外部广播）：
     * 已处于真隐身时无损恢复，否则进入真隐身（支持 forceFull 强制关闭 USB 调试与开发者选项）。
     */
    public static StealthToggleResult toggleTrueStealth(Context ctx, boolean forceFull) {
        boolean wasActive = isTrueStealthActive(ctx);
        String msg = wasActive ? exitTrueStealth(ctx) : enterTrueStealth(ctx, forceFull);
        boolean failed = msg != null && (msg.startsWith("❌") || msg.contains("未能"));
        if (wasActive) {
            return new StealthToggleResult(failed, failed,
                    failed ? "隐身恢复未完成" : "已退出隐身模式", msg);
        }
        return new StealthToggleResult(!failed, failed,
                failed ? "隐私隐身未开启" : "已进入隐私隐身模式", msg);
    }

    /**
     * 检查当前是否存在活跃调试/副屏/无障碍风险态（用于 2 级轮询器低耗电惰性判断）。
     */
    public static boolean hasActiveSensitiveRiskState(Context ctx) {
        if (ctx == null) return false;
        try {
            if (PrivilegeExecutor.getActiveBgDisplayId() > 0) return true;
            if (PrivilegeSeedManager.isOwnAccessibilityEnabled(ctx)) return true;
            String wifiAdb = Settings.Global.getString(ctx.getContentResolver(), "adb_wifi_enabled");
            if ("1".equals(wifiAdb)) return true;
            String usbAdb = Settings.Global.getString(ctx.getContentResolver(), "adb_enabled");
            if ("1".equals(usbAdb)) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static void savePreStealthSnapshot(Context app) {
        if (app == null) return;
        try {
            SharedPreferences sp = ConfigManager.prefs(app);
            if (sp == null || sp.getBoolean(PREF_PREV_SNAPSHOT_SAVED, false)) {
                return;
            }
            String wifiAdb = Settings.Global.getString(app.getContentResolver(), "adb_wifi_enabled");
            String usbAdb = Settings.Global.getString(app.getContentResolver(), "adb_enabled");
            String devOpts = Settings.Global.getString(app.getContentResolver(), "development_settings_enabled");
            boolean hudWasActive = false;
            try {
                hudWasActive = OverlayHudManager.isShowingAny();
            } catch (Throwable ignored) {}
            sp.edit()
                    .putBoolean(PREF_PREV_SNAPSHOT_SAVED, true)
                    .putBoolean(PREF_PREV_ADB_WIFI, "1".equals(wifiAdb))
                    .putBoolean(PREF_PREV_ADB, "1".equals(usbAdb))
                    .putBoolean(PREF_PREV_DEV, "1".equals(devOpts))
                    .putBoolean(PREF_PREV_HUD_ACTIVE, hudWasActive)
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static void restoreFromPreStealthSnapshot(Context app, boolean allowOpenDevUiIfBlocked) {
        if (app == null) return;
        SharedPreferences sp = ConfigManager.prefs(app);
        boolean hadSnapshot = sp != null && sp.getBoolean(PREF_PREV_SNAPSHOT_SAVED, false);
        boolean prevDev = !hadSnapshot || sp.getBoolean(PREF_PREV_DEV, true);
        boolean prevAdb = !hadSnapshot || sp.getBoolean(PREF_PREV_ADB, true);
        boolean prevWifiAdb = hadSnapshot && sp.getBoolean(PREF_PREV_ADB_WIFI, false);

        if (prevDev) {
            PrivilegeSeedManager.putGlobal(app, "development_settings_enabled", "1");
        }
        if (prevAdb) {
            PrivilegeSeedManager.putGlobal(app, "adb_enabled", "1");
        }
        if (prevWifiAdb) {
            PrivilegeSeedManager.putGlobal(app, "adb_wifi_enabled", "1");
        }
        if (sp != null) {
            sp.edit().putBoolean(PREF_PREV_SNAPSHOT_SAVED, false).apply();
        }
        if (allowOpenDevUiIfBlocked && prevAdb) {
            try {
                boolean devOn = "1".equals(Settings.Global.getString(
                        app.getContentResolver(), "development_settings_enabled"));
                boolean adbOn = "1".equals(Settings.Global.getString(
                        app.getContentResolver(), "adb_enabled"));
                if (devOn && !adbOn) {
                    app.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 1 级手动一键真隐身（零额外权限随时真管用）：
     * 真实执行无障碍关闭 + 后台副屏释放 + 无线调试/USB调试（有权限时）关闭 + 后台连接静默，
     * 并保存进入前状态快照供退出时真实还原。
     */
    public static String enterTrueStealth(Context ctx) {
        return enterTrueStealth(ctx, false);
    }

    public static String enterTrueStealth(Context ctx, boolean forceFull) {
        if (ctx == null) {
            return "未能进入隐身模式：上下文无效。";
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        SelfAdbReviver.cancelActiveAutoResume("manual_stealth");
        savePreStealthSnapshot(app);
        UsageStatsForegroundWatcher.stop();
        syncManualStealthOverride(true);

        PrivilegeSeedManager.forceDisableOwnAccessibility(app);
        PrivilegeExecutor.releaseBgDisplay();
        ConfigManager.setCleanShieldStealthActive(app, true);
        try {
            OverlayHudManager.dismissAll(app);
        } catch (Throwable ignored) {}
        ExoRemoteClient.stopBackgroundNetworkActivity(app);
        MobileCompanionServer.stopQuietly();
        ShizukuCompatHub.stopHubQuietly();

        boolean hasPriv = PrivilegeSeedManager.hasWriteSecureSettings(app)
                || PrivilegeExecutor.detectBestMode() == PrivilegeExecutor.Mode.SHIZUKU
                || PrivilegeExecutor.detectBestMode() == PrivilegeExecutor.Mode.ROOT;
        PrivilegeSeedManager.putGlobal(app, "adb_wifi_enabled", "0");
        boolean usbNow = PrivilegeSeedManager.isUsbPlugged(app);
        if (hasPriv && (forceFull || !usbNow)) {
            PrivilegeSeedManager.putGlobal(app, "adb_enabled", "0");
            PrivilegeSeedManager.putGlobal(app, "development_settings_enabled", "0");
        }

        boolean adbOn = false;
        boolean wifiAdbOn = false;
        try {
            adbOn = "1".equals(Settings.Global.getString(app.getContentResolver(), "adb_enabled"));
            wifiAdbOn = "1".equals(Settings.Global.getString(app.getContentResolver(), "adb_wifi_enabled"));
        } catch (Throwable ignored) {}
        boolean a11yOn = PrivilegeSeedManager.isOwnAccessibilityEnabled(app);

        SelfDiagnostics.log("STEALTH", "enterTrueStealth forceFull=" + forceFull
                + " hasPriv=" + hasPriv + " usbNow=" + usbNow
                + " adbOn=" + adbOn + " wifiAdbOn=" + wifiAdbOn + " a11yOn=" + a11yOn);

        if (!adbOn && !wifiAdbOn && !a11yOn) {
            FeedbackController.pulseSuccess(app);
            return "已进入真隐身模式：无障碍、后台副屏、无线调试与 USB 调试已全部关闭，可放心打开银行或游戏应用。";
        }
        if (!forceFull && usbNow && !wifiAdbOn && !a11yOn) {
            FeedbackController.pulseSuccess(app);
            return "已进入隐身模式：无障碍、后台副屏与无线调试已关闭（检测到当前连着数据线，已保留 USB 调试；拔线后再点可全关）。";
        }
        return "已关闭后台副屏、无障碍与后台连网；当前缺少修改系统安全设置权限，若系统开发者选项或无线调试仍开启，请顺手在系统设置中关闭。";
    }

    /**
     * 退出 1 级真隐身：按进入前记录的快照真实恢复调试状态与后台连接，并按需重启 2 级自动守护。
     */
    public static String exitTrueStealth(Context ctx) {
        if (ctx == null) {
            return "未能退出隐身模式：上下文无效。";
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        boolean prevHudActive = false;
        try {
            SharedPreferences sp = ConfigManager.prefs(app);
            prevHudActive = sp != null && sp.getBoolean(PREF_PREV_HUD_ACTIVE, false);
            if (sp != null) {
                sp.edit().putBoolean(PREF_PREV_HUD_ACTIVE, false).apply();
            }
        } catch (Throwable ignored) {}
        ConfigManager.setCleanShieldStealthActive(app, false);
        syncManualStealthOverride(false);
        restoreFromPreStealthSnapshot(app, true);
        if (prevHudActive) {
            try {
                if (ConfigManager.isPartEnabled(app, "overlay-hud") && PrivilegeSeedManager.canDrawOverlays(app)) {
                    OverlayHudManager.showCapsule(app);
                }
            } catch (Throwable ignored) {}
        }
        if (ConfigManager.isPartEnabled(app, "exo-remote")) {
            MobileCompanionServer.ensureStarted(app);
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(app);
            RemoteRelayCommandPoller.ensureSyncedWithHostState(app);
            ExoStreamHub.ensureSyncedWithHostState(app);
        }
        syncWatcherLifecycle(app);
        FeedbackController.pulseSuccess(app);
        SelfDiagnostics.log("STEALTH", "exitTrueStealth restored");
        return "已退出隐身模式，之前开启的调试状态与电脑连接已按原样恢复。";
    }

    /**
     * 同步 2 级后台守护轮询器的启停生命周期（严格依赖用户开关 + PACKAGE_USAGE_STATS 真实授权）。
     */
    public static void syncWatcherLifecycle(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        boolean manualLocked = isLevel1ManualStealthActive(app);
        boolean eligible = !manualLocked
                && canActivateLevel2AutoStealth(
                        ConfigManager.isAutoStealthEnabled(app),
                        hasUsageStatsPermission(app));
        if (eligible) {
            UsageStatsForegroundWatcher.start(app);
        } else {
            UsageStatsForegroundWatcher.stop();
        }
    }

    /**
     * 2 级银行/游戏自动隐身守护轮询器（彻底脱离无障碍服务的鸡生蛋依赖）：
     * 仅在开启开关且获得 PACKAGE_USAGE_STATS 权限时运行；
     * 每 2.5 秒低耗电巡检一次，且仅当存在活跃敏感态（副屏/无障碍/无线调试/USB调试）
     * 或正处于自动隐身等待退出恢复时才调用 UsageStatsManager.queryEvents。
     */
    public static final class UsageStatsForegroundWatcher {
        static final long POLL_INTERVAL_MS = 2500L;
        private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
        private static final Object LOCK = new Object();
        private static HandlerThread workerThread;
        private static Handler workerHandler;
        private static Context appCtx;
        private static String lastObservedPackage = "";

        private UsageStatsForegroundWatcher() {}

        public static boolean isRunning() {
            return RUNNING.get();
        }

        public static void start(Context ctx) {
            if (ctx == null) return;
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            if (!canActivateLevel2AutoStealth(
                    ConfigManager.isAutoStealthEnabled(app),
                    hasUsageStatsPermission(app))) {
                stop();
                return;
            }
            synchronized (LOCK) {
                appCtx = app;
                if (RUNNING.get() && workerHandler != null) {
                    return;
                }
                workerThread = new HandlerThread("sm-stealth-usage-watcher");
                workerThread.setDaemon(true);
                workerThread.start();
                workerHandler = new Handler(workerThread.getLooper());
                RUNNING.set(true);
                workerHandler.post(POLL_TASK);
                SelfDiagnostics.log("AUTO_STEALTH", "UsageStatsForegroundWatcher started (2.5s interval)");
            }
        }

        public static void stop() {
            synchronized (LOCK) {
                RUNNING.set(false);
                if (workerHandler != null) {
                    workerHandler.removeCallbacksAndMessages(null);
                    workerHandler = null;
                }
                if (workerThread != null) {
                    try {
                        workerThread.quitSafely();
                    } catch (Throwable ignored) {}
                    workerThread = null;
                }
                lastObservedPackage = "";
            }
        }

        private static final Runnable POLL_TASK = new Runnable() {
            @Override
            public void run() {
                if (!RUNNING.get()) return;
                Context app = appCtx;
                if (app == null
                        || isLevel1ManualStealthActive(app)
                        || !canActivateLevel2AutoStealth(
                                ConfigManager.isAutoStealthEnabled(app),
                                hasUsageStatsPermission(app))) {
                    stop();
                    return;
                }
                try {
                    boolean screenOn = true;
                    PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        screenOn = pm.isInteractive();
                    }
                    // 仅在亮屏且存在敏感风险态或需要检测退出恢复时才查询系统使用情况事件，保持极低耗电
                    if (screenOn && (isAutoStealthCurrentlyActive() || hasActiveSensitiveRiskState(app))) {
                        String fgPkg = queryLatestForegroundPackage(app);
                        if (fgPkg != null && !fgPkg.isEmpty() && !fgPkg.equals(lastObservedPackage)) {
                            lastObservedPackage = fgPkg;
                            onForegroundAppObserved(app, fgPkg);
                        }
                    }
                } catch (Throwable ignored) {}
                synchronized (LOCK) {
                    if (RUNNING.get() && workerHandler != null) {
                        workerHandler.postDelayed(this, POLL_INTERVAL_MS);
                    }
                }
            }
        };

        static String queryLatestForegroundPackage(Context app) {
            if (app == null) return "";
            try {
                UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
                if (usm == null) return "";
                long now = System.currentTimeMillis();
                UsageEvents events = usm.queryEvents(now - 10_000L, now);
                if (events == null) return "";
                UsageEvents.Event ev = new UsageEvents.Event();
                String latestPkg = "";
                long latestTs = -1L;
                while (events.hasNextEvent()) {
                    events.getNextEvent(ev);
                    int type = ev.getEventType();
                    boolean isForeground = type == UsageEvents.Event.MOVE_TO_FOREGROUND
                            || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                                && type == UsageEvents.Event.ACTIVITY_RESUMED);
                    if (isForeground) {
                        String pkg = ev.getPackageName();
                        if (pkg != null && !pkg.trim().isEmpty() && ev.getTimeStamp() >= latestTs) {
                            latestTs = ev.getTimeStamp();
                            latestPkg = pkg.trim();
                        }
                    }
                }
                return latestPkg;
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    private static final List<String> COMMON_GAME_PACKAGE_SEGMENTS = Arrays.asList(
            ".tmgp.",
            ".game.",
            ".games.",
            ".gaming.",
            ".moba.",
            ".pubg",
            ".unity3d.",
            ".unreal.",
            ".supercell.",
            ".riotgames.",
            ".hypergryph.",
            ".kurogame.",
            ".lilithgames.",
            ".garena.",
            ".epicgames.",
            ".blizzard.",
            ".activision.",
            ".gameloft.",
            ".hoyoverse.",
            ".cognosphere.",
            ".playrix.",
            ".miniclip.",
            ".zynga."
    );

    private static final List<String> COMMON_GAME_PACKAGE_SUFFIXES = Arrays.asList(
            ".game",
            ".games",
            ".moba",
            ".fps",
            ".rpg"
    );

    /** 设置弹窗「隐私黑名单」勾选列表数据项。 */
    public static final class SelectablePrivacyApp {
        public final String packageName;
        public final String label;
        public final boolean isGame;
        public final boolean blacklisted;

        public SelectablePrivacyApp(String packageName, String label, boolean isGame, boolean blacklisted) {
            this.packageName = packageName != null ? packageName.trim() : "";
            this.label = label != null && !label.trim().isEmpty() ? label.trim() : this.packageName;
            this.isGame = isGame;
            this.blacklisted = blacklisted;
        }
    }

    /**
     * 通用游戏包结构特征识别（零商业品牌词硬编码，覆盖常见手游包名段落与引擎后缀）。
     */
    public static boolean isLikelyGamePackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        String lowPkg = packageName.trim().toLowerCase(Locale.ROOT);
        if (SAFE_SYSTEM_PACKAGES.contains(lowPkg) || lowPkg.startsWith("com.android.")) {
            return false;
        }
        for (String seg : COMMON_GAME_PACKAGE_SEGMENTS) {
            if (lowPkg.contains(seg)) return true;
        }
        for (String suffix : COMMON_GAME_PACKAGE_SUFFIXES) {
            if (lowPkg.endsWith(suffix)) return true;
        }
        return false;
    }

    /** 综合 Android 系统游戏元数据（CATEGORY_GAME / FLAG_IS_GAME）与包名结构识别常见游戏应用。 */
    public static boolean isLikelyGameApp(String packageName, int appCategory, boolean isGameFlag) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        String lowPkg = packageName.trim().toLowerCase(Locale.ROOT);
        if (SAFE_SYSTEM_PACKAGES.contains(lowPkg) || lowPkg.startsWith("com.android.launcher")) {
            return false;
        }
        return appCategory == CATEGORY_GAME_COMPAT || isGameFlag || isLikelyGamePackage(lowPkg);
    }

    /** 扫描本机已安装的第三方应用供设置弹窗一键勾选隐私黑名单（已勾选与游戏优先置顶）。 */
    public static List<SelectablePrivacyApp> listSelectablePrivacyApps(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        PackageManager pm = app.getPackageManager();
        if (pm == null) return Collections.emptyList();
        Set<String> currentBlacklist = ConfigManager.getPrivacyBlacklistSet(app);
        Set<String> lowerBl = new HashSet<>();
        for (String item : currentBlacklist) {
            lowerBl.add(item.trim().toLowerCase(Locale.ROOT));
        }

        List<SelectablePrivacyApp> out = new ArrayList<>();
        try {
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : installed) {
                if (ai == null || ai.packageName == null) continue;
                String pkg = ai.packageName.trim();
                String lowPkg = pkg.toLowerCase(Locale.ROOT);
                if (pkg.isEmpty() || SAFE_SYSTEM_PACKAGES.contains(lowPkg)) continue;
                boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                boolean checked = lowerBl.contains(lowPkg);
                if (isSystem && !checked) continue;

                int category = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? ai.category : CATEGORY_UNDEFINED_COMPAT;
                @SuppressWarnings("deprecation")
                boolean gameFlag = (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                boolean isGame = isLikelyGameApp(pkg, category, gameFlag);

                String label = pkg;
                try {
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null && cs.length() > 0) {
                        label = cs.toString().trim();
                    }
                } catch (Throwable ignored) {}
                out.add(new SelectablePrivacyApp(pkg, label, isGame, checked));
            }
        } catch (Throwable ignored) {}

        out.sort(new Comparator<SelectablePrivacyApp>() {
            @Override
            public int compare(SelectablePrivacyApp a, SelectablePrivacyApp b) {
                if (a.blacklisted != b.blacklisted) return a.blacklisted ? -1 : 1;
                if (a.isGame != b.isGame) return a.isGame ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    /**
     * 确定性核心判定函数（纯 JVM 可直接单测，零商业包名硬编码）：
     * 认用户自定义黑名单与通用游戏包结构特征；不因宽泛金融/钱包/账单普通词误触发。
     */
    public static boolean shouldAutoStealth(
            String packageName,
            int appCategory,
            String appLabel,
            Set<String> customProtectedSet
    ) {
        return evaluate(packageName, appCategory, appLabel, customProtectedSet).shouldStealth;
    }

    public static Decision evaluate(
            String packageName,
            int appCategory,
            String appLabel,
            Set<String> customProtectedSet
    ) {
        return evaluateWithControlState(
                packageName, appCategory, appLabel, customProtectedSet, false, "");
    }

    /**
     * 完整场景判定函数：认（a）用户隐私黑名单（支持精确包名、通配前缀 pkg.* 与应用名）、
     * （b）常见游戏包结构特征，以及（c）真正的密码输入框或付款确认弹窗。
     */
    public static Decision evaluateWithControlState(
            String packageName,
            int appCategory,
            String appLabel,
            Set<String> customProtectedSet,
            boolean isPasswordField,
            String controlOrDialogText
    ) {
        return evaluateForAutoStealth(
                packageName,
                appCategory,
                false,
                appLabel,
                customProtectedSet,
                false,
                isPasswordField,
                controlOrDialogText
        );
    }

    /**
     * 2 级前台自动隐身完整判定函数：在自定义黑名单与游戏包特征基础上，
     * 按用户「游戏自动隐身」开关启用 Android 系统 CATEGORY_GAME / FLAG_IS_GAME 识别。
     */
    public static Decision evaluateForAutoStealth(
            String packageName,
            int appCategory,
            boolean isGameFlag,
            String appLabel,
            Set<String> customProtectedSet,
            boolean autoStealthSystemGames,
            boolean isPasswordField,
            String controlOrDialogText
    ) {
        String pkg = packageName != null ? packageName.trim() : "";
        String lowPkg = pkg.toLowerCase(Locale.ROOT);
        String label = appLabel != null ? appLabel.trim() : "";
        String lowLabel = label.toLowerCase(Locale.ROOT);

        if (lowPkg.isEmpty() || SAFE_SYSTEM_PACKAGES.contains(lowPkg) || lowPkg.startsWith("com.android.launcher")) {
            return new Decision(false, "none", "系统界面或本应用无需隐身");
        }

        // (a) 用户在隐私黑名单（ConfigManager.getPrivacyBlacklistSet）中显式勾选的 App
        if (customProtectedSet != null && !customProtectedSet.isEmpty()) {
            for (String item : customProtectedSet) {
                if (item == null) continue;
                String clean = item.trim().toLowerCase(Locale.ROOT);
                if (clean.isEmpty()) continue;
                if (clean.endsWith(".*")) {
                    String prefix = clean.substring(0, clean.length() - 1);
                    if (lowPkg.startsWith(prefix)) {
                        return new Decision(true, "custom", "命中用户隐私黑名单前缀");
                    }
                } else if (clean.equals(lowPkg) || (!lowLabel.isEmpty() && clean.equals(lowLabel))) {
                    return new Decision(true, "custom", "命中用户隐私黑名单");
                }
            }
        }

        // (b) 常见游戏包特征或系统声明的游戏应用（CATEGORY_GAME / FLAG_IS_GAME）
        if (isLikelyGamePackage(lowPkg)) {
            return new Decision(true, "game", "检测到常见游戏应用");
        }
        if (autoStealthSystemGames && (appCategory == CATEGORY_GAME_COMPAT || isGameFlag)) {
            return new Decision(true, "game", "检测到系统游戏分类应用");
        }

        // (c) 真正的密码输入框或付款确认弹窗
        String cleanCtrl = controlOrDialogText != null ? controlOrDialogText.trim() : "";
        if (isPasswordField
                || ShellMindAccessibilityService.isPaymentConfirmText(cleanCtrl)
                || "payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(isPasswordField, cleanCtrl))) {
            return new Decision(true, "sensitive_control", "检测到密码输入框或付款确认弹窗");
        }

        return new Decision(false, "none", "");
    }

    public static Set<String> parseCustomProtectedSet(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new HashSet<>();
        for (String part : csv.split("[,;\\n]+")) {
            String t = part != null ? part.trim() : "";
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    public static void syncManualStealthOverride(boolean manualActive) {
        GLOBAL_STATE.setManualStealthLocked(manualActive);
    }

    public static boolean isAutoStealthCurrentlyActive() {
        return GLOBAL_STATE.isAutoStealthActive();
    }

    public static String getLastProtectedPackage() {
        return GLOBAL_STATE.getLastProtectedPackage();
    }

    /**
     * 前台应用切换回调：结合系统包信息与用户开关执行确定性自动隐身退守与按需恢复。
     */
    public static Transition onForegroundAppObserved(Context ctx, String packageName) {
        if (ctx == null || packageName == null || packageName.trim().isEmpty()) {
            return new Transition("noop", new Decision(false, "none", ""));
        }
        Context app = ctx.getApplicationContext();
        String pkg = packageName.trim();
        if ("io.github.shellmind".equals(pkg)) {
            return new Transition("noop", new Decision(false, "none", ""));
        }

        boolean guardEnabled = ConfigManager.isAutoStealthEnabled(app);
        boolean autoStealthGames = ConfigManager.isAutoStealthGamesEnabled(app);
        int category = CATEGORY_UNDEFINED_COMPAT;
        boolean isGameFlag = false;
        String label = "";
        try {
            PackageManager pm = app.getPackageManager();
            if (pm != null) {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                if (ai != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        category = ai.category;
                    }
                    @SuppressWarnings("deprecation")
                    boolean gf = (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                    isGameFlag = gf;
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) label = cs.toString().trim();
                }
            }
        } catch (Throwable ignored) {}

        Set<String> customSet = ConfigManager.getPrivacyBlacklistSet(app);
        Decision decision = evaluateForAutoStealth(
                pkg, category, isGameFlag, label, customSet, autoStealthGames, false, "");
        Transition tr = GLOBAL_STATE.onForegroundEvaluated(guardEnabled, pkg, decision);

        if ("enter_auto_stealth".equals(tr.action)) {
            suspendNonEssentialAssistQuietly(app, pkg, decision);
        } else if ("exit_auto_stealth".equals(tr.action)) {
            resumeAfterAutoStealthQuietly(app, pkg);
        }
        return tr;
    }

    private static void suspendNonEssentialAssistQuietly(Context app, String pkg, Decision decision) {
        try {
            // 仅允许在显式隐私黑名单 (custom)、识别到的游戏应用 (game) 或真正密码/付款确认控件 (sensitive_control) 时触发自动退守
            if (decision == null || !decision.shouldStealth
                    || (!"custom".equals(decision.category)
                        && !"game".equals(decision.category)
                        && !"sensitive_control".equals(decision.category))) {
                return;
            }
            SelfAdbReviver.cancelActiveAutoResume("auto_stealth_" + decision.category);
            savePreStealthSnapshot(app);
            PrivilegeSeedManager.forceDisableOwnAccessibility(app);
            PrivilegeExecutor.releaseBgDisplay();
            boolean hasPriv = PrivilegeSeedManager.hasWriteSecureSettings(app)
                    || PrivilegeExecutor.detectBestMode() == PrivilegeExecutor.Mode.SHIZUKU
                    || PrivilegeExecutor.detectBestMode() == PrivilegeExecutor.Mode.ROOT;
            // 命中隐私黑名单或游戏应用且用户开启了同步断无线调试时关闭 adb_wifi_enabled
            boolean shouldCutWifiAdb = ("custom".equals(decision.category) || "game".equals(decision.category))
                    && ConfigManager.isAutoStealthDisableWifiAdb(app);
            if (shouldCutWifiAdb) {
                PrivilegeSeedManager.putGlobal(app, "adb_wifi_enabled", "0");
                if (hasPriv && !PrivilegeSeedManager.isUsbPlugged(app)) {
                    PrivilegeSeedManager.putGlobal(app, "adb_enabled", "0");
                }
            }
            SelfDiagnostics.log("AUTO_STEALTH",
                    "2级自动隐身触发: pkg=" + pkg + " cat=" + decision.category
                            + " disableWifiAdb=" + shouldCutWifiAdb
                            + " reason=" + decision.reason);
        } catch (Throwable ignored) {}
    }

    private static void resumeAfterAutoStealthQuietly(Context app, String nextPkg) {
        try {
            if (!ConfigManager.isCleanShieldStealthActive(app)) {
                restoreFromPreStealthSnapshot(app, false);
                if (ConfigManager.isPartEnabled(app, "exo-remote")) {
                    MobileCompanionServer.ensureStarted(app);
                }
            }
            SelfDiagnostics.log("AUTO_STEALTH",
                    "已离开受保护敏感场景，已按原样恢复待命: nextPkg=" + nextPkg);
        } catch (Throwable ignored) {}
    }
}
