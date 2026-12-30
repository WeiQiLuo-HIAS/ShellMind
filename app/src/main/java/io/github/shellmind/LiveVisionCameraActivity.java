package io.github.shellmind;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.AudioAttributes;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 纯原生 Camera2 + TextureView + ImageReader 应用内实时相机 (LiveVisionCameraActivity)：
 * 零第三方库、一步打开全屏取景，支持前后镜头切换与闪光灯补光，顶部双模式随心切换：
 * 1. 「边看边问」：对标 Look and Ask / 实时视频问答，按下说话或发送文字瞬间自动抓一帧高清画面直发视觉 AI 并实时播报结果；
 * 2. 「实时离线提字」：完全不联网，点按即用随包 LocalOcrEngine 把镜头里的中英文抠出来一键复制、翻译或发给 AI。
 */
public class LiveVisionCameraActivity extends Activity {

    public static final String ACTION_LIVE_VISION_CAMERA = "io.github.shellmind.ACTION_LIVE_VISION_CAMERA";
    public static final String EXTRA_INITIAL_MODE = "live_vision_initial_mode";

    public static final String MODE_LOOK_AND_ASK = "look_and_ask";
    public static final String MODE_LIVE_OCR = "live_ocr";

    public static final String LABEL_MODE_LOOK_AND_ASK = "边看边问";
    public static final String LABEL_MODE_LIVE_OCR = "实时离线提字";

    public static final int DEFAULT_MAX_VISION_LONG_SIDE = 1280;
    public static final int DEFAULT_MAX_PREVIEW_W = 1920;
    public static final int DEFAULT_MAX_PREVIEW_H = 1080;

    private static final int REQ_CAMERA_PERMISSION = 4501;
    private static final int REQ_AUDIO_PERMISSION = 4502;
    private static final long HOLD_TO_TALK_THRESHOLD_MS = 320L;

    private interface FrameReadyCallback {
        void onFrameReady(Bitmap frameBitmap, byte[] jpegBytes);
    }

    // ==================== 公开静态启动与纯算法辅助（供 JVM 单测覆盖） ====================

    public static String normalizeMode(String rawMode) {
        if (rawMode == null) return MODE_LOOK_AND_ASK;
        String clean = rawMode.trim().toLowerCase(Locale.ROOT);
        if (MODE_LIVE_OCR.equals(clean)
                || "ocr".equals(clean)
                || "offline_ocr".equals(clean)
                || clean.contains("提字")) {
            return MODE_LIVE_OCR;
        }
        return MODE_LOOK_AND_ASK;
    }

    public static boolean resolveAutoSpeakDefault(String mode) {
        return MODE_LOOK_AND_ASK.equals(normalizeMode(mode));
    }

    /**
     * 纯 Java 启动参数规格对象（与 buildLaunchIntent 同源，便于纯 JVM 单元测试核对模式切换与意图参数）。
     */
    public static final class LaunchSpec {
        public final String action;
        public final String initialMode;
        public final boolean autoSpeakDefault;

        public LaunchSpec(String rawMode) {
            this.action = ACTION_LIVE_VISION_CAMERA;
            this.initialMode = normalizeMode(rawMode);
            this.autoSpeakDefault = resolveAutoSpeakDefault(this.initialMode);
        }
    }

    public static LaunchSpec buildLaunchSpec(String rawMode) {
        return new LaunchSpec(rawMode);
    }

    public static Intent buildLaunchIntent(Context ctx, String initialMode) {
        LaunchSpec spec = buildLaunchSpec(initialMode);
        Intent intent = new Intent(ctx, LiveVisionCameraActivity.class);
        intent.setAction(spec.action);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(EXTRA_INITIAL_MODE, spec.initialMode);
        return intent;
    }

    public static void launch(Context ctx, String initialMode) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        if (AutoStealthGuard.isTrueStealthActive(app)) {
            Toast.makeText(app, "当前处于隐私隐身模式，退出隐身后即可打开实时相机", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            app.startActivity(buildLaunchIntent(app, initialMode));
        } catch (Throwable err) {
            SelfDiagnostics.log("LIVE_CAM", "launch err: " + err.getMessage());
            Toast.makeText(app, "暂时无法打开实时相机，请检查相机权限后重试", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 计算标准 Camera2 JPEG 输出旋转角：
     * 后置镜头为 (sensorOrientation - displayRotationDeg + 360) % 360，
     * 前置镜头为 (sensorOrientation + displayRotationDeg) % 360。
     */
    public static int computeJpegOrientation(int sensorOrientation, int displayRotationDeg, boolean isFrontFacing) {
        int s = ((sensorOrientation % 360) + 360) % 360;
        int d = ((displayRotationDeg % 360) + 360) % 360;
        if (isFrontFacing) {
            return (s + d) % 360;
        }
        return (s - d + 360) % 360;
    }

    /**
     * 从可用预览分辨率中选出最匹配取景视图长宽比、且不超过上限的最优尺寸 [w, h]。
     */
    public static int[] chooseOptimalPreviewSize(
            int[][] availableSizes,
            int viewW,
            int viewH,
            int maxW,
            int maxH
    ) {
        if (availableSizes == null || availableSizes.length == 0) {
            return new int[]{1280, 720};
        }
        int capW = maxW > 0 ? maxW : DEFAULT_MAX_PREVIEW_W;
        int capH = maxH > 0 ? maxH : DEFAULT_MAX_PREVIEW_H;
        double targetRatio = (viewW > 0 && viewH > 0)
                ? (double) Math.max(viewW, viewH) / (double) Math.min(viewW, viewH)
                : (16.0 / 9.0);

        int[] bestWithin = null;
        double bestWithinScore = Double.MAX_VALUE;
        int[] fallback = null;
        long fallbackArea = Long.MAX_VALUE;

        for (int[] s : availableSizes) {
            if (s == null || s.length < 2 || s[0] <= 0 || s[1] <= 0) continue;
            int w = s[0];
            int h = s[1];
            long area = (long) w * h;
            if (area < fallbackArea) {
                fallbackArea = area;
                fallback = new int[]{w, h};
            }
            if (Math.max(w, h) > Math.max(capW, capH) || Math.min(w, h) > Math.min(capW, capH)) {
                continue;
            }
            double ratio = (double) Math.max(w, h) / (double) Math.min(w, h);
            double ratioDiff = Math.abs(ratio - targetRatio);
            // 优先贴合长宽比，同时偏好更高清晰度
            double score = ratioDiff * 100.0 - (Math.min(w, h) / 10000.0);
            if (score < bestWithinScore) {
                bestWithinScore = score;
                bestWithin = new int[]{w, h};
            }
        }
        if (bestWithin != null) return bestWithin;
        return fallback != null ? fallback : new int[]{1280, 720};
    }

    /**
     * 从 JPEG 静态抓拍分辨率中选出长边最接近且不超过 maxLongSide 的清晰尺寸，避免超高像素机型爆内存。
     */
    public static int[] chooseOptimalCaptureSize(int[][] jpegSizes, int maxLongSide) {
        if (jpegSizes == null || jpegSizes.length == 0) {
            return new int[]{1280, 720};
        }
        int limit = maxLongSide > 320 ? maxLongSide : DEFAULT_MAX_VISION_LONG_SIDE;
        int[] bestFit = null;
        int bestFitLong = -1;
        int[] smallestOver = null;
        int smallestOverLong = Integer.MAX_VALUE;

        for (int[] s : jpegSizes) {
            if (s == null || s.length < 2 || s[0] <= 0 || s[1] <= 0) continue;
            int longSide = Math.max(s[0], s[1]);
            if (longSide <= limit) {
                if (longSide > bestFitLong) {
                    bestFitLong = longSide;
                    bestFit = new int[]{s[0], s[1]};
                }
            } else if (longSide < smallestOverLong) {
                smallestOverLong = longSide;
                smallestOver = new int[]{s[0], s[1]};
            }
        }
        if (bestFit != null) return bestFit;
        return smallestOver != null ? smallestOver : new int[]{1280, 720};
    }

    // ==================== 资源安全封装（可纯 JVM 单元测试） ====================

    static final long CAMERA_CLOSE_LOCK_TIMEOUT_MS = 1500L;

    /**
     * 相机开闭互斥锁护卫：严格匹配 acquire/release 配对，杜绝异常分支未 acquire 却 release 把 permits 击穿成 >1，
     * 且支持有限超时避免 onPause 无限阻塞引发 ANR。
     */
    static final class CameraLockGuard {
        private final Semaphore semaphore = new Semaphore(1);
        private final AtomicBoolean held = new AtomicBoolean(false);

        boolean tryAcquire(long timeoutMs) throws InterruptedException {
            boolean ok = semaphore.tryAcquire(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
            if (ok) {
                held.set(true);
            }
            return ok;
        }

        void releaseIfHeld() {
            if (held.compareAndSet(true, false)) {
                semaphore.release();
            }
        }

        int availablePermits() {
            return semaphore.availablePermits();
        }
    }

    /**
     * 跨线程 Bitmap 引用计数封装：保证 UI 缩略图与后台 OCR 线程共享或替换帧时绝不提前 recycle 引发 UAF 崩溃。
     */
    static final class SafeBitmapRef {
        interface Recycler {
            void recycle(Bitmap bmp);
        }

        private final Bitmap bitmap;
        private final Recycler recycler;
        private final AtomicInteger refCount = new AtomicInteger(1);
        private final AtomicBoolean recycled = new AtomicBoolean(false);

        SafeBitmapRef(Bitmap bitmap) {
            this(bitmap, LiveVisionCameraActivity::recycleQuietly);
        }

        SafeBitmapRef(Bitmap bitmap, Recycler recycler) {
            this.bitmap = bitmap;
            this.recycler = recycler != null ? recycler : LiveVisionCameraActivity::recycleQuietly;
        }

        boolean retain() {
            while (true) {
                int cur = refCount.get();
                if (cur <= 0 || recycled.get()) {
                    return false;
                }
                if (refCount.compareAndSet(cur, cur + 1)) {
                    return true;
                }
            }
        }

        void release() {
            while (true) {
                int cur = refCount.get();
                if (cur <= 0) {
                    return;
                }
                if (refCount.compareAndSet(cur, cur - 1)) {
                    if (cur == 1 && recycled.compareAndSet(false, true)) {
                        if (bitmap != null) {
                            recycler.recycle(bitmap);
                        }
                    }
                    return;
                }
            }
        }

        Bitmap getBitmapIfAlive() {
            if (refCount.get() <= 0 || recycled.get() || bitmap == null) {
                return null;
            }
            try {
                return bitmap.isRecycled() ? null : bitmap;
            } catch (Throwable ignored) {
                return bitmap;
            }
        }

        int getRefCount() {
            return refCount.get();
        }

        boolean isRecycledFlag() {
            return recycled.get();
        }
    }

    static boolean shouldOpenCameraNow(
            boolean hasPermission,
            boolean resumed,
            boolean surfaceAvailable,
            boolean alreadyOpened,
            boolean openingInProgress
    ) {
        return hasPermission && resumed && surfaceAvailable && !alreadyOpened && !openingInProgress;
    }

    // ==================== 运行时成员 ====================

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CameraLockGuard cameraLockGuard = new CameraLockGuard();
    private final Object lockedFrameLock = new Object();

    private String currentMode = MODE_LOOK_AND_ASK;
    private boolean autoSpeakEnabled = true;
    private boolean useFrontCamera = false;
    private boolean torchEnabled = false;
    private boolean flashSupported = false;
    private int sensorOrientation = 90;

    private String backCameraId = "";
    private String frontCameraId = "";
    private String activeCameraId = "";

    private HandlerThread cameraBgThread;
    private Handler cameraBgHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private Surface previewSurface;
    private ImageReader imageReader;
    private Size previewSize = new Size(1280, 720);

    private volatile boolean activityResumed = false;
    private volatile boolean cameraOpenInProgress = false;
    private boolean cameraPermissionRequestPending = false;
    private volatile FrameReadyCallback pendingFrameCallback;
    private final Object captureLock = new Object();

    // 视图控件
    private FrameLayout rootLayout;
    private TextureView textureView;
    private View focusRingView;
    private LinearLayout topContainer;
    private TextView tabLookAndAsk;
    private TextView tabLiveOcr;
    private TextView btnSwitchLens;
    private TextView btnFlashToggle;
    private TextView btnSpeakToggle;
    private TextView tvModeSubHint;

    private LinearLayout permissionPanel;
    private TextView tvPermissionDetail;

    private FrameLayout lockedFrameThumbWrap;
    private ImageView ivLockedFrameThumb;
    private TextView tvLockedFrameTag;

    private LinearLayout liveStatusStrip;
    private TextView tvLiveStatus;

    private LinearLayout bottomControlPanel;
    private LinearLayout textInputRow;
    private EditText etTextQuestion;
    private Button btnPrimaryAction;
    private TextView btnToggleTextInput;

    private LinearLayout resultCard;
    private TextView tvResultTitle;
    private TextView tvResultMeta;
    private TextView tvResultBody;
    private LinearLayout resultActionRow;

    // 实时会话状态
    private volatile boolean visionBusy = false;
    private volatile boolean holdingTalkButton = false;
    private long talkPressDownMs = 0L;
    private SafeBitmapRef lockedFrameRef;
    private volatile byte[] lockedFrameJpegBytes;
    private String lastSavedFramePath = "";
    private String lastQuestionText = "";
    private String lastResultText = "";
    private boolean lastResultWasOcr = false;

    private TextToSpeech localTts;
    private volatile boolean localTtsReady = false;

    // ==================== Activity 生命周期 ====================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        if (getWindow() != null) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.parseColor("#CC0E1311"));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().setDecorFitsSystemWindows(false);
            }
        }

        Intent intent = getIntent();
        currentMode = normalizeMode(intent != null ? intent.getStringExtra(EXTRA_INITIAL_MODE) : null);
        autoSpeakEnabled = resolveAutoSpeakDefault(currentMode);

        discoverCameras();
        buildUi();
        setContentView(rootLayout);
        refreshModeUi();
        initLocalTts();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_INITIAL_MODE)) {
            switchMode(normalizeMode(intent.getStringExtra(EXTRA_INITIAL_MODE)));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        startCameraBackgroundThread();
        if (hasCameraPermission()) {
            cameraPermissionRequestPending = false;
            permissionPanel.setVisibility(View.GONE);
            textureView.setSurfaceTextureListener(surfaceTextureListener);
            tryOpenCameraIfReady();
        } else {
            showPermissionGuide();
            if (!cameraPermissionRequestPending) {
                cameraPermissionRequestPending = true;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION);
            }
        }
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        UniversalVoiceEngine.stopListening(getApplicationContext());
        stopSpeakingNow();
        closeCamera();
        stopCameraBackgroundThread();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        clearLockedFrame();
        if (localTts != null) {
            try {
                localTts.stop();
                localTts.shutdown();
            } catch (Throwable ignored) {}
            localTts = null;
            localTtsReady = false;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_CAMERA_PERMISSION) {
            cameraPermissionRequestPending = false;
            if (granted) {
                permissionPanel.setVisibility(View.GONE);
                // 避免与紧随其后的 onResume 二次并发开相机：仅当已处于 resumed 状态且尚未打开时才触发
                if (activityResumed) {
                    startCameraBackgroundThread();
                    tryOpenCameraIfReady();
                }
            } else {
                showPermissionGuide();
            }
        } else if (requestCode == REQ_AUDIO_PERMISSION) {
            if (granted) {
                startLookAndAskVoiceTurn();
            } else {
                Toast.makeText(getApplicationContext(),
                        "尚未授予麦克风权限，可点右侧「打字问」直接边看边问", Toast.LENGTH_LONG).show();
                setTextInputVisible(true);
            }
        }
    }

    private void tryOpenCameraIfReady() {
        boolean surfaceReady = textureView != null && textureView.isAvailable();
        if (shouldOpenCameraNow(
                hasCameraPermission(),
                activityResumed,
                surfaceReady,
                cameraDevice != null,
                cameraOpenInProgress)) {
            openCamera(textureView.getWidth(), textureView.getHeight());
        }
    }

    // ==================== 界面构建（暖纸白 × 森林青，纯原生 View） ====================

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. 全屏相机取景 TextureView
        textureView = new TextureView(this);
        textureView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        textureView.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                showFocusRingAt(ev.getX(), ev.getY());
                triggerTapFocus();
            }
            return true;
        });
        rootLayout.addView(textureView);

        // 对焦提示光圈
        focusRingView = new View(this);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.RECTANGLE);
        ringBg.setColor(Color.TRANSPARENT);
        ringBg.setStroke(dp(2), Color.parseColor("#3BA387"));
        ringBg.setCornerRadius(dp(12));
        focusRingView.setBackground(ringBg);
        focusRingView.setVisibility(View.GONE);
        rootLayout.addView(focusRingView, new FrameLayout.LayoutParams(dp(64), dp(64)));

        // 2. 顶部双模式切换 + 镜头/闪光灯/播报控制条
        topContainer = new LinearLayout(this);
        topContainer.setOrientation(LinearLayout.VERTICAL);
        topContainer.setPadding(dp(12), dp(14), dp(12), dp(12));
        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xDF0E1311, 0x000E1311});
        topContainer.setBackground(topGrad);

        LinearLayout topToolsRow = new LinearLayout(this);
        topToolsRow.setOrientation(LinearLayout.HORIZONTAL);
        topToolsRow.setBaselineAligned(false);
        topToolsRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnClose = makeSmallTopChip("关闭", "#40FFFFFF", "#F7F7F5");
        btnClose.setOnClickListener(v -> finish());
        topToolsRow.addView(btnClose);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        topToolsRow.addView(spacer);

        btnSpeakToggle = makeSmallTopChip("播报：开", "#991F6F5B", "#F7F7F5");
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.setMarginEnd(dp(6));
        btnSpeakToggle.setLayoutParams(spLp);
        btnSpeakToggle.setOnClickListener(v -> {
            autoSpeakEnabled = !autoSpeakEnabled;
            if (!autoSpeakEnabled) stopSpeakingNow();
            refreshTopToolChips();
        });
        topToolsRow.addView(btnSpeakToggle);

        btnFlashToggle = makeSmallTopChip("闪光灯", "#40FFFFFF", "#F7F7F5");
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flLp.setMarginEnd(dp(6));
        btnFlashToggle.setLayoutParams(flLp);
        btnFlashToggle.setOnClickListener(v -> toggleTorch());
        topToolsRow.addView(btnFlashToggle);

        btnSwitchLens = makeSmallTopChip("切镜头", "#40FFFFFF", "#F7F7F5");
        btnSwitchLens.setOnClickListener(v -> switchFrontBackCamera());
        topToolsRow.addView(btnSwitchLens);

        topContainer.addView(topToolsRow);

        // 双模式分段胶囊
        LinearLayout modeBar = new LinearLayout(this);
        modeBar.setOrientation(LinearLayout.HORIZONTAL);
        modeBar.setBaselineAligned(false);
        modeBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable segBg = new GradientDrawable();
        segBg.setColor(0xB8141A18);
        segBg.setStroke(1, Color.parseColor("#355046"));
        segBg.setCornerRadius(dp(99));
        modeBar.setBackground(segBg);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mbLp.topMargin = dp(10);
        modeBar.setLayoutParams(mbLp);

        tabLookAndAsk = new TextView(this);
        tabLookAndAsk.setText(LABEL_MODE_LOOK_AND_ASK);
        tabLookAndAsk.setTextSize(13f);
        tabLookAndAsk.setTypeface(null, Typeface.BOLD);
        tabLookAndAsk.setGravity(Gravity.CENTER);
        tabLookAndAsk.setPadding(dp(10), dp(8), dp(10), dp(8));
        tabLookAndAsk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabLookAndAsk.setOnClickListener(v -> switchMode(MODE_LOOK_AND_ASK));
        modeBar.addView(tabLookAndAsk);

        tabLiveOcr = new TextView(this);
        tabLiveOcr.setText(LABEL_MODE_LIVE_OCR);
        tabLiveOcr.setTextSize(13f);
        tabLiveOcr.setTypeface(null, Typeface.BOLD);
        tabLiveOcr.setGravity(Gravity.CENTER);
        tabLiveOcr.setPadding(dp(10), dp(8), dp(10), dp(8));
        tabLiveOcr.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabLiveOcr.setOnClickListener(v -> switchMode(MODE_LIVE_OCR));
        modeBar.addView(tabLiveOcr);

        topContainer.addView(modeBar);

        tvModeSubHint = new TextView(this);
        tvModeSubHint.setTextColor(0xDCF7F7F5);
        tvModeSubHint.setTextSize(11.8f);
        tvModeSubHint.setGravity(Gravity.CENTER);
        tvModeSubHint.setPadding(dp(8), dp(6), dp(8), 0);
        topContainer.addView(tvModeSubHint);

        rootLayout.addView(topContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 3. 无相机权限引导卡
        permissionPanel = buildPermissionPanel();
        permissionPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams permLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        permLp.setMargins(dp(24), 0, dp(24), 0);
        rootLayout.addView(permissionPanel, permLp);

        // 4. 说话瞬间锁定的高清帧缩略图徽标（左下浮现）
        lockedFrameThumbWrap = new FrameLayout(this);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setColor(0xE6141A18);
        thumbBg.setStroke(dp(2), Color.parseColor("#3BA387"));
        thumbBg.setCornerRadius(dp(12));
        lockedFrameThumbWrap.setBackground(thumbBg);
        lockedFrameThumbWrap.setPadding(dp(3), dp(3), dp(3), dp(3));
        lockedFrameThumbWrap.setVisibility(View.GONE);

        ivLockedFrameThumb = new ImageView(this);
        ivLockedFrameThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        lockedFrameThumbWrap.addView(ivLockedFrameThumb, new FrameLayout.LayoutParams(dp(76), dp(102)));

        tvLockedFrameTag = new TextView(this);
        tvLockedFrameTag.setText("已锁帧");
        tvLockedFrameTag.setTextColor(Color.parseColor("#F7F7F5"));
        tvLockedFrameTag.setTextSize(10f);
        tvLockedFrameTag.setTypeface(null, Typeface.BOLD);
        tvLockedFrameTag.setBackgroundColor(0xB31F6F5B);
        tvLockedFrameTag.setGravity(Gravity.CENTER);
        tvLockedFrameTag.setPadding(dp(4), dp(2), dp(4), dp(2));
        lockedFrameThumbWrap.addView(tvLockedFrameTag, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        thLp.setMargins(dp(14), 0, 0, dp(140));
        rootLayout.addView(lockedFrameThumbWrap, thLp);

        // 5. 底部交互容器（实时状态条 + 可选打字栏 + 主行动胶囊 + 回答浮卡）
        bottomControlPanel = new LinearLayout(this);
        bottomControlPanel.setOrientation(LinearLayout.VERTICAL);
        bottomControlPanel.setPadding(dp(14), dp(10), dp(14), dp(18));
        GradientDrawable botGrad = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xEA0E1311, 0x000E1311});
        bottomControlPanel.setBackground(botGrad);

        // 实时状态/字幕胶囊
        liveStatusStrip = new LinearLayout(this);
        liveStatusStrip.setOrientation(LinearLayout.HORIZONTAL);
        liveStatusStrip.setGravity(Gravity.CENTER);
        liveStatusStrip.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable stBg = new GradientDrawable();
        stBg.setColor(0xCC16201D);
        stBg.setStroke(1, Color.parseColor("#355C50"));
        stBg.setCornerRadius(dp(14));
        liveStatusStrip.setBackground(stBg);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(10);
        liveStatusStrip.setLayoutParams(stLp);
        liveStatusStrip.setVisibility(View.GONE);

        tvLiveStatus = new TextView(this);
        tvLiveStatus.setTextColor(Color.parseColor("#F7F7F5"));
        tvLiveStatus.setTextSize(13f);
        tvLiveStatus.setMaxLines(3);
        tvLiveStatus.setGravity(Gravity.CENTER);
        liveStatusStrip.addView(tvLiveStatus);
        bottomControlPanel.addView(liveStatusStrip);

        // 回答 / 离线提字结果卡片（暖纸白高对比卡片）
        resultCard = buildResultCard();
        resultCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rcLp.bottomMargin = dp(10);
        resultCard.setLayoutParams(rcLp);
        bottomControlPanel.addView(resultCard);

        // 可选文字提问条（静音场景也能边看边问）
        textInputRow = new LinearLayout(this);
        textInputRow.setOrientation(LinearLayout.HORIZONTAL);
        textInputRow.setBaselineAligned(false);
        textInputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tiLp.bottomMargin = dp(10);
        textInputRow.setLayoutParams(tiLp);
        textInputRow.setVisibility(View.GONE);

        etTextQuestion = new EditText(this);
        etTextQuestion.setHint("对准画面，输入想问的问题…");
        etTextQuestion.setTextColor(Color.parseColor("#F7F7F5"));
        etTextQuestion.setHintTextColor(Color.parseColor("#9BA8A2"));
        etTextQuestion.setTextSize(13.5f);
        etTextQuestion.setSingleLine(true);
        etTextQuestion.setImeOptions(EditorInfo.IME_ACTION_SEND);
        etTextQuestion.setPadding(dp(12), dp(9), dp(12), dp(9));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(0xE618201D);
        etBg.setStroke(1, Color.parseColor("#3BA387"));
        etBg.setCornerRadius(dp(14));
        etTextQuestion.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etLp.setMarginEnd(dp(8));
        etTextQuestion.setLayoutParams(etLp);
        etTextQuestion.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                submitTextLookAndAsk();
                return true;
            }
            return false;
        });
        textInputRow.addView(etTextQuestion);

        Button btnSendTyped = makeCapsuleButton("抓帧提问", "#1F6F5B", "#F7F7F5", "#3BA387");
        btnSendTyped.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        btnSendTyped.setOnClickListener(v -> submitTextLookAndAsk());
        textInputRow.addView(btnSendTyped);
        bottomControlPanel.addView(textInputRow);

        // 主操作行：[主大按钮（按住/点击说话 或 离线提字）] + [打字问]
        LinearLayout primaryRow = new LinearLayout(this);
        primaryRow.setOrientation(LinearLayout.HORIZONTAL);
        primaryRow.setBaselineAligned(false);
        primaryRow.setGravity(Gravity.CENTER_VERTICAL);

        btnPrimaryAction = makeCapsuleButton("按住或点击说话 · 边看边问", "#1F6F5B", "#F7F7F5", "#7AD4BC");
        btnPrimaryAction.setMinHeight(dp(50));
        btnPrimaryAction.setMinimumHeight(dp(50));
        btnPrimaryAction.setTextSize(14.5f);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnPrimaryAction.setLayoutParams(prLp);
        setupPrimaryActionTouchAndClick();
        primaryRow.addView(btnPrimaryAction);

        btnToggleTextInput = makeSmallTopChip("打字问", "#CC1C352E", "#E5F3EE");
        btnToggleTextInput.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kbLp.setMarginStart(dp(8));
        btnToggleTextInput.setLayoutParams(kbLp);
        btnToggleTextInput.setOnClickListener(v -> setTextInputVisible(textInputRow.getVisibility() != View.VISIBLE));
        primaryRow.addView(btnToggleTextInput);

        bottomControlPanel.addView(primaryRow);

        rootLayout.addView(bottomControlPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                topContainer.setPadding(dp(12), Math.max(dp(14), sys.top + dp(8)), dp(12), dp(12));
                int botPad = Math.max(dp(18), Math.max(sys.bottom, ime.bottom) + dp(10));
                bottomControlPanel.setPadding(dp(14), dp(10), dp(14), botPad);
                return insets;
            });
        }
    }

    private LinearLayout buildPermissionPanel() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(ThemeManager.LIGHT_SURFACE));
        bg.setStroke(dp(1), Color.parseColor(ThemeManager.LIGHT_BORDER));
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);

        TextView t = new TextView(this);
        t.setText("需要相机权限以开启实时取景");
        t.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        t.setTextSize(15.5f);
        t.setTypeface(null, Typeface.BOLD);
        card.addView(t);

        tvPermissionDetail = new TextView(this);
        tvPermissionDetail.setText("授予相机权限后，可在应用内一步边看边问或离线提取镜头里的文字，无需来回跳转系统相机。");
        tvPermissionDetail.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT_SUB));
        tvPermissionDetail.setTextSize(13f);
        tvPermissionDetail.setPadding(0, dp(8), 0, dp(14));
        card.addView(tvPermissionDetail);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);

        Button btnGrant = makeCapsuleButton("授予相机权限", ThemeManager.LIGHT_PRIMARY_BG, ThemeManager.LIGHT_PRIMARY_FG, null);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        gLp.setMarginEnd(dp(8));
        btnGrant.setLayoutParams(gLp);
        btnGrant.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION));
        row.addView(btnGrant);

        Button btnClose = makeCapsuleButton("返回", ThemeManager.LIGHT_INPUT_BG, ThemeManager.LIGHT_TEXT, ThemeManager.LIGHT_BORDER);
        btnClose.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        btnClose.setOnClickListener(v -> finish());
        row.addView(btnClose);
        card.addView(row);
        return card;
    }

    private LinearLayout buildResultCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(ThemeManager.LIGHT_BG));
        bg.setStroke(dp(1), Color.parseColor(ThemeManager.LIGHT_PRIMARY_BG));
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);

        tvResultTitle = new TextView(this);
        tvResultTitle.setText("实时视觉回答");
        tvResultTitle.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        tvResultTitle.setTextSize(14f);
        tvResultTitle.setTypeface(null, Typeface.BOLD);
        tvResultTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvResultTitle);

        tvResultMeta = new TextView(this);
        tvResultMeta.setTextColor(Color.parseColor(ThemeManager.LIGHT_ACCENT_TEXT));
        tvResultMeta.setTextSize(11f);
        tvResultMeta.setPadding(dp(8), dp(2), dp(8), dp(2));
        GradientDrawable mBg = new GradientDrawable();
        mBg.setColor(Color.parseColor(ThemeManager.LIGHT_ACCENT_SOFT));
        mBg.setCornerRadius(dp(99));
        tvResultMeta.setBackground(mBg);
        head.addView(tvResultMeta);

        ImageView ivDismiss = new ImageView(this);
        ivDismiss.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 18, Color.parseColor(ThemeManager.LIGHT_TEXT_SUB)));
        ivDismiss.setPadding(dp(8), dp(4), dp(2), dp(4));
        ivDismiss.setOnClickListener(v -> {
            stopSpeakingNow();
            resultCard.setVisibility(View.GONE);
            lockedFrameThumbWrap.setVisibility(View.GONE);
        });
        head.addView(ivDismiss);
        card.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(138));
        sLp.topMargin = dp(8);
        sLp.bottomMargin = dp(10);
        scroll.setLayoutParams(sLp);
        GradientDrawable bodyBg = new GradientDrawable();
        bodyBg.setColor(Color.parseColor(ThemeManager.LIGHT_SURFACE));
        bodyBg.setStroke(1, Color.parseColor(ThemeManager.LIGHT_BORDER));
        bodyBg.setCornerRadius(dp(12));
        scroll.setBackground(bodyBg);

        tvResultBody = new TextView(this);
        tvResultBody.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        tvResultBody.setTextSize(13.5f);
        tvResultBody.setTextIsSelectable(true);
        tvResultBody.setPadding(dp(11), dp(9), dp(11), dp(9));
        scroll.addView(tvResultBody);
        card.addView(scroll);

        resultActionRow = new LinearLayout(this);
        resultActionRow.setOrientation(LinearLayout.HORIZONTAL);
        resultActionRow.setBaselineAligned(false);
        card.addView(resultActionRow);

        return card;
    }

    private void setupPrimaryActionTouchAndClick() {
        btnPrimaryAction.setOnTouchListener((v, ev) -> {
            if (MODE_LIVE_OCR.equals(currentMode)) {
                return false; // 交由 onClick 执行离线提字
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    talkPressDownMs = System.currentTimeMillis();
                    holdingTalkButton = true;
                    if (!UniversalVoiceEngine.isListening() && !visionBusy) {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            holdingTalkButton = false;
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERMISSION);
                            return true;
                        }
                        startLookAndAskVoiceTurn();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    long heldMs = System.currentTimeMillis() - talkPressDownMs;
                    boolean wasHolding = holdingTalkButton;
                    holdingTalkButton = false;
                    if (wasHolding && UniversalVoiceEngine.isListening()) {
                        if (heldMs >= HOLD_TO_TALK_THRESHOLD_MS) {
                            // 长按松手即刻提交语音
                            UniversalVoiceEngine.finishAndCommitNow(getApplicationContext());
                            showLiveStatus("已收音，正在结合画面思考…");
                        } else {
                            // 轻点保持继续聆听，再次轻点按钮时提交
                            btnPrimaryAction.setText("正在聆听… 再点一下结束说话");
                        }
                    } else if (!wasHolding && UniversalVoiceEngine.isListening()) {
                        UniversalVoiceEngine.finishAndCommitNow(getApplicationContext());
                    }
                    return true;
                default:
                    return false;
            }
        });

        btnPrimaryAction.setOnClickListener(v -> {
            if (MODE_LIVE_OCR.equals(currentMode)) {
                runLiveOfflineOcrCapture();
            } else if (UniversalVoiceEngine.isListening()) {
                UniversalVoiceEngine.finishAndCommitNow(getApplicationContext());
            }
        });
    }

    // ==================== 模式切换与 UI 状态同步 ====================

    private void switchMode(String nextMode) {
        String normalized = normalizeMode(nextMode);
        if (normalized.equals(currentMode)) return;
        UniversalVoiceEngine.stopListening(getApplicationContext());
        stopSpeakingNow();
        currentMode = normalized;
        autoSpeakEnabled = resolveAutoSpeakDefault(currentMode);
        setTextInputVisible(false);
        resultCard.setVisibility(View.GONE);
        liveStatusStrip.setVisibility(View.GONE);
        refreshModeUi();
    }

    private void refreshModeUi() {
        boolean isLookAsk = MODE_LOOK_AND_ASK.equals(currentMode);
        styleModeTab(tabLookAndAsk, isLookAsk);
        styleModeTab(tabLiveOcr, !isLookAsk);

        if (isLookAsk) {
            tvModeSubHint.setText("按住或轻点说话，开口瞬间自动抓一帧高清图直发视觉 AI 并播报");
            btnPrimaryAction.setText("按住或点击说话 · 边看边问");
            btnToggleTextInput.setVisibility(View.VISIBLE);
            btnSpeakToggle.setVisibility(View.VISIBLE);
        } else {
            tvModeSubHint.setText("离线可用 · 对准纸页、屏幕或铭牌点按即可提取文字");
            btnPrimaryAction.setText("离线提取镜头文字（零消耗）");
            btnToggleTextInput.setVisibility(View.GONE);
            btnSpeakToggle.setVisibility(View.GONE);
        }
        refreshTopToolChips();
    }

    private void styleModeTab(TextView tab, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (selected) {
            bg.setColor(Color.parseColor("#1F6F5B"));
            tab.setTextColor(Color.parseColor("#F7F7F5"));
        } else {
            bg.setColor(Color.TRANSPARENT);
            tab.setTextColor(Color.parseColor("#B8C7C1"));
        }
        tab.setBackground(bg);
    }

    private void refreshTopToolChips() {
        btnSpeakToggle.setText(autoSpeakEnabled ? "播报：开" : "播报：关");
        GradientDrawable spBg = new GradientDrawable();
        spBg.setColor(autoSpeakEnabled ? 0xCC1F6F5B : 0x55000000);
        spBg.setCornerRadius(dp(99));
        btnSpeakToggle.setBackground(spBg);

        boolean canFlash = flashSupported && !useFrontCamera;
        btnFlashToggle.setAlpha(canFlash ? 1.0f : 0.4f);
        btnFlashToggle.setEnabled(canFlash);
        btnFlashToggle.setText(torchEnabled ? "闪光灯：开" : "闪光灯");
        GradientDrawable flBg = new GradientDrawable();
        flBg.setColor(torchEnabled ? 0xCCF59E0B : 0x40FFFFFF);
        flBg.setCornerRadius(dp(99));
        btnFlashToggle.setBackground(flBg);

        boolean canSwitch = !backCameraId.isEmpty() && !frontCameraId.isEmpty();
        btnSwitchLens.setVisibility(canSwitch ? View.VISIBLE : View.GONE);
        btnSwitchLens.setText(useFrontCamera ? "切后置" : "切前置");
    }

    private void setTextInputVisible(boolean visible) {
        textInputRow.setVisibility(visible ? View.VISIBLE : View.GONE);
        btnToggleTextInput.setText(visible ? "收起" : "打字问");
        if (visible) {
            etTextQuestion.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(etTextQuestion, 0);
        } else {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(etTextQuestion.getWindowToken(), 0);
        }
    }

    // ==================== 边看边问（说话瞬间抓帧 + 视觉 AI + 语音播报） ====================

    private void startLookAndAskVoiceTurn() {
        if (visionBusy) {
            Toast.makeText(getApplicationContext(), "上一轮视觉回答正在生成，请稍等片刻", Toast.LENGTH_SHORT).show();
            return;
        }
        stopSpeakingNow();
        resultCard.setVisibility(View.GONE);
        FeedbackController.pulseListen(this);
        showLiveStatus("已锁定当前镜头画面，请直接说出你的问题…");
        btnPrimaryAction.setText("正在聆听… 松手或再点提交");

        // 说话瞬间异步锁定当前高清帧！
        captureCurrentFrameAsync((bmp, jpegBytes) -> {
            if (isFinishing() || isDestroyed()) {
                recycleQuietly(bmp);
                return;
            }
            storeLockedFrame(bmp, jpegBytes);
        });

        UniversalVoiceEngine.startDirectListening(getApplicationContext(), new UniversalVoiceEngine.VoiceCallback() {
            @Override
            public void onListeningStarted(String engineBadge) {
                showLiveStatus("正在听你说（" + engineBadge + "），说完自动结合锁定画面回答…");
            }

            @Override
            public void onVolumeLevel(int level0To100) {}

            @Override
            public void onPartialTranscript(String partialText) {
                if (partialText != null && !partialText.trim().isEmpty()) {
                    showLiveStatus("“" + partialText.trim() + "…”");
                }
            }

            @Override
            public void onFinalTranscript(String finalText, String engineBadge) {
                btnPrimaryAction.setText("按住或点击说话 · 边看边问");
                String q = finalText != null ? finalText.trim() : "";
                if (q.isEmpty()) {
                    showLiveStatus("未听清问题，请按住按钮重说或点右侧「打字问」");
                    return;
                }
                executeLookAndAskWithCurrentFrame(q, null);
            }

            @Override
            public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                btnPrimaryAction.setText("按住或点击说话 · 边看边问");
                executeLookAndAskWithCurrentFrame("", wavBytes);
            }

            @Override
            public void onSwitchToImeAutoVoice() {
                btnPrimaryAction.setText("按住或点击说话 · 边看边问");
                showLiveStatus("请直接输入你想问镜头画面的问题");
                setTextInputVisible(true);
            }

            @Override
            public void onVoiceError(String errorMsg) {
                btnPrimaryAction.setText("按住或点击说话 · 边看边问");
                if (errorMsg != null && !errorMsg.trim().isEmpty()) {
                    showLiveStatus(errorMsg.trim());
                }
            }
        });
    }

    private void submitTextLookAndAsk() {
        if (visionBusy) return;
        String question = etTextQuestion.getText().toString().trim();
        etTextQuestion.setText("");
        setTextInputVisible(false);
        final String effectiveQ = question.isEmpty()
                ? "请帮我看看眼前镜头里拍到了什么，挑重点说清楚。"
                : question;
        showLiveStatus("正在抓取高清镜头画面…");
        captureCurrentFrameAsync((bmp, jpegBytes) -> {
            if (isFinishing() || isDestroyed()) {
                recycleQuietly(bmp);
                return;
            }
            storeLockedFrame(bmp, jpegBytes);
            executeLookAndAskWithCurrentFrame(effectiveQ, null);
        });
    }

    private void executeLookAndAskWithCurrentFrame(final String spokenText, final byte[] rawWavBytes) {
        if (visionBusy) return;
        visionBusy = true;
        final String questionDisplay = (spokenText != null && !spokenText.trim().isEmpty())
                ? spokenText.trim()
                : "请听取语音并结合眼前画面直接回答我的问题";
        lastQuestionText = questionDisplay;
        showLiveStatus("正在看图思考：「" + (questionDisplay.length() > 28 ? questionDisplay.substring(0, 28) + "…" : questionDisplay) + "」");

        AppExecutors.runIo(() -> {
            // 等待最多 800ms 让异步锁帧完成
            int waited = 0;
            while (lockedFrameJpegBytes == null && waited < 800) {
                try { Thread.sleep(50L); } catch (InterruptedException ignored) { break; }
                waited += 50;
            }
            byte[] frameBytes = lockedFrameJpegBytes;
            if (frameBytes == null || frameBytes.length == 0) {
                // 最终兜底：主线程取预览帧
                final byte[][] fallbackHolder = new byte[1][];
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                mainHandler.post(() -> {
                    try {
                        Bitmap snap = textureView != null ? textureView.getBitmap() : null;
                        if (snap != null) {
                            fallbackHolder[0] = compressBitmapToBoundedJpeg(snap, DEFAULT_MAX_VISION_LONG_SIDE, 85);
                            storeLockedFrame(snap, fallbackHolder[0]);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        latch.countDown();
                    }
                });
                try { latch.await(1000L, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                frameBytes = fallbackHolder[0];
            }

            if (frameBytes == null || frameBytes.length == 0) {
                visionBusy = false;
                AppExecutors.postMain(() -> showLiveStatus("未能抓取镜头画面，请稍后重试"));
                return;
            }

            HarnessSessionStore.Attachment savedAtt = ChatAttachmentMedia.saveJpegBytesToDir(
                    ChatAttachmentMedia.getMediaDir(getApplicationContext()),
                    frameBytes,
                    "边看边问.jpg");
            final String savedPath = savedAtt != null ? savedAtt.localPath : "";
            lastSavedFramePath = savedPath;
            final String jpegB64 = Base64.encodeToString(frameBytes, Base64.NO_WRAP);

            String resolvedQuestion = spokenText != null ? spokenText.trim() : "";
            if (resolvedQuestion.isEmpty() && rawWavBytes != null && rawWavBytes.length > 0) {
                try {
                    String transcribed = AiRouterClient.transcribeAudioWithHelper(getApplicationContext(), rawWavBytes);
                    if (transcribed != null && !transcribed.trim().isEmpty()) {
                        resolvedQuestion = transcribed.trim();
                    }
                } catch (Throwable ignored) {}
            }
            final String finalPrompt = resolvedQuestion.isEmpty()
                    ? "请直接结合这张实时相机画面听取我的语音问题并简明清晰地回答（先给结论再补充关键细节）。"
                    : resolvedQuestion;
            lastQuestionText = finalPrompt;

            String replyText = "";
            String engineTag = "";
            boolean shouldForwardToMain = false;

            try {
                Context app = getApplicationContext();
                String primaryKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
                if (!primaryKey.isEmpty()) {
                    JSONObject primary = ModelProfileManager.getSlot(app, "primary");
                    String baseUrl = primary.optString("baseUrl", MainActivity.DEFAULT_BASE_URL).trim();
                    String model = primary.optString("model", "gemini-2.5-flash").trim();
                    VisionGateway.VisionPartsResult vpr = VisionGateway.buildMultimodalUserParts(
                            app, this, finalPrompt, jpegB64);
                    JSONArray parts = vpr.parts;
                    if (resolvedQuestion.isEmpty() && rawWavBytes != null && rawWavBytes.length > 0) {
                        String audioB64 = Base64.encodeToString(rawWavBytes, Base64.NO_WRAP);
                        parts.put(new JSONObject().put("inlineData", new JSONObject()
                                .put("mimeType", "audio/wav")
                                .put("data", audioB64)));
                    }
                    JSONArray hist = new JSONArray().put(new JSONObject()
                            .put("role", "user")
                            .put("parts", parts));
                    AiRouterClient.RouteResponse resp = AiRouterClient.generateSummaryWithoutTools(
                            app, baseUrl, primaryKey, model,
                            "实时相机边看边问（简明直接口语化回答）",
                            ThemeManager.load(app).toJsonString(),
                            hist,
                            false,
                            finalPrompt);
                    if (resp != null && resp.normalizedGeminiResponse != null) {
                        replyText = AiRouterClient.extractPlainTextReply(resp.normalizedGeminiResponse);
                        engineTag = resp.actualModelUsed != null ? resp.actualModelUsed : model;
                    }
                } else if (ModelProfileManager.isHelperImageReady(app)) {
                    replyText = AiRouterClient.describeImageWithHelper(app, jpegB64, finalPrompt);
                    engineTag = "视觉副模型";
                } else if (ConfigManager.isExoPaired(app) || ConfigManager.hasUsableHubConfig(app)) {
                    shouldForwardToMain = true;
                } else {
                    // 无模型且未连电脑时，自动做一次离线提字兜底并诚实提示
                    LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeJpegBase64Sync(
                            app, jpegB64, 0, 0, LocalOcrEngine.recommendedFallbackTimeoutMs());
                    engineTag = "离线模式";
                    if (ocr != null && ocr.hasReadableText()) {
                        replyText = "当前尚未配置视觉模型且未连接电脑，已为你离线提取画面中的文字：\n\n" + ocr.compactText;
                    } else {
                        replyText = "当前尚未配置手机视觉模型且未连接电脑，暂无法直接理解画面。你可以在设置里填一个模型密钥或配对电脑，也可以切到顶部「实时离线提字」不联网识别文字。";
                    }
                }
            } catch (Throwable err) {
                replyText = AiRouterClient.humanizeApiError(err);
                engineTag = "请求受阻";
            }

            final String finalReply = (replyText != null && !replyText.trim().isEmpty())
                    ? replyText.trim()
                    : "已收到画面，但暂未返回文字答复，可点「发到对话页」继续追问。";
            final String finalTag = engineTag.isEmpty() ? "视觉回答" : engineTag;
            final boolean forwardMain = shouldForwardToMain;

            visionBusy = false;
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                liveStatusStrip.setVisibility(View.GONE);
                if (forwardMain && !savedPath.isEmpty()) {
                    Toast.makeText(getApplicationContext(), "已将画面和问题转交电脑助手回答", Toast.LENGTH_SHORT).show();
                    forwardToMainActivity(ScreenCircleOverlayActivity.VISUAL_ACTION_LIVE_LOOK_ASK, finalPrompt, "", true);
                    return;
                }
                FeedbackController.pulseSuccess(this);
                showLookAndAskResultCard(finalReply, finalTag);
                if (autoSpeakEnabled) {
                    speakResultText(finalReply);
                }
            });
        });
    }

    // ==================== 实时离线提字（零网络，直调随包 LocalOcrEngine） ====================

    private void runLiveOfflineOcrCapture() {
        if (visionBusy) return;
        visionBusy = true;
        resultCard.setVisibility(View.GONE);
        FeedbackController.pulseListen(this);
        showLiveStatus("正在离线识别镜头文字（不联网、零消耗）…");

        captureCurrentFrameAsync((bmp, jpegBytes) -> {
            if (isFinishing() || isDestroyed()) {
                visionBusy = false;
                recycleQuietly(bmp);
                return;
            }
            storeLockedFrame(bmp, jpegBytes);
            final SafeBitmapRef retainedRef = retainLockedFrameRef();
            final byte[] targetBytes = jpegBytes;

            AppExecutors.runBackground(() -> {
                LocalOcrEngine.OcrResult res = null;
                try {
                    Bitmap targetBmp = retainedRef != null ? retainedRef.getBitmapIfAlive() : null;
                    if (targetBmp != null && !targetBmp.isRecycled()) {
                        res = LocalOcrEngine.recognizeBitmapSync(
                                getApplicationContext(), targetBmp, LocalOcrEngine.recommendedFallbackTimeoutMs());
                    } else if (targetBytes != null && targetBytes.length > 0) {
                        String b64 = Base64.encodeToString(targetBytes, Base64.NO_WRAP);
                        res = LocalOcrEngine.recognizeJpegBase64Sync(
                                getApplicationContext(), b64, 0, 0, LocalOcrEngine.recommendedFallbackTimeoutMs());
                    }
                } finally {
                    if (retainedRef != null) {
                        retainedRef.release();
                    }
                }
                if (targetBytes != null && targetBytes.length > 0) {
                    HarnessSessionStore.Attachment att = ChatAttachmentMedia.saveJpegBytesToDir(
                            ChatAttachmentMedia.getMediaDir(getApplicationContext()),
                            targetBytes,
                            "镜头提字.jpg");
                    lastSavedFramePath = att != null ? att.localPath : "";
                }
                final LocalOcrEngine.OcrResult finalRes = res;
                visionBusy = false;
                AppExecutors.postMain(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    liveStatusStrip.setVisibility(View.GONE);
                    if (finalRes != null && finalRes.hasReadableText()) {
                        FeedbackController.pulseSuccess(this);
                        showOfflineOcrResultCard(finalRes.compactText, finalRes.elapsedMs);
                    } else {
                        showLiveStatus("未检测到清晰文字，请把镜头对准文字并保持稳定后再点一次");
                    }
                });
            });
        });
    }

    // ==================== 结果卡片渲染与回传 MainActivity ====================

    private void showLookAndAskResultCard(String reply, String engineTag) {
        lastResultText = reply;
        lastResultWasOcr = false;
        tvResultTitle.setText("边看边问结果");
        tvResultMeta.setText(engineTag);
        tvResultBody.setText(reply);

        resultActionRow.removeAllViews();
        addResultRowBtn("朗读 / 停止", ThemeManager.LIGHT_PRIMARY_BG, ThemeManager.LIGHT_PRIMARY_FG, null, 1.0f, v -> {
            if (localTts != null && localTts.isSpeaking()) {
                stopSpeakingNow();
            } else {
                speakResultText(lastResultText);
            }
        });
        addResultRowBtn("发到对话页", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG, 1.05f, v -> {
            forwardToMainActivity(ScreenCircleOverlayActivity.VISUAL_ACTION_LIVE_LOOK_ASK, lastQuestionText, "", false);
        });
        addResultRowBtn("复制", ThemeManager.LIGHT_INPUT_BG, ThemeManager.LIGHT_TEXT, ThemeManager.LIGHT_BORDER_STRONG, 0.75f, v -> {
            copyToClipboard("ShellMind 边看边问结果", lastResultText);
        });

        resultCard.setVisibility(View.VISIBLE);
    }

    private void showOfflineOcrResultCard(String extractedText, long elapsedMs) {
        lastResultText = extractedText;
        lastResultWasOcr = true;
        tvResultTitle.setText("实时离线提字结果");
        tvResultMeta.setText("完全离线 · " + elapsedMs + "ms");
        tvResultBody.setText(extractedText);

        resultActionRow.removeAllViews();
        addResultRowBtn("一键复制", ThemeManager.LIGHT_PRIMARY_BG, ThemeManager.LIGHT_PRIMARY_FG, null, 1.05f, v -> {
            copyToClipboard("ShellMind 离线提字", lastResultText);
        });
        addResultRowBtn("翻译这段", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG, 1.0f, v -> {
            forwardToMainActivity(ScreenCircleOverlayActivity.VISUAL_ACTION_TRANSLATE, "", lastResultText, false);
        });
        addResultRowBtn("问 AI", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG, 0.85f, v -> {
            forwardToMainActivity(ScreenCircleOverlayActivity.VISUAL_ACTION_ASK_AI, "", lastResultText, false);
        });

        resultCard.setVisibility(View.VISIBLE);
    }

    private void addResultRowBtn(
            String label,
            String bgHex,
            String fgHex,
            String strokeHex,
            float weight,
            View.OnClickListener listener
    ) {
        Button b = makeCapsuleButton(label, bgHex, fgHex, strokeHex);
        b.setTextSize(12.2f);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        if (resultActionRow.getChildCount() > 0) {
            lp.setMarginStart(dp(6));
        }
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        resultActionRow.addView(b);
    }

    private void forwardToMainActivity(String action, String customQuestion, String ocrText, boolean speakReply) {
        stopSpeakingNow();
        String prompt = ScreenCircleOverlayActivity.resolvePromptForAction(action, customQuestion, ocrText);
        Intent intent = ScreenCircleOverlayActivity.buildReturnToMainIntent(
                this,
                ScreenCircleOverlayActivity.SOURCE_LIVE_CAMERA,
                action,
                lastSavedFramePath,
                prompt,
                ocrText,
                speakReply);
        startActivity(intent);
        finish();
    }

    // ==================== 原生 Camera2 + TextureView + ImageReader 核心引擎 ====================

    private final TextureView.SurfaceTextureListener surfaceTextureListener = new TextureView.SurfaceTextureListener() {
        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
            tryOpenCameraIfReady();
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            configureTransform(width, height);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
            releasePreviewSurfaceQuietly();
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
    };

    private void discoverCameras() {
        CameraManager mgr = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (mgr == null) return;
        try {
            for (String id : mgr.getCameraIdList()) {
                CameraCharacteristics cc = mgr.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK && backCameraId.isEmpty()) {
                    backCameraId = id;
                } else if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT && frontCameraId.isEmpty()) {
                    frontCameraId = id;
                }
            }
            if (backCameraId.isEmpty() && !frontCameraId.isEmpty()) {
                useFrontCamera = true;
            }
        } catch (Throwable err) {
            SelfDiagnostics.log("LIVE_CAM", "discoverCameras err: " + err.getMessage());
        }
    }

    private void openCamera(int viewWidth, int viewHeight) {
        if (!hasCameraPermission() || !activityResumed || cameraDevice != null || cameraOpenInProgress) return;
        CameraManager mgr = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (mgr == null) return;

        activeCameraId = useFrontCamera
                ? (!frontCameraId.isEmpty() ? frontCameraId : backCameraId)
                : (!backCameraId.isEmpty() ? backCameraId : frontCameraId);
        if (activeCameraId.isEmpty()) {
            showLiveStatus("未检测到可用摄像头");
            return;
        }

        startCameraBackgroundThread();
        boolean lockAcquired = false;
        cameraOpenInProgress = true;
        try {
            CameraCharacteristics chars = mgr.getCameraCharacteristics(activeCameraId);
            Integer orient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = orient != null ? orient : 90;
            Boolean hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            flashSupported = Boolean.TRUE.equals(hasFlash) && !useFrontCamera;
            if (!flashSupported) torchEnabled = false;
            mainHandler.post(this::refreshTopToolChips);

            StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] previewChoices = map.getOutputSizes(SurfaceTexture.class);
                int[] optPrev = chooseOptimalPreviewSize(
                        toIntMatrix(previewChoices), viewWidth, viewHeight, DEFAULT_MAX_PREVIEW_W, DEFAULT_MAX_PREVIEW_H);
                previewSize = new Size(optPrev[0], optPrev[1]);

                Size[] jpegChoices = map.getOutputSizes(ImageFormat.JPEG);
                int[] optCap = chooseOptimalCaptureSize(toIntMatrix(jpegChoices), 1600);
                if (imageReader != null) {
                    try { imageReader.close(); } catch (Throwable ignored) {}
                }
                imageReader = ImageReader.newInstance(optCap[0], optCap[1], ImageFormat.JPEG, 2);
                imageReader.setOnImageAvailableListener(onImageAvailableListener, cameraBgHandler);
            }

            configureTransform(viewWidth, viewHeight);
            if (!cameraLockGuard.tryAcquire(1800L)) {
                cameraOpenInProgress = false;
                return;
            }
            lockAcquired = true;
            mgr.openCamera(activeCameraId, cameraStateCallback, cameraBgHandler);
        } catch (SecurityException se) {
            cameraOpenInProgress = false;
            if (lockAcquired) {
                cameraLockGuard.releaseIfHeld();
            }
            showPermissionGuide();
        } catch (Throwable err) {
            cameraOpenInProgress = false;
            if (lockAcquired) {
                cameraLockGuard.releaseIfHeld();
            }
            SelfDiagnostics.log("LIVE_CAM", "openCamera err: " + err.getMessage());
            mainHandler.post(() -> showLiveStatus("打开相机失败，请稍后重试"));
        }
    }

    private final CameraDevice.StateCallback cameraStateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            cameraOpenInProgress = false;
            cameraLockGuard.releaseIfHeld();
            if (!activityResumed || isFinishing() || isDestroyed()) {
                try { camera.close(); } catch (Throwable ignored) {}
                return;
            }
            cameraDevice = camera;
            createCameraPreviewSession();
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            cameraOpenInProgress = false;
            cameraLockGuard.releaseIfHeld();
            try { camera.close(); } catch (Throwable ignored) {}
            cameraDevice = null;
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            cameraOpenInProgress = false;
            cameraLockGuard.releaseIfHeld();
            try { camera.close(); } catch (Throwable ignored) {}
            cameraDevice = null;
            mainHandler.post(() -> showLiveStatus("相机服务暂时不可用（错误码 " + error + "）"));
        }
    };

    private void releasePreviewSurfaceQuietly() {
        Surface s = previewSurface;
        previewSurface = null;
        if (s != null) {
            try { s.release(); } catch (Throwable ignored) {}
        }
    }

    private void createCameraPreviewSession() {
        Surface createdSurface = null;
        try {
            SurfaceTexture texture = textureView.getSurfaceTexture();
            if (texture == null || cameraDevice == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            releasePreviewSurfaceQuietly();
            createdSurface = new Surface(texture);
            previewSurface = createdSurface;

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequestBuilder.addTarget(createdSurface);
            applyPreviewDefaults(previewRequestBuilder);

            List<Surface> outputs = new ArrayList<>();
            outputs.add(createdSurface);
            if (imageReader != null) {
                outputs.add(imageReader.getSurface());
            }

            cameraDevice.createCaptureSession(outputs, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    if (cameraDevice == null) {
                        try { session.close(); } catch (Throwable ignored) {}
                        return;
                    }
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(previewRequestBuilder.build(), null, cameraBgHandler);
                    } catch (Throwable err) {
                        SelfDiagnostics.log("LIVE_CAM", "setRepeatingRequest err: " + err.getMessage());
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    mainHandler.post(() -> showLiveStatus("相机预览初始化失败，请切镜头或重开试试"));
                }
            }, cameraBgHandler);
        } catch (Throwable err) {
            if (createdSurface != null && createdSurface == previewSurface) {
                releasePreviewSurfaceQuietly();
            } else if (createdSurface != null) {
                try { createdSurface.release(); } catch (Throwable ignored) {}
            }
            SelfDiagnostics.log("LIVE_CAM", "createPreviewSession err: " + err.getMessage());
        }
    }

    private void applyPreviewDefaults(CaptureRequest.Builder builder) {
        if (builder == null) return;
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        if (flashSupported) {
            builder.set(CaptureRequest.FLASH_MODE,
                    torchEnabled ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        }
    }

    private void toggleTorch() {
        if (!flashSupported || useFrontCamera) return;
        torchEnabled = !torchEnabled;
        refreshTopToolChips();
        try {
            if (previewRequestBuilder != null && captureSession != null) {
                previewRequestBuilder.set(CaptureRequest.FLASH_MODE,
                        torchEnabled ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
                captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, cameraBgHandler);
            }
        } catch (Throwable ignored) {}
    }

    private void switchFrontBackCamera() {
        if (backCameraId.isEmpty() || frontCameraId.isEmpty()) return;
        useFrontCamera = !useFrontCamera;
        torchEnabled = false;
        closeCamera();
        refreshTopToolChips();
        if (textureView.isAvailable()) {
            openCamera(textureView.getWidth(), textureView.getHeight());
        }
    }

    private void triggerTapFocus() {
        try {
            if (previewRequestBuilder != null && captureSession != null) {
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START);
                captureSession.capture(previewRequestBuilder.build(), null, cameraBgHandler);
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
            }
        } catch (Throwable ignored) {}
    }

    private void showFocusRingAt(float x, float y) {
        int half = dp(32);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) focusRingView.getLayoutParams();
        lp.leftMargin = Math.max(0, Math.round(x - half));
        lp.topMargin = Math.max(0, Math.round(y - half));
        focusRingView.setLayoutParams(lp);
        focusRingView.setVisibility(View.VISIBLE);
        focusRingView.setAlpha(1f);
        focusRingView.animate().alpha(0f).setDuration(550L)
                .withEndAction(() -> focusRingView.setVisibility(View.GONE)).start();
    }

    /**
     * 毫秒级高清抓帧：优先通过 Camera2 ImageReader 静帧抓拍，1200ms 内未就绪自动无感回退 TextureView 高清预览帧。
     */
    private void captureCurrentFrameAsync(final FrameReadyCallback callback) {
        if (callback == null) return;
        final AtomicBoolean delivered = new AtomicBoolean(false);

        final Runnable deliverFallback = () -> {
            if (!delivered.compareAndSet(false, true)) return;
            synchronized (captureLock) {
                pendingFrameCallback = null;
            }
            mainHandler.post(() -> {
                Bitmap previewBmp = textureView != null ? textureView.getBitmap() : null;
                if (previewBmp == null) {
                    callback.onFrameReady(null, null);
                    return;
                }
                AppExecutors.runBackground(() -> {
                    byte[] jpeg = compressBitmapToBoundedJpeg(previewBmp, DEFAULT_MAX_VISION_LONG_SIDE, 86);
                    mainHandler.post(() -> callback.onFrameReady(previewBmp, jpeg));
                });
            });
        };

        if (cameraDevice == null || captureSession == null || imageReader == null) {
            deliverFallback.run();
            return;
        }

        synchronized (captureLock) {
            pendingFrameCallback = (bmp, jpegBytes) -> {
                if (delivered.compareAndSet(false, true)) {
                    mainHandler.post(() -> callback.onFrameReady(bmp, jpegBytes));
                } else {
                    recycleQuietly(bmp);
                }
            };
        }

        // 看门狗保护：避免个别机型静止对焦慢阻塞实时问答体验
        mainHandler.postDelayed(deliverFallback, 1200L);

        try {
            CaptureRequest.Builder stillBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            stillBuilder.addTarget(imageReader.getSurface());
            stillBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            stillBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            if (flashSupported && torchEnabled) {
                stillBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
            }
            int jpegOrientation = computeJpegOrientation(sensorOrientation, getDisplayRotationDegrees(), useFrontCamera);
            stillBuilder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation);
            captureSession.capture(stillBuilder.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {}
            }, cameraBgHandler);
        } catch (Throwable err) {
            SelfDiagnostics.log("LIVE_CAM", "still capture err -> fallback preview: " + err.getMessage());
            deliverFallback.run();
        }
    }

    private final ImageReader.OnImageAvailableListener onImageAvailableListener = reader -> {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] rawJpeg = new byte[buffer.remaining()];
            buffer.get(rawJpeg);

            FrameReadyCallback cb;
            synchronized (captureLock) {
                cb = pendingFrameCallback;
                pendingFrameCallback = null;
            }
            if (cb == null) return;

            Bitmap decoded = decodeAndScaleJpegBytes(rawJpeg, DEFAULT_MAX_VISION_LONG_SIDE);
            byte[] normalizedJpeg = (decoded != null)
                    ? compressBitmapToBoundedJpeg(decoded, DEFAULT_MAX_VISION_LONG_SIDE, 86)
                    : rawJpeg;
            cb.onFrameReady(decoded, normalizedJpeg);
        } catch (Throwable err) {
            SelfDiagnostics.log("LIVE_CAM", "onImageAvailable err: " + err.getMessage());
        } finally {
            if (image != null) {
                try { image.close(); } catch (Throwable ignored) {}
            }
        }
    };

    private void closeCamera() {
        boolean acquired = false;
        try {
            acquired = cameraLockGuard.tryAcquire(CAMERA_CLOSE_LOCK_TIMEOUT_MS);
            if (!acquired) {
                SelfDiagnostics.log("LIVE_CAM", "closeCamera lock timed out after " + CAMERA_CLOSE_LOCK_TIMEOUT_MS + "ms, forcing cleanup");
            }
            cameraOpenInProgress = false;
            if (captureSession != null) {
                try { captureSession.close(); } catch (Throwable ignored) {}
                captureSession = null;
            }
            if (cameraDevice != null) {
                try { cameraDevice.close(); } catch (Throwable ignored) {}
                cameraDevice = null;
            }
            releasePreviewSurfaceQuietly();
            if (imageReader != null) {
                try { imageReader.close(); } catch (Throwable ignored) {}
                imageReader = null;
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            if (acquired) {
                cameraLockGuard.releaseIfHeld();
            }
        }
    }

    private void startCameraBackgroundThread() {
        if (cameraBgThread != null) return;
        cameraBgThread = new HandlerThread("sm-camera2-bg");
        cameraBgThread.start();
        cameraBgHandler = new Handler(cameraBgThread.getLooper());
    }

    private void stopCameraBackgroundThread() {
        if (cameraBgThread == null) return;
        try {
            cameraBgThread.quitSafely();
            cameraBgThread.join(600L);
        } catch (Throwable ignored) {}
        cameraBgThread = null;
        cameraBgHandler = null;
    }

    private void configureTransform(int viewWidth, int viewHeight) {
        if (textureView == null || previewSize == null || viewWidth <= 0 || viewHeight <= 0) return;
        int rotation = getWindowManager() != null && getWindowManager().getDefaultDisplay() != null
                ? getWindowManager().getDefaultDisplay().getRotation()
                : Surface.ROTATION_0;
        Matrix matrix = new Matrix();
        RectF viewRect = new RectF(0, 0, viewWidth, viewHeight);
        RectF bufferRect = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
        float centerX = viewRect.centerX();
        float centerY = viewRect.centerY();

        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY());
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
            float scale = Math.max(
                    (float) viewHeight / previewSize.getHeight(),
                    (float) viewWidth / previewSize.getWidth());
            matrix.postScale(scale, scale, centerX, centerY);
            matrix.postRotate(90 * (rotation - 2), centerX, centerY);
        } else {
            // 竖屏按中心裁切铺满，杜绝人脸与文字被压扁拉伸
            float previewAspect = (float) previewSize.getHeight() / (float) previewSize.getWidth();
            float viewAspect = (float) viewWidth / (float) viewHeight;
            float sx = 1f;
            float sy = 1f;
            if (previewAspect > viewAspect) {
                sx = previewAspect / viewAspect;
            } else {
                sy = viewAspect / previewAspect;
            }
            matrix.postScale(sx, sy, centerX, centerY);
            if (rotation == Surface.ROTATION_180) {
                matrix.postRotate(180, centerX, centerY);
            }
        }
        mainHandler.post(() -> textureView.setTransform(matrix));
    }

    private int getDisplayRotationDegrees() {
        if (getWindowManager() == null || getWindowManager().getDefaultDisplay() == null) return 0;
        switch (getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: return 90;
            case Surface.ROTATION_180: return 180;
            case Surface.ROTATION_270: return 270;
            case Surface.ROTATION_0:
            default: return 0;
        }
    }

    // ==================== 语音播报与通用工具 ====================

    private void initLocalTts() {
        try {
            localTts = new TextToSpeech(getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && localTts != null) {
                    try {
                        localTts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                        localTts.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build());
                        localTtsReady = true;
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    private void speakResultText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        String clean = text.replaceAll("[#*`]", "").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return;
        String speakSlice = clean.length() > 260 ? clean.substring(0, 260) : clean;
        if (localTtsReady && localTts != null) {
            try {
                localTts.speak(speakSlice, TextToSpeech.QUEUE_FLUSH, null, "sm_live_cam_" + System.currentTimeMillis());
                return;
            } catch (Throwable ignored) {}
        }
        FeedbackController.speakIfAllowed(getApplicationContext(), speakSlice, true);
    }

    private void stopSpeakingNow() {
        try {
            if (localTts != null) localTts.stop();
        } catch (Throwable ignored) {}
        FeedbackController.stopSpeaking();
    }

    private SafeBitmapRef retainLockedFrameRef() {
        synchronized (lockedFrameLock) {
            if (lockedFrameRef != null && lockedFrameRef.retain()) {
                return lockedFrameRef;
            }
            return null;
        }
    }

    private void storeLockedFrame(Bitmap bmp, byte[] jpegBytes) {
        SafeBitmapRef oldRef = null;
        SafeBitmapRef newRef = null;
        synchronized (lockedFrameLock) {
            Bitmap currentBmp = lockedFrameRef != null ? lockedFrameRef.getBitmapIfAlive() : null;
            if (bmp != null && bmp != currentBmp) {
                oldRef = lockedFrameRef;
                newRef = new SafeBitmapRef(bmp);
                lockedFrameRef = newRef;
            } else {
                newRef = lockedFrameRef;
            }
            lockedFrameJpegBytes = jpegBytes;
        }
        Bitmap aliveBmp = newRef != null ? newRef.getBitmapIfAlive() : null;
        if (ivLockedFrameThumb != null) {
            if (aliveBmp != null) {
                ivLockedFrameThumb.setImageBitmap(aliveBmp);
                lockedFrameThumbWrap.setVisibility(View.VISIBLE);
            } else {
                ivLockedFrameThumb.setImageDrawable(null);
            }
        }
        if (oldRef != null) {
            oldRef.release();
        }
    }

    private void clearLockedFrame() {
        SafeBitmapRef oldRef;
        synchronized (lockedFrameLock) {
            oldRef = lockedFrameRef;
            lockedFrameRef = null;
            lockedFrameJpegBytes = null;
        }
        if (ivLockedFrameThumb != null && Looper.myLooper() == Looper.getMainLooper()) {
            try { ivLockedFrameThumb.setImageDrawable(null); } catch (Throwable ignored) {}
        }
        if (oldRef != null) {
            oldRef.release();
        }
    }

    private static Bitmap decodeAndScaleJpegBytes(byte[] jpegBytes, int maxLongSide) {
        if (jpegBytes == null || jpegBytes.length == 0) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = LocalOcrEngine.computeInSampleSize(w, h, maxLongSide);
            Bitmap decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, opts);
            if (decoded == null) return null;
            int[] target = ScreenCircleCropView.computeSafeScaledSize(decoded.getWidth(), decoded.getHeight(), maxLongSide);
            if (target[0] > 0 && target[1] > 0
                    && (target[0] != decoded.getWidth() || target[1] != decoded.getHeight())) {
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, target[0], target[1], true);
                if (scaled != null && scaled != decoded) {
                    decoded.recycle();
                    return scaled;
                }
            }
            return decoded;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] compressBitmapToBoundedJpeg(Bitmap src, int maxLongSide, int quality) {
        if (src == null || src.isRecycled()) return null;
        Bitmap work = src;
        boolean ownsWork = false;
        try {
            int[] dims = ScreenCircleCropView.computeSafeScaledSize(src.getWidth(), src.getHeight(), maxLongSide);
            if (dims[0] > 0 && dims[1] > 0 && (dims[0] != src.getWidth() || dims[1] != src.getHeight())) {
                work = Bitmap.createScaledBitmap(src, dims[0], dims[1], true);
                ownsWork = (work != null && work != src);
            }
            if (work == null) work = src;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            work.compress(Bitmap.CompressFormat.JPEG, Math.max(50, Math.min(95, quality)), bos);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (ownsWork) recycleQuietly(work);
        }
    }

    private static int[][] toIntMatrix(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new int[0][0];
        int[][] out = new int[sizes.length][2];
        for (int i = 0; i < sizes.length; i++) {
            out[i][0] = sizes[i] != null ? sizes[i].getWidth() : 0;
            out[i][1] = sizes[i] != null ? sizes[i].getHeight() : 0;
        }
        return out;
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void showPermissionGuide() {
        permissionPanel.setVisibility(View.VISIBLE);
    }

    private void showLiveStatus(String text) {
        tvLiveStatus.setText(text != null ? text : "");
        liveStatusStrip.setVisibility(TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE);
    }

    private void copyToClipboard(String label, String text) {
        if (text == null || text.trim().isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            FeedbackController.pulseSuccess(this);
            Toast.makeText(getApplicationContext(), "已复制到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private static void recycleQuietly(Bitmap bmp) {
        if (bmp != null) {
            try {
                if (!bmp.isRecycled()) bmp.recycle();
            } catch (Throwable ignored) {}
        }
    }

    private TextView makeSmallTopChip(String text, String bgHex, String fgHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setPadding(dp(11), dp(6), dp(11), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, 0x40FFFFFF));
        gd.setCornerRadius(dp(99));
        tv.setBackground(gd);
        return tv;
    }

    private Button makeCapsuleButton(String label, String bgHex, String fgHex, String strokeHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        b.setTextSize(13.2f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(42));
        b.setMinimumHeight(dp(42));
        b.setIncludeFontPadding(false);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setStateListAnimator(null);
        b.setElevation(0f);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, Color.parseColor(ThemeManager.LIGHT_PRIMARY_BG)));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            gd.setStroke(dp(1), ThemeManager.parseColorSafe(strokeHex, Color.parseColor("#3BA387")));
        }
        gd.setCornerRadius(dp(14));
        b.setBackground(gd);
        return b;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
