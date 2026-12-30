package io.github.shellmind;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * 悬浮窗「一键识当前屏 & 手指圈选即问」独立 Activity (ScreenCircleOverlayActivity)：
 * 1. 支持外部已截好的屏幕图片路径，或在启动前/启动时自动经 UnifiedScreenEngine / 无障碍 takeScreenshot 抓当前屏；
 * 2. 叠加 ScreenCircleCropView，手指画圈或拖框松手后，底部浮出 4 颗森林青大白话胶囊：
 *    「离线提取文字（零消耗）」「翻译这段」「问 AI / 解题」「记入待办」；
 * 3. 「离线提取文字」直接调用随包 LocalOcrEngine 秒出文字并支持一键复制或转交 AI；
 *    其余 3 项将裁好的局部高清图持久化至 chat_media 并附带明确指令回传 MainActivity 对话页。
 */
public class ScreenCircleOverlayActivity extends Activity {

    public static final String ACTION_SCREEN_CIRCLE_ASK = "io.github.shellmind.ACTION_SCREEN_CIRCLE_ASK";
    public static final String ACTION_VISUAL_ASK_RESULT = "io.github.shellmind.ACTION_VISUAL_ASK_RESULT";

    public static final String EXTRA_SCREENSHOT_PATH = "screen_circle_shot_path";
    public static final String EXTRA_AUTO_CAPTURE = "screen_circle_auto_capture";
    public static final String EXTRA_SOURCE_PACKAGE = "screen_circle_source_pkg";

    // 回传给 MainActivity 对话页的统一视觉问答协议字段（同时被 LiveVisionCameraActivity 复用）
    public static final String EXTRA_VISUAL_SOURCE = "visual_source";
    public static final String EXTRA_VISUAL_ACTION = "visual_action";
    public static final String EXTRA_IMAGE_PATH = "visual_image_path";
    public static final String EXTRA_PROMPT_TEXT = "visual_prompt_text";
    public static final String EXTRA_EXTRACTED_TEXT = "visual_extracted_text";
    public static final String EXTRA_SPEAK_REPLY = "visual_speak_reply";
    public static final String EXTRA_AUTO_DISPATCH = "visual_auto_dispatch";

    public static final String SOURCE_SCREEN_CIRCLE = "screen_circle";
    public static final String SOURCE_LIVE_CAMERA = "live_camera";

    public static final String VISUAL_ACTION_OCR = "ocr_offline";
    public static final String VISUAL_ACTION_TRANSLATE = "translate";
    public static final String VISUAL_ACTION_ASK_AI = "ask_ai";
    public static final String VISUAL_ACTION_TODO = "todo";
    public static final String VISUAL_ACTION_LIVE_LOOK_ASK = "live_look_ask";

    // 4 颗大白话胶囊标准文案常量（供单测核验零漂移）
    public static final String PILL_OFFLINE_OCR = "离线提取文字（零消耗）";
    public static final String PILL_TRANSLATE = "翻译这段";
    public static final String PILL_ASK_AI = "问 AI / 解题";
    public static final String PILL_SAVE_TODO = "记入待办";

    private static final String CACHE_SUBDIR = "screen_circle";
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;

    private ThemeManager theme;
    private FrameLayout rootLayout;
    private ScreenCircleCropView cropView;
    private LinearLayout topBar;
    private TextView tvTopHint;
    private TextView tvBtnSelectAll;
    private TextView tvBtnReset;
    private LinearLayout loadingPanel;
    private TextView tvLoadingMsg;
    private LinearLayout errorPanel;
    private TextView tvErrorDetail;
    private LinearLayout bottomActionSheet;
    private EditText etOptionalQuestion;
    private LinearLayout ocrResultSheet;
    private TextView tvOcrMeta;
    private TextView tvOcrBody;

    private Bitmap screenBitmap;
    private String lastOcrExtractedText = "";
    private String lastCroppedSavedPath = "";
    private volatile boolean capturing = false;
    private volatile boolean ocrRunning = false;

    // ==================== 公开静态启动与协议构造器（纯逻辑可单测） ====================

    /**
     * 从悬浮球 / L1 语音舱 / 快捷入口一键启动：
     * 先静默隐藏悬浮窗 70ms 避免把自己截入画面，在后台抓当前主屏高清图落盘至缓存目录，再零延迟打开圈选页。
     */
    public static void launchWithAutoCapture(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (AutoStealthGuard.isTrueStealthActive(app)) {
            Toast.makeText(app, "当前处于隐私隐身模式，退出隐身后即可识屏圈选", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean hudWasVisible = OverlayHudManager.isShowingAny();
        if (hudWasVisible) {
            OverlayHudManager.dismissAll(app);
        }
        AppExecutors.runIo(() -> {
            if (hudWasVisible) {
                try { Thread.sleep(90L); } catch (InterruptedException ignored) {}
            }
            String shotPath = captureCurrentScreenToCacheFile(app);
            AppExecutors.postMain(() -> {
                Intent intent = buildLaunchIntent(app, shotPath, shotPath == null || shotPath.isEmpty());
                try {
                    app.startActivity(intent);
                } catch (Throwable err) {
                    SelfDiagnostics.log("SCREEN_CIRCLE", "launch err: " + err.getMessage());
                    Toast.makeText(app, "暂时无法打开圈选识屏，请稍后重试", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    public static Intent buildLaunchIntent(Context ctx, String screenshotPath, boolean autoCapture) {
        Intent intent = new Intent(ctx, ScreenCircleOverlayActivity.class);
        intent.setAction(ACTION_SCREEN_CIRCLE_ASK);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (screenshotPath != null && !screenshotPath.trim().isEmpty()) {
            intent.putExtra(EXTRA_SCREENSHOT_PATH, screenshotPath.trim());
        }
        intent.putExtra(EXTRA_AUTO_CAPTURE, autoCapture);
        return intent;
    }

    /**
     * 为不同动作生成明确、可直接驱动多模态对话的自然语言指令（纯 Java，供 JVM 单测验证）。
     */
    public static String resolvePromptForAction(String action, String customQuestion, String extractedOcrText) {
        String custom = customQuestion != null ? customQuestion.trim() : "";
        String ocr = extractedOcrText != null ? extractedOcrText.trim() : "";
        String safeAction = action != null ? action.trim().toLowerCase(Locale.ROOT) : VISUAL_ACTION_ASK_AI;

        String base;
        switch (safeAction) {
            case VISUAL_ACTION_TRANSLATE:
                base = custom.isEmpty()
                        ? "请把这张圈选截图里的内容翻译成自然流畅的中文，保留原有层次和关键信息。"
                        : "请结合这张圈选截图翻译并回答：" + custom;
                break;
            case VISUAL_ACTION_TODO:
                base = custom.isEmpty()
                        ? "请识别这张圈选截图里的待办事项、时间地点和关键细节，帮我整理成清晰待办并记入随手暂存。"
                        : "请把这张圈选截图里的内容按以下要求整理并记入待办：" + custom;
                break;
            case VISUAL_ACTION_LIVE_LOOK_ASK:
                base = custom.isEmpty()
                        ? "请帮我看看眼前镜头画面里的内容，直接告诉我重点并给出实用建议。"
                        : custom;
                break;
            case VISUAL_ACTION_ASK_AI:
            default:
                base = custom.isEmpty()
                        ? "请帮我分析这张圈选截图里的内容；如果是题目或报错请给出清晰解题步骤和结论。"
                        : custom;
                break;
        }
        if (!ocr.isEmpty()) {
            String snippet = ocr.length() > 800 ? ocr.substring(0, 800) + "…" : ocr;
            return base + "\n\n[已离线提取参考文字]\n" + snippet;
        }
        return base;
    }

    /**
     * 纯 Java 回传参数规格对象（与 buildReturnToMainIntent 同源，支持纯 JVM 单元测试验证）。
     */
    public static final class VisualReturnSpec {
        public final String action;
        public final String targetTab;
        public final String source;
        public final String visualAction;
        public final String imagePath;
        public final String promptText;
        public final String extractedText;
        public final boolean speakReply;
        public final boolean autoDispatch;

        public VisualReturnSpec(
                String source,
                String visualAction,
                String imagePath,
                String promptText,
                String extractedText,
                boolean speakReply
        ) {
            this.action = ACTION_VISUAL_ASK_RESULT;
            this.targetTab = "chat";
            this.source = (source != null && !source.trim().isEmpty()) ? source.trim() : SOURCE_SCREEN_CIRCLE;
            this.visualAction = (visualAction != null && !visualAction.trim().isEmpty())
                    ? visualAction.trim().toLowerCase(Locale.ROOT) : VISUAL_ACTION_ASK_AI;
            this.imagePath = imagePath != null ? imagePath.trim() : "";
            this.extractedText = extractedText != null ? extractedText.trim() : "";
            this.promptText = (promptText != null && !promptText.trim().isEmpty())
                    ? promptText.trim()
                    : resolvePromptForAction(this.visualAction, "", this.extractedText);
            this.speakReply = speakReply;
            this.autoDispatch = true;
        }
    }

    public static VisualReturnSpec buildReturnSpec(
            String source,
            String action,
            String savedImagePath,
            String promptText,
            String extractedText,
            boolean speakReply
    ) {
        return new VisualReturnSpec(source, action, savedImagePath, promptText, extractedText, speakReply);
    }

    /**
     * 构造回传 MainActivity 对话页的标准 Intent（供本页与 LiveVisionCameraActivity 共享）。
     */
    public static Intent buildReturnToMainIntent(
            Context ctx,
            String source,
            String action,
            String savedImagePath,
            String promptText,
            String extractedText,
            boolean speakReply
    ) {
        VisualReturnSpec spec = buildReturnSpec(
                source, action, savedImagePath, promptText, extractedText, speakReply);
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setAction(spec.action);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("tab", spec.targetTab);
        intent.putExtra(EXTRA_VISUAL_SOURCE, spec.source);
        intent.putExtra(EXTRA_VISUAL_ACTION, spec.visualAction);
        if (!spec.imagePath.isEmpty()) {
            intent.putExtra(EXTRA_IMAGE_PATH, spec.imagePath);
        }
        intent.putExtra(EXTRA_PROMPT_TEXT, spec.promptText);
        if (!spec.extractedText.isEmpty()) {
            intent.putExtra(EXTRA_EXTRACTED_TEXT, spec.extractedText);
        }
        intent.putExtra(EXTRA_SPEAK_REPLY, spec.speakReply);
        intent.putExtra(EXTRA_AUTO_DISPATCH, spec.autoDispatch);
        return intent;
    }

    /**
     * 抓取当前主屏并落盘为临时 JPEG 文件：
     * 优先走 UnifiedScreenEngine（Shizuku screencap -> 无障碍 takeScreenshot -> 脉冲无障碍），
     * 兜底直调当前在线的 ShellMindAccessibilityService.takeMainDisplayScreenshotJpegBase64。
     */
    public static String captureCurrentScreenToCacheFile(Context app) {
        if (app == null) return "";
        try {
            cleanupExpiredCacheFiles(app);
            String b64 = UnifiedScreenEngine.captureDisplayJpegBase64(app, 0, 1440, 88);
            if ((b64 == null || b64.isEmpty()) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ShellMindAccessibilityService svc = ShellMindAccessibilityService.getActiveInstance();
                if (svc != null) {
                    b64 = svc.takeMainDisplayScreenshotJpegBase64(1440, 88);
                }
            }
            if (b64 == null || b64.trim().isEmpty()) {
                return "";
            }
            byte[] jpeg = Base64.decode(b64.trim(), Base64.DEFAULT);
            if (jpeg == null || jpeg.length < 128) {
                return "";
            }
            File dir = new File(app.getCacheDir(), CACHE_SUBDIR);
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File out = new File(dir, "screen_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(jpeg);
                fos.flush();
            }
            return out.getAbsolutePath();
        } catch (Throwable err) {
            SelfDiagnostics.log("SCREEN_CIRCLE", "capture err: " + err.getMessage());
            return "";
        }
    }

    private static void cleanupExpiredCacheFiles(Context app) {
        try {
            File dir = new File(app.getCacheDir(), CACHE_SUBDIR);
            File[] files = dir.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - CACHE_TTL_MS;
            for (File f : files) {
                if (f != null && f.isFile() && f.lastModified() < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {}
    }

    // ==================== Activity 生命周期与界面装配 ====================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        theme = ThemeManager.load(this);

        if (getWindow() != null) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.parseColor("#CC0F1412"));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().setDecorFitsSystemWindows(false);
            }
        }

        buildUi();
        setContentView(rootLayout);
        loadInitialScreenshot(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        loadInitialScreenshot(intent);
    }

    @Override
    protected void onDestroy() {
        if (cropView != null) {
            cropView.setSourceBitmap(null);
        }
        if (screenBitmap != null && !screenBitmap.isRecycled()) {
            try { screenBitmap.recycle(); } catch (Throwable ignored) {}
            screenBitmap = null;
        }
        super.onDestroy();
    }

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#FF0E1311"));
        rootLayout.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. 底层圈选裁剪视图
        cropView = new ScreenCircleCropView(this);
        cropView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        cropView.setSelectionListener(new ScreenCircleCropView.SelectionListener() {
            @Override
            public void onSelectionStarted() {
                hideOcrResultSheet();
                bottomActionSheet.setVisibility(View.GONE);
                tvTopHint.setText("继续框选，松手即可选中");
            }

            @Override
            public void onSelectionChanged(ScreenCircleCropView.NormalizedRect norm, android.graphics.RectF viewRect) {
                lastOcrExtractedText = "";
                lastCroppedSavedPath = "";
                tvTopHint.setText("拖动四角可微调，或直接点下方功能");
                tvBtnReset.setVisibility(View.VISIBLE);
                showBottomActionSheet();
            }

            @Override
            public void onSelectionCleared() {
                lastOcrExtractedText = "";
                lastCroppedSavedPath = "";
                tvTopHint.setText("手指画圈或框选想问的区域");
                tvBtnReset.setVisibility(View.GONE);
                bottomActionSheet.setVisibility(View.GONE);
                hideOcrResultSheet();
            }
        });
        rootLayout.addView(cropView);

        // 2. 顶部悬浮控制条
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBaselineAligned(false);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(14), dp(12), dp(10));
        GradientDrawable topBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xD90E1311, 0x000E1311});
        topBar.setBackground(topBg);

        TextView btnClose = makeTopPill("取消", "#33FFFFFF", "#F7F7F5");
        btnClose.setOnClickListener(v -> finish());
        topBar.addView(btnClose);

        tvTopHint = new TextView(this);
        tvTopHint.setText("手指画圈或框选想问的区域");
        tvTopHint.setTextColor(Color.parseColor("#F7F7F5"));
        tvTopHint.setTextSize(13f);
        tvTopHint.setTypeface(null, Typeface.BOLD);
        tvTopHint.setGravity(Gravity.CENTER);
        tvTopHint.setSingleLine(true);
        tvTopHint.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.setMarginStart(dp(8));
        hintLp.setMarginEnd(dp(8));
        tvTopHint.setLayoutParams(hintLp);
        topBar.addView(tvTopHint);

        tvBtnReset = makeTopPill("重选", "#33FFFFFF", "#F7F7F5");
        tvBtnReset.setVisibility(View.GONE);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resetLp.setMarginEnd(dp(6));
        tvBtnReset.setLayoutParams(resetLp);
        tvBtnReset.setOnClickListener(v -> cropView.clearSelection());
        topBar.addView(tvBtnReset);

        tvBtnSelectAll = makeTopPill("全屏", "#CC1F6F5B", "#F7F7F5");
        tvBtnSelectAll.setOnClickListener(v -> cropView.selectFullScreen());
        topBar.addView(tvBtnSelectAll);

        rootLayout.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 3. 截屏加载中提示浮层
        loadingPanel = new LinearLayout(this);
        loadingPanel.setOrientation(LinearLayout.VERTICAL);
        loadingPanel.setGravity(Gravity.CENTER);
        loadingPanel.setPadding(dp(20), dp(16), dp(20), dp(16));
        GradientDrawable loadBg = new GradientDrawable();
        loadBg.setColor(0xE6161C19);
        loadBg.setStroke(dp(1), Color.parseColor("#3BA387"));
        loadBg.setCornerRadius(dp(16));
        loadingPanel.setBackground(loadBg);
        loadingPanel.setVisibility(View.GONE);

        tvLoadingMsg = new TextView(this);
        tvLoadingMsg.setText("正在抓取当前屏幕画面…");
        tvLoadingMsg.setTextColor(Color.parseColor("#F7F7F5"));
        tvLoadingMsg.setTextSize(14f);
        tvLoadingMsg.setTypeface(null, Typeface.BOLD);
        loadingPanel.addView(tvLoadingMsg);

        rootLayout.addView(loadingPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 4. 无法截屏时的友好引导卡（绝不黑屏或静默闪退）
        errorPanel = buildErrorGuidePanel();
        errorPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams errLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        errLp.setMargins(dp(24), 0, dp(24), 0);
        rootLayout.addView(errorPanel, errLp);

        // 5. 底部 4 颗森林青大白话动作胶囊面板（松手圈选后浮出）
        bottomActionSheet = buildBottomActionSheet();
        bottomActionSheet.setVisibility(View.GONE);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sheetLp.setMargins(dp(12), 0, dp(12), dp(16));
        rootLayout.addView(bottomActionSheet, sheetLp);

        // 6. 离线提取文字结果浮卡（暖纸白卡片，点击「离线提取文字」秒出）
        ocrResultSheet = buildOcrResultSheet();
        ocrResultSheet.setVisibility(View.GONE);
        FrameLayout.LayoutParams ocrLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        ocrLp.setMargins(dp(12), 0, dp(12), dp(16));
        rootLayout.addView(ocrResultSheet, ocrLp);

        // 处理系统状态栏 / 导航栏安全内边距
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                topBar.setPadding(dp(12), Math.max(dp(14), sys.top + dp(8)), dp(12), dp(10));
                int bottomPad = Math.max(dp(16), sys.bottom + dp(10));
                FrameLayout.LayoutParams bsLp = (FrameLayout.LayoutParams) bottomActionSheet.getLayoutParams();
                bsLp.bottomMargin = bottomPad;
                bottomActionSheet.setLayoutParams(bsLp);
                FrameLayout.LayoutParams osLp = (FrameLayout.LayoutParams) ocrResultSheet.getLayoutParams();
                osLp.bottomMargin = bottomPad;
                ocrResultSheet.setLayoutParams(osLp);
                return insets;
            });
        }
    }

    private LinearLayout buildErrorGuidePanel() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(ThemeManager.LIGHT_SURFACE));
        bg.setStroke(dp(1), Color.parseColor(ThemeManager.LIGHT_BORDER));
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);

        TextView title = new TextView(this);
        title.setText("暂时无法直接读取当前屏幕");
        title.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        title.setTextSize(15.5f);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);

        tvErrorDetail = new TextView(this);
        tvErrorDetail.setText("开启无障碍服务或后台小窗授权后，可一键截取任意应用画面并圈选提问；若当前页面受隐私保护禁止截屏，也可改用实时相机拍一下。");
        tvErrorDetail.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT_SUB));
        tvErrorDetail.setTextSize(13f);
        tvErrorDetail.setPadding(0, dp(8), 0, dp(14));
        card.addView(tvErrorDetail);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);

        Button btnRetry = makeActionCapsule("重新抓取", ThemeManager.LIGHT_PRIMARY_BG, ThemeManager.LIGHT_PRIMARY_FG, null);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rLp.setMarginEnd(dp(8));
        btnRetry.setLayoutParams(rLp);
        btnRetry.setOnClickListener(v -> triggerInPlaceScreenCapture());
        row.addView(btnRetry);

        Button btnLiveCam = makeActionCapsule("改用实时相机", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG);
        btnLiveCam.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnLiveCam.setOnClickListener(v -> {
            LiveVisionCameraActivity.launch(this, LiveVisionCameraActivity.MODE_LOOK_AND_ASK);
            finish();
        });
        row.addView(btnLiveCam);
        card.addView(row);

        Button btnBack = makeActionCapsule("返回", ThemeManager.LIGHT_INPUT_BG, ThemeManager.LIGHT_TEXT, ThemeManager.LIGHT_BORDER);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(8);
        btnBack.setLayoutParams(bLp);
        btnBack.setOnClickListener(v -> finish());
        card.addView(btnBack);

        return card;
    }

    private LinearLayout buildBottomActionSheet() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2151B18);
        bg.setStroke(dp(1), Color.parseColor("#2F5A4D"));
        bg.setCornerRadius(dp(18));
        sheet.setBackground(bg);

        // 轻巧可选补充问句输入框（不填也可直接一键点下方 4 颗胶囊）
        etOptionalQuestion = new EditText(this);
        etOptionalQuestion.setHint("补充一句你想问的话（可不填，直接点下方功能）");
        etOptionalQuestion.setTextColor(Color.parseColor("#F7F7F5"));
        etOptionalQuestion.setHintTextColor(Color.parseColor("#92A39C"));
        etOptionalQuestion.setTextSize(12.5f);
        etOptionalQuestion.setSingleLine(true);
        etOptionalQuestion.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable inBg = new GradientDrawable();
        inBg.setColor(Color.parseColor("#202925"));
        inBg.setStroke(1, Color.parseColor("#354740"));
        inBg.setCornerRadius(dp(12));
        etOptionalQuestion.setBackground(inBg);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inLp.bottomMargin = dp(10);
        etOptionalQuestion.setLayoutParams(inLp);
        sheet.addView(etOptionalQuestion);

        // 第一排：主推「离线提取文字（零消耗）」+「翻译这段」
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setBaselineAligned(false);
        LinearLayout.LayoutParams row1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row1Lp.bottomMargin = dp(8);
        row1.setLayoutParams(row1Lp);

        Button btnOfflineOcr = makeActionCapsule(PILL_OFFLINE_OCR, "#1F6F5B", "#F7F7F5", "#3BA387");
        LinearLayout.LayoutParams p1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f);
        p1Lp.setMarginEnd(dp(8));
        btnOfflineOcr.setLayoutParams(p1Lp);
        btnOfflineOcr.setOnClickListener(v -> runOfflineOcrOnSelection());
        row1.addView(btnOfflineOcr);

        Button btnTranslate = makeActionCapsule(PILL_TRANSLATE, "#1C352E", "#E5F3EE", "#3BA387");
        btnTranslate.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.95f));
        btnTranslate.setOnClickListener(v -> dispatchCroppedRegionToMain(VISUAL_ACTION_TRANSLATE, ""));
        row1.addView(btnTranslate);
        sheet.addView(row1);

        // 第二排：「问 AI / 解题」+「记入待办」
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setBaselineAligned(false);

        Button btnAskAi = makeActionCapsule(PILL_ASK_AI, "#3BA387", "#0E1412", "#7AD4BC");
        LinearLayout.LayoutParams p3Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f);
        p3Lp.setMarginEnd(dp(8));
        btnAskAi.setLayoutParams(p3Lp);
        btnAskAi.setOnClickListener(v -> dispatchCroppedRegionToMain(VISUAL_ACTION_ASK_AI, ""));
        row2.addView(btnAskAi);

        Button btnTodo = makeActionCapsule(PILL_SAVE_TODO, "#1C352E", "#E5F3EE", "#3BA387");
        btnTodo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
        btnTodo.setOnClickListener(v -> dispatchCroppedRegionToMain(VISUAL_ACTION_TODO, ""));
        row2.addView(btnTodo);
        sheet.addView(row2);

        return sheet;
    }

    private LinearLayout buildOcrResultSheet() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(ThemeManager.LIGHT_BG));
        bg.setStroke(dp(1), Color.parseColor(ThemeManager.LIGHT_PRIMARY_BG));
        bg.setCornerRadius(dp(18));
        sheet.setBackground(bg);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("离线提取文字结果");
        tvTitle.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvTitle);

        tvOcrMeta = new TextView(this);
        tvOcrMeta.setText("本机离线识别 · 零消耗");
        tvOcrMeta.setTextColor(Color.parseColor(ThemeManager.LIGHT_ACCENT_TEXT));
        tvOcrMeta.setTextSize(11.5f);
        tvOcrMeta.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable metaBg = new GradientDrawable();
        metaBg.setColor(Color.parseColor(ThemeManager.LIGHT_ACCENT_SOFT));
        metaBg.setCornerRadius(dp(99));
        tvOcrMeta.setBackground(metaBg);
        head.addView(tvOcrMeta);

        ImageView ivClose = new ImageView(this);
        ivClose.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 18, Color.parseColor(ThemeManager.LIGHT_TEXT_SUB)));
        ivClose.setPadding(dp(8), dp(4), dp(2), dp(4));
        ivClose.setOnClickListener(v -> {
            hideOcrResultSheet();
            if (cropView.hasActiveSelection()) {
                showBottomActionSheet();
            }
        });
        head.addView(ivClose);
        sheet.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(156));
        sLp.topMargin = dp(10);
        sLp.bottomMargin = dp(12);
        scroll.setLayoutParams(sLp);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(Color.parseColor(ThemeManager.LIGHT_SURFACE));
        boxBg.setStroke(1, Color.parseColor(ThemeManager.LIGHT_BORDER));
        boxBg.setCornerRadius(dp(12));
        scroll.setBackground(boxBg);

        tvOcrBody = new TextView(this);
        tvOcrBody.setTextColor(Color.parseColor(ThemeManager.LIGHT_TEXT));
        tvOcrBody.setTextSize(13.5f);
        tvOcrBody.setTextIsSelectable(true);
        tvOcrBody.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(tvOcrBody);
        sheet.addView(scroll);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);

        Button btnCopy = makeActionCapsule("一键复制", ThemeManager.LIGHT_PRIMARY_BG, ThemeManager.LIGHT_PRIMARY_FG, null);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f);
        cLp.setMarginEnd(dp(6));
        btnCopy.setLayoutParams(cLp);
        btnCopy.setOnClickListener(v -> copyOcrTextToClipboard());
        row.addView(btnCopy);

        Button btnTrans = makeActionCapsule("翻译这段", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        tLp.setMarginEnd(dp(6));
        btnTrans.setLayoutParams(tLp);
        btnTrans.setOnClickListener(v -> dispatchCroppedRegionToMain(VISUAL_ACTION_TRANSLATE, lastOcrExtractedText));
        row.addView(btnTrans);

        Button btnAsk = makeActionCapsule("问 AI", ThemeManager.LIGHT_ACCENT_SOFT, ThemeManager.LIGHT_ACCENT_TEXT, ThemeManager.LIGHT_PRIMARY_BG);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f);
        aLp.setMarginEnd(dp(6));
        btnAsk.setLayoutParams(aLp);
        btnAsk.setOnClickListener(v -> dispatchCroppedRegionToMain(VISUAL_ACTION_ASK_AI, lastOcrExtractedText));
        row.addView(btnAsk);

        Button btnSaveTodo = makeActionCapsule("记待办", ThemeManager.LIGHT_INPUT_BG, ThemeManager.LIGHT_TEXT, ThemeManager.LIGHT_BORDER_STRONG);
        btnSaveTodo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f));
        btnSaveTodo.setOnClickListener(v -> saveOcrTextDirectlyToPocketAndNotify());
        row.addView(btnSaveTodo);

        sheet.addView(row);
        return sheet;
    }

    // ==================== 截屏加载、离线提字与回传主对话逻辑 ====================

    private void loadInitialScreenshot(Intent intent) {
        String shotPath = intent != null ? intent.getStringExtra(EXTRA_SCREENSHOT_PATH) : "";
        boolean autoCap = intent == null || intent.getBooleanExtra(EXTRA_AUTO_CAPTURE, true);
        if (shotPath != null && !shotPath.trim().isEmpty()) {
            loadBitmapFromPathAsync(shotPath.trim());
        } else if (autoCap) {
            triggerInPlaceScreenCapture();
        } else {
            showErrorGuide("未收到屏幕截图，点下方「重新抓取」即可立即识屏。");
        }
    }

    private void loadBitmapFromPathAsync(final String path) {
        showLoading("正在载入屏幕画面…");
        AppExecutors.runBackground(() -> {
            Bitmap decoded = null;
            try {
                File f = new File(path);
                if (f.isFile() && f.length() > 0) {
                    decoded = ChatAttachmentMedia.decodeSampledBitmap(f, 1600, 2600);
                    if (decoded == null) {
                        decoded = BitmapFactory.decodeFile(f.getAbsolutePath());
                    }
                }
            } catch (Throwable ignored) {}
            final Bitmap finalBmp = decoded;
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (finalBmp != null && !finalBmp.isRecycled()) finalBmp.recycle();
                    return;
                }
                if (finalBmp != null) {
                    applyCapturedBitmap(finalBmp);
                } else {
                    triggerInPlaceScreenCapture();
                }
            });
        });
    }

    private void triggerInPlaceScreenCapture() {
        if (capturing) return;
        capturing = true;
        showLoading("正在抓取当前屏幕画面…");
        AppExecutors.runIo(() -> {
            String path = captureCurrentScreenToCacheFile(getApplicationContext());
            Bitmap decoded = null;
            if (path != null && !path.isEmpty()) {
                decoded = BitmapFactory.decodeFile(path);
            }
            final Bitmap finalBmp = decoded;
            capturing = false;
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (finalBmp != null && !finalBmp.isRecycled()) finalBmp.recycle();
                    return;
                }
                if (finalBmp != null) {
                    applyCapturedBitmap(finalBmp);
                } else {
                    showErrorGuide("当前未能抓取到屏幕截图。请确认已开启无障碍服务或后台小窗权限；若目标应用禁止截屏，可点右侧「改用实时相机」。");
                }
            });
        });
    }

    private void applyCapturedBitmap(Bitmap bmp) {
        if (screenBitmap != null && screenBitmap != bmp && !screenBitmap.isRecycled()) {
            try { screenBitmap.recycle(); } catch (Throwable ignored) {}
        }
        screenBitmap = bmp;
        loadingPanel.setVisibility(View.GONE);
        errorPanel.setVisibility(View.GONE);
        cropView.setSourceBitmap(bmp);
        cropView.clearSelection();
        tvTopHint.setText("手指画圈或框选想问的区域");
    }

    private void runOfflineOcrOnSelection() {
        if (ocrRunning) return;
        if (!cropView.hasActiveSelection()) {
            Toast.makeText(getApplicationContext(), "请先在屏幕上画圈或框选一段区域", Toast.LENGTH_SHORT).show();
            return;
        }
        final Bitmap cropped = cropView.cropSelectedBitmap(ScreenCircleCropView.DEFAULT_MAX_CROP_LONG_SIDE_PX);
        if (cropped == null) {
            Toast.makeText(getApplicationContext(), "裁剪区域无效，请重新框选", Toast.LENGTH_SHORT).show();
            return;
        }
        ocrRunning = true;
        bottomActionSheet.setVisibility(View.GONE);
        showLoading("正在离线提取文字（零消耗）…");

        AppExecutors.runBackground(() -> {
            LocalOcrEngine.OcrResult result = LocalOcrEngine.recognizeBitmapSync(
                    getApplicationContext(), cropped, LocalOcrEngine.recommendedFallbackTimeoutMs());
            String savedPath = persistCroppedBitmapToChatMedia(cropped);
            try {
                if (!cropped.isRecycled()) cropped.recycle();
            } catch (Throwable ignored) {}

            ocrRunning = false;
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                loadingPanel.setVisibility(View.GONE);
                lastCroppedSavedPath = savedPath != null ? savedPath : "";
                if (result != null && result.hasReadableText()) {
                    FeedbackController.pulseSuccess(this);
                    lastOcrExtractedText = result.compactText;
                    tvOcrMeta.setText("离线完成 · " + result.elapsedMs + "ms · 零消耗");
                    tvOcrBody.setText(result.compactText);
                    ocrResultSheet.setVisibility(View.VISIBLE);
                } else {
                    String errTip = (result != null && !result.error.isEmpty())
                            ? "未识别到清晰文字（" + result.error + "），可直接点「问 AI / 解题」看图分析"
                            : "选中区域未识别到文字，可直接点「问 AI / 解题」让视觉模型查看";
                    Toast.makeText(getApplicationContext(), errTip, Toast.LENGTH_LONG).show();
                    showBottomActionSheet();
                }
            });
        });
    }

    private void dispatchCroppedRegionToMain(final String action, final String extractedOcrText) {
        if (!cropView.hasActiveSelection() && (lastCroppedSavedPath == null || lastCroppedSavedPath.isEmpty())) {
            Toast.makeText(getApplicationContext(), "请先画圈或框选区域", Toast.LENGTH_SHORT).show();
            return;
        }
        final String customQ = etOptionalQuestion != null ? etOptionalQuestion.getText().toString().trim() : "";
        final String existingPath = lastCroppedSavedPath;
        final Bitmap cropped = (existingPath == null || existingPath.isEmpty())
                ? cropView.cropSelectedBitmap(ScreenCircleCropView.DEFAULT_MAX_CROP_LONG_SIDE_PX)
                : null;
        if ((existingPath == null || existingPath.isEmpty()) && cropped == null) {
            Toast.makeText(getApplicationContext(), "裁剪区域无效，请重新框选", Toast.LENGTH_SHORT).show();
            return;
        }

        showLoading("正在发送局部高清图到对话页…");
        AppExecutors.runBackground(() -> {
            String savedPath = (existingPath != null && !existingPath.isEmpty() && new File(existingPath).isFile())
                    ? existingPath
                    : persistCroppedBitmapToChatMedia(cropped);
            if (cropped != null && !cropped.isRecycled()) {
                try { cropped.recycle(); } catch (Throwable ignored) {}
            }
            final String finalPath = savedPath != null ? savedPath : "";
            final String prompt = resolvePromptForAction(action, customQ, extractedOcrText);
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                loadingPanel.setVisibility(View.GONE);
                if (finalPath.isEmpty()) {
                    Toast.makeText(getApplicationContext(), "保存局部截图失败，请重试", Toast.LENGTH_SHORT).show();
                    showBottomActionSheet();
                    return;
                }
                FeedbackController.pulseSuccess(this);
                Intent returnIntent = buildReturnToMainIntent(
                        this,
                        SOURCE_SCREEN_CIRCLE,
                        action,
                        finalPath,
                        prompt,
                        extractedOcrText,
                        false);
                startActivity(returnIntent);
                finish();
                overridePendingTransition(0, 0);
            });
        });
    }

    private void copyOcrTextToClipboard() {
        if (lastOcrExtractedText == null || lastOcrExtractedText.trim().isEmpty()) {
            Toast.makeText(getApplicationContext(), "暂无可复制文字", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ShellMind 离线提字", lastOcrExtractedText));
            FeedbackController.pulseSuccess(this);
            Toast.makeText(getApplicationContext(), "已复制提取到的文字", Toast.LENGTH_SHORT).show();
        }
    }

    private void saveOcrTextDirectlyToPocketAndNotify() {
        String text = lastOcrExtractedText != null ? lastOcrExtractedText.trim() : "";
        if (text.isEmpty()) {
            dispatchCroppedRegionToMain(VISUAL_ACTION_TODO, "");
            return;
        }
        String topic = text.length() > 36 ? text.substring(0, 36) + "…" : text;
        DualMemoryVault.addPocketItem(getApplicationContext(), "screen_circle", topic, text, 72);
        FeedbackController.pulseSuccess(this);
        Toast.makeText(getApplicationContext(), "已直接记入随手暂存待办", Toast.LENGTH_SHORT).show();
        finish();
    }

    private String persistCroppedBitmapToChatMedia(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, bos);
            byte[] jpegBytes = bos.toByteArray();
            if (jpegBytes.length == 0) return "";
            HarnessSessionStore.Attachment att = ChatAttachmentMedia.saveJpegBytesToDir(
                    ChatAttachmentMedia.getMediaDir(getApplicationContext()),
                    jpegBytes,
                    "圈选识屏.jpg");
            return att != null ? att.localPath : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void showLoading(String msg) {
        errorPanel.setVisibility(View.GONE);
        tvLoadingMsg.setText(msg != null ? msg : "处理中…");
        loadingPanel.setVisibility(View.VISIBLE);
    }

    private void showErrorGuide(String detail) {
        loadingPanel.setVisibility(View.GONE);
        bottomActionSheet.setVisibility(View.GONE);
        ocrResultSheet.setVisibility(View.GONE);
        tvErrorDetail.setText(detail);
        errorPanel.setVisibility(View.VISIBLE);
    }

    private void showBottomActionSheet() {
        ocrResultSheet.setVisibility(View.GONE);
        bottomActionSheet.setVisibility(View.VISIBLE);
    }

    private void hideOcrResultSheet() {
        if (ocrResultSheet != null) {
            ocrResultSheet.setVisibility(View.GONE);
        }
    }

    private TextView makeTopPill(String text, String bgHex, String fgHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        tv.setTextSize(12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, 0x33FFFFFF));
        gd.setCornerRadius(dp(99));
        tv.setBackground(gd);
        return tv;
    }

    private Button makeActionCapsule(String label, String bgHex, String fgHex, String strokeHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        b.setTextSize(12.8f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(42));
        b.setMinimumHeight(dp(42));
        b.setIncludeFontPadding(false);
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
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
