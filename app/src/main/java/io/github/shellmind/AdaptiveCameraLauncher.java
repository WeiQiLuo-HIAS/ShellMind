package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 自适应 OEM 原生相机探针 + 全端统一极简「+」附件面板（拍照 / 相册 / 文件）。
 *
 * 多策略容错降级链路：
 * - 策略 A：探测本机可解析 ACTION_IMAGE_CAPTURE 的相机应用，优先系统预装原生相机（FLAG_SYSTEM），
 *   为 FileProvider 输出 URI 显式配置 ClipData、读写授权 Flag，并对所有候选目标包调用 grantUriPermission；
 *   返回后校验文件存在、字节数 > 0 且 BitmapFactory inJustDecodeBounds 宽高合法；
 *   若国产 ROM 忽略 EXTRA_OUTPUT 而将图片放入 data.getData() 或 extras.get("data")，自动兜底落盘取出。
 * - 策略 B：无 EXTRA_OUTPUT 通用拍照 Intent，直接从返回 data / extras 落盘取出并验图。
 * - 策略 C：应用内置 LiveVisionCameraActivity 拍照兜底。
 * - 策略 D：系统相册选择兜底，确保任意机型不黑屏卡死、不吞图。
 */
public final class AdaptiveCameraLauncher {

    public static final int REQ_CAMERA_STRATEGY_A = 26441;
    public static final int REQ_CAMERA_STRATEGY_B = 26442;
    public static final int REQ_CAMERA_STRATEGY_C = 26443;
    public static final int REQ_GALLERY_PICK = 26444;
    public static final int REQ_FILE_PICK = 26445;

    private static final String PREFS_NAME = "shellmind_oem_camera_probe_v1";
    private static final String KEY_PROBE_FAIL_A_COUNT = "fail_a_count";
    private static final String KEY_PROBE_FAIL_B_COUNT = "fail_b_count";
    private static final String KEY_PROBE_LAST_STRATEGY = "last_ok_strategy";
    private static final String KEY_PROBE_UPDATED_MS = "updated_ms";
    private static final long PROBE_EXPIRE_MS = 7L * 24L * 3600L * 1000L;
    private static final int MAX_FALLBACK_COPY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_NORMALIZED_LONG_SIDE = 2400;

    public enum Strategy {
        EXTRA_OUTPUT_SYSTEM,
        GENERIC_NO_OUTPUT,
        BUILTIN_LIVE_VISION,
        GALLERY_FALLBACK
    }

    /** 可单测的候选相机条目模型。 */
    public static final class CameraCandidate {
        public final String packageName;
        public final String activityName;
        public final boolean systemApp;
        public final boolean updatedSystemApp;

        public CameraCandidate(String packageName, String activityName, boolean systemApp, boolean updatedSystemApp) {
            this.packageName = packageName == null ? "" : packageName.trim();
            this.activityName = activityName == null ? "" : activityName.trim();
            this.systemApp = systemApp;
            this.updatedSystemApp = updatedSystemApp;
        }

        public boolean isPreinstalledSystemCamera() {
            return systemApp || updatedSystemApp;
        }
    }

    /** 拍照或相册降级成功后的结构化产出。 */
    public static final class CameraResult {
        public final File imageFile;
        public final Uri contentUri;
        public final String mimeType;
        public final String displayName;
        public final Strategy usedStrategy;
        public final boolean fromGallery;

        public CameraResult(
                File imageFile,
                Uri contentUri,
                String mimeType,
                String displayName,
                Strategy usedStrategy,
                boolean fromGallery
        ) {
            this.imageFile = imageFile;
            this.contentUri = contentUri;
            this.mimeType = mimeType == null || mimeType.trim().isEmpty() ? "image/jpeg" : mimeType.trim();
            this.displayName = displayName == null || displayName.trim().isEmpty()
                    ? (imageFile != null ? imageFile.getName() : "photo.jpg")
                    : displayName.trim();
            this.usedStrategy = usedStrategy != null ? usedStrategy : Strategy.EXTRA_OUTPUT_SYSTEM;
            this.fromGallery = fromGallery;
        }
    }

    public interface CaptureCallback {
        void onCaptured(CameraResult result);
        default void onCancelled() {}
        default void onFailed(String humanReason) {}
    }

    public interface AttachmentSheetCallbacks {
        void onTakePhoto();
        void onPickGallery();
        void onPickFile();
    }

    private static final class PendingCameraSession {
        final CaptureCallback callback;
        final List<String> grantedPackages = new ArrayList<>();
        Strategy currentStrategy;
        Uri pendingOutputUri;
        File pendingOutputFile;
        long startedAtMs;

        PendingCameraSession(CaptureCallback callback) {
            this.callback = callback;
            this.startedAtMs = System.currentTimeMillis();
        }
    }

    private static final Object SESSION_LOCK = new Object();
    private static PendingCameraSession pendingCamera;
    private static Consumer<Intent> pendingGalleryCallback;
    private static Consumer<Intent> pendingFileCallback;

    private AdaptiveCameraLauncher() {}

    // ==================== 1. 纯算法探测排序与降级策略（纯 JVM 可单测） ====================

    /**
     * 排序本机所有候选相机：排除自身包名，严格优先系统预装原生相机（FLAG_SYSTEM / FLAG_UPDATED_SYSTEM_APP），
     * 保留系统返回顺序的相对稳定性。
     */
    public static List<CameraCandidate> rankCameraCandidates(
            List<CameraCandidate> rawCandidates,
            String selfPackageName
    ) {
        if (rawCandidates == null || rawCandidates.isEmpty()) {
            return Collections.emptyList();
        }
        String selfPkg = selfPackageName == null ? "" : selfPackageName.trim();
        List<CameraCandidate> systemList = new ArrayList<>();
        List<CameraCandidate> thirdPartyList = new ArrayList<>();
        Set<String> seenPkg = new LinkedHashSet<>();
        for (CameraCandidate cand : rawCandidates) {
            if (cand == null || cand.packageName.isEmpty()) continue;
            if (!selfPkg.isEmpty() && selfPkg.equals(cand.packageName)) continue;
            if (!seenPkg.add(cand.packageName)) continue;
            if (cand.isPreinstalledSystemCamera()) {
                systemList.add(cand);
            } else {
                thirdPartyList.add(cand);
            }
        }
        List<CameraCandidate> ranked = new ArrayList<>(systemList.size() + thirdPartyList.size());
        ranked.addAll(systemList);
        ranked.addAll(thirdPartyList);
        return Collections.unmodifiableList(ranked);
    }

    /** 根据历史设备探针记录与硬件能力选择起始策略。 */
    public static Strategy chooseInitialStrategy(int strategyAFailCount, int strategyBFailCount, boolean hasCameraCandidate) {
        if (hasCameraCandidate) {
            if (strategyAFailCount < 2) {
                return Strategy.EXTRA_OUTPUT_SYSTEM;
            }
            if (strategyBFailCount < 2) {
                return Strategy.GENERIC_NO_OUTPUT;
            }
        }
        return Strategy.BUILTIN_LIVE_VISION;
    }

    /** 单调递进计算下一级容错降级策略：A -> B -> C -> D。 */
    public static Strategy nextFallbackStrategy(Strategy failedStrategy) {
        if (failedStrategy == null) return Strategy.EXTRA_OUTPUT_SYSTEM;
        switch (failedStrategy) {
            case EXTRA_OUTPUT_SYSTEM:
                return Strategy.GENERIC_NO_OUTPUT;
            case GENERIC_NO_OUTPUT:
                return Strategy.BUILTIN_LIVE_VISION;
            case BUILTIN_LIVE_VISION:
                return Strategy.GALLERY_FALLBACK;
            case GALLERY_FALLBACK:
            default:
                return null;
        }
    }

    /** 校验文件头尾是否已为标准完整 JPEG（FFD8FF 开头且 FFD9 结尾）。 */
    public static boolean hasCleanJpegBounds(File file) {
        if (file == null || !file.isFile() || file.length() < 16L) return false;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] head = new byte[3];
            raf.seek(0L);
            raf.readFully(head);
            byte[] tail = new byte[2];
            raf.seek(file.length() - 2L);
            raf.readFully(tail);
            return (head[0] & 0xFF) == 0xFF
                    && (head[1] & 0xFF) == 0xD8
                    && (head[2] & 0xFF) == 0xFF
                    && (tail[0] & 0xFF) == 0xFF
                    && (tail[1] & 0xFF) == 0xD9;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ==================== 2. 公开拍照 / 相册 / 文件启动入口 ====================

    /**
     * 启动自适应 OEM 原生相机（自动执行 A -> B -> C -> D 探测与容错降级）。
     * 需要在宿主 Activity.onActivityResult 中接入 {@link #handleActivityResult(Activity, int, int, Intent)}。
     */
    public static void launchCamera(Activity activity, CaptureCallback callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || callback == null) {
            return;
        }
        if (AutoStealthGuard.isTrueStealthActive(activity)) {
            Toast.makeText(activity.getApplicationContext(), "当前处于隐私隐身模式，暂不调用相机", Toast.LENGTH_SHORT).show();
            callback.onCancelled();
            return;
        }
        PendingCameraSession session = new PendingCameraSession(callback);
        synchronized (SESSION_LOCK) {
            pendingCamera = session;
        }

        List<CameraCandidate> candidates = probeCameraCandidates(activity);
        SharedPreferences prefs = probePrefs(activity);
        resetExpiredProbeIfNeeded(prefs);
        int failA = prefs.getInt(KEY_PROBE_FAIL_A_COUNT, 0);
        int failB = prefs.getInt(KEY_PROBE_FAIL_B_COUNT, 0);
        Strategy start = chooseInitialStrategy(failA, failB, !candidates.isEmpty());
        launchWithStrategy(activity, session, start, candidates);
    }

    /** 统一启动系统相册选图（支持单选或多选）。 */
    public static void launchGallery(Activity activity, boolean allowMultiple, Consumer<Intent> callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || callback == null) {
            return;
        }
        synchronized (SESSION_LOCK) {
            pendingGalleryCallback = callback;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("image/*");
        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple);
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/jpeg", "image/png", "image/webp"});
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(pick, REQ_GALLERY_PICK);
        } catch (Throwable firstErr) {
            Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("image/*");
            fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple);
            fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                activity.startActivityForResult(Intent.createChooser(fallback, "选择图片"), REQ_GALLERY_PICK);
            } catch (Throwable secondErr) {
                synchronized (SESSION_LOCK) {
                    pendingGalleryCallback = null;
                }
                Toast.makeText(activity.getApplicationContext(), "未找到可用的系统相册", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** 统一启动系统文件选择器（供随身助理等任意入口复用）。 */
    public static void launchFilePicker(Activity activity, boolean allowMultiple, Consumer<Intent> callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || callback == null) {
            return;
        }
        synchronized (SESSION_LOCK) {
            pendingFileCallback = callback;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple);
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/pdf", "text/*", "application/json",
                "application/javascript", "application/yaml",
                "image/png", "image/jpeg", "image/webp", "application/octet-stream"
        });
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(pick, REQ_FILE_PICK);
        } catch (Throwable err) {
            synchronized (SESSION_LOCK) {
                pendingFileCallback = null;
            }
            Toast.makeText(activity.getApplicationContext(), "未找到可用的系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 取消挂起中的拍照/相册/文件回调，防止 Activity 销毁时持有旧引用。 */
    public static void clearPendingSessions() {
        synchronized (SESSION_LOCK) {
            pendingCamera = null;
            pendingGalleryCallback = null;
            pendingFileCallback = null;
        }
    }

    // ==================== 3. 宿主 Activity 极简 1~2 行回调接线口 ====================

    /**
     * 供 MainActivity.onActivityResult 调用：
     * {@code if (AdaptiveCameraLauncher.handleActivityResult(this, requestCode, resultCode, data)) return;}
     */
    public static boolean handleActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_GALLERY_PICK) {
            PendingCameraSession cameraFallback = null;
            Consumer<Intent> galleryCb = null;
            synchronized (SESSION_LOCK) {
                if (pendingCamera != null && pendingCamera.currentStrategy == Strategy.GALLERY_FALLBACK) {
                    cameraFallback = pendingCamera;
                    pendingCamera = null;
                } else {
                    galleryCb = pendingGalleryCallback;
                    pendingGalleryCallback = null;
                }
            }
            if (cameraFallback != null) {
                handleGalleryFallbackResult(activity, cameraFallback, resultCode, data);
                return true;
            }
            if (galleryCb != null && resultCode == Activity.RESULT_OK && data != null) {
                galleryCb.accept(data);
            }
            return true;
        }

        if (requestCode == REQ_FILE_PICK) {
            Consumer<Intent> fileCb;
            synchronized (SESSION_LOCK) {
                fileCb = pendingFileCallback;
                pendingFileCallback = null;
            }
            if (fileCb != null && resultCode == Activity.RESULT_OK && data != null) {
                fileCb.accept(data);
            }
            return true;
        }

        if (requestCode != REQ_CAMERA_STRATEGY_A
                && requestCode != REQ_CAMERA_STRATEGY_B
                && requestCode != REQ_CAMERA_STRATEGY_C) {
            return false;
        }

        PendingCameraSession session;
        synchronized (SESSION_LOCK) {
            session = pendingCamera;
        }
        if (session == null) {
            return true;
        }

        if (requestCode == REQ_CAMERA_STRATEGY_A) {
            handleStrategyAResult(activity, session, resultCode, data);
            return true;
        }
        if (requestCode == REQ_CAMERA_STRATEGY_B) {
            handleStrategyBResult(activity, session, resultCode, data);
            return true;
        }
        handleStrategyCResult(activity, session, resultCode, data);
        return true;
    }

    /**
     * 可选接线（供 MainActivity.onNewIntent 调用）：
     * 若策略 C 降级到 LiveVisionCameraActivity 并经由 ACTION_VISUAL_ASK_RESULT 返回抓拍图，接管并交付给当前拍照回调。
     */
    public static boolean handleNewIntentIfVisualCapture(Activity activity, Intent intent) {
        if (activity == null || intent == null) return false;
        PendingCameraSession session;
        synchronized (SESSION_LOCK) {
            session = pendingCamera;
            if (session == null || session.currentStrategy != Strategy.BUILTIN_LIVE_VISION) {
                return false;
            }
            pendingCamera = null;
        }
        String imagePath = intent.getStringExtra("image_path");
        if (imagePath == null || imagePath.trim().isEmpty()) {
            imagePath = intent.getStringExtra("saved_image_path");
        }
        File f = (imagePath != null && !imagePath.trim().isEmpty()) ? new File(imagePath.trim()) : null;
        if (f != null && isValidDecodedImage(f)) {
            deliverNormalizedCaptureAsync(activity, session, f, Strategy.BUILTIN_LIVE_VISION, false);
            return true;
        }
        fallbackToNextStrategy(activity, session, Strategy.BUILTIN_LIVE_VISION, "内置相机未返回有效图片");
        return true;
    }

    // ==================== 4. 多策略执行与探针校验实现 ====================

    private static void launchWithStrategy(
            Activity activity,
            PendingCameraSession session,
            Strategy strategy,
            List<CameraCandidate> preprobed
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            clearIfSame(session);
            return;
        }
        if (strategy == null) {
            clearIfSame(session);
            Toast.makeText(activity.getApplicationContext(), "当前设备无法完成拍照，请稍后重试或手动从相册选图", Toast.LENGTH_LONG).show();
            session.callback.onFailed("当前设备无法完成拍照");
            return;
        }
        session.currentStrategy = strategy;
        session.startedAtMs = System.currentTimeMillis();

        switch (strategy) {
            case EXTRA_OUTPUT_SYSTEM:
                launchStrategyA(activity, session, preprobed != null ? preprobed : probeCameraCandidates(activity));
                break;
            case GENERIC_NO_OUTPUT:
                launchStrategyB(activity, session, preprobed != null ? preprobed : probeCameraCandidates(activity));
                break;
            case BUILTIN_LIVE_VISION:
                launchStrategyC(activity, session);
                break;
            case GALLERY_FALLBACK:
                launchStrategyD(activity, session);
                break;
        }
    }

    private static void launchStrategyA(
            Activity activity,
            PendingCameraSession session,
            List<CameraCandidate> candidates
    ) {
        Uri captureUri = CameraCaptureProvider.createCaptureUri(activity);
        File captureFile = CameraCaptureProvider.resolveCaptureFile(activity, captureUri);
        if (captureUri == null || captureFile == null) {
            recordProbeFailure(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
            fallbackToNextStrategy(activity, session, Strategy.EXTRA_OUTPUT_SYSTEM, "无法创建临时拍照文件");
            return;
        }
        session.pendingOutputUri = captureUri;
        session.pendingOutputFile = captureFile;
        session.grantedPackages.clear();

        String action = MediaStore.ACTION_IMAGE_CAPTURE;
        if (candidates.isEmpty() && canResolveAction(activity, MediaStore.ACTION_IMAGE_CAPTURE_SECURE)) {
            action = MediaStore.ACTION_IMAGE_CAPTURE_SECURE;
            candidates = probeCandidatesForAction(activity, action);
        }

        Intent intent = new Intent(action);
        intent.putExtra(MediaStore.EXTRA_OUTPUT, captureUri);
        intent.setClipData(ClipData.newRawUri("camera_capture", captureUri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

        // 为所有候选相机应用显式授予读写权限，覆盖不同 OEM 对 ClipData 与 EXTRA_OUTPUT 的权限差异
        for (CameraCandidate cand : candidates) {
            try {
                activity.grantUriPermission(
                        cand.packageName,
                        captureUri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                session.grantedPackages.add(cand.packageName);
            } catch (Throwable ignored) {}
        }

        // 优先显式拉起系统预装原生相机（FLAG_SYSTEM），避免被第三方美颜/扫描应用劫持或兼容崩溃
        CameraCandidate preferredSystem = null;
        for (CameraCandidate cand : candidates) {
            if (cand.isPreinstalledSystemCamera()) {
                preferredSystem = cand;
                break;
            }
        }
        if (preferredSystem != null) {
            intent.setPackage(preferredSystem.packageName);
        }

        try {
            activity.startActivityForResult(intent, REQ_CAMERA_STRATEGY_A);
            return;
        } catch (Throwable firstErr) {
            if (preferredSystem != null) {
                // 若指定包名受 ROM 限制失败，去掉包名限制重试通用系统解析一次
                intent.setPackage(null);
                try {
                    activity.startActivityForResult(intent, REQ_CAMERA_STRATEGY_A);
                    return;
                } catch (Throwable ignored) {}
            }
        }

        cleanupPendingOutput(activity, session);
        recordProbeFailure(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
        fallbackToNextStrategy(activity, session, Strategy.EXTRA_OUTPUT_SYSTEM, "系统原生相机启动异常");
    }

    private static void launchStrategyB(
            Activity activity,
            PendingCameraSession session,
            List<CameraCandidate> candidates
    ) {
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        CameraCandidate preferredSystem = null;
        for (CameraCandidate cand : candidates) {
            if (cand.isPreinstalledSystemCamera()) {
                preferredSystem = cand;
                break;
            }
        }
        if (preferredSystem != null) {
            intent.setPackage(preferredSystem.packageName);
        }
        try {
            activity.startActivityForResult(intent, REQ_CAMERA_STRATEGY_B);
            return;
        } catch (Throwable firstErr) {
            if (preferredSystem != null) {
                intent.setPackage(null);
                try {
                    activity.startActivityForResult(intent, REQ_CAMERA_STRATEGY_B);
                    return;
                } catch (Throwable ignored) {}
            }
        }
        recordProbeFailure(activity, Strategy.GENERIC_NO_OUTPUT);
        fallbackToNextStrategy(activity, session, Strategy.GENERIC_NO_OUTPUT, "通用相机启动异常");
    }

    private static void launchStrategyC(Activity activity, PendingCameraSession session) {
        boolean hasHardware = false;
        try {
            PackageManager pm = activity.getPackageManager();
            hasHardware = pm != null && (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                    || pm.hasSystemFeature(PackageManager.FEATURE_CAMERA));
        } catch (Throwable ignored) {}

        if (!hasHardware) {
            fallbackToNextStrategy(activity, session, Strategy.BUILTIN_LIVE_VISION, "设备未检测到可用相机硬件");
            return;
        }
        try {
            Intent intent = new Intent(activity, LiveVisionCameraActivity.class);
            intent.setAction(LiveVisionCameraActivity.ACTION_LIVE_VISION_CAMERA);
            intent.putExtra(LiveVisionCameraActivity.EXTRA_INITIAL_MODE, LiveVisionCameraActivity.MODE_LOOK_AND_ASK);
            activity.startActivityForResult(intent, REQ_CAMERA_STRATEGY_C);
            Toast.makeText(activity.getApplicationContext(), "已自动切换至应用内置相机拍照", Toast.LENGTH_SHORT).show();
            return;
        } catch (Throwable ignored) {}
        fallbackToNextStrategy(activity, session, Strategy.BUILTIN_LIVE_VISION, "内置相机启动异常");
    }

    private static void launchStrategyD(Activity activity, PendingCameraSession session) {
        Toast.makeText(activity.getApplicationContext(), "系统相机暂不可用，已自动切换为从相册选图", Toast.LENGTH_SHORT).show();
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("image/*");
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/jpeg", "image/png", "image/webp"});
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(pick, REQ_GALLERY_PICK);
            return;
        } catch (Throwable ignored) {}

        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
        fallback.addCategory(Intent.CATEGORY_OPENABLE);
        fallback.setType("image/*");
        fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(Intent.createChooser(fallback, "选择图片"), REQ_GALLERY_PICK);
        } catch (Throwable err) {
            clearIfSame(session);
            session.callback.onFailed("未能打开相机或相册，请检查系统权限");
        }
    }

    private static void handleStrategyAResult(
            Activity activity,
            PendingCameraSession session,
            int resultCode,
            Intent data
    ) {
        final File outFile = session.pendingOutputFile;
        revokeGrantedUris(activity, session);

        if (resultCode != Activity.RESULT_OK) {
            // 部分 ROM 取消拍照时仅创建了 0 字节文件；若未落盘有效图则视为主动取消，不误弹降级
            if (outFile != null && isValidDecodedImage(outFile)) {
                clearIfSame(session);
                recordProbeSuccess(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
                deliverNormalizedCaptureAsync(activity, session, outFile, Strategy.EXTRA_OUTPUT_SYSTEM, false);
                return;
            }
            cleanupPendingOutput(activity, session);
            clearIfSame(session);
            session.callback.onCancelled();
            return;
        }

        // 1. 主探测：校验 EXTRA_OUTPUT 文件是否真实落盘且 BitmapFactory 宽高合法
        if (outFile != null && isValidDecodedImage(outFile)) {
            clearIfSame(session);
            recordProbeSuccess(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
            deliverNormalizedCaptureAsync(activity, session, outFile, Strategy.EXTRA_OUTPUT_SYSTEM, false);
            return;
        }

        // 2. 国产 ROM 忽略 EXTRA_OUTPUT 兜底：从 data.getData() 或 extras.get("data") Bitmap 抢救落盘
        File rescued = rescueImageFromResultIntent(activity, data, "oem_rescue_a");
        cleanupPendingOutput(activity, session);
        if (rescued != null && isValidDecodedImage(rescued)) {
            clearIfSame(session);
            recordProbeSuccess(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
            deliverNormalizedCaptureAsync(activity, session, rescued, Strategy.EXTRA_OUTPUT_SYSTEM, false);
            return;
        }

        // 3. 策略 A 探针校验失败（返回空文件或被吞图）：记录失败并无感降级至策略 B
        recordProbeFailure(activity, Strategy.EXTRA_OUTPUT_SYSTEM);
        fallbackToNextStrategy(activity, session, Strategy.EXTRA_OUTPUT_SYSTEM, "原相机未返回有效图片");
    }

    private static void handleStrategyBResult(
            Activity activity,
            PendingCameraSession session,
            int resultCode,
            Intent data
    ) {
        if (resultCode != Activity.RESULT_OK) {
            clearIfSame(session);
            session.callback.onCancelled();
            return;
        }
        File rescued = rescueImageFromResultIntent(activity, data, "oem_camera_b");
        if (rescued != null && isValidDecodedImage(rescued)) {
            clearIfSame(session);
            recordProbeSuccess(activity, Strategy.GENERIC_NO_OUTPUT);
            deliverNormalizedCaptureAsync(activity, session, rescued, Strategy.GENERIC_NO_OUTPUT, false);
            return;
        }
        recordProbeFailure(activity, Strategy.GENERIC_NO_OUTPUT);
        fallbackToNextStrategy(activity, session, Strategy.GENERIC_NO_OUTPUT, "通用相机未返回有效图片");
    }

    private static void handleStrategyCResult(
            Activity activity,
            PendingCameraSession session,
            int resultCode,
            Intent data
    ) {
        File rescued = rescueImageFromResultIntent(activity, data, "builtin_camera_c");
        if (rescued == null) {
            rescued = findNewestCapturedMediaSince(activity, session.startedAtMs - 1000L);
        }
        if (rescued != null && isValidDecodedImage(rescued)) {
            clearIfSame(session);
            recordProbeSuccess(activity, Strategy.BUILTIN_LIVE_VISION);
            deliverNormalizedCaptureAsync(activity, session, rescued, Strategy.BUILTIN_LIVE_VISION, false);
            return;
        }
        if (resultCode == Activity.RESULT_CANCELED) {
            clearIfSame(session);
            session.callback.onCancelled();
            return;
        }
        fallbackToNextStrategy(activity, session, Strategy.BUILTIN_LIVE_VISION, "内置相机未获取到图片");
    }

    private static void handleGalleryFallbackResult(
            Activity activity,
            PendingCameraSession session,
            int resultCode,
            Intent data
    ) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            session.callback.onCancelled();
            return;
        }
        File rescued = rescueImageFromResultIntent(activity, data, "gallery_fallback");
        if (rescued != null && isValidDecodedImage(rescued)) {
            deliverNormalizedCaptureAsync(activity, session, rescued, Strategy.GALLERY_FALLBACK, true);
            return;
        }
        session.callback.onFailed("未能读取所选图片，请重新选择");
    }

    private static void fallbackToNextStrategy(
            Activity activity,
            PendingCameraSession session,
            Strategy failed,
            String reason
    ) {
        Strategy next = nextFallbackStrategy(failed);
        if (next == null) {
            clearIfSame(session);
            Toast.makeText(activity.getApplicationContext(), reason + "，请改用相册选图", Toast.LENGTH_LONG).show();
            session.callback.onFailed(reason);
            return;
        }
        launchWithStrategy(activity, session, next, null);
    }

    private static void clearIfSame(PendingCameraSession session) {
        synchronized (SESSION_LOCK) {
            if (pendingCamera == session) {
                pendingCamera = null;
            }
        }
    }

    // ==================== 5. 严格探针验图、兜底落盘与标准 JPEG 归一化 ====================

    /** 严格探针验证：文件存在、字节数 > 0 且 BitmapFactory inJustDecodeBounds 解出合法宽高。 */
    public static boolean isValidDecodedImage(File file) {
        if (file == null || !file.isFile() || file.length() <= 0L) {
            return false;
        }
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            return opts.outWidth > 0 && opts.outHeight > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File rescueImageFromResultIntent(Activity activity, Intent data, String prefix) {
        if (activity == null || data == null) return null;
        File dir = ensureCaptureDir(activity);
        if (dir == null) return null;

        // 优先尝试 data.getData() 或 ClipData 中的 Uri
        Uri uri = data.getData();
        if (uri == null && data.getClipData() != null && data.getClipData().getItemCount() > 0) {
            uri = data.getClipData().getItemAt(0).getUri();
        }
        if (uri != null) {
            File copied = copyUriToTempFile(activity.getContentResolver(), uri, dir, prefix);
            if (copied != null && isValidDecodedImage(copied)) {
                return copied;
            }
            if (copied != null) copied.delete();
        }

        // 检查字符串路径（如内置相机扩展字段）
        String directPath = data.getStringExtra("image_path");
        if (directPath != null && !directPath.trim().isEmpty()) {
            File f = new File(directPath.trim());
            if (isValidDecodedImage(f)) return f;
        }

        // 兜底从 extras.get("data") 取出缩略/内联 Bitmap 落盘
        Bundle extras = data.getExtras();
        if (extras != null) {
            Object raw = extras.get("data");
            if (raw instanceof Bitmap) {
                Bitmap bmp = (Bitmap) raw;
                if (!bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
                    File out = new File(dir, prefix + "_" + System.currentTimeMillis() + ".jpg");
                    if (writeBitmapAsCleanJpeg(bmp, out, 92)) {
                        return out;
                    }
                    out.delete();
                }
            }
        }
        return null;
    }

    private static File copyUriToTempFile(ContentResolver resolver, Uri uri, File dir, String prefix) {
        if (resolver == null || uri == null || dir == null) return null;
        File out = new File(dir, prefix + "_" + System.currentTimeMillis() + ".jpg");
        boolean ok = false;
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) return null;
            byte[] buf = new byte[32768];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FALLBACK_COPY_BYTES) return null;
                fos.write(buf, 0, n);
            }
            fos.flush();
            ok = total > 0;
            return ok ? out : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (!ok && out.exists()) out.delete();
        }
    }

    private static File findNewestCapturedMediaSince(Context ctx, long sinceMs) {
        if (ctx == null) return null;
        File dir = ChatAttachmentMedia.getMediaDir(ctx.getApplicationContext());
        if (dir == null || !dir.isDirectory()) return null;
        File[] list = dir.listFiles();
        if (list == null) return null;
        File newest = null;
        long newestTs = sinceMs;
        for (File f : list) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (!(n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp"))) {
                continue;
            }
            if (f.lastModified() >= newestTs && isValidDecodedImage(f)) {
                newestTs = f.lastModified();
                newest = f;
            }
        }
        return newest;
    }

    /**
     * 后台规范化拍照产物：
     * - 校验大小（<= 7.5 MiB）与 JPEG 完整起止字节（FFD8FF..FFD9）；
     * - 若部分国产 ROM 相机拍出的照片带有尾随 XMP/LivePhoto 数据或体积过大，自动纠偏旋转并重编码为干净 JPEG，
     *   保证 100% 通过 ConversationMaterials.validate 校验且不爆内存。
     */
    private static void deliverNormalizedCaptureAsync(
            Activity activity,
            PendingCameraSession session,
            File rawFile,
            Strategy usedStrategy,
            boolean fromGallery
    ) {
        final Context appCtx = activity.getApplicationContext();
        AppExecutors.runBackground(() -> {
            File ready = normalizeToCleanJpegIfNeeded(appCtx, rawFile);
            if (ready == null || !isValidDecodedImage(ready)) {
                AppExecutors.postMain(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        session.callback.onFailed("照片文件校验未通过，请重试");
                    }
                });
                return;
            }
            String displayName = "photo_" + System.currentTimeMillis() + ".jpg";
            Uri shareUri = null;
            try {
                shareUri = Uri.fromFile(ready);
            } catch (Throwable ignored) {}
            CameraResult result = new CameraResult(
                    ready, shareUri, "image/jpeg", displayName, usedStrategy, fromGallery);
            AppExecutors.postMain(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    session.callback.onCaptured(result);
                }
            });
        });
    }

    private static File normalizeToCleanJpegIfNeeded(Context ctx, File rawFile) {
        if (rawFile == null || !rawFile.isFile() || rawFile.length() <= 0L) return null;
        boolean cleanJpeg = hasCleanJpegBounds(rawFile);
        boolean sizeSafe = rawFile.length() <= (7L * 1024L * 1024L);
        int rotationDeg = readExifRotationDegrees(rawFile);
        if (cleanJpeg && sizeSafe && rotationDeg == 0) {
            return rawFile;
        }
        File dir = ensureCaptureDir(ctx);
        if (dir == null) return cleanJpeg ? rawFile : null;

        Bitmap decoded = null;
        Bitmap rotated = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(rawFile.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / sample > MAX_NORMALIZED_LONG_SIDE) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            decoded = BitmapFactory.decodeFile(rawFile.getAbsolutePath(), opts);
            if (decoded == null) return cleanJpeg ? rawFile : null;

            Bitmap target = decoded;
            if (rotationDeg != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotationDeg);
                rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), m, true);
                if (rotated != null) target = rotated;
            }

            File out = new File(dir, "normalized_" + System.currentTimeMillis() + ".jpg");
            int quality = 90;
            for (int attempt = 0; attempt < 3; attempt++) {
                if (writeBitmapAsCleanJpeg(target, out, quality)
                        && out.length() <= (7L * 1024L * 1024L)
                        && hasCleanJpegBounds(out)) {
                    return out;
                }
                quality = Math.max(68, quality - 12);
            }
            if (out.exists()) out.delete();
            return cleanJpeg ? rawFile : null;
        } catch (Throwable ignored) {
            return cleanJpeg ? rawFile : null;
        } finally {
            if (rotated != null && rotated != decoded && !rotated.isRecycled()) {
                rotated.recycle();
            }
            if (decoded != null && !decoded.isRecycled()) {
                decoded.recycle();
            }
        }
    }

    private static int readExifRotationDegrees(File file) {
        if (file == null || !file.isFile()) return 0;
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            int orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean writeBitmapAsCleanJpeg(Bitmap bmp, File out, int quality) {
        if (bmp == null || bmp.isRecycled() || out == null) return false;
        try (FileOutputStream fos = new FileOutputStream(out)) {
            boolean ok = bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
            fos.flush();
            return ok && out.isFile() && out.length() > 16L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File ensureCaptureDir(Context ctx) {
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), "camera_captures");
        if (!dir.exists() && !dir.mkdirs()) return null;
        return dir;
    }

    private static void revokeGrantedUris(Activity activity, PendingCameraSession session) {
        if (activity == null || session == null || session.pendingOutputUri == null) return;
        for (String pkg : session.grantedPackages) {
            try {
                activity.revokeUriPermission(
                        pkg,
                        session.pendingOutputUri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {}
        }
        session.grantedPackages.clear();
    }

    private static void cleanupPendingOutput(Activity activity, PendingCameraSession session) {
        revokeGrantedUris(activity, session);
        if (session != null && session.pendingOutputFile != null && session.pendingOutputFile.exists()) {
            try { session.pendingOutputFile.delete(); } catch (Throwable ignored) {}
        }
        if (session != null) {
            session.pendingOutputUri = null;
            session.pendingOutputFile = null;
        }
    }

    // ==================== 6. 包可见性探测与设备探针持久化 ====================

    public static List<CameraCandidate> probeCameraCandidates(Context ctx) {
        return probeCandidatesForAction(ctx, MediaStore.ACTION_IMAGE_CAPTURE);
    }

    private static List<CameraCandidate> probeCandidatesForAction(Context ctx, String action) {
        if (ctx == null || action == null || action.isEmpty()) return Collections.emptyList();
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return Collections.emptyList();
        Intent probe = new Intent(action);
        List<ResolveInfo> resolved = null;
        try {
            resolved = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (Throwable ignored) {}
        if (resolved == null || resolved.isEmpty()) {
            try {
                resolved = pm.queryIntentActivities(probe, 0);
            } catch (Throwable ignored) {}
        }
        if (resolved == null || resolved.isEmpty()) return Collections.emptyList();
        List<CameraCandidate> list = new ArrayList<>(resolved.size());
        for (ResolveInfo ri : resolved) {
            if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
            int flags = ri.activityInfo.applicationInfo != null ? ri.activityInfo.applicationInfo.flags : 0;
            boolean isSys = (flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean isUpdatedSys = (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            list.add(new CameraCandidate(
                    ri.activityInfo.packageName,
                    ri.activityInfo.name,
                    isSys,
                    isUpdatedSys));
        }
        return rankCameraCandidates(list, ctx.getPackageName());
    }

    private static boolean canResolveAction(Context ctx, String action) {
        return !probeCandidatesForAction(ctx, action).isEmpty();
    }

    private static SharedPreferences probePrefs(Context ctx) {
        String fingerprint = (Build.MANUFACTURER + "_" + Build.MODEL + "_" + Build.VERSION.SDK_INT)
                .replaceAll("[^A-Za-z0-9_]", "_");
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME + "_" + fingerprint, Context.MODE_PRIVATE);
    }

    private static void resetExpiredProbeIfNeeded(SharedPreferences prefs) {
        long last = prefs.getLong(KEY_PROBE_UPDATED_MS, 0L);
        if (last > 0L && (System.currentTimeMillis() - last) > PROBE_EXPIRE_MS) {
            prefs.edit().clear().apply();
        }
    }

    private static void recordProbeSuccess(Context ctx, Strategy strategy) {
        if (ctx == null || strategy == null) return;
        SharedPreferences prefs = probePrefs(ctx);
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_PROBE_LAST_STRATEGY, strategy.name());
        ed.putLong(KEY_PROBE_UPDATED_MS, System.currentTimeMillis());
        if (strategy == Strategy.EXTRA_OUTPUT_SYSTEM) {
            ed.putInt(KEY_PROBE_FAIL_A_COUNT, 0);
        } else if (strategy == Strategy.GENERIC_NO_OUTPUT) {
            ed.putInt(KEY_PROBE_FAIL_B_COUNT, 0);
        }
        ed.apply();
    }

    private static void recordProbeFailure(Context ctx, Strategy strategy) {
        if (ctx == null || strategy == null) return;
        SharedPreferences prefs = probePrefs(ctx);
        SharedPreferences.Editor ed = prefs.edit();
        ed.putLong(KEY_PROBE_UPDATED_MS, System.currentTimeMillis());
        if (strategy == Strategy.EXTRA_OUTPUT_SYSTEM) {
            ed.putInt(KEY_PROBE_FAIL_A_COUNT, prefs.getInt(KEY_PROBE_FAIL_A_COUNT, 0) + 1);
        } else if (strategy == Strategy.GENERIC_NO_OUTPUT) {
            ed.putInt(KEY_PROBE_FAIL_B_COUNT, prefs.getInt(KEY_PROBE_FAIL_B_COUNT, 0) + 1);
        }
        ed.apply();
    }

    // ==================== 7. 全端统一极简「+」按钮与底部 3 项面板（拍照 / 相册 / 文件） ====================

    /**
     * 统一极简圆润「+」按钮（40dp x 40dp 圆形单色线性图标，供单聊 / 群聊 / 随身助理共用）。
     */
    public static FrameLayout createUnifiedPlusButton(
            Activity activity,
            ThemeManager theme,
            String contentDescription,
            View.OnClickListener onClick
    ) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(activity);
        float d = activity.getResources().getDisplayMetrics().density;
        int sizePx = Math.round(40 * d);

        FrameLayout btn = new FrameLayout(activity);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ThemeManager.parseColorSafe(t.bg, Color.WHITE));
        bg.setStroke(Math.max(1, Math.round(0.8f * d)), ThemeManager.parseColorSafe(t.border, Color.LTGRAY));
        btn.setBackground(bg);
        btn.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        btn.setContentDescription(contentDescription != null && !contentDescription.isEmpty()
                ? contentDescription : "添加附件：拍照、相册或文件");

        ImageView plusIcon = new ImageView(activity);
        plusIcon.setImageDrawable(MonoIcons.create(
                activity,
                MonoIcons.Icon.PLUS,
                19,
                ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK)));
        int iconPx = Math.round(19 * d);
        btn.addView(plusIcon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
        btn.setOnClickListener(onClick);
        return btn;
    }

    /**
     * 统一极简底部 3 项附件面板：严格仅展示「拍照 / 相册 / 文件」三项（零杂项、零裸 AlertDialog、零彩色 Emoji）。
     */
    public static Dialog showUnifiedPlusSheet(
            Activity activity,
            ThemeManager theme,
            AttachmentSheetCallbacks callbacks
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || callbacks == null) {
            return null;
        }
        ThemeManager t = theme != null ? theme : ThemeManager.load(activity);
        float d = activity.getResources().getDisplayMetrics().density;
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSecondary = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
        int surfaceColor = ThemeManager.parseColorSafe(t.surface, Color.WHITE);
        int tileBgColor = ThemeManager.parseColorSafe(t.bg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(t.border, Color.LTGRAY);
        int accentText = ThemeManager.parseColorSafe(t.accentTextHex(), Color.DKGRAY);

        Dialog sheet = new Dialog(activity, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Math.round(16 * d), Math.round(12 * d), Math.round(16 * d), Math.round(18 * d));
        GradientDrawable cardBg = new GradientDrawable();
        float rTop = Math.round(22 * d);
        cardBg.setCornerRadii(new float[]{rTop, rTop, rTop, rTop, 0f, 0f, 0f, 0f});
        cardBg.setColor(surfaceColor);
        card.setBackground(cardBg);

        // 顶部柔和拉手条
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Math.round(99 * d));
        handleBg.setColor(borderColor);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Math.round(36 * d), Math.round(4 * d));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = Math.round(14 * d);
        card.addView(handle, hlp);

        // 严格仅 3 项等宽入口：拍照 / 相册 / 文件
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setGravity(Gravity.CENTER_VERTICAL);
        grid.setBaselineAligned(false);

        grid.addView(buildSheetActionTile(activity, MonoIcons.Icon.CAMERA, "拍照",
                tileBgColor, borderColor, accentText, textPrimary, d, () -> {
                    sheet.dismiss();
                    callbacks.onTakePhoto();
                }), sheetTileLayoutParams(d, false));

        grid.addView(buildSheetActionTile(activity, MonoIcons.Icon.IMAGE, "相册",
                tileBgColor, borderColor, accentText, textPrimary, d, () -> {
                    sheet.dismiss();
                    callbacks.onPickGallery();
                }), sheetTileLayoutParams(d, true));

        grid.addView(buildSheetActionTile(activity, MonoIcons.Icon.FILE, "文件",
                tileBgColor, borderColor, accentText, textPrimary, d, () -> {
                    sheet.dismiss();
                    callbacks.onPickFile();
                }), sheetTileLayoutParams(d, true));

        card.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView cancel = new TextView(activity);
        cancel.setText("取消");
        cancel.setTextSize(13.8f);
        cancel.setGravity(Gravity.CENTER);
        cancel.setTextColor(textSecondary);
        cancel.setPadding(0, Math.round(12 * d), 0, Math.round(6 * d));
        cancel.setOnClickListener(v -> sheet.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Math.round(8 * d);
        card.addView(cancel, clp);

        sheet.setContentView(card);
        sheet.setCanceledOnTouchOutside(true);
        sheet.show();
        Window win = sheet.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setGravity(Gravity.BOTTOM);
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return sheet;
    }

    private static LinearLayout.LayoutParams sheetTileLayoutParams(float d, boolean marginStart) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (marginStart) {
            lp.setMarginStart(Math.round(10 * d));
        }
        return lp;
    }

    private static LinearLayout buildSheetActionTile(
            Activity activity,
            MonoIcons.Icon icon,
            String labelText,
            int bgColor,
            int borderColor,
            int iconColor,
            int textColor,
            float d,
            Runnable onClick
    ) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(Math.round(8 * d), Math.round(16 * d), Math.round(8 * d), Math.round(14 * d));
        GradientDrawable tileBg = new GradientDrawable();
        tileBg.setCornerRadius(Math.round(16 * d));
        tileBg.setColor(bgColor);
        tileBg.setStroke(Math.max(1, Math.round(0.6f * d)), borderColor);
        tile.setBackground(tileBg);
        tile.setContentDescription(labelText);

        ImageView iv = new ImageView(activity);
        iv.setImageDrawable(MonoIcons.create(activity, icon, 24, iconColor));
        int iconPx = Math.round(24 * d);
        tile.addView(iv, new LinearLayout.LayoutParams(iconPx, iconPx));

        TextView tv = new TextView(activity);
        tv.setText(labelText);
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(textColor);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Math.round(8 * d);
        tile.addView(tv, tlp);

        tile.setOnClickListener(v -> onClick.run());
        return tile;
    }

    /** 将本地照片文件安全拷贝封装为 ConversationMaterials.Item（与文件选择器同口径校验）。 */
    static ConversationMaterials.Item copyImageFileToMaterialItem(
            Context ctx,
            File imageFile,
            String displayName,
            int remainingBytes
    ) throws Exception {
        ConversationMaterials.check(ctx != null && imageFile != null && imageFile.isFile(), "未能读取拍照图片，请重试。");
        File root = new File(ctx.getCacheDir(), "conversation_materials");
        ConversationMaterials.check(root.isDirectory() || root.mkdirs(), "本机无法暂存，请检查可用空间。");
        String safeName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim() : ("photo_" + System.currentTimeMillis() + ".jpg");
        if (!safeName.toLowerCase(Locale.ROOT).endsWith(".jpg")
                && !safeName.toLowerCase(Locale.ROOT).endsWith(".jpeg")
                && !safeName.toLowerCase(Locale.ROOT).endsWith(".png")
                && !safeName.toLowerCase(Locale.ROOT).endsWith(".webp")) {
            safeName = safeName + ".jpg";
        }
        try (FileInputStream fis = new FileInputStream(imageFile)) {
            return ConversationMaterials.Item.copy(root, safeName, "image/jpeg", fis, remainingBytes);
        }
    }
}
