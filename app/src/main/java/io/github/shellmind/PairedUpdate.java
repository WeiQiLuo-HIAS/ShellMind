package io.github.shellmind;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * 仅经原配对电脑端到端加密通道（公网 5G 优先，室内 Wi-Fi/热点/USB 公网波动时平滑回退同密钥加密通道）
 * 分片下载更新包（支持 256KB 断点续传与弱网自动重试）并强制通过三重硬校验（SHA-256、同包名同证书签名、版本码递增）。
 * 安装阶段走双轨覆盖策略：轨道 A（本地高权限服务在线时下载校验通过后自动独立进程静默覆盖并重启新版与服务）；
 * 轨道 B（服务离线或系统限制时平滑降级为 Android 12+ PackageInstaller 会话或标准系统安装页一次确认），保留全部数据与配对。
 */
final class PairedUpdate {
    static final String PATH = "/api/exoskeleton/mobile/update";
    static final int BLOCK = 262144;
    static final long LIMIT = 256L * 1024 * 1024;
    static final int DEFAULT_CHUNK_RETRIES = 2;
    static final long DEFAULT_RETRY_BACKOFF_MS = 600L;
    static final long SILENT_CHECK_COOLDOWN_MS = 10L * 60_000L;

    private static final Map<String, Long> LAST_SILENT_CHECK_MS = new ConcurrentHashMap<>();
    private static final AtomicBoolean silentCheckInFlight = new AtomicBoolean();
    private static volatile Manifest cachedAvailableManifest;
    private static volatile String cachedAvailablePair = "";
    static final class Manifest {
        final String name, digest, notes;
        final int code;
        final long size;
        Manifest(JSONObject data) { this(data,false); }
        private Manifest(JSONObject data,boolean card) {
            if(data==null || (card ? data.length()!=5 : !Boolean.TRUE.equals(data.opt("ok")))
                    || !BuildConfig.APPLICATION_ID.equals(data.opt("packageName"))
                    || !(data.opt("versionName") instanceof String) || !(data.opt("sha256") instanceof String)
                    || !integer(data.opt("versionCode")) || !integer(data.opt("size")))throw invalid();
            name=data.optString("versionName");
            digest=data.optString("sha256");
            notes=card ? "" : data.optString("notes","");
            long n=data.optLong("versionCode");
            size=data.optLong("size");
            if(!name.matches("[0-9][A-Za-z0-9.+_-]{0,62}") || !digest.matches("[a-f0-9]{64}")
                    || n<36 || n>2100000000L || size<1 || size>LIMIT)throw invalid();
            code=(int)n;
        }
        private static boolean integer(Object v) {return v instanceof Integer || v instanceof Long;}
        private static IllegalStateException invalid() {
            return new IllegalStateException("电脑提供的版本信息不完整或与本应用不匹配。");
        }
        static Manifest fromCard(JSONObject data){return new Manifest(data,true);}
        JSONObject card() throws Exception {
            return new JSONObject().put("packageName",BuildConfig.APPLICATION_ID).put("versionCode",code)
                    .put("versionName",name).put("size",size).put("sha256",digest);
        }
        boolean same(Manifest other) {
            return other!=null && code==other.code && size==other.size && name.equals(other.name) && digest.equals(other.digest);
        }
        String identity() {return code+"|"+name+"|"+size+"|"+digest;}
        String summary() {
            return "ShellMind v"+name+" · "+String.format(Locale.ROOT,"%.1f MiB",size/1048576.0);
        }
        String installedLabel() {
            if(code==BuildConfig.VERSION_CODE && BuildConfig.VERSION_NAME.equals(name))return "当前已装 v"+BuildConfig.VERSION_NAME;
            return "当前已装 v"+BuildConfig.VERSION_NAME+"，这份汇报没有更新的版本。";
        }
        void requireCurrent(Manifest actual) {
            if(!same(actual))throw new IllegalStateException("电脑已更换安装包。未下载或安装其他版本，请查看最新汇报。");
        }
        boolean newer() {
            return code > BuildConfig.VERSION_CODE && AppSelfUpdater.compareSemanticVersions(name,BuildConfig.VERSION_NAME) >= 0;
        }
    }
    interface Transport { JSONObject call(JSONObject body) throws Exception; }
    static byte[] chunk(Manifest manifest, long offset, int length, JSONObject data) {
        String encoded = data.optString("dataB64","");
        if (!data.optBoolean("ok") || !manifest.digest.equalsIgnoreCase(data.optString("sha256"))
                || data.optLong("offset",-1) != offset || length <= 0 || length > BLOCK
                || offset < 0 || offset + length > manifest.size || encoded.length() > (BLOCK+2)/3*4) {
            throw new IllegalStateException("更新包或分段位置有变化，请重新检查更新。");
        }
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length != length) throw new IllegalStateException("分段内容不完整，可重新点下载续传。");
        return bytes;
    }
    static File download(File dir, Manifest manifest, Transport remote, LongConsumer progress) throws Exception {
        if (!manifest.newer()) throw new IllegalStateException("只能下载较新的版本。");
        return downloadInternal(dir, manifest, remote, progress, "", 0, 0L);
    }

    static File downloadWithRetry(
            File dir,
            Manifest manifest,
            Transport remote,
            LongConsumer progress,
            int maxChunkRetries,
            long retryBaseDelayMs
    ) throws Exception {
        if (!manifest.newer()) throw new IllegalStateException("只能下载较新的版本。");
        return downloadInternal(dir, manifest, remote, progress, "", Math.max(0, maxChunkRetries), Math.max(0L, retryBaseDelayMs));
    }

    static boolean isRetryableChunkError(Throwable error) {
        if (error == null) return false;
        if (error instanceof java.io.IOException) {
            String m = String.valueOf(error.getMessage());
            return !m.contains("ENOSPC");
        }
        String msg = error.getMessage();
        if (msg == null || msg.isEmpty()) return true;
        if (msg.contains("已暂停")
                || msg.contains("原电脑或配对已变化")
                || msg.contains("已换包")
                || msg.contains("暂无可用更新")
                || msg.contains("无法核实")
                || msg.contains("存储空间不足")
                || msg.contains("更新包或分段位置有变化")) {
            return false;
        }
        return true;
    }

    static byte[] fetchChunkWithRetry(
            Manifest manifest,
            long offset,
            int length,
            Transport remote,
            int maxRetries,
            long baseDelayMs
    ) throws Exception {
        JSONObject req = new JSONObject().put("action", "chunk").put("sha256", manifest.digest)
                .put("offset", offset).put("length", length);
        int tries = Math.max(0, maxRetries);
        Throwable lastErr = null;
        for (int attempt = 0; attempt <= tries; attempt++) {
            try {
                return chunk(manifest, offset, length, remote.call(req));
            } catch (Throwable err) {
                lastErr = err;
                if (attempt >= tries || !isRetryableChunkError(err)) {
                    if (err instanceof Exception) throw (Exception) err;
                    throw new IllegalStateException(err.getMessage(), err);
                }
                if (baseDelayMs > 0L) {
                    long delay = baseDelayMs * (attempt + 1);
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("已暂停。");
                    }
                }
            }
        }
        if (lastErr instanceof Exception) throw (Exception) lastErr;
        throw new IllegalStateException("分段下载失败，请稍后重试。");
    }

    private static File downloadInternal(
            File dir,
            Manifest manifest,
            Transport remote,
            LongConsumer progress,
            String computer,
            int maxChunkRetries,
            long retryBaseDelayMs
    ) throws Exception {
        if (dir == null || !dir.isDirectory()) throw new IllegalStateException("无法打开更新缓存，请检查手机存储空间。");
        if (!computer.isEmpty() && !computer.matches("[0-9a-f]{64}")) throw new IllegalStateException("无法核对原电脑。");
        String stem = "paired-" + (computer.isEmpty() ? "" : computer + "-") + manifest.digest;
        File saved = new File(dir, stem + ".apk");
        if (saved.isFile() && saved.length() == manifest.size
                && manifest.digest.equals(AppSelfUpdater.computeFileSha256Hex(saved))) return saved;
        if (saved.exists() && !saved.delete()) throw new IllegalStateException("请先清理本应用的更新缓存。");
        File temp = new File(dir, stem + ".part");
        try (RandomAccessFile out = new RandomAccessFile(temp, "rw")) {
            long offset = out.length();
            if (offset > manifest.size || (offset < manifest.size && offset % BLOCK != 0)) {
                offset = 0;
                out.setLength(0);
            }
            if (dir.getUsableSpace() < manifest.size - offset + 1024 * 1024)
                throw new IllegalStateException("手机存储空间不足，清理后可继续下载。");
            out.seek(offset);
            progress.accept(offset);
            while (offset < manifest.size) {
                int length = (int) Math.min(BLOCK, manifest.size - offset);
                byte[] part = fetchChunkWithRetry(manifest, offset, length, remote, maxChunkRetries, retryBaseDelayMs);
                out.write(part);
                offset += length;
                progress.accept(offset);
            }
            out.getFD().sync();
        } catch (java.io.IOException error) {
            if (dir.getUsableSpace() < BLOCK || String.valueOf(error.getMessage()).contains("ENOSPC"))
                throw new IllegalStateException("手机存储空间不足，清理后可继续下载。");
            throw error;
        }
        if (!AppSelfUpdater.verifyAndFinalizeApk(temp, manifest.digest).ok) {
            throw new IllegalStateException("安装包完整性校验未通过，已自动清理。");
        }
        if (!temp.renameTo(saved)) throw new IllegalStateException("无法保存已校验的更新包。");
        return saved;
    }

    static boolean hasEncryptedUpdateChannel(ExoHostProfileStore.HostProfile host) {
        return host != null && host.hasToken() && host.hasE2ee()
                && (host.hasRemoteEngine() || host.hasLan() || host.hasUsb());
    }

    static boolean shouldAutoTriggerSilentInstall(PairedSilentInstaller.RouteDecision decision) {
        return decision != null && decision.track == PairedSilentInstaller.Track.SILENT_HUB;
    }

    static Manifest getCachedAvailableUpdate(ExoHostProfileStore.HostProfile host) {
        if (host == null || cachedAvailableManifest == null) return null;
        String pair = DesktopReports.pair(host);
        if (pair.isEmpty() || !pair.equals(cachedAvailablePair)) return null;
        return cachedAvailableManifest.newer() ? cachedAvailableManifest : null;
    }

    static void clearCachedAvailableUpdate() {
        cachedAvailableManifest = null;
        cachedAvailablePair = "";
    }

    static boolean shouldRunSilentCheck(String pairKey, long nowMs, boolean force) {
        if (pairKey == null || pairKey.isEmpty()) return false;
        if (force) return true;
        Long last = LAST_SILENT_CHECK_MS.get(pairKey);
        return last == null || (nowMs - last) >= SILENT_CHECK_COOLDOWN_MS;
    }

    static void checkUpdateSilentlyIfNeeded(
            Context ctx,
            ExoHostProfileStore.HostProfile host,
            boolean force,
            Consumer<Manifest> onNewerFound
    ) {
        if (ctx == null || !hasEncryptedUpdateChannel(host)) return;
        Context app = ctx.getApplicationContext();
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) return;
        String pairKey = DesktopReports.pair(host);
        long now = System.currentTimeMillis();
        if (!shouldRunSilentCheck(pairKey, now, force)) return;
        if (!silentCheckInFlight.compareAndSet(false, true)) return;
        LAST_SILENT_CHECK_MS.put(pairKey, now);
        new Thread(() -> {
            try {
                ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(app);
                if (!host.samePair(active) || !hasEncryptedUpdateChannel(active)) return;
                ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        app, host, "POST", PATH, new JSONObject().put("action", "check"), 15_000, true);
                if (r == null || !r.ok || !r.encrypted || r.data == null || !Boolean.TRUE.equals(r.data.opt("ok"))) {
                    return;
                }
                Manifest found = new Manifest(r.data);
                if (!host.samePair(ExoHostProfileStore.getActiveHost(app))) return;
                if (found.newer()) {
                    cachedAvailablePair = pairKey;
                    cachedAvailableManifest = found;
                    if (onNewerFound != null) onNewerFound.accept(found);
                } else if (pairKey.equals(cachedAvailablePair)) {
                    clearCachedAvailableUpdate();
                }
            } catch (Throwable ignored) {
            } finally {
                silentCheckInFlight.set(false);
            }
        }, "sm-paired-update-silent-check").start();
    }
    private static Signature[] signers(PackageInfo p) {
        if (Build.VERSION.SDK_INT >= 28) return p.signingInfo == null ? null : p.signingInfo.getApkContentsSigners();
        return p.signatures;
    }
    static void verify(Context ctx, Manifest release, File apk) throws Exception {
        if (!release.newer() || apk.length() != release.size
                || !release.digest.equals(AppSelfUpdater.computeFileSha256Hex(apk))) {
            throw new IllegalStateException("安装前完整性复核失败，已停止安装。");
        }
        PackageManager pm = ctx.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = pm.getPackageInfo(ctx.getPackageName(),flags);
        PackageInfo candidate = pm.getPackageArchiveInfo(apk.getAbsolutePath(),flags);
        if (candidate == null || !installed.packageName.equals(candidate.packageName)
                || !release.name.equals(candidate.versionName)
                || (Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode) != release.code
                || (Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode) >= release.code) {
            throw new IllegalStateException("程序包名、版本或版本码核对失败，已停止安装。");
        }
        Signature[] old = signers(installed), next = signers(candidate);
        if (old == null || next == null || old.length == 0 || old.length != next.length
                || !new HashSet<>(Arrays.asList(old)).equals(new HashSet<>(Arrays.asList(next)))) {
            throw new IllegalStateException("与手机当前版本的签名不一致，已停止安装。");
        }
    }

    private static final AtomicBoolean inFlight = new AtomicBoolean();
    private static final int SOURCE=22417, INSTALL=22418;
    private static WeakReference<PairedUpdate> active=new WeakReference<>(null);
    private final Context app;
    private final Activity owner;
    private final ExoHostProfileStore.HostProfile host;
    private final TextView status;
    private final AlertDialog dialog;
    private final Button action;
    private final Manifest offer;
    private final boolean autoInstallRequested;
    private volatile boolean cancelled;
    private boolean silentRejected;
    private boolean silentInstalling;
    private String sessionNonce = "";
    private int awaiting;
    private Manifest manifest;
    private File apk;

    private PairedUpdate(Activity activity, ExoHostProfileStore.HostProfile original, Manifest pinned, boolean autoInstall) {
        owner = activity;
        app = activity.getApplicationContext();
        host = original;
        offer = pinned;
        autoInstallRequested = autoInstall;
        manifest = pinned;
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        status = new TextView(activity);
        status.setPadding(pad, pad, pad, pad);
        status.setTextIsSelectable(true);
        status.setTextSize(15);
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(status);
        String title = autoInstall
                ? "安装新版更新"
                : (offer == null ? "从电脑安装测试版" : "本条汇报的更新");
        String posLabel = autoInstall
                ? "正在升级…"
                : (offer == null ? "检查更新" : "下载并安装");
        dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(scroll).setNegativeButton("关闭", null)
                .setPositiveButton(posLabel, null).show();
        active = new WeakReference<>(this);
        dialog.setOnDismissListener(d -> {
            cancelled = true;
            PairedSilentInstaller.clearSessionCallback(sessionNonce);
            sessionNonce = "";
            if (active.get() == this) active.clear();
        });
        action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        action.setOnClickListener(v -> step());
        if (offer != null && !offer.newer()) {
            status.setText(offer.installedLabel());
            action.setVisibility(android.view.View.GONE);
        } else step();
    }
    static void show(Activity app) { show(app, ExoHostProfileStore.getActiveHost(app), null); }
    static void show(Activity app, ExoHostProfileStore.HostProfile host, Manifest offer) {
        showInternal(app, host, offer, false);
    }
    static void showAutoInstall(Activity app, ExoHostProfileStore.HostProfile host, Manifest offer) {
        showInternal(app, host, offer, true);
    }
    private static void showInternal(Activity app, ExoHostProfileStore.HostProfile host, Manifest offer, boolean autoInstall) {
        PairedUpdate prior = active.get();
        if (prior != null && prior.visible()) {
            android.widget.Toast.makeText(app, "已有更新窗口，请先关闭后再核对另一条。", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        new PairedUpdate(app, host, offer, autoInstall);
    }
    static void close(Activity app) {
        PairedUpdate prior=active.get();
        if(prior!=null && prior.owner==app && prior.dialog.isShowing())prior.dialog.dismiss();
    }
    static boolean activityResult(Activity app,int request,int result) {
        if(request!=SOURCE && request!=INSTALL)return false;
        PairedUpdate flow=active.get();
        if(flow==null || flow.owner!=app || !flow.visible() || flow.awaiting!=request)return true;
        flow.awaiting=0;
        flow.action.setEnabled(true);
        if(request==SOURCE) {
            if(!app.getPackageManager().canRequestPackageInstalls()) {
                flow.status.setText("未允许此来源安装。更新包已保留，尚未安装。");
                flow.action.setText("查看安装来源");
            } else {
                flow.status.setText("已允许此来源。再次点击将复核同一版本并继续覆盖安装。");
                flow.action.setText("继续覆盖更新");
            }
        } else {
            flow.status.setText(result==Activity.RESULT_CANCELED
                    ? "已取消系统安装，仍在使用 v"+BuildConfig.VERSION_NAME+"。可再次核对更新包后继续。"
                    : result==Activity.RESULT_OK ? "系统已返回。重新打开 ShellMind 后核对正在运行的版本。"
                    : "系统未完成安装。请检查手机存储空间和此来源的安装权限。");
            flow.action.setText("再次打开安装页");
        }
        return true;
    }

    private ExoHostProfileStore.HostProfile checkComputer() {
        ExoHostProfileStore.HostProfile fresh = ExoHostProfileStore.resolveFreshSamePairHost(app, host);
        if (fresh == null || !hasEncryptedUpdateChannel(fresh))
            throw new IllegalStateException("原电脑或配对已变化，已停止更新。请核对当前电脑。");
        return fresh;
    }
    private JSONObject call(JSONObject body) {
        if (cancelled) throw new IllegalStateException("已暂停。");
        ExoHostProfileStore.HostProfile freshHost = checkComputer();
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, "POST", PATH, body, 35_000, true);
        checkComputer();
        if (r == null || !r.ok || !r.encrypted || r.data == null || !Boolean.TRUE.equals(r.data.opt("ok"))) {
            if (r != null && r.status == 409) throw new IllegalStateException("电脑版已换包，请查看最新汇报。");
            if (r != null && r.status == 404) throw new IllegalStateException("原电脑暂无可用更新，可能已撤下此版本。");
            if (r != null && (r.status == 401 || r.status == 403)) throw new IllegalStateException("原配对无法核实，请检查当前电脑。");
            throw new IllegalStateException("未收到电脑更新回包。请核对连接后重试，已下载的部分可续传。");
        }
        return r.data;
    }
    private boolean visible(){return !cancelled && !owner.isFinishing() && !owner.isDestroyed() && dialog.isShowing();}

    private String resolveReadyButtonLabel(PairedSilentInstaller.RouteDecision decision) {
        if (decision != null && decision.track == PairedSilentInstaller.Track.SILENT_HUB) {
            return "直接安装并重启新版";
        }
        return "打开系统安装页";
    }

    private static String sanitizeUpdateError(Throwable error) {
        if (error != null) {
            SelfDiagnostics.log("PAIRED_UPDATE", "Update error: " + error.getClass().getSimpleName() + ": " + error.getMessage());
        }
        if (error instanceof IllegalStateException) {
            String msg = error.getMessage() != null ? error.getMessage().trim() : "";
            if (!msg.isEmpty() && !msg.contains("SHA-256") && !msg.contains("Exception") && !msg.contains("HTTP")) {
                return msg;
            }
        }
        return "更新未完成，请检查网络和存储空间后重试。";
    }

    private void launchDualTrackInstall(Manifest selected, File file) {
        checkComputer();
        PairedSilentInstaller.RouteDecision decision = PairedSilentInstaller.decideLiveTrack(app, silentRejected);
        if (decision.track == PairedSilentInstaller.Track.SILENT_HUB) {
            runTrackASilentInstall(selected, file);
        } else {
            runTrackBSystemInstall(file, "");
        }
    }

    private void runTrackASilentInstall(Manifest selected, File file) {
        silentInstalling = true;
        action.setEnabled(false);
        status.setText("校验通过，正在安装更新…\n安装完成后会自动重新打开新版 ShellMind。");
        new Thread(() -> {
            PairedSilentInstaller.SilentOutcome outcome =
                    PairedSilentInstaller.executeSilentTrackA(app, file, selected.digest);
            owner.runOnUiThread(() -> {
                silentInstalling = false;
                if (!visible()) return;
                if (outcome.fallbackToTrackB) {
                    silentRejected = true;
                    try {
                        runTrackBSystemInstall(file, outcome.userMessage);
                    } catch (IllegalStateException error) {
                        status.setText(outcome.userMessage + "\n\n" + sanitizeUpdateError(error));
                        action.setText("打开系统安装页");
                        action.setEnabled(true);
                    }
                    return;
                }
                status.setText(outcome.userMessage);
                action.setText("改用系统安装页");
                silentRejected = true;
                action.setEnabled(true);
            });
        }, "sm-paired-silent-install").start();
    }

    private void runTrackBSystemInstall(File file, String fallbackNotice) {
        checkComputer();
        String prefix = (fallbackNotice != null && !fallbackNotice.trim().isEmpty())
                ? (fallbackNotice.trim() + "\n\n") : "";
        if (!owner.getPackageManager().canRequestPackageInstalls()) {
            Intent request = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.getPackageName()));
            status.setText(prefix + "需要你先允许此来源安装应用。未允许前不会安装，原有数据与配对均会保留。");
            startForResult(request, SOURCE);
            return;
        }

        // Android 12+ (API 31+) 优先走 PackageInstaller.Session（USER_ACTION_NOT_REQUIRED + 兼容系统一次确认）
        if (Build.VERSION.SDK_INT >= 31) {
            PairedSilentInstaller.clearSessionCallback(sessionNonce);
            action.setEnabled(false);
            status.setText(prefix + "正在通过系统安装会话准备覆盖更新（保留全部数据与配对）…");
            String nonce = PairedSilentInstaller.launchPackageInstallerSession(owner, file, outcome ->
                    owner.runOnUiThread(() -> {
                        if (!visible()) return;
                        if (outcome.pendingUserAction && outcome.confirmIntent != null) {
                            status.setText(prefix + outcome.userMessage);
                            try {
                                startForResult(outcome.confirmIntent, INSTALL);
                            } catch (IllegalStateException fallbackErr) {
                                sessionNonce = "";
                                try {
                                    launchActionViewFallback(file, prefix);
                                } catch (IllegalStateException viewErr) {
                                    status.setText(prefix + sanitizeUpdateError(viewErr));
                                    action.setText("再次打开安装页");
                                    action.setEnabled(true);
                                }
                            }
                            return;
                        }
                        sessionNonce = "";
                        if (outcome.needsFallback) {
                            try {
                                launchActionViewFallback(file, prefix + outcome.userMessage + "\n\n");
                            } catch (IllegalStateException viewErr) {
                                status.setText(prefix + outcome.userMessage + "\n\n" + sanitizeUpdateError(viewErr));
                                action.setText("再次打开安装页");
                                action.setEnabled(true);
                            }
                            return;
                        }
                        awaiting = 0;
                        status.setText(outcome.userMessage);
                        action.setText(outcome.completed ? "完成" : "再次安装");
                        action.setEnabled(true);
                    }));
            if (nonce != null) {
                sessionNonce = nonce;
                return;
            }
            action.setEnabled(true);
        }

        launchActionViewFallback(file, prefix);
    }

    private void launchActionViewFallback(File file, String prefix) {
        Uri uri = UpdateApkProvider.getUriForApkFile(app, file);
        if (uri == null) throw new IllegalStateException("无法读取安装文件，请重新下载。");
        Intent request = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, UpdateApkProvider.MIME_APK)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        status.setText(prefix + "请在 Android 系统安装页确认一次即可原地覆盖更新，聊天记录、密钥与电脑配对都会保留。");
        startForResult(request, INSTALL);
    }

    private void startForResult(Intent request, int code) {
        awaiting = code;
        action.setEnabled(false);
        try {
            owner.startActivityForResult(request, code);
        } catch (Exception unavailable) {
            awaiting = 0;
            action.setEnabled(true);
            throw new IllegalStateException("无法打开系统安装页，请检查系统安装权限。");
        }
    }

    private void step() {
        if(awaiting!=0 || !visible())return;
        if(!inFlight.compareAndSet(false,true)) {
            status.setText("本机已有更新正在进行，请等待完成后再检查。");
            return;
        }
        action.setEnabled(false);
        status.setText(manifest==null?"通过已配对的电脑检查更新…":"正在核对原电脑和 "+manifest.summary()+"…");
        final Manifest selected=manifest;
        final File verified=apk;
        new Thread(()->{
            try {
                checkComputer();
                Manifest actual=new Manifest(call(new JSONObject().put("action","check")));
                if(offer!=null)offer.requireCurrent(actual);
                if(selected!=null)selected.requireCurrent(actual);
                if(selected==null) {
                    owner.runOnUiThread(()->{
                        if(!visible())return;
                        if(!actual.newer()) {status.setText(actual.installedLabel());return;}
                        manifest=actual;
                        cachedAvailablePair = DesktopReports.pair(host);
                        cachedAvailableManifest = actual;
                        PairedSilentInstaller.RouteDecision previewDecision =
                                PairedSilentInstaller.decideLiveTrack(app, silentRejected);
                        String modeTip = shouldAutoTriggerSilentInstall(previewDecision)
                                ? "校验通过后将直接完成升级，聊天记录和配置都会保留。"
                                : "下载校验通过后将打开系统安装页确认，聊天记录和配置都会保留。";
                        String notesBlock = (actual.notes != null && !actual.notes.trim().isEmpty())
                                ? ("\n\n" + actual.notes.trim()) : "";
                        status.setText(host.identityLabel() + "\n" + actual.summary() + "\n" + modeTip + notesBlock);
                        action.setText(shouldAutoTriggerSilentInstall(previewDecision) ? "下载并升级" : "下载并安装");
                    });
                } else {
                    if(!selected.newer())throw new IllegalStateException(selected.installedLabel());
                    File file=verified!=null?verified:downloadInternal(UpdateApkProvider.getUpdateDir(app),selected,this::call,done->
                        owner.runOnUiThread(()->{
                            if(visible())status.setText("正在下载并校验安装包 v"+selected.name+" · "+done*100/selected.size+"%");
                        }),DesktopReports.pair(host), DEFAULT_CHUNK_RETRIES, DEFAULT_RETRY_BACKOFF_MS);
                    if(cancelled)return;
                    checkComputer();
                    verify(app,selected,file);
                    PairedSilentInstaller.RouteDecision decision =
                            PairedSilentInstaller.decideLiveTrack(app, silentRejected);
                    owner.runOnUiThread(()->{
                        if(!visible())return;
                        try {
                            checkComputer();
                            apk=file;
                            action.setText(resolveReadyButtonLabel(decision));
                            if (shouldAutoTriggerSilentInstall(decision)) {
                                // 轨道 A（sm_shz_hub）在线且三重校验已通过：直接自动安装并拉起新版
                                runTrackASilentInstall(selected, file);
                            } else if (verified != null || autoInstallRequested) {
                                // 轨道 A 离线或主动点击顶部一键升级卡片：直接走轨道 B（系统安装会话 / 系统安装页一次确认）
                                runTrackBSystemInstall(file, "");
                            } else {
                                status.setText(host.identityLabel()+"\n"+selected.summary()
                                        +"\n\n校验通过，准备安装更新。聊天记录和配置都会保留。\n"
                                        +decision.reason);
                            }
                        } catch(IllegalStateException error){status.setText(sanitizeUpdateError(error));}
                    });
                }
            } catch(Exception error) {
                owner.runOnUiThread(()->{
                    if(!visible())return;
                    status.setText(sanitizeUpdateError(error));
                    if(verified!=null && !verified.isFile()){apk=null;action.setText("重新下载");}
                });
            } finally {
                inFlight.set(false);
                owner.runOnUiThread(()->{if(visible() && awaiting==0 && !silentInstalling && sessionNonce.isEmpty())action.setEnabled(true);});
            }
        },"sm-paired-update").start();
    }
}
