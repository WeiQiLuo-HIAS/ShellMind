package io.github.shellmind;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 分级主动自更新编排器 (SelfUpdateOrchestrator)：
 * 1. 收到已配对电脑发来的新版更新通知（或轮询发现新版）后，在后台通过原配对 E2EE 加密通道
 *    静默预下载新版 APK 到应用私有 cache（支持 256KB 断点续传与弱网重试），并严格校验 SHA-256、
 *    同包名同证书签名与版本码递增（任何一项不通过立刻删除文件，绝不安装）；
 * 2. 提供清晰的分级能力探测与双模式执行路径：
 *    - 模式 1（默认零折腾）：预下载校验完成后立刻回调应用内呈现醒目悬浮/顶栏条
 *      「ShellMind 新版 vX.Y.Z 已下载好 · 一键安装」，点一下直呼系统安装器；
 *    - 模式 2（用户显式开启「允许可信电脑自动更新」开关后）：依次探测免 Root Shizuku /
 *      PackageInstaller 通道；若无且已授予 ShellMind 无障碍权限，经
 *      {@link ShellMindAccessibilityService} 严格受控的限时 30 秒安装会话（仅针对
 *      {@code io.github.shellmind} 本身、确认 SHA-256 与已配对电脑来源、完成后自动退出监控），
 *      自动点击系统安装器确认按钮实现电脑发包 -> 手机自动升级上线。
 */
public final class SelfUpdateOrchestrator {

    public static final String PREF_ALLOW_TRUSTED_PC_AUTO_UPDATE = "self_update_allow_trusted_pc_auto_install";
    public static final long CONTROLLED_A11Y_TIMEOUT_MS = ShellMindAccessibilityService.MAX_SELF_UPDATE_ASSIST_TIMEOUT_MS;
    private static final long AUTO_POLL_COOLDOWN_MS = 3L * 60_000L;

    public enum InstallChannel {
        /** 模式 1 默认展示应用内一键安装条，等用户轻点触发 */
        IN_APP_BANNER_PROMPT,
        /** 本地高权限服务 / Shizuku 脱离子进程静默覆盖并重启新版 */
        SHIZUKU_SILENT_TRACK_A,
        /** Android 12+ PackageInstaller 免确认会话 */
        PACKAGE_INSTALLER_SESSION,
        /** 受控 30 秒无障碍辅助点击系统安装器（仅针对 io.github.shellmind） */
        A11Y_CONTROLLED_ASSIST,
        /** 标准系统安装器手动一次确认 */
        SYSTEM_INSTALLER_MANUAL
    }

    public static final class CapabilityProbe {
        public final boolean autoUpdateEnabled;
        public final boolean shizukuReady;
        public final boolean packageInstallerSilentReady;
        public final boolean accessibilityReady;
        public final InstallChannel recommendedChannel;
        public final String summary;

        public CapabilityProbe(
                boolean autoUpdateEnabled,
                boolean shizukuReady,
                boolean packageInstallerSilentReady,
                boolean accessibilityReady,
                InstallChannel recommendedChannel,
                String summary
        ) {
            this.autoUpdateEnabled = autoUpdateEnabled;
            this.shizukuReady = shizukuReady;
            this.packageInstallerSilentReady = packageInstallerSilentReady;
            this.accessibilityReady = accessibilityReady;
            this.recommendedChannel = recommendedChannel != null
                    ? recommendedChannel : InstallChannel.IN_APP_BANNER_PROMPT;
            this.summary = summary != null ? summary : "";
        }
    }

    public static final class ReadyUpdateSnapshot {
        public final String versionName;
        public final int versionCode;
        public final long sizeBytes;
        public final String sha256;
        public final String notes;
        public final String hostId;
        public final String hostName;
        public final File verifiedApkFile;
        public final long readyAtMs;

        public ReadyUpdateSnapshot(
                String versionName,
                int versionCode,
                long sizeBytes,
                String sha256,
                String notes,
                String hostId,
                String hostName,
                File verifiedApkFile,
                long readyAtMs
        ) {
            this.versionName = versionName != null ? versionName.trim() : "";
            this.versionCode = versionCode;
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.sha256 = sha256 != null ? sha256.trim().toLowerCase(Locale.ROOT) : "";
            this.notes = notes != null ? notes.trim() : "";
            this.hostId = hostId != null ? hostId.trim() : "";
            this.hostName = hostName != null ? hostName.trim() : "";
            this.verifiedApkFile = verifiedApkFile;
            this.readyAtMs = readyAtMs > 0L ? readyAtMs : System.currentTimeMillis();
        }

        public boolean isStillValid() {
            return verifiedApkFile != null
                    && verifiedApkFile.isFile()
                    && verifiedApkFile.length() == sizeBytes
                    && versionCode > BuildConfig.VERSION_CODE
                    && sha256.matches("^[0-9a-f]{64}$");
        }

        public String bannerTitle() {
            return "ShellMind 新版 v" + versionName + " 已下载好 · 一键安装";
        }
    }

    public interface BannerListener {
        void onReadyUpdateChanged(ReadyUpdateSnapshot snapshot);
    }

    public interface StatusCallback {
        void onStatus(String stage, String message);
    }

    private static final AtomicBoolean preDownloadInFlight = new AtomicBoolean(false);
    private static volatile ReadyUpdateSnapshot readySnapshot = null;
    private static final CopyOnWriteArrayList<BannerListener> bannerListeners = new CopyOnWriteArrayList<>();
    private static volatile BannerListener legacyBannerListener = null;
    private static volatile long lastAutoPollMs = 0L;
    private static volatile String lastAutoInstallAttemptedSha = "";

    private SelfUpdateOrchestrator() {}

    // ==================== 用户开关与能力探测 ====================

    public static boolean isTrustedPcAutoUpdateEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        return sp != null && sp.getBoolean(PREF_ALLOW_TRUSTED_PC_AUTO_UPDATE, false);
    }

    public static void setTrustedPcAutoUpdateEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean(PREF_ALLOW_TRUSTED_PC_AUTO_UPDATE, enabled).apply();
        }
    }

    /**
     * 兼容旧版单槽位接口：替换旧的单槽位监听者，不覆盖也不清除通过 {@link #addBannerListener(BannerListener)} 注册的其他页面监听者。
     */
    public static void setBannerListener(BannerListener listener) {
        BannerListener prev = legacyBannerListener;
        if (prev != null && prev != listener) {
            bannerListeners.remove(prev);
        }
        legacyBannerListener = listener;
        if (listener != null) {
            addBannerListener(listener);
        }
    }

    /** 注册线程安全横幅监听者（支持首页、聊天详情页、关于弹窗等多页面同时接收新版就绪广播）。 */
    public static void addBannerListener(BannerListener listener) {
        if (listener == null) return;
        bannerListeners.addIfAbsent(listener);
        ReadyUpdateSnapshot cur = getReadyUpdate();
        if (cur != null) {
            runOnMain(() -> {
                try { listener.onReadyUpdateChanged(cur); } catch (Throwable ignored) {}
            });
        }
    }

    /** 移除横幅监听者，页面销毁或 detach 时调用以防泄漏。 */
    public static void removeBannerListener(BannerListener listener) {
        if (listener == null) return;
        bannerListeners.remove(listener);
        if (legacyBannerListener == listener) {
            legacyBannerListener = null;
        }
    }

    static void publishReadyUpdateForTest(ReadyUpdateSnapshot snapshot) {
        readySnapshot = snapshot;
        notifyBannerListeners(snapshot);
    }

    static void resetForTest() {
        bannerListeners.clear();
        legacyBannerListener = null;
        readySnapshot = null;
        lastAutoPollMs = 0L;
        lastAutoInstallAttemptedSha = "";
        preDownloadInFlight.set(false);
    }

    public static ReadyUpdateSnapshot getReadyUpdate() {
        ReadyUpdateSnapshot snap = readySnapshot;
        if (snap == null) return null;
        if (!snap.isStillValid()) {
            readySnapshot = null;
            return null;
        }
        return snap;
    }

    public static void clearReadyUpdate() {
        readySnapshot = null;
        notifyBannerListeners(null);
    }

    /** 纯算法分级能力决策（纯 JVM 可单测）。 */
    public static CapabilityProbe decideCapability(
            boolean autoUpdateEnabled,
            boolean shizukuReady,
            int sdkInt,
            boolean hasUpdateWithoutUserActionPermission,
            boolean installReceiverRegistered,
            boolean accessibilityReady
    ) {
        boolean pkgSessionSilent = sdkInt >= 31 && hasUpdateWithoutUserActionPermission && installReceiverRegistered;
        if (!autoUpdateEnabled) {
            return new CapabilityProbe(
                    false, shizukuReady, pkgSessionSilent, accessibilityReady,
                    InstallChannel.IN_APP_BANNER_PROMPT,
                    "默认模式：新版后台校验下载完成后，在应用内顶部提示一键安装。"
            );
        }
        if (shizukuReady) {
            return new CapabilityProbe(
                    true, true, pkgSessionSilent, accessibilityReady,
                    InstallChannel.SHIZUKU_SILENT_TRACK_A,
                    "自动更新已就绪：将经本地高权限通道静默覆盖升级并自动重开新版。"
            );
        }
        if (pkgSessionSilent) {
            return new CapabilityProbe(
                    true, false, true, accessibilityReady,
                    InstallChannel.PACKAGE_INSTALLER_SESSION,
                    "自动更新已就绪：将经 Android 12+ 系统安装会话无感覆盖升级。"
            );
        }
        if (accessibilityReady) {
            return new CapabilityProbe(
                    true, false, false, true,
                    InstallChannel.A11Y_CONTROLLED_ASSIST,
                    "自动更新已就绪：拉起系统安装器后由限时 30 秒受控无障碍辅助自动确认安装 ShellMind。"
            );
        }
        return new CapabilityProbe(
                true, false, false, false,
                InstallChannel.SYSTEM_INSTALLER_MANUAL,
                "已开启自动更新，但当前无 Shizuku 或无障碍权限，下载后将提示一键打开系统安装器。"
        );
    }

    public static CapabilityProbe probeLiveCapability(Context ctx) {
        boolean autoEnabled = isTrustedPcAutoUpdateEnabled(ctx);
        boolean shizukuReady = ShizukuCompatHub.isHubAlive() || PrivilegeExecutor.isShizukuGranted();
        boolean hasSilentPerm = PairedSilentInstaller.hasUpdateWithoutUserActionPermission(ctx);
        boolean receiverOk = PairedSilentInstaller.isInstallStatusReceiverRegistered(ctx);
        boolean a11yReady = ShellMindAccessibilityService.getActiveInstance() != null;
        return decideCapability(autoEnabled, shizukuReady, Build.VERSION.SDK_INT,
                hasSilentPerm, receiverOk, a11yReady);
    }

    // ==================== 电脑通知触发 & 后台预下载与强制 SHA-256 校验 ====================

    /**
     * 供 {@link RemoteRelayCommandPoller} 或实时流收到电脑推送更新事件（如 {@code app_update_available} / {@code self_update}）时调用。
     */
    public static void onDesktopUpdateNotification(Context ctx, JSONObject payload) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) {
            return;
        }
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        if (!PairedUpdate.hasEncryptedUpdateChannel(activeHost)) {
            return;
        }
        preDownloadAndOrchestrateAsync(app, activeHost, payload, null);
    }

    /**
     * 供主界面或连接恢复后主动轮询检查电脑是否有新版并自动后台预下载。
     */
    public static void pollAndPreDownloadIfPaired(Context ctx, boolean force) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && (now - lastAutoPollMs) < AUTO_POLL_COOLDOWN_MS) {
            return;
        }
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        if (!PairedUpdate.hasEncryptedUpdateChannel(activeHost)) {
            return;
        }
        lastAutoPollMs = now;
        preDownloadAndOrchestrateAsync(app, activeHost, null, null);
    }

    public static void preDownloadAndOrchestrateAsync(
            Context ctx,
            ExoHostProfileStore.HostProfile expectedHost,
            JSONObject optionalPushPayload,
            StatusCallback statusCallback
    ) {
        if (ctx == null || !PairedUpdate.hasEncryptedUpdateChannel(expectedHost)) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!preDownloadInFlight.compareAndSet(false, true)) {
            return;
        }
        AppExecutors.runIo(() -> {
            try {
                emitStatus(statusCallback, "checking", "正在通过已配对加密通道核对新版安装包…");
                ExoHostProfileStore.HostProfile freshHost =
                        ExoHostProfileStore.resolveFreshSamePairHost(app, expectedHost);
                if (freshHost == null || !PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
                    emitStatus(statusCallback, "aborted", "已配对电脑通道不可用，已取消后台预下载");
                    return;
                }

                // 始终通过原配对电脑 E2EE 通道拉取权威清单（即使收到了推送事件，也要以加密核对清单为准）
                ExoRemoteClient.EngineJsonResponse checkResp = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        app, freshHost, "POST", PairedUpdate.PATH,
                        new JSONObject().put("action", "check"), 18_000, true);
                if (checkResp == null || !checkResp.ok || !checkResp.encrypted
                        || checkResp.data == null || !Boolean.TRUE.equals(checkResp.data.opt("ok"))) {
                    emitStatus(statusCallback, "no_update", "电脑端暂未发布新版本");
                    return;
                }

                PairedUpdate.Manifest manifest = new PairedUpdate.Manifest(checkResp.data);
                if (!manifest.newer()) {
                    emitStatus(statusCallback, "up_to_date", "当前已是最新版本 v" + BuildConfig.VERSION_NAME);
                    return;
                }

                // 若推送通知带了预期 sha256，校验与电脑端加密清单一致，防止不一致包被误装
                if (optionalPushPayload != null) {
                    String pushedSha = optionalPushPayload.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
                    if (!pushedSha.isEmpty() && !pushedSha.equalsIgnoreCase(manifest.digest)) {
                        emitStatus(statusCallback, "mismatch", "推送校验值与电脑清单不一致，已中止下载");
                        return;
                    }
                }

                File updateDir = UpdateApkProvider.getUpdateDir(app);
                if (updateDir == null || !updateDir.isDirectory()) {
                    emitStatus(statusCallback, "error", "无法创建应用私有更新缓存目录");
                    return;
                }

                // 若同 SHA-256 的合法文件已在私有缓存中通过校验，直接复用免重复下载
                ReadyUpdateSnapshot existing = getReadyUpdate();
                File apkFile;
                if (existing != null && manifest.digest.equalsIgnoreCase(existing.sha256)
                        && freshHost.hostId.equals(existing.hostId)) {
                    apkFile = existing.verifiedApkFile;
                } else {
                    emitStatus(statusCallback, "downloading", "正在后台预下载 ShellMind v" + manifest.name + "…");
                    final ExoHostProfileStore.HostProfile dlHost = freshHost;
                    PairedUpdate.Transport e2eeTransport = reqBody -> {
                        ExoHostProfileStore.HostProfile verifiedNow =
                                ExoHostProfileStore.resolveFreshSamePairHost(app, dlHost);
                        if (verifiedNow == null || !PairedUpdate.hasEncryptedUpdateChannel(verifiedNow)) {
                            throw new IllegalStateException("原电脑或配对已变化，已停止下载。");
                        }
                        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                                app, verifiedNow, "POST", PairedUpdate.PATH, reqBody, 35_000, true);
                        if (r == null || !r.ok || !r.encrypted || r.data == null || !Boolean.TRUE.equals(r.data.opt("ok"))) {
                            throw new IllegalStateException("分段拉取失败，稍后自动续传");
                        }
                        return r.data;
                    };
                    apkFile = PairedUpdate.downloadWithRetry(
                            updateDir,
                            manifest,
                            e2eeTransport,
                            doneBytes -> {
                                if (manifest.size > 0) {
                                    int pct = (int) Math.min(100L, doneBytes * 100L / manifest.size);
                                    if (pct % 25 == 0) {
                                        emitStatus(statusCallback, "downloading",
                                                "后台预下载 v" + manifest.name + " · " + pct + "%");
                                    }
                                }
                            },
                            PairedUpdate.DEFAULT_CHUNK_RETRIES,
                            PairedUpdate.DEFAULT_RETRY_BACKOFF_MS
                    );
                }

                // 强制双层完整性硬校验：SHA-256 逐字节比对 + 同包名同证书签名 + 版本码递增
                AppSelfUpdater.DownloadVerifyResult shaCheck =
                        AppSelfUpdater.verifyAndFinalizeApk(apkFile, manifest.digest);
                if (!shaCheck.ok) {
                    emitStatus(statusCallback, "verify_failed", shaCheck.message);
                    return;
                }
                try {
                    PairedUpdate.verify(app, manifest, apkFile);
                } catch (Throwable verifyErr) {
                    try {
                        //noinspection ResultOfMethodCallIgnored
                        apkFile.delete();
                    } catch (Throwable ignored) {}
                    emitStatus(statusCallback, "verify_failed",
                            verifyErr.getMessage() != null ? verifyErr.getMessage() : "签名或版本复核失败，已删除文件");
                    return;
                }

                ReadyUpdateSnapshot snapshot = new ReadyUpdateSnapshot(
                        manifest.name,
                        manifest.code,
                        manifest.size,
                        manifest.digest,
                        manifest.notes,
                        freshHost.hostId,
                        freshHost.displayName(),
                        apkFile,
                        System.currentTimeMillis()
                );
                readySnapshot = snapshot;
                notifyBannerListeners(snapshot);
                emitStatus(statusCallback, "ready", snapshot.bannerTitle());

                // 分级路由：模式 2（用户显式开启「允许可信电脑自动更新」）且同版本未自动尝试过 -> 触发自动静默/受控安装
                CapabilityProbe cap = probeLiveCapability(app);
                if (cap.autoUpdateEnabled && !manifest.digest.equals(lastAutoInstallAttemptedSha)) {
                    lastAutoInstallAttemptedSha = manifest.digest;
                    executeMode2AutoInstallInBackground(app, freshHost, snapshot, cap, statusCallback);
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("SelfUpdate", "preDownloadAndOrchestrate", err);
                emitStatus(statusCallback, "error",
                        err.getMessage() != null ? err.getMessage() : "后台检查或预下载更新失败");
            } finally {
                preDownloadInFlight.set(false);
            }
        });
    }

    private static void executeMode2AutoInstallInBackground(
            Context app,
            ExoHostProfileStore.HostProfile verifiedHost,
            ReadyUpdateSnapshot snapshot,
            CapabilityProbe cap,
            StatusCallback statusCallback
    ) {
        // 再次确认原配对电脑未切换、文件未被改动
        ExoHostProfileStore.HostProfile curHost = ExoHostProfileStore.resolveFreshSamePairHost(app, verifiedHost);
        if (curHost == null || !snapshot.isStillValid()) {
            return;
        }
        AppSelfUpdater.DownloadVerifyResult recheck =
                AppSelfUpdater.verifyAndFinalizeApk(snapshot.verifiedApkFile, snapshot.sha256);
        if (!recheck.ok) {
            clearReadyUpdate();
            emitStatus(statusCallback, "verify_failed", recheck.message);
            return;
        }

        // 1) 优先免 Root 高权限静默通道（Shizuku / sm_shz_hub）
        if (cap.recommendedChannel == InstallChannel.SHIZUKU_SILENT_TRACK_A) {
            emitStatus(statusCallback, "installing", "正在通过免 Root 高权限通道静默升级 v" + snapshot.versionName + "…");
            PairedSilentInstaller.SilentOutcome outcome =
                    PairedSilentInstaller.executeSilentTrackA(app, snapshot.verifiedApkFile, snapshot.sha256);
            if (!outcome.fallbackToTrackB) {
                emitStatus(statusCallback, "installed", outcome.userMessage);
                return;
            }
            // ROM 拦截高权限静默时，若已开启无障碍权限则无缝续接严格受控无障碍安装
            if (ShellMindAccessibilityService.getActiveInstance() == null) {
                emitStatus(statusCallback, "ready", "高权限静默受限，请在顶栏点击「一键安装」完成更新");
                return;
            }
        }

        // 2) 若具备无障碍权限，走严格受控的限时 30 秒系统安装器辅助通道
        if (ShellMindAccessibilityService.getActiveInstance() != null) {
            boolean armed = ShellMindAccessibilityService.armSelfUpdateInstallAssist(
                    snapshot.sha256,
                    snapshot.hostId,
                    CONTROLLED_A11Y_TIMEOUT_MS,
                    new ShellMindAccessibilityService.SelfUpdateAssistCallback() {
                        @Override
                        public void onAssistStep(String stage, String detail) {
                            emitStatus(statusCallback, "installing", detail);
                        }

                        @Override
                        public void onAssistEnded(boolean completed, String reason) {
                            emitStatus(statusCallback, completed ? "installed" : "ready",
                                    completed ? "受控自更新已完成并退出监控" : ("受控安装辅助已退出：" + reason));
                        }
                    }
            );
            if (armed) {
                emitStatus(statusCallback, "installing",
                        "已开启 30 秒受控自更新会话，正在拉起系统安装器升级 v" + snapshot.versionName + "…");
                AppSelfUpdater.InstallLaunchResult launch =
                        AppSelfUpdater.launchSystemInstaller(app, snapshot.verifiedApkFile);
                if (!launch.launched) {
                    ShellMindAccessibilityService.disarmSelfUpdateInstallAssist("launch_failed");
                    emitStatus(statusCallback, "ready", launch.message);
                }
                return;
            }
        }

        // 3) 无自动安装条件时，安稳保留顶栏一键安装条
        emitStatus(statusCallback, "ready", snapshot.bannerTitle());
    }

    // ==================== 模式 1 醒目一键安装顶栏条 & 用户点击直装 ====================

    /**
     * 用户点击顶栏条「一键安装」触发安装：
     * 安装前再次复核 SHA-256；优先使用可用免确认通道（Shizuku / PackageInstaller），否则直呼系统安装器。
     */
    public static void triggerInstallNow(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        final Context app = activity.getApplicationContext();
        final ReadyUpdateSnapshot snap = getReadyUpdate();
        if (snap == null || !snap.isStillValid()) {
            Toast.makeText(activity, "更新包尚未就绪，正在重新检查…", Toast.LENGTH_SHORT).show();
            pollAndPreDownloadIfPaired(app, true);
            return;
        }
        AppExecutors.runIo(() -> {
            AppSelfUpdater.DownloadVerifyResult check =
                    AppSelfUpdater.verifyAndFinalizeApk(snap.verifiedApkFile, snap.sha256);
            if (!check.ok) {
                clearReadyUpdate();
                runOnMain(() -> Toast.makeText(app, check.message, Toast.LENGTH_LONG).show());
                return;
            }
            CapabilityProbe cap = probeLiveCapability(app);
            if (cap.shizukuReady) {
                runOnMain(() -> Toast.makeText(app, "正在静默覆盖更新至 v" + snap.versionName + "…", Toast.LENGTH_SHORT).show());
                PairedSilentInstaller.SilentOutcome out =
                        PairedSilentInstaller.executeSilentTrackA(app, snap.verifiedApkFile, snap.sha256);
                if (!out.fallbackToTrackB) {
                    return;
                }
            }
            runOnMain(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (cap.packageInstallerSilentReady && Build.VERSION.SDK_INT >= 31) {
                    String nonce = PairedSilentInstaller.launchPackageInstallerSession(
                            activity,
                            snap.verifiedApkFile,
                            outcome -> runOnMain(() -> {
                                if (outcome.pendingUserAction && outcome.confirmIntent != null) {
                                    try {
                                        activity.startActivity(outcome.confirmIntent);
                                        return;
                                    } catch (Throwable ignored) {}
                                }
                                if (outcome.needsFallback) {
                                    launchStandardInstallerWithToast(activity, snap);
                                } else if (!outcome.userMessage.isEmpty()) {
                                    Toast.makeText(app, outcome.userMessage, Toast.LENGTH_LONG).show();
                                }
                            }));
                    if (nonce != null) {
                        Toast.makeText(app, "正在准备无损覆盖安装 v" + snap.versionName + "…", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                if (cap.autoUpdateEnabled && ShellMindAccessibilityService.getActiveInstance() != null) {
                    ShellMindAccessibilityService.armSelfUpdateInstallAssist(
                            snap.sha256, snap.hostId, CONTROLLED_A11Y_TIMEOUT_MS, null);
                }
                launchStandardInstallerWithToast(activity, snap);
            });
        });
    }

    private static void launchStandardInstallerWithToast(Activity activity, ReadyUpdateSnapshot snap) {
        AppSelfUpdater.InstallLaunchResult res =
                AppSelfUpdater.launchSystemInstaller(activity, snap.verifiedApkFile);
        if (!res.message.isEmpty()) {
            Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 在宿主容器（如 MainActivity 的顶栏条位）渲染醒目但克制的「ShellMind 新版 vX.Y.Z 已下载好 · 一键安装」悬浮/顶栏条。
     * 若无已校验就绪的新版本，自动隐藏宿主容器不占像素。
     */
    public static void renderReadyUpdateBanner(
            Activity activity,
            LinearLayout hostContainer,
            ThemeManager providedTheme
    ) {
        if (activity == null || hostContainer == null) return;
        ReadyUpdateSnapshot snap = getReadyUpdate();
        hostContainer.removeAllViews();
        if (snap == null) {
            hostContainer.setVisibility(View.GONE);
            return;
        }
        ThemeManager theme = providedTheme != null ? providedTheme : ThemeManager.load(activity);
        int bgColor = ThemeManager.parseColorSafe(theme.accentSoftHex(), theme.isDark ? 0xFF1C352E : 0xFFE5F3EE);
        int borderColor = ThemeManager.parseColorSafe(theme.accent, 0xFF1B7A62);
        int textColor = ThemeManager.parseColorSafe(theme.accentTextHex(), theme.isDark ? 0xFF7AD4BC : 0xFF165B4A);
        int btnBg = ThemeManager.parseColorSafe(theme.primaryBtnBg, 0xFF1B7A62);
        int btnFg = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBaselineAligned(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(bgColor);
        barBg.setStroke(Math.max(1, dp(activity, 1)), borderColor);
        barBg.setCornerRadius(dp(activity, 12));
        bar.setBackground(barBg);

        TextView tvLabel = new TextView(activity);
        tvLabel.setText(snap.bannerTitle());
        tvLabel.setTextColor(textColor);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        tvLabel.setTypeface(null, Typeface.BOLD);
        tvLabel.setSingleLine(true);
        tvLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lblLp.setMarginEnd(dp(activity, 8));
        bar.addView(tvLabel, lblLp);

        TextView btnInstall = new TextView(activity);
        btnInstall.setText("一键安装");
        btnInstall.setTextColor(btnFg);
        btnInstall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnInstall.setTypeface(null, Typeface.BOLD);
        btnInstall.setSingleLine(true);
        btnInstall.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(btnBg);
        ibg.setCornerRadius(dp(activity, 999));
        btnInstall.setBackground(ibg);
        btnInstall.setOnClickListener(v -> triggerInstallNow(activity));
        bar.addView(btnInstall, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar.setOnClickListener(v -> triggerInstallNow(activity));
        hostContainer.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hostContainer.setVisibility(View.VISIBLE);
    }

    private static void notifyBannerListeners(ReadyUpdateSnapshot snapshot) {
        if (bannerListeners.isEmpty()) return;
        runOnMain(() -> {
            for (BannerListener l : bannerListeners) {
                if (l == null) continue;
                try {
                    l.onReadyUpdateChanged(snapshot);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void emitStatus(StatusCallback cb, String stage, String msg) {
        if (cb == null) return;
        try {
            cb.onStatus(stage, msg);
        } catch (Throwable ignored) {}
    }

    private static void runOnMain(Runnable task) {
        if (task == null) return;
        Looper main = Looper.getMainLooper();
        if (main == null) {
            // 纯 JVM 单元测试环境下无 Android 主线程 Looper，直接同步回调
            task.run();
            return;
        }
        if (Looper.myLooper() == main) task.run();
        else new Handler(main).post(task);
    }

    private static int dp(Context ctx, int value) {
        if (ctx == null || ctx.getResources() == null || ctx.getResources().getDisplayMetrics() == null) {
            return value;
        }
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
