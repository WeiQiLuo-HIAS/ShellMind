package io.github.shellmind;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import rikka.shizuku.Shizuku;

/**
 * 多级自适应命令与系统设置执行器 (PrivilegeExecutor v2.2)：
 * 1. 修复原版 Shizuku 卸载后误判 Mode.SHIZUKU 导致返回“尚未授予 Shizuku 权限”的缺陷（仅在 isShizukuGranted()==true 时走 Shizuku）；
 * 2. 植入永久过户火种 (SEED✓) 后，对 settings get/put global|secure|system 命令直接在应用进程内走 ContentResolver 原生执行，
 *    并对 dumpsys / pm / am / getprop 走已获 DUMP 授权的进程沙箱执行，拔线免 Shizuku 照样满血可用！
 */
public class PrivilegeExecutor {

    public static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final int DEFAULT_TIMEOUT_SEC = 45;

    public enum Mode {
        SHIZUKU("ADB"),
        ROOT("SU"),
        SHELL("标准权限");

        public final String tag;
        Mode(String tag) { this.tag = tag; }
    }

    private static final String[] RISKY_TOKENS = {
            "rm -rf", "pm uninstall", "pm clear", "pm disable-user",
            "/dev/block", "init_boot", "vendor_boot", "vbmeta", "by-name/boot", "by-name/abl",
            "fastboot", "mkfs", "setenforce 0"
    };

    // 短词/易误伤词采用词边界与命令语境正则匹配，仅拦截真正毁机/清数据红线，放行 am force-stop、settings put 等日常运维与只读查询
    private static final Pattern RISKY_WORD_BOUNDARY_CMD = Pattern.compile(
            "(?i)(?:^|[;&|]\\s*|(?:su|sh|bash|toybox|busybox)\\s+(?:-c\\s+)?)(?:/[\\w/.-]+/)?"
                    + "(?:"
                    + "dd\\b"
                    + "|reboot\\b"
                    + "|wipe\\b"
                    + "|mke2fs\\b"
                    + "|format\\b"
                    + "|sm\\s+format\\b"
                    + "|recovery\\b"
                    + "|edl\\b"
                    + ")"
    );

    private static final Pattern RISKY_REBOOT_OR_PARTITION_TARGET = Pattern.compile(
            "(?i)\\b(?:reboot|svc\\s+power\\s+reboot|setprop\\s+sys\\.powerctl)\\s+[^;&|]*(?:recovery|bootloader|edl|fastboot)\\b"
                    + "|\\bdd\\s+[^;&|]*(?:of=|if=/dev/)"
                    + "|\\b(?:sm|vdc|mkfs\\.[a-z0-9]+|newfs_msdos)\\s+[^;&|]*\\bformat\\b"
    );

    private static volatile Context appContext;
    private static volatile String appPackageName = "io.github.shellmind";
    private static volatile IShellService boundService;
    private static volatile Shizuku.UserServiceArgs serviceArgs;
    private static final Object bindLock = new Object();
    private static volatile CountDownLatch pendingBindLatch;

    private static final ServiceConnection USER_SERVICE_CONN = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder != null && binder.pingBinder()) {
                boundService = IShellService.Stub.asInterface(binder);
            }
            CountDownLatch latch = pendingBindLatch;
            if (latch != null) latch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            boundService = null;
        }
    };

    public static void init(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
            appPackageName = appContext.getPackageName();
        }
        if (isShizukuGranted()) {
            ensureUserServiceAsync();
        }
    }

    public static String shQuote(String raw) {
        if (raw == null) return "''";
        return "'" + raw.replace("'", "'\"'\"'") + "'";
    }

    public static boolean isValidSettingKey(String key) {
        return key != null && key.matches("^[A-Za-z0-9._:-]{1,128}$");
    }

    public static boolean isValidPackageOrComponent(String s) {
        return s != null && s.matches("^[A-Za-z0-9._/$]{1,256}$") && !s.contains("..");
    }

    public static String unwrapSingleOrDoubleQuotes(String val) {
        if (val != null && val.length() >= 2
                && ((val.startsWith("\"") && val.endsWith("\""))
                || (val.startsWith("'") && val.endsWith("'")))) {
            return val.substring(1, val.length() - 1);
        }
        return val;
    }

    private static final Pattern SHELL_WRAPPER_CMD = Pattern.compile(
            "(?i)^(?:(?:/[\\w/.-]+/)?(?:sh|bash|toybox|busybox))\\s+(?:-c\\s+)?(.+)$"
    );

    private static final Pattern DIRECT_LOGCAT_SEGMENT = Pattern.compile(
            "(?i)^(?:/[\\w/.-]+/)?logcat(?:\\s+(.*))?$"
    );

    /**
     * 按执行模式判断是否需要拦截全设备 logcat：
     * - Shizuku / ADB / ROOT 高权限模式下绝不拦截；
     * - 仅在非特权 Mode.SHELL 下拦截全设备 logcat，避免 Android 13/14+ 弹出 LogAccessDialogActivity，
     *   同时不误伤普通诊断命令（如 grep/dumpsys/getprop、引号内含 logcat 字样或 logcat --help）。
     */
    static boolean isUnsafeUnprivilegedLogcatCommand(Mode mode, String cmd) {
        if (mode == Mode.SHIZUKU || mode == Mode.ROOT) {
            return false;
        }
        return isUnsafeUnprivilegedLogcatCommand(cmd);
    }

    /**
     * 检测普通非特权进程（Mode.SHELL）是否试图直接执行全设备 logcat，避免在 Android 13/14+ 触发
     * LogAccessDialogActivity（"Allow ShellMind to access all device logs?"）系统敏感弹窗。
     */
    static boolean isUnsafeUnprivilegedLogcatCommand(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return false;
        return containsUnprivilegedLogcatInvocation(cmd.trim(), 0);
    }

    private static boolean containsUnprivilegedLogcatInvocation(String cmd, int depth) {
        if (cmd == null || cmd.isEmpty() || depth > 3) return false;
        for (String seg : splitShellCommandSegments(cmd)) {
            String trimmedSeg = seg.trim();
            if (trimmedSeg.isEmpty()) continue;

            java.util.regex.Matcher direct = DIRECT_LOGCAT_SEGMENT.matcher(trimmedSeg);
            if (direct.matches()) {
                String args = direct.group(1) != null ? direct.group(1).trim() : "";
                if (isSafeLogcatArgs(args)) {
                    continue;
                }
                return true;
            }

            java.util.regex.Matcher wrapper = SHELL_WRAPPER_CMD.matcher(trimmedSeg);
            if (wrapper.matches()) {
                String inner = unwrapSingleOrDoubleQuotes(wrapper.group(1).trim());
                if (containsUnprivilegedLogcatInvocation(inner, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSafeLogcatArgs(String args) {
        if (args == null || args.isEmpty()) return false;
        if (args.equals("-h") || args.equals("--help")) {
            return true;
        }
        int selfPid = android.os.Process.myPid();
        return selfPid > 0 && args.contains("--pid=" + selfPid);
    }

    /**
     * 尊重单/双引号与转义，按顶层命令分隔符（; / & / | / 换行）拆分命令段，
     * 防止把 grep -E "crash|logcat" 或 echo "a; logcat" 中的引号内容误判为执行 logcat。
     */
    private static java.util.List<String> splitShellCommandSegments(String cmd) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean escaped = false;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (escaped) {
                cur.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\' && !inSingle) {
                cur.append(c);
                escaped = true;
                continue;
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                cur.append(c);
                continue;
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                cur.append(c);
                continue;
            }
            if (!inSingle && !inDouble && (c == ';' || c == '&' || c == '|' || c == '\n')) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    public static boolean isRiskyShellCommand(String cmd) {
        if (cmd == null) return false;
        String trimmed = cmd.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        for (String token : RISKY_TOKENS) {
            if (lower.contains(token)) return true;
        }
        if (RISKY_WORD_BOUNDARY_CMD.matcher(trimmed).find()) {
            return true;
        }
        return RISKY_REBOOT_OR_PARTITION_TARGET.matcher(trimmed).find();
    }

    public static boolean isHighRisk(String cmd) {
        return isRiskyShellCommand(cmd);
    }

    public static boolean isShizukuInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(SHIZUKU_PKG, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isShizukuGranted() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasSuBinary() {
        String[] paths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/vendor/bin/su", "/debug_ramdisk/su"};
        for (String p : paths) {
            try {
                if (new File(p).exists()) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /**
     * 仅在 Shizuku 真正处于已连接且已授权状态时才选 Mode.SHIZUKU，否则直接走自带永久火种的 Mode.SHELL (SEED/SH)！
     */
    public static Mode detectBestMode() {
        if (hasSuBinary()) return Mode.ROOT;
        if (isShizukuGranted()) return Mode.SHIZUKU;
        return Mode.SHELL;
    }

    public static void requestShizukuIfAvailable(int requestCode) {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(requestCode);
                } else {
                    ensureUserServiceAsync();
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void ensureUserServiceAsync() {
        if (!isShizukuGranted()) return;
        IShellService current = boundService;
        if (current != null && current.asBinder().pingBinder()) return;

        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                synchronized (bindLock) {
                    if (boundService != null && boundService.asBinder().pingBinder()) return;
                    if (serviceArgs == null) {
                        serviceArgs = new Shizuku.UserServiceArgs(
                                new ComponentName(appPackageName, ShellUserService.class.getName()))
                                .daemon(false)
                                .processNameSuffix("shell_service")
                                .debuggable(false)
                                .version(7);
                    }
                    Shizuku.bindUserService(serviceArgs, USER_SERVICE_CONN);
                }
            } catch (Throwable ignored) {}
        });
    }

    private static IShellService awaitUserService(long timeoutMs) {
        IShellService svc = boundService;
        if (svc != null && svc.asBinder().pingBinder()) {
            return svc;
        }
        CountDownLatch latch;
        synchronized (bindLock) {
            svc = boundService;
            if (svc != null && svc.asBinder().pingBinder()) return svc;
            if (pendingBindLatch == null || pendingBindLatch.getCount() == 0) {
                pendingBindLatch = new CountDownLatch(1);
            }
            latch = pendingBindLatch;
        }
        ensureUserServiceAsync();
        if (Looper.myLooper() != Looper.getMainLooper()) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {}
        }
        svc = boundService;
        return (svc != null && svc.asBinder().pingBinder()) ? svc : null;
    }

    public static String execute(Mode mode, String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) {
            return "(空命令，已跳过)";
        }
        String trimmed = cmd.trim();
        try {
            if (mode == Mode.ROOT && hasSuBinary()) {
                return ShellUserService.runLocalProcess(new String[]{"su", "-c", trimmed}, DEFAULT_TIMEOUT_SEC);
            }

            if (mode == Mode.SHIZUKU && isShizukuGranted()) {
                IShellService svc = awaitUserService(4500);
                if (svc != null) {
                    try {
                        return svc.execCommand(trimmed, DEFAULT_TIMEOUT_SEC);
                    } catch (Throwable ipcErr) {
                        boundService = null;
                    }
                }
                return executeShizukuFallback(trimmed);
            }

            // SEED + 本进程直通：针对单条 settings get/put global|secure|system 命令直接利用永久过户火种执行！
            String seedHandled = tryExecuteSettingsViaGraftedSeed(trimmed);
            if (seedHandled != null) {
                SelfDiagnostics.log("SEED_EXEC", "Direct ContentResolver handled: " + trimmed);
                return seedHandled;
            }

            // 仅在非特权 Mode.SHELL 进程中拦截全设备 logcat（Android 13/14+ 会触发系统 LogAccessDialogActivity 弹窗）；Shizuku/ADB/ROOT 通道已在上方直接放行
            if (isUnsafeUnprivilegedLogcatCommand(Mode.SHELL, trimmed)) {
                SelfDiagnostics.log("SEED_EXEC", "Blocked unprivileged logcat in Mode.SHELL to prevent LogAccessDialog");
                return "已拦截普通权限下的全设备 logcat 读取（避免触发系统日志权限弹窗）；请使用自诊断日志或开启高权限通道后再查。";
            }

            // 其余命令（如 getprop, pm list, dumpsys [已获永久 DUMP 权限], ls 等）直接走本应用进程 sh 执行
            SelfDiagnostics.log("SEED_EXEC", "Running via local process (SEED+DUMP): " + trimmed);
            return ShellUserService.runLocalProcess(new String[]{"/system/bin/sh", "-c", trimmed}, DEFAULT_TIMEOUT_SEC);
        } catch (Throwable e) {
            SelfDiagnostics.log("SEED_EXEC", "Exec error: " + e.getMessage());
            return "执行失败: " + e.getMessage();
        }
    }

    /**
     * 进程内永久火种拦截器：不依赖 /system/bin/sh 子进程 SELinux 权限，直接用本进程已过户的 WRITE_SECURE_SETTINGS 读写系统表
     */
    private static String tryExecuteSettingsViaGraftedSeed(String cmd) {
        Context ctx = appContext;
        if (ctx == null || cmd.contains(";") || cmd.contains("|") || cmd.contains("&&")) {
            return null;
        }
        String[] parts = cmd.split("\\s+", 5);
        if (parts.length < 4 || !"settings".equals(parts[0])) {
            return null;
        }
        String op = parts[1].toLowerCase();
        String ns = parts[2].toLowerCase();
        String key = parts[3];
        if (!isValidSettingKey(key)) {
            return null;
        }
        ContentResolver cr = ctx.getContentResolver();

        if ("get".equals(op)) {
            try {
                String val;
                if ("global".equals(ns)) val = Settings.Global.getString(cr, key);
                else if ("secure".equals(ns)) val = Settings.Secure.getString(cr, key);
                else if ("system".equals(ns)) val = Settings.System.getString(cr, key);
                else return null;
                return val != null ? val : "null";
            } catch (Throwable t) {
                return null;
            }
        }

        if ("put".equals(op) && parts.length >= 5) {
            String val = unwrapSingleOrDoubleQuotes(parts[4]);
            try {
                boolean ok;
                if ("global".equals(ns)) {
                    if (!PrivilegeSeedManager.hasWriteSecureSettings(ctx)) return null;
                    ok = Settings.Global.putString(cr, key, val);
                } else if ("secure".equals(ns)) {
                    if (!PrivilegeSeedManager.hasWriteSecureSettings(ctx)) return null;
                    ok = Settings.Secure.putString(cr, key, val);
                } else if ("system".equals(ns)) {
                    if (!PrivilegeSeedManager.hasWriteSettings(ctx)) return null;
                    ok = Settings.System.putString(cr, key, val);
                } else {
                    return null;
                }
                return ok ? "(已通过系统授权直接修改 " + ns + ":" + key + "=" + val + ")"
                        : "修改失败：系统拒绝写入 " + ns + ":" + key;
            } catch (Throwable t) {
                return "修改失败: " + t.getMessage();
            }
        }
        return null;
    }

    public static int ensureBgDisplay(int width, int height, int dpi) {
        if (!isShizukuGranted()) return -1;
        IShellService svc = awaitUserService(4500);
        if (svc == null) return -1;
        try {
            return svc.ensureBgDisplay(width, height, dpi);
        } catch (Throwable t) {
            boundService = null;
            return -1;
        }
    }

    public static int getActiveBgDisplayId() {
        if (!isShizukuGranted()) return -1;
        IShellService svc = awaitUserService(2500);
        if (svc == null) return -1;
        try {
            return svc.getActiveBgDisplayId();
        } catch (Throwable t) {
            boundService = null;
            return -1;
        }
    }

    public static String captureBgDisplayJpegBase64(int maxSide, int quality) {
        if (!isShizukuGranted()) return "";
        IShellService svc = awaitUserService(3500);
        if (svc == null) return "";
        try {
            String b64 = svc.captureBgDisplayJpegBase64(maxSide, quality);
            return b64 != null ? b64 : "";
        } catch (Throwable t) {
            boundService = null;
            return "";
        }
    }

    /**
     * 统一屏幕截帧：displayId > 0 走后台虚拟副屏快通道，displayId == 0 优先走 Shizuku UserService
     * 或 Root 内存管道 screencap -p 缩放转 JPEG Base64（零外部临时文件与存储权限依赖）。
     */
    public static String captureDisplayJpegBase64(int displayId, int maxSide, int quality) {
        int clampedSide = maxSide > 128 ? Math.min(1440, maxSide) : LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX;
        int clampedQ = quality >= 30 ? Math.min(95, quality) : 82;
        if (displayId > 0) {
            String bgB64 = captureBgDisplayJpegBase64(clampedSide, clampedQ);
            if (!bgB64.isEmpty()) return bgB64;
        }
        if (isShizukuGranted()) {
            IShellService svc = awaitUserService(3500);
            if (svc != null) {
                try {
                    String b64 = svc.captureDisplayJpegBase64(displayId, clampedSide, clampedQ);
                    if (b64 != null && !b64.trim().isEmpty()) {
                        return b64.trim();
                    }
                } catch (Throwable t) {
                    SelfDiagnostics.log("SCREEN_CAP", "IPC captureDisplayJpegBase64 fallback: " + t.getMessage());
                }
            }
        }
        if (hasSuBinary()) {
            return captureDisplayViaRootPipe(displayId, clampedSide, clampedQ);
        }
        return "";
    }

    private static String captureDisplayViaRootPipe(int displayId, int maxSide, int quality) {
        Process proc = null;
        try {
            String cmd = displayId <= 0
                    ? "/system/bin/screencap -p"
                    : ("/system/bin/screencap -d " + displayId + " -p");
            proc = new ProcessBuilder("su", "-c", cmd).start();
            ByteArrayOutputStream pngBuf = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (java.io.InputStream is = proc.getInputStream()) {
                int n;
                while ((n = is.read(buf)) != -1) {
                    pngBuf.write(buf, 0, n);
                    if (pngBuf.size() > 16 * 1024 * 1024) break;
                }
            }
            proc.waitFor(5, TimeUnit.SECONDS);
            byte[] png = pngBuf.toByteArray();
            if (png.length < 100) return "";
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) return "";
            return encodeScaledBitmapToJpegBase64(bmp, maxSide, quality);
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    static String encodeScaledBitmapToJpegBase64(android.graphics.Bitmap src, int maxSide, int quality) {
        if (src == null) return "";
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            if (w <= 0 || h <= 0) return "";
            int longest = Math.max(w, h);
            android.graphics.Bitmap target = src;
            if (longest > maxSide && maxSide > 0) {
                float ratio = (float) maxSide / longest;
                int nw = Math.max(1, Math.round(w * ratio));
                int nh = Math.max(1, Math.round(h * ratio));
                target = android.graphics.Bitmap.createScaledBitmap(src, nw, nh, true);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            target.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, baos);
            if (target != src) target.recycle();
            src.recycle();
            byte[] bytes = baos.toByteArray();
            return bytes.length > 0 ? android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP) : "";
        } catch (Throwable ignored) {
            try { src.recycle(); } catch (Throwable ignored2) {}
            return "";
        }
    }

    public static void releaseBgDisplay() {
        if (!isShizukuGranted()) return;
        IShellService svc = awaitUserService(2000);
        if (svc == null) return;
        try {
            svc.releaseBgDisplay();
        } catch (Throwable t) {
            boundService = null;
        }
    }

    public static String getBgDisplayDiag() {
        if (!isShizukuGranted()) return "shizuku_not_granted";
        IShellService svc = awaitUserService(2500);
        if (svc == null) return "shell_service_unavailable";
        try {
            String d = svc.getBgDisplayDiag();
            return d != null ? d : "";
        } catch (Throwable t) {
            boundService = null;
            return "ipc_error: " + t.getMessage();
        }
    }

    public static int getBgDisplayWidth() {
        if (!isShizukuGranted()) return 720;
        IShellService svc = awaitUserService(2000);
        if (svc == null) return 720;
        try {
            int w = svc.getBgDisplayWidth();
            return w > 0 ? w : 720;
        } catch (Throwable t) {
            boundService = null;
            return 720;
        }
    }

    public static int getBgDisplayHeight() {
        if (!isShizukuGranted()) return 1600;
        IShellService svc = awaitUserService(2000);
        if (svc == null) return 1600;
        try {
            int h = svc.getBgDisplayHeight();
            return h > 0 ? h : 1600;
        } catch (Throwable t) {
            boundService = null;
            return 1600;
        }
    }

    private static String executeShizukuFallback(String cmd) {
        Process process = null;
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            process = (Process) m.invoke(null, new Object[]{new String[]{"/system/bin/sh", "-c", cmd + " 2>&1"}, null, null});
            if (process == null) {
                return ShellUserService.runLocalProcess(new String[]{"/system/bin/sh", "-c", cmd}, DEFAULT_TIMEOUT_SEC);
            }

            try { process.getOutputStream().close(); } catch (Throwable ignored) {}
            final Process pRef = process;
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Thread t = new Thread(() -> {
                byte[] buf = new byte[4096];
                int n;
                try {
                    while ((n = pRef.getInputStream().read(buf)) != -1) {
                        synchronized (baos) {
                            int remain = 48000 - baos.size();
                            if (remain > 0) baos.write(buf, 0, Math.min(n, remain));
                        }
                    }
                } catch (Throwable ignored) {}
            });
            t.setDaemon(true);
            t.start();
            if (!process.waitFor(DEFAULT_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                t.join(500);
                String partial;
                synchronized (baos) {
                    partial = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
                }
                return (partial.isEmpty() ? "" : partial + "\n") + "命令执行超时已终止。";
            }
            t.join(800);
            String res;
            synchronized (baos) {
                res = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
            }
            return res.isEmpty() ? "(执行完成，无输出)" : res;
        } catch (Throwable e) {
            return ShellUserService.runLocalProcess(new String[]{"/system/bin/sh", "-c", cmd}, DEFAULT_TIMEOUT_SEC);
        } finally {
            if (process != null) {
                try { process.destroy(); } catch (Throwable ignored) {}
            }
        }
    }
}
