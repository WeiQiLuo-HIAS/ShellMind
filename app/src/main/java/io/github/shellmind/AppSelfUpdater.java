package io.github.shellmind;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ShellMind 应用内 SHA-256 验签一键覆盖更新器 (AppSelfUpdater)：
 * 1. 纯 Java 零第三方依赖，默认拉取公开 GitHub Releases API（更新源可在 ConfigManager 配置）；
 * 2. 严格比对语义版本 / versionCode，发现新版本后下载 APK 与 SHA256SUMS.txt；
 * 3. 下载完成后强制逐字节校验 SHA-256 哈希，不匹配立即删除文件并拒绝安装；
 * 4. 校验通过后通过 UpdateApkProvider 拉起系统安装器原地覆盖升级，不丢失配置与记忆。
 */
public final class AppSelfUpdater {

    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
    private static final Pattern VERSION_CODE_TAG_PATTERN = Pattern.compile("(?i)(?:versionCode|vc)[\\s:=]+(\\d+)");

    public interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes, String statusText);
    }

    public static final class ReleaseInfo {
        public final String tagName;
        public final String versionName;
        public final int versionCode;
        public final String releaseNotes;
        public final String apkUrl;
        public final String apkFileName;
        public final String checksumUrl;
        public final String inlineSha256;
        public final String publishedAt;

        public ReleaseInfo(
                String tagName,
                String versionName,
                int versionCode,
                String releaseNotes,
                String apkUrl,
                String apkFileName,
                String checksumUrl,
                String inlineSha256,
                String publishedAt
        ) {
            this.tagName = tagName != null ? tagName.trim() : "";
            this.versionName = versionName != null ? versionName.trim() : "";
            this.versionCode = Math.max(0, versionCode);
            this.releaseNotes = releaseNotes != null ? MonoIcons.stripColorEmoji(releaseNotes).trim() : "";
            this.apkUrl = apkUrl != null ? apkUrl.trim() : "";
            this.apkFileName = apkFileName != null ? apkFileName.trim() : "";
            this.checksumUrl = checksumUrl != null ? checksumUrl.trim() : "";
            this.inlineSha256 = normalizeSha256Hex(inlineSha256);
            this.publishedAt = publishedAt != null ? publishedAt.trim() : "";
        }

        public boolean hasDownloadableApk() {
            return !apkUrl.isEmpty() && !apkFileName.isEmpty();
        }

        public boolean hasChecksumSource() {
            return !checksumUrl.isEmpty() || !inlineSha256.isEmpty();
        }
    }

    public static final class UpdateCheckResult {
        public final boolean ok;
        public final boolean hasUpdate;
        public final String currentVersionName;
        public final int currentVersionCode;
        public final ReleaseInfo latestRelease;
        public final String message;

        public UpdateCheckResult(
                boolean ok,
                boolean hasUpdate,
                String currentVersionName,
                int currentVersionCode,
                ReleaseInfo latestRelease,
                String message
        ) {
            this.ok = ok;
            this.hasUpdate = hasUpdate;
            this.currentVersionName = currentVersionName != null ? currentVersionName : "";
            this.currentVersionCode = currentVersionCode;
            this.latestRelease = latestRelease;
            this.message = message != null ? message : "";
        }
    }

    public static final class DownloadVerifyResult {
        public final boolean ok;
        public final File apkFile;
        public final String expectedSha256;
        public final String actualSha256;
        public final String message;

        public DownloadVerifyResult(
                boolean ok,
                File apkFile,
                String expectedSha256,
                String actualSha256,
                String message
        ) {
            this.ok = ok;
            this.apkFile = apkFile;
            this.expectedSha256 = expectedSha256 != null ? expectedSha256 : "";
            this.actualSha256 = actualSha256 != null ? actualSha256 : "";
            this.message = message != null ? message : "";
        }
    }

    public static final class InstallLaunchResult {
        public final boolean launched;
        public final boolean needsInstallPermission;
        public final String message;

        public InstallLaunchResult(boolean launched, boolean needsInstallPermission, String message) {
            this.launched = launched;
            this.needsInstallPermission = needsInstallPermission;
            this.message = message != null ? message : "";
        }
    }

    private AppSelfUpdater() {}

    /**
     * 语义版本比较：返回正数表示 a > b，0 表示相等，负数表示 a < b。
     * 支持可选前缀 v/V 以及预发布后缀（正式版 4.2.0 大于 4.2.0-beta.1）。
     */
    public static int compareSemanticVersions(String a, String b) {
        ParsedVersion va = ParsedVersion.parse(a);
        ParsedVersion vb = ParsedVersion.parse(b);
        int maxLen = Math.max(va.nums.size(), vb.nums.size());
        for (int i = 0; i < maxLen; i++) {
            int na = i < va.nums.size() ? va.nums.get(i) : 0;
            int nb = i < vb.nums.size() ? vb.nums.get(i) : 0;
            if (na != nb) return Integer.compare(na, nb);
        }
        if (va.preRelease.isEmpty() && !vb.preRelease.isEmpty()) return 1;
        if (!va.preRelease.isEmpty() && vb.preRelease.isEmpty()) return -1;
        return va.preRelease.compareToIgnoreCase(vb.preRelease);
    }

    /**
     * 判断远端版本是否严格高于当前版本（先比语义版本号，若版本号相同再比对 versionCode）。
     */
    public static boolean isNewerVersion(
            String currentVersionName,
            int currentVersionCode,
            String remoteVersionName,
            int remoteVersionCode
    ) {
        String curName = currentVersionName != null ? currentVersionName.trim() : "";
        String remName = remoteVersionName != null ? remoteVersionName.trim() : "";
        if (!remName.isEmpty() && !curName.isEmpty()) {
            int cmp = compareSemanticVersions(remName, curName);
            if (cmp != 0) return cmp > 0;
        }
        return remoteVersionCode > 0 && currentVersionCode > 0 && remoteVersionCode > currentVersionCode;
    }

    public static boolean isAllowedUpdateUrl(String rawUrl) {
        if (rawUrl == null) return false;
        String u = rawUrl.trim();
        if (u.startsWith("https://")) return true;
        // 仅允许本地回环用于开发/单测验证，禁止公网明文 http
        return u.startsWith("http://127.0.0.1:") || u.startsWith("http://localhost:");
    }

    /**
     * 解析公开 GitHub Releases API JSON（或兼容 JSON 格式）为 ReleaseInfo。
     */
    public static ReleaseInfo parseGitHubReleaseJson(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(jsonBody.trim());
            String tagName = obj.optString("tag_name", obj.optString("versionName", "")).trim();
            String name = obj.optString("name", "").trim();
            String body = obj.optString("body", obj.optString("releaseNotes", "")).trim();
            String publishedAt = obj.optString("published_at", "").trim();
            String versionName = normalizeVersionName(!tagName.isEmpty() ? tagName : name);
            int versionCode = obj.optInt("versionCode", 0);
            if (versionCode <= 0 && !body.isEmpty()) {
                Matcher vm = VERSION_CODE_TAG_PATTERN.matcher(body);
                if (vm.find()) {
                    try {
                        versionCode = Integer.parseInt(vm.group(1));
                    } catch (NumberFormatException ignored) {}
                }
            }

            String apkUrl = obj.optString("apkUrl", "").trim();
            String apkName = obj.optString("apkFileName", "").trim();
            String checksumUrl = obj.optString("checksumUrl", "").trim();
            String inlineSha256 = normalizeSha256Hex(obj.optString("sha256", ""));

            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String aName = asset.optString("name", "").trim();
                    String dlUrl = asset.optString("browser_download_url",
                            asset.optString("download_url", "")).trim();
                    if (aName.isEmpty() || dlUrl.isEmpty()) continue;
                    String low = aName.toLowerCase(Locale.ROOT);
                    if (low.endsWith(".apk")) {
                        // 优先选 release / universal / 首个 apk
                        if (apkUrl.isEmpty() || low.contains("release")) {
                            apkUrl = dlUrl;
                            apkName = aName;
                        }
                    } else if (low.equals("sha256sums.txt")
                            || low.contains("sha256")
                            || low.endsWith(".sha256")) {
                        if (checksumUrl.isEmpty() || low.equals("sha256sums.txt")) {
                            checksumUrl = dlUrl;
                        }
                    }
                }
            }
            if (apkName.isEmpty() && !apkUrl.isEmpty()) {
                int slash = apkUrl.lastIndexOf('/');
                apkName = slash >= 0 && slash + 1 < apkUrl.length()
                        ? apkUrl.substring(slash + 1)
                        : "shellmind-update.apk";
            }
            if (versionName.isEmpty() && apkUrl.isEmpty()) {
                return null;
            }
            return new ReleaseInfo(
                    tagName, versionName, versionCode, body,
                    apkUrl, apkName, checksumUrl, inlineSha256, publishedAt);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 解析 SHA256SUMS.txt 文本并匹配目标 APK 文件的 64 位小写 SHA-256 哈希。
     */
    public static String parseExpectedSha256(String sumsText, String targetFileName) {
        if (sumsText == null || sumsText.trim().isEmpty()) return "";
        String target = targetFileName != null ? targetFileName.trim().toLowerCase(Locale.ROOT) : "";
        String singleLineFallback = "";
        int validHashLines = 0;

        for (String rawLine : sumsText.split("\\r?\\n")) {
            String line = rawLine != null ? rawLine.trim() : "";
            if (line.isEmpty() || line.startsWith("#")) continue;
            Matcher m = SHA256_HEX_PATTERN.matcher(line);
            if (!m.find()) continue;
            String hash = m.group(1).toLowerCase(Locale.ROOT);
            validHashLines++;
            singleLineFallback = hash;

            String rest = line.substring(m.end()).trim();
            if (rest.startsWith("*")) rest = rest.substring(1).trim();
            int slash = Math.max(rest.lastIndexOf('/'), rest.lastIndexOf('\\'));
            String baseName = slash >= 0 ? rest.substring(slash + 1) : rest;
            if (!target.isEmpty() && baseName.toLowerCase(Locale.ROOT).equals(target)) {
                return hash;
            }
        }
        // 若校验文件本身只包含单一 APK 的哈希值，直接采用该哈希
        if (validHashLines == 1 && !singleLineFallback.isEmpty()) {
            return singleLineFallback;
        }
        return "";
    }

    public static String computeFileSha256Hex(File file) throws IOException {
        if (file == null || !file.exists() || !file.isFile()) {
            throw new IOException("APK 文件不存在");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return hex.toString();
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable t) {
            throw new IOException("计算文件校验值失败: " + t.getMessage(), t);
        }
    }

    /**
     * 严格逐字节校验下载好的 APK 文件 SHA-256；若不一致立刻删除可疑文件并返回失败！
     */
    public static DownloadVerifyResult verifyAndFinalizeApk(File downloadedApk, String expectedSha256Hex) {
        String expected = normalizeSha256Hex(expectedSha256Hex);
        if (downloadedApk == null || !downloadedApk.exists()) {
            return new DownloadVerifyResult(false, null, expected, "", "安装包下载未完成，请稍后重试");
        }
        if (expected.isEmpty()) {
            downloadedApk.delete();
            return new DownloadVerifyResult(false, null, "", "",
                    "未获取到官方 SHA-256 校验值，出于安全考虑已取消安装");
        }
        try {
            String actual = computeFileSha256Hex(downloadedApk);
            if (!constantTimeEquals(expected, actual)) {
                downloadedApk.delete();
                return new DownloadVerifyResult(false, null, expected, actual,
                        "安装包完整性校验未通过（SHA-256 不一致），已自动删除该文件");
            }
            return new DownloadVerifyResult(true, downloadedApk, expected, actual,
                    "完整性校验通过，可以安全覆盖更新");
        } catch (Throwable t) {
            downloadedApk.delete();
            return new DownloadVerifyResult(false, null, expected, "",
                    "校验安装包失败，已自动清理：" + (t.getMessage() != null ? t.getMessage() : "读取异常"));
        }
    }

    public static UpdateCheckResult checkLatestRelease(Context ctx) {
        String feedUrl = ConfigManager.getUpdateFeedUrl(ctx);
        return checkLatestReleaseFromUrl(feedUrl, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE);
    }

    public static UpdateCheckResult checkLatestReleaseFromUrl(
            String feedUrl, String currentVersionName, int currentVersionCode
    ) {
        if (!isAllowedUpdateUrl(feedUrl)) {
            return new UpdateCheckResult(false, false, currentVersionName, currentVersionCode, null,
                    "更新源地址仅支持 HTTPS，请检查配置");
        }
        try {
            String body = httpGetText(feedUrl, 8_000, 12_000);
            ReleaseInfo info = parseGitHubReleaseJson(body);
            if (info == null) {
                return new UpdateCheckResult(false, false, currentVersionName, currentVersionCode, null,
                        "暂未读取到有效的版本发布信息");
            }
            boolean newer = isNewerVersion(
                    currentVersionName, currentVersionCode, info.versionName, info.versionCode);
            String msg = newer
                    ? ("发现新版本 v" + info.versionName)
                    : ("当前已是最新版本（v" + currentVersionName + "）");
            return new UpdateCheckResult(true, newer, currentVersionName, currentVersionCode, info, msg);
        } catch (Throwable t) {
            return new UpdateCheckResult(false, false, currentVersionName, currentVersionCode, null,
                    "检查更新失败，请检查网络后重试");
        }
    }

    public static DownloadVerifyResult downloadAndVerifyApk(
            Context ctx, ReleaseInfo release, ProgressListener listener
    ) {
        if (ctx == null || release == null || !release.hasDownloadableApk()) {
            return new DownloadVerifyResult(false, null, "", "", "更新包信息不完整");
        }
        if (!isAllowedUpdateUrl(release.apkUrl)) {
            return new DownloadVerifyResult(false, null, "", "", "下载地址未使用安全 HTTPS，已拦截");
        }
        if (!release.hasChecksumSource()) {
            return new DownloadVerifyResult(false, null, "", "",
                    "该版本未附带 SHA256SUMS.txt 校验文件，为保障安全无法应用内直装");
        }
        File dir = UpdateApkProvider.getUpdateDir(ctx);
        if (dir == null) {
            return new DownloadVerifyResult(false, null, "", "", "无法创建本机更新缓存目录");
        }
        // 清理旧的更新安装包缓存
        File[] oldFiles = dir.listFiles();
        if (oldFiles != null) {
            for (File f : oldFiles) {
                if (f != null && f.isFile()) f.delete();
            }
        }
        String safeFileName = sanitizeApkFileName(release.apkFileName, release.versionName);
        File targetApk = new File(dir, safeFileName);

        try {
            String expectedHash = release.inlineSha256;
            if (expectedHash.isEmpty()) {
                if (!isAllowedUpdateUrl(release.checksumUrl)) {
                    return new DownloadVerifyResult(false, null, "", "", "校验文件地址不安全，已拦截");
                }
                if (listener != null) listener.onProgress(0, 0, "正在获取官方校验清单…");
                String sumsText = httpGetText(release.checksumUrl, 8_000, 12_000);
                expectedHash = parseExpectedSha256(sumsText, release.apkFileName);
                if (expectedHash.isEmpty()) {
                    return new DownloadVerifyResult(false, null, "", "",
                            "校验清单中未找到该安装包的 SHA-256 记录，已取消下载");
                }
            }

            if (listener != null) listener.onProgress(0, 0, "正在下载安装包…");
            downloadFile(release.apkUrl, targetApk, listener);

            if (listener != null) listener.onProgress(targetApk.length(), targetApk.length(), "正在校验 SHA-256 完整性…");
            return verifyAndFinalizeApk(targetApk, expectedHash);
        } catch (Throwable t) {
            if (targetApk.exists()) targetApk.delete();
            return new DownloadVerifyResult(false, null, "", "",
                    "下载更新失败：" + (t.getMessage() != null ? t.getMessage() : "网络中断"));
        }
    }

    public static InstallLaunchResult launchSystemInstaller(Context ctx, File verifiedApk) {
        if (ctx == null || verifiedApk == null || !verifiedApk.exists()) {
            return new InstallLaunchResult(false, false, "未找到已校验的安装包");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (!ctx.getPackageManager().canRequestPackageInstalls()) {
                    Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + ctx.getPackageName()));
                    permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(permIntent);
                    return new InstallLaunchResult(false, true,
                            "请先允许「安装未知应用」权限，开启后返回即可继续覆盖更新");
                }
            } catch (Throwable ignored) {}
        }
        Uri contentUri = UpdateApkProvider.getUriForApkFile(ctx, verifiedApk);
        if (contentUri == null) {
            return new InstallLaunchResult(false, false, "安装包路径无效，无法拉起安装器");
        }
        try {
            Intent installIntent = new Intent(Intent.ACTION_VIEW);
            installIntent.setDataAndType(contentUri, UpdateApkProvider.MIME_APK);
            installIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(installIntent);
            return new InstallLaunchResult(true, false, "已拉起系统安装器，确认后即可原地覆盖更新");
        } catch (Throwable t) {
            return new InstallLaunchResult(false, false, "未能拉起系统安装器，请检查系统安装权限");
        }
    }

    private static String httpGetText(String urlStr, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = openSafeConnection(urlStr, connectMs, readMs);
        try {
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/json, text/plain");
            conn.setRequestProperty("User-Agent", "ShellMind-Android/" + BuildConfig.VERSION_NAME);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    if (out.size() > 1_048_576) break;
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadFile(String urlStr, File dest, ProgressListener listener) throws IOException {
        HttpURLConnection conn = openSafeConnection(urlStr, 10_000, 30_000);
        try {
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "ShellMind-Android/" + BuildConfig.VERSION_NAME);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            long downloaded = 0L;
            long lastNotify = 0L;
            byte[] buf = new byte[8192];
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream fos = new FileOutputStream(dest)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (listener != null && (now - lastNotify >= 150L || (total > 0 && downloaded >= total))) {
                        lastNotify = now;
                        String label = total > 0
                                ? ("正在下载更新：" + (downloaded * 100L / total) + "%")
                                : ("正在下载更新：" + (downloaded / 1024L) + " KB");
                        listener.onProgress(downloaded, total, label);
                    }
                }
                fos.flush();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openSafeConnection(String urlStr, int connectMs, int readMs) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 5; hops++) {
            if (!isAllowedUpdateUrl(current)) {
                throw new IOException("重定向目标未使用 HTTPS");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", "ShellMind-Android/" + BuildConfig.VERSION_NAME);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new IOException("重定向地址为空");
                }
                current = new URL(new URL(current), loc.trim()).toString();
                continue;
            }
            // 重新建立连接给上层读取，避免已读 code 后无法设置额外头
            conn.disconnect();
            HttpURLConnection finalConn = (HttpURLConnection) new URL(current).openConnection();
            finalConn.setInstanceFollowRedirects(false);
            finalConn.setConnectTimeout(connectMs);
            finalConn.setReadTimeout(readMs);
            return finalConn;
        }
        throw new IOException("重定向次数过多");
    }

    private static String normalizeVersionName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    static String normalizeSha256Hex(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.matches("^[0-9a-f]{64}$") ? s : "";
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= (a.charAt(i) ^ b.charAt(i));
        }
        return diff == 0;
    }

    private static String sanitizeApkFileName(String rawName, String versionName) {
        String base = rawName != null ? rawName.replaceAll("[^A-Za-z0-9._\\-]", "_") : "";
        if (!base.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            String ver = (versionName != null && !versionName.isEmpty())
                    ? versionName.replaceAll("[^A-Za-z0-9._\\-]", "_")
                    : "latest";
            base = "shellmind-" + ver + ".apk";
        }
        return base;
    }

    private static final class ParsedVersion {
        final List<Integer> nums;
        final String preRelease;

        ParsedVersion(List<Integer> nums, String preRelease) {
            this.nums = nums;
            this.preRelease = preRelease;
        }

        static ParsedVersion parse(String raw) {
            String clean = normalizeVersionName(raw);
            int plus = clean.indexOf('+');
            if (plus >= 0) clean = clean.substring(0, plus);
            String core = clean;
            String pre = "";
            int dash = clean.indexOf('-');
            if (dash >= 0) {
                core = clean.substring(0, dash);
                pre = clean.substring(dash + 1).trim();
            }
            List<Integer> out = new ArrayList<>();
            for (String part : core.split("\\.")) {
                String digits = part.replaceAll("[^0-9]", "");
                if (digits.isEmpty()) continue;
                try {
                    out.add(Integer.parseInt(digits));
                } catch (NumberFormatException ignored) {
                    out.add(0);
                }
            }
            if (out.isEmpty()) out.add(0);
            return new ParsedVersion(out, pre);
        }
    }
}
